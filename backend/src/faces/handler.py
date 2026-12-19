"""Face profile and search API (design section 09, SD-04, SD-05, UC-07, UC-08, UC-11).

POST   /albums/{albumId}/face-profile/uploads  URL for the caller's own reference photo
PUT    /albums/{albumId}/face-profile          consent + verify exactly one face → READY
GET    /albums/{albumId}/face-profile          caller's profile status
DELETE /albums/{albumId}/face-profile          revoke: search blocked at once, reference deleted
POST   /albums/{albumId}/searches              photos in this album where the caller was found,
                                               plus "is this you?" candidates (issue #22)
PUT    /albums/{albumId}/face-profile/matches/{photoId}
                                               confirm / reject a candidate, or add a photo by hand

A profile belongs to one album and one user. Only members with a READY profile
are ever looked for in photos (consent-only matching, common/matching.py); the
worker stores "member appears in photo" matches and search simply reads them.
"""

import re
import uuid

from boto3.dynamodb.conditions import Key
from botocore.exceptions import ClientError

from common import aws, jobs, keys
from common.access import require_member
from common.aws import bucket_name, dynamodb, s3, table, table_name, to_ddb
from common.faces import CONSENT_VERSION, revoke_profile
from common.http import ApiError, bad_request, iso, iso_after, make_handler, now
from common.matching import CANDIDATE, CONFIRMED, MANUAL, MIN_FACE_CONFIDENCE, MINE, REJECTED, record_match, tier
from common.storage import (
    ANALYSIS_PENDING_STATUSES,
    FILE_SIGNATURES,
    MAX_PHOTO_BYTES,
    presigned_get,
    read_version,
)

UPLOAD_URL_SECONDS = 300
REFERENCE_ID_PATTERN = re.compile(r"^[0-9a-f]{32}$")


def _profile_key(album_id: str, user_id: str) -> dict:
    return {"PK": keys.album_pk(album_id), "SK": keys.profile_sk(user_id)}


def _get_profile(album_id: str, user_id: str):
    return table().get_item(Key=_profile_key(album_id, user_id), ConsistentRead=True).get("Item")


def _profile_view(profile) -> dict:
    view = {"status": "NONE", "currentConsentVersion": CONSENT_VERSION}
    if profile:
        view["status"] = profile["status"]
        if profile.get("status") == "READY":
            view["consentVersion"] = profile.get("consentVersion")
            view["consentedAt"] = profile.get("consentedAt")
    return view


def create_reference_upload(request):
    user_id = request.user_id
    album_id = request.path_id("albumId")
    require_member(album_id, user_id)
    data = request.json()
    mime_type = data.get("mimeType")
    if mime_type not in FILE_SIGNATURES:
        raise bad_request("UNSUPPORTED_MEDIA_TYPE", "JPEG 또는 PNG 사진만 등록할 수 있습니다.")
    size = data.get("byteSize")
    if isinstance(size, bool) or not isinstance(size, int) or size <= 0:
        raise bad_request("INVALID_BYTE_SIZE", "byteSize는 1 이상의 정수여야 합니다.")
    if size > MAX_PHOTO_BYTES:
        raise ApiError(413, "PAYLOAD_TOO_LARGE", "사진은 5MB 이하만 등록할 수 있습니다.")
    reference_id = uuid.uuid4().hex
    url = s3().generate_presigned_url(
        "put_object",
        Params={"Bucket": bucket_name(), "Key": keys.reference_object_key(album_id, user_id, reference_id),
                "ContentType": mime_type},
        ExpiresIn=UPLOAD_URL_SECONDS,
    )
    return 201, {
        "referenceId": reference_id,
        "uploadUrl": url,
        "method": "PUT",
        "requiredHeaders": {"Content-Type": mime_type},
        "expiresAt": iso_after(UPLOAD_URL_SECONDS),
    }


def _discard(key: str, version_id: str) -> None:
    try:
        s3().delete_object(Bucket=bucket_name(), Key=key, VersionId=version_id)
    except ClientError:
        pass  # leftover uploads are also removed when the profile is replaced or revoked


def _delete_other_references(album_id: str, user_id: str, keep_key: str, keep_version: str) -> None:
    prefix = keys.reference_prefix(album_id, user_id)
    paginator = s3().get_paginator("list_object_versions")
    for page in paginator.paginate(Bucket=bucket_name(), Prefix=prefix):
        targets = [
            {"Key": entry["Key"], "VersionId": entry["VersionId"]}
            for entry in page.get("Versions", []) + page.get("DeleteMarkers", [])
            if entry["Key"].startswith(prefix)
            and not (entry["Key"] == keep_key and entry["VersionId"] == keep_version)
        ]
        if targets:
            s3().delete_objects(Bucket=bucket_name(), Delete={"Objects": targets, "Quiet": True})


