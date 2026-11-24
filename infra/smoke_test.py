"""End-to-end smoke test against a deployed Glimpse API (M1 upload, M2 sharing, M3 faces).

Use a photo without people unless everyone pictured agreed to face analysis
(design section 19). Such a photo exercises the worker (NO_FACE) and the
single-face check (NO_FACE_FOUND) without any personal data.

Uses only the Python standard library. Two confirmed Cognito users are needed;
see infra/README.md ("Smoke test") for creating them without sending email.

    python infra/smoke_test.py --api https://xxxx.execute-api.us-east-1.amazonaws.com/v1 \
        --region us-east-1 --client-id xxxx --photo path/to/photo.jpg

Credentials come from the environment, never from arguments or logs:
    GLIMPSE_SMOKE_A_EMAIL, GLIMPSE_SMOKE_A_PASSWORD, GLIMPSE_SMOKE_B_EMAIL, GLIMPSE_SMOKE_B_PASSWORD

The test creates one album owned by A and deletes it at the end. With
--verify-cleanup (needs boto3 and AWS credentials for the account) it also
waits for the worker and checks on the server that nothing of the album is
left: Collection, every S3 version, records, and that every Job succeeded (AT-12).
Presigned URLs, tokens and passwords are never printed.
"""

import argparse
import base64
import hashlib
import json
import os
import sys
import time
import uuid
from urllib import error, parse, request

RESULTS = []


def check(name, condition, detail=""):
    RESULTS.append((name, bool(condition), detail))
    mark = "PASS" if condition else "FAIL"
    print(f"[{mark}] {name}" + (f" — {detail}" if detail and not condition else ""))
    return bool(condition)


def http(method, url, headers=None, body=None):
    data = None
    headers = dict(headers or {})
    if isinstance(body, (dict, list)):
        data = json.dumps(body).encode("utf-8")
        headers.setdefault("Content-Type", "application/json")
    elif isinstance(body, bytes):
        data = body
    req = request.Request(url, data=data, headers=headers, method=method)
    try:
        with request.urlopen(req, timeout=30) as resp:
            return resp.status, resp.read()
    except error.HTTPError as exc:
        return exc.code, exc.read()


def as_json(raw):
    try:
        return json.loads(raw.decode("utf-8")) if raw else {}
    except ValueError:
        return {}


def sign_in(region, client_id, email, password):
    status, raw = http(
        "POST",
        f"https://cognito-idp.{region}.amazonaws.com/",
        {"Content-Type": "application/x-amz-json-1.1",
         "X-Amz-Target": "AWSCognitoIdentityProviderService.InitiateAuth"},
        json.dumps({"AuthFlow": "USER_PASSWORD_AUTH", "ClientId": client_id,
                    "AuthParameters": {"USERNAME": email, "PASSWORD": password}}).encode(),
    )
    body = as_json(raw)
    if status != 200 or "AuthenticationResult" not in body:
        raise SystemExit(f"Sign-in failed for {email}: HTTP {status} {body.get('__type', '')}")
    return body["AuthenticationResult"]["AccessToken"]


class Client:
    def __init__(self, api, token):
        self.api = api.rstrip("/")
        self.token = token

    def call(self, method, path, body=None):
        headers = {"Authorization": f"Bearer {self.token}"} if self.token else {}
        status, raw = http(method, self.api + path, headers, body)
        return status, as_json(raw)