def register_profile(request):
    user_id = request.user_id
    album_id = request.path_id("albumId")
    require_member(album_id, user_id)
    data = request.json()
    if data.get("accepted") is not True:
        raise bad_request("CONSENT_REQUIRED", "얼굴 등록에 동의해야 등록할 수 있습니다.")
    if data.get("consentVersion") != CONSENT_VERSION:
        raise ApiError(409, "CONSENT_OUTDATED", "동의 안내가 바뀌었습니다. 최신 안내를 확인한 뒤 다시 동의해 주세요.")
    reference_id = data.get("referenceId")
    if not isinstance(reference_id, str) or not REFERENCE_ID_PATTERN.match(reference_id):
        raise bad_request("INVALID_REFERENCE", "referenceId가 올바르지 않습니다.")

    # The key is built from the caller's own ID, so nobody can register someone else's upload.
    key = keys.reference_object_key(album_id, user_id, reference_id)
    try:
        head = s3().head_object(Bucket=bucket_name(), Key=key)
    except ClientError as error:
        if error.response.get("Error", {}).get("Code") in ("404", "NoSuchKey", "NotFound"):
            raise ApiError(409, "UPLOAD_NOT_FOUND", "업로드된 사진이 없습니다. 사진을 올린 뒤 다시 시도해 주세요.",
                           retryable=True)
        raise
    version_id = head.get("VersionId")
    mime_type = head.get("ContentType")
    if not version_id or version_id == "null":
        raise RuntimeError("Photo bucket must have versioning enabled")
    content = read_version(key, version_id)
    if len(content) > MAX_PHOTO_BYTES or mime_type not in FILE_SIGNATURES \
            or not content.startswith(FILE_SIGNATURES[mime_type]):
        _discard(key, version_id)
        raise bad_request("INVALID_IMAGE", "5MB 이하의 JPEG 또는 PNG 사진을 선택해 주세요.")

    try:
        details = aws.rekognition().detect_faces(Image={"Bytes": content}, Attributes=["DEFAULT"])["FaceDetails"]
    except ClientError as error:
        if error.response["Error"]["Code"] in ("InvalidImageFormatException", "ImageTooLargeException",
                                               "InvalidParameterException"):
            _discard(key, version_id)
            raise bad_request("INVALID_IMAGE", "사진을 읽을 수 없습니다. 다른 사진을 선택해 주세요.")
        raise
    faces = [face for face in details if face.get("Confidence", 0) >= MIN_FACE_CONFIDENCE]
    if len(faces) != 1:
        # A failed check keeps any existing profile untouched (UC-07).
        _discard(key, version_id)
        if not faces:
            raise bad_request("NO_FACE_FOUND", "얼굴을 찾지 못했습니다. 얼굴이 잘 보이는 정면 사진을 선택해 주세요.")
        raise bad_request("MULTIPLE_FACES", "사진에 얼굴이 여러 개 있습니다. 본인 얼굴만 나온 사진을 선택해 주세요.")

    # Membership may have ended while Rekognition was working.
    require_member(album_id, user_id)
    consented_at = iso(now())
    profile = {
        **_profile_key(album_id, user_id),
        "albumId": album_id,
        "userId": user_id,
        "status": "READY",
        "referenceId": reference_id,
        "referenceKey": key,
        "versionId": version_id,
        "mimeType": mime_type,
        "consentVersion": CONSENT_VERSION,
        "consentedAt": consented_at,
        # Photos already in the album are matched by a Job; search says so until it ends.
        "matchStatus": "MATCHING",
    }
    job = jobs.new_job(jobs.match_profile_job_id(reference_id), jobs.MATCH_PROFILE, album_id,
                       userId=user_id, referenceVersionId=version_id)
    try:
        dynamodb().transact_write_items(TransactItems=[
            {"Put": {"TableName": table_name(), "Item": to_ddb(profile)}},
            jobs.put_in_transaction(job, table_name()),
        ])
    except ClientError as error:
        if error.response["Error"]["Code"] != "TransactionCanceledException":
            raise
        # Same reference registered twice: the first request already did all of this.
    # Replacing a profile: the pointer moved first, now remove the old reference (SD-04).
    _delete_other_references(album_id, user_id, key, version_id)
    return 200, {"status": "READY", "consentVersion": CONSENT_VERSION, "consentedAt": consented_at,
                 "currentConsentVersion": CONSENT_VERSION}


def get_profile(request):
    user_id = request.user_id
    album_id = request.path_id("albumId")
    require_member(album_id, user_id)
    return 200, _profile_view(_get_profile(album_id, user_id))


def delete_profile(request):
    user_id = request.user_id
    album_id = request.path_id("albumId")
    require_member(album_id, user_id)
    status = revoke_profile(album_id, user_id)
    return 202, {"status": "REVOKED" if status == "NONE" else status}


def _batch_get(keys_list: list) -> list:
    items = []
    for start in range(0, len(keys_list), 100):
        pending = {table_name(): {"Keys": keys_list[start:start + 100], "ConsistentRead": True}}
        for _ in range(5):
            response = aws.dynamodb_resource().batch_get_item(RequestItems=pending)
            items += response.get("Responses", {}).get(table_name(), [])
            pending = response.get("UnprocessedKeys") or {}
            if not pending:
                break
        else:
            raise ApiError(503, "SERVICE_UNAVAILABLE", "잠시 후 다시 시도해 주세요.", retryable=True)
    return items


def _pending_count(album_id: str, include_ready: bool) -> int:
    """Photos that cannot be in the result yet: not analyzed, or (while the caller's
    new face is still being matched against the album) not compared yet."""
    waiting = set(ANALYSIS_PENDING_STATUSES) | ({"READY"} if include_ready else set())
    query = {"KeyConditionExpression": Key("PK").eq(keys.album_pk(album_id)) & Key("SK").begins_with(keys.PHOTO_PREFIX),
             "ProjectionExpression": "#s", "ExpressionAttributeNames": {"#s": "status"}}
    count = 0
    while True:
        page = table().query(**query)
        count += sum(1 for item in page.get("Items", []) if item.get("status") in waiting)
        if "LastEvaluatedKey" not in page:
            return count
        query["ExclusiveStartKey"] = page["LastEvaluatedKey"]


def _my_matches(album_id: str, user_id: str) -> list:
    query = {
        "KeyConditionExpression": Key("PK").eq(keys.album_pk(album_id))
        & Key("SK").begins_with(keys.match_user_prefix(user_id)),
        "ConsistentRead": True,
    }
    found = []
    while True:
        page = table().query(**query)
        found += page.get("Items", [])
        if "LastEvaluatedKey" not in page:
            return found
        query["ExclusiveStartKey"] = page["LastEvaluatedKey"]


def _require_ready_profile(album_id: str, user_id: str) -> dict:
    profile = _get_profile(album_id, user_id)
    if not profile or profile.get("status") != "READY":
        raise ApiError(409, "PROFILE_REQUIRED", "내 사진을 찾으려면 먼저 얼굴을 등록해 주세요.")
    return profile


def search(request):
    user_id = request.user_id
    album_id = request.path_id("albumId")
    album, _ = require_member(album_id, user_id)
    profile = _require_ready_profile(album_id, user_id)
    matching = profile.get("matchStatus") == "MATCHING"
    result = {"items": [], "truncated": False, "pendingCount": _pending_count(album_id, include_ready=matching),
              "indexRevision": int(album.get("indexRevision", 0))}

    # Matches are kept per album (AT-07) and count only for the current reference photo.
    current = {
        match["photoId"]: match for match in _my_matches(album_id, user_id)
        if match.get("referenceVersionId") == profile["versionId"] and tier(match)
    }
    photos = _batch_get([{"PK": keys.album_pk(album_id), "SK": keys.photo_sk(photo_id)} for photo_id in current])
    usable = {
        photo["photoId"]: photo for photo in photos
        if photo.get("status") == "READY" and int(photo.get("generation", 0)) == int(current[photo["photoId"]]["photoGeneration"])
    }

    # Re-check right before answering: leaving or revoking during the search wins (SD-05 step 8).
    require_member(album_id, user_id)
    _require_ready_profile(album_id, user_id)

    def score(photo_id):
        similarity = current[photo_id].get("similarity")
        return float(similarity) if similarity is not None else -1.0  # added by hand: last

    mine = sorted((p for p in usable if tier(current[p]) == MINE), key=score, reverse=True)
    candidates = sorted((p for p in usable if tier(current[p]) == CANDIDATE), key=score, reverse=True)
    result["items"] = [
        {
            "photoId": photo_id,
            # A ranking value, not a probability or an identity check (section 01).
            "similarity": round(score(photo_id), 1) if score(photo_id) >= 0 else None,
            "confirmed": current[photo_id].get("decision") == CONFIRMED,
            "createdAt": usable[photo_id]["createdAt"],
            "displayUrl": presigned_get(usable[photo_id]),
        }
        for photo_id in mine
    ]
    # "Is this me?" (issue #22): best first, a few at a time; no score is shown for them.
    result["candidateCount"] = len(candidates)
    result["candidates"] = [
        {
            "photoId": photo_id,
            "createdAt": usable[photo_id]["createdAt"],
            "displayUrl": presigned_get(usable[photo_id]),
            "faceBox": _face_box(current[photo_id].get("faceBox")),
        }
        for photo_id in candidates[:CANDIDATE_LIMIT]
    ]
    return 200, result