def verify_cleanup(stack, region, album_id, wait_seconds=180):
    """AT-12 on the real account: after the worker finishes, nothing of the album remains."""
    import boto3  # only this optional check needs the SDK
    from boto3.dynamodb.conditions import Attr, Key

    session = boto3.Session(region_name=region)
    stacks = session.client("cloudformation").describe_stacks(StackName=stack)["Stacks"][0]
    outputs = {o["OutputKey"]: o["OutputValue"] for o in stacks["Outputs"]}
    stage = {p["ParameterKey"]: p.get("ParameterValue") for p in stacks["Parameters"]}.get("Stage", "dev")
    table = session.resource("dynamodb").Table(outputs["TableName"])
    pk = f"ALBUM#{album_id}"

    deadline = time.time() + wait_seconds
    meta = {}
    while time.time() < deadline:
        meta = table.get_item(Key={"PK": pk, "SK": "META"}, ConsistentRead=True).get("Item", {})
        if meta.get("status") == "DELETED":
            break
        time.sleep(5)
    check("AT-12 worker finished: album is DELETED", meta.get("status") == "DELETED", f"status {meta.get('status')}")

    rest = table.query(KeyConditionExpression=Key("PK").eq(pk), ConsistentRead=True)["Items"]
    check("AT-12 no photo, member, face or profile records remain",
          [i["SK"] for i in rest] == ["META"], f"{[i['SK'] for i in rest]}")
    s3 = session.client("s3")
    versions = 0
    for prefix in (f"originals/{album_id}/", f"references/{album_id}/"):
        listing = s3.list_object_versions(Bucket=outputs["PhotoBucketName"], Prefix=prefix)
        versions += len(listing.get("Versions", [])) + len(listing.get("DeleteMarkers", []))
    check("AT-12 every S3 version and delete marker is gone", versions == 0, f"{versions} left")
    found = session.client("rekognition").list_collections()["CollectionIds"]
    check("AT-12 Rekognition Collection is gone", f"glimpse-{stage}-{album_id}" not in found)
    invites = table.scan(FilterExpression=Attr("PK").begins_with("INVITE#") & Attr("albumId").eq(album_id))["Items"]
    check("AT-12 invites are gone", not invites, f"{len(invites)} left")
    jobs = table.scan(FilterExpression=Attr("PK").begins_with("JOB#") & Attr("albumId").eq(album_id))["Items"]
    unfinished = sorted(f"{j['type']}:{j['status']}" for j in jobs if j["status"] != "SUCCEEDED")
    check("AT-10 every Job of the album SUCCEEDED", jobs and not unfinished, f"{unfinished}")
    dlq = session.client("sqs").get_queue_attributes(QueueUrl=outputs["JobDeadLetterQueueUrl"],
                                                     AttributeNames=["ApproximateNumberOfMessages"])
    count = int(dlq["Attributes"]["ApproximateNumberOfMessages"])
    check("AT-10 dead-letter queue is empty", count == 0, f"{count} messages")