CANDIDATE_LIMIT = 10
DECISIONS = (CONFIRMED, REJECTED, None)


def _face_box(box):
    if not box:
        return None
    return {side.lower(): float(box[side]) for side in ("Left", "Top", "Width", "Height") if side in box}


def decide_match(request):
    """PUT /albums/{albumId}/face-profile/matches/{photoId}  {"decision": "CONFIRMED" | "REJECTED" | null}

    CONFIRMED on a candidate makes it mine; CONFIRMED on a photo with no match is
    "I am in this photo" (added by hand). REJECTED hides a candidate for good.
    null undoes the last decision (a hand-added photo is removed again).
    """
    user_id = request.user_id
    album_id = request.path_id("albumId")
    photo_id = request.path_id("photoId")
    body = request.json()
    if "decision" not in body or body["decision"] not in DECISIONS:
        raise bad_request("INVALID_DECISION", "decision은 CONFIRMED, REJECTED 또는 null이어야 해요.")
    decision = body["decision"]

    require_member(album_id, user_id)
    profile = _require_ready_profile(album_id, user_id)
    photo = table().get_item(Key={"PK": keys.album_pk(album_id), "SK": keys.photo_sk(photo_id)},
                             ConsistentRead=True).get("Item")
    if not photo or photo.get("status") != "READY":
        raise ApiError(404, "NOT_FOUND", "사진을 찾을 수 없어요.")
    match_key = {"PK": keys.album_pk(album_id), "SK": keys.match_sk(user_id, photo_id)}
    match = table().get_item(Key=match_key, ConsistentRead=True).get("Item")
    if match and (match.get("referenceVersionId") != profile["versionId"]
                  or int(match.get("photoGeneration", -1)) != int(photo.get("generation", 0))):
        match = None  # left over from an older reference photo or analysis: does not count

    if match is None:
        if decision != CONFIRMED:
            raise ApiError(404, "NOT_FOUND", "확인할 후보가 없어요.")
        if not record_match(album_id, profile, photo, None, manual=True):
            raise ApiError(409, "CONFLICT", "얼굴 등록이나 사진이 바뀌었어요. 다시 시도해 주세요.", retryable=True)
    elif decision != CONFIRMED and match.get("source") == MANUAL:
        table().delete_item(Key=match_key)  # undoing "I am in this photo"
    else:
        update = ("SET #decision = :d" if decision else "REMOVE #decision")
        try:
            table().update_item(
                Key=match_key,
                UpdateExpression=update,
                ConditionExpression="referenceVersionId = :v",
                ExpressionAttributeNames={"#decision": "decision"},
                ExpressionAttributeValues={":v": profile["versionId"], **({":d": decision} if decision else {})},
            )
        except ClientError as error:
            if error.response["Error"]["Code"] != "ConditionalCheckFailedException":
                raise
            raise ApiError(409, "CONFLICT", "얼굴 등록이 바뀌었어요. 다시 찾아 주세요.", retryable=True)

    stored = table().get_item(Key=match_key, ConsistentRead=True).get("Item")
    return 200, {"photoId": photo_id, "decision": (stored or {}).get("decision"),
                 "inMyPhotos": bool(stored and tier(stored) == MINE)}


handler = make_handler({
    "POST /albums/{albumId}/face-profile/uploads": create_reference_upload,
    "PUT /albums/{albumId}/face-profile": register_profile,
    "GET /albums/{albumId}/face-profile": get_profile,
    "DELETE /albums/{albumId}/face-profile": delete_profile,
    "POST /albums/{albumId}/searches": search,
    "PUT /albums/{albumId}/face-profile/matches/{photoId}": decide_match,
})