def main():
    parser = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    parser.add_argument("--api", required=True)
    parser.add_argument("--region", required=True)
    parser.add_argument("--client-id", required=True)
    parser.add_argument("--photo", required=True, help="JPEG under 5MB")
    parser.add_argument("--verify-cleanup", metavar="STACK",
                        help="stack name; check server-side cleanup after the album is deleted (AT-12)")
    args = parser.parse_args()

    env = {k: os.environ.get(k) for k in (
        "GLIMPSE_SMOKE_A_EMAIL", "GLIMPSE_SMOKE_A_PASSWORD", "GLIMPSE_SMOKE_B_EMAIL", "GLIMPSE_SMOKE_B_PASSWORD")}
    missing = [k for k, v in env.items() if not v]
    if missing:
        raise SystemExit("Missing environment variables: " + ", ".join(missing))
    with open(args.photo, "rb") as handle:
        photo = handle.read()
    if not photo.startswith(b"\xff\xd8\xff"):
        raise SystemExit("--photo must be a JPEG file")

    run = uuid.uuid4().hex[:12]
    anonymous = Client(args.api, None)
    status, _ = anonymous.call("GET", "/albums")
    check("AT-01 no token is rejected (401)", status == 401, f"got {status}")
    status, _ = Client(args.api, "not.a.token").call("GET", "/albums")
    check("AT-01 invalid token is rejected (401)", status == 401, f"got {status}")

    a = Client(args.api, sign_in(args.region, args.client_id, env["GLIMPSE_SMOKE_A_EMAIL"], env["GLIMPSE_SMOKE_A_PASSWORD"]))
    b = Client(args.api, sign_in(args.region, args.client_id, env["GLIMPSE_SMOKE_B_EMAIL"], env["GLIMPSE_SMOKE_B_PASSWORD"]))
    check("Cognito sign-in for both users", True)

    status, album = a.call("POST", "/albums", {"title": f"smoke {run}", "requestId": f"smoke-album-{run}"})
    check("A creates album (202)", status == 202 and album.get("status") == "ACTIVE", f"{status} {album}")
    album_id = album.get("albumId", "")
    status, again = a.call("POST", "/albums", {"title": f"smoke {run}", "requestId": f"smoke-album-{run}"})
    check("Retried create returns the same album", again.get("albumId") == album_id, f"{status} {again}")

    status, _ = b.call("GET", f"/albums/{album_id}")
    check("B cannot see the album before joining (404)", status == 404, f"got {status}")

    status, invite = a.call("POST", f"/albums/{album_id}/invites")
    check("A creates invite link (201)", status == 201 and "inviteUrl" in invite, f"{status}")
    token = parse.parse_qs(parse.urlparse(invite.get("inviteUrl", "")).query).get("token", [""])[0]

    status_b, joined = b.call("POST", "/invitations/accept", {"token": token})
    check("B joins with the link (200, MEMBER)", status_b == 200 and joined.get("role") == "MEMBER", f"{status_b} {joined}")
    status, _ = b.call("POST", "/invitations/accept", {"token": token})
    check("Joining again is harmless (200)", status == 200, f"got {status}")
    status, _ = b.call("POST", f"/albums/{album_id}/invites")
    check("Member cannot create invites (403)", status == 403, f"got {status}")
    status, detail = a.call("GET", f"/albums/{album_id}")
    check("memberCount is 2", detail.get("memberCount") == 2, f"{status} {detail}")

    checksum = base64.b64encode(hashlib.sha256(photo).digest()).decode()
    status, upload = b.call("POST", f"/albums/{album_id}/photos/uploads", {
        "fileName": os.path.basename(args.photo), "mimeType": "image/jpeg", "byteSize": len(photo),
        "checksumSha256": checksum, "requestId": f"smoke-photo-{run}"})
    check("B requests upload URL (201)", status == 201 and "uploadUrl" in upload, f"{status}")
    put_status, _ = http("PUT", upload.get("uploadUrl", ""), upload.get("requiredHeaders", {}), photo)
    check("B PUTs the original to S3 (200)", put_status == 200, f"got {put_status}")
    photo_id = upload.get("photoId", "")
    status, done = b.call("POST", f"/albums/{album_id}/photos/{photo_id}/complete", {"requestId": f"smoke-complete-{run}"})
    check("Upload confirmed (202 QUEUED)", status == 202 and done.get("status") == "QUEUED", f"{status} {done}")
    status, done2 = b.call("POST", f"/albums/{album_id}/photos/{photo_id}/complete", {})
    check("Retried complete gives the same result", status == 202 and done2.get("status") == "QUEUED", f"{status}")

    status, listing = a.call("GET", f"/albums/{album_id}/photos")
    ids = [item.get("photoId") for item in listing.get("items", [])]
    check("A sees B's photo in the album", photo_id in ids, f"{status} {ids}")
    status, download = a.call("GET", f"/albums/{album_id}/photos/{photo_id}/download")
    get_status, original = http("GET", download.get("downloadUrl", "")) if status == 200 else (status, b"")
    check("AT-08 downloaded original matches the upload (SHA-256)",
          get_status == 200 and hashlib.sha256(original).digest() == hashlib.sha256(photo).digest(), f"{get_status}")

    # M3: the worker analyses the confirmed photo (SD-03). A photo without faces
    # ends as NO_FACE, one with faces as READY; both stay visible in the album.
    final = ""
    for _ in range(30):
        status, listing = a.call("GET", f"/albums/{album_id}/photos")
        final = next((i.get("status") for i in listing.get("items", []) if i.get("photoId") == photo_id), "")
        if final not in ("QUEUED", "PROCESSING"):
            break
        time.sleep(2)
    check("M3 worker finished analysis (READY or NO_FACE)", final in ("READY", "NO_FACE"), f"status {final}")

    # Face profile with the same photo: exactly one face → READY, otherwise refused (SD-04).
    status, ref = b.call("POST", f"/albums/{album_id}/face-profile/uploads",
                         {"mimeType": "image/jpeg", "byteSize": len(photo)})
    check("M3 reference upload URL (201)", status == 201 and "referenceId" in ref, f"{status}")
    put_status, _ = http("PUT", ref.get("uploadUrl", ""), ref.get("requiredHeaders", {}), photo)
    status, profile = b.call("GET", f"/albums/{album_id}/face-profile")
    consent = profile.get("currentConsentVersion", "")
    status, registered = b.call("PUT", f"/albums/{album_id}/face-profile",
                                {"referenceId": ref.get("referenceId"), "consentVersion": consent, "accepted": True})
    one_face = status == 200 and registered.get("status") == "READY"
    refused = status == 400 and registered.get("code") in ("NO_FACE_FOUND", "MULTIPLE_FACES")
    check("M3 profile is READY for one face or refused otherwise", put_status == 200 and (one_face or refused),
          f"{status} {registered.get('code') or registered.get('status')}")
    status, found = b.call("POST", f"/albums/{album_id}/searches", {})
    if one_face:
        check("M3 search answers with my photos (200)", status == 200 and "items" in found, f"{status}")
    else:
        check("M3 search without a profile asks for one (409)",
              status == 409 and found.get("code") == "PROFILE_REQUIRED", f"{status} {found.get('code')}")
    status, revoked = b.call("DELETE", f"/albums/{album_id}/face-profile")
    check("M3 revoke answers REVOKED (202)", status == 202 and revoked.get("status") == "REVOKED", f"{status} {revoked}")

    status, big = b.call("POST", f"/albums/{album_id}/photos/uploads", {
        "fileName": "big.jpg", "mimeType": "image/jpeg", "byteSize": 5 * 1024 * 1024 + 1,
        "checksumSha256": checksum, "requestId": f"smoke-big-{run}"})
    check("Over 5MB is refused (413)", status == 413, f"{status} {big.get('code')}")
    status, gif = b.call("POST", f"/albums/{album_id}/photos/uploads", {
        "fileName": "a.gif", "mimeType": "image/gif", "byteSize": 10,
        "checksumSha256": checksum, "requestId": f"smoke-gif-{run}"})
    check("Non JPEG/PNG is refused (400)", status == 400, f"{status} {gif.get('code')}")

    status, _ = a.call("DELETE", f"/albums/{album_id}/members/me")
    check("Owner cannot leave (409)", status == 409, f"got {status}")
    status, _ = b.call("DELETE", f"/albums/{album_id}/members/me")
    check("B leaves (204)", status == 204, f"got {status}")
    status, _ = b.call("GET", f"/albums/{album_id}/photos")
    check("AT-11 B loses access after leaving (404)", status == 404, f"got {status}")
    status, _ = b.call("GET", f"/albums/{album_id}/photos/{photo_id}/download")
    check("AT-11 B gets no new download URL (404)", status == 404, f"got {status}")

    status, _ = a.call("DELETE", f"/albums/{album_id}/invites/{invite.get('inviteId', '')}")
    check("A revokes the invite (204)", status == 204, f"got {status}")
    status, rejoin = b.call("POST", "/invitations/accept", {"token": token})
    check("AT-02 revoked link is refused (409)", status == 409 and rejoin.get("code") == "INVITE_REVOKED", f"{status} {rejoin.get('code')}")

    # M4: photo deletion hides at once and the queue-driven worker finishes it (UC-10, AT-09).
    status, _ = a.call("DELETE", f"/albums/{album_id}/photos/{photo_id}")
    check("M4 owner deletes the photo (202 DELETING)", status == 202, f"got {status}")
    status, listing = a.call("GET", f"/albums/{album_id}/photos")
    ids = [item.get("photoId") for item in listing.get("items", [])]
    check("M4 deleted photo leaves the list at once", photo_id not in ids, f"{status} {ids}")
    status, _ = a.call("GET", f"/albums/{album_id}/photos/{photo_id}/download")
    check("M4 deleted photo has no download URL (404)", status == 404, f"got {status}")
    status, again = a.call("DELETE", f"/albums/{album_id}/photos/{photo_id}")
    check("M4 deleting again gives the same answer (202)", status == 202, f"got {status}")

    # M4: album deletion ends access for everyone, then cleans up (UC-12, AT-12).
    status, deleting = a.call("DELETE", f"/albums/{album_id}")
    check("M4 owner deletes the album (202 DELETING)",
          status == 202 and deleting.get("status") == "DELETING", f"{status} {deleting}")
    status, _ = a.call("GET", f"/albums/{album_id}")
    check("M4 deleted album is not found (404)", status == 404, f"got {status}")
    status, albums = a.call("GET", "/albums?limit=100")
    listed = [item.get("albumId") for item in albums.get("items", [])]
    check("M4 deleted album leaves the album list", album_id not in listed, f"{status}")

    if args.verify_cleanup:
        verify_cleanup(args.verify_cleanup, args.region, album_id)

    failed = [name for name, ok, _ in RESULTS if not ok]
    print(f"\n{len(RESULTS) - len(failed)}/{len(RESULTS)} passed. album={album_id}")
    return 1 if failed else 0


if __name__ == "__main__":
    sys.exit(main())
