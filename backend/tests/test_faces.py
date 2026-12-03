import os

import boto3
import pytest

from albums.handler import handler as albums
from common import keys
from common.faces import CONSENT_VERSION
from conftest import USER_A, USER_B, call, face_jpeg, sha256_b64
from faces.handler import handler as faces
from photos.handler import handler as photos
from worker.handler import RetryLater, process_job

USER_C = "33333333-cccc-4ccc-8ccc-333333333333"
PROFILE = "PUT /albums/{albumId}/face-profile"
SEARCH = "POST /albums/{albumId}/searches"


def table():
    return boto3.resource("dynamodb").Table(os.environ["TABLE_NAME"])


def s3():
    return boto3.client("s3")


def new_album(title="여행", request_id="req-album-0001", user=USER_A):
    return call(albums, "POST /albums", user=user, body={"title": title, "requestId": request_id})[1]["albumId"]


def join(album_id, user):
    _, invite = call(albums, "POST /albums/{albumId}/invites", path={"albumId": album_id})
    token = invite["inviteUrl"].split("token=")[1]
    assert call(albums, "POST /invitations/accept", user=user, body={"token": token})[0] == 200


def run(*job_ids):
    """Deliver each Job to the worker once, as one SQS message would."""
    return {job_id: process_job(job_id) for job_id in job_ids}


def upload(album_id, content, user=USER_A, request_id=None):
    """Upload and confirm a photo; returns (photoId, jobId)."""
    request_id = request_id or f"req-photo-{sha256_b64(content)[:12].replace('/', '_').replace('+', '-')}"
    _, ticket = call(photos, "POST /albums/{albumId}/photos/uploads", user=user, path={"albumId": album_id},
                     body={"fileName": "p.jpg", "mimeType": "image/jpeg", "byteSize": len(content),
                           "checksumSha256": sha256_b64(content), "requestId": request_id})
    s3().put_object(Bucket=os.environ["BUCKET_NAME"], Key=keys.photo_object_key(album_id, ticket["photoId"]),
                    Body=content, ContentType="image/jpeg")
    assert call(photos, "POST /albums/{albumId}/photos/{photoId}/complete", user=user,
                path={"albumId": album_id, "photoId": ticket["photoId"]}, body={})[0] == 202
    return ticket["photoId"], f"index-photo-{ticket['photoId']}-1"


def photo_item(album_id, photo_id):
    return table().get_item(Key={"PK": keys.album_pk(album_id), "SK": keys.photo_sk(photo_id)})["Item"]


def job_item(job_id):
    return table().get_item(Key={"PK": keys.job_pk(job_id), "SK": keys.META})["Item"]


def register(album_id, content, user=USER_A, accepted=True, consent=CONSENT_VERSION, match=True):
    """Register a face; with match=True also run the Job that matches it against existing photos."""
    _, ticket = call(faces, "POST /albums/{albumId}/face-profile/uploads", user=user, path={"albumId": album_id},
                     body={"mimeType": "image/jpeg", "byteSize": len(content)})
    key = keys.reference_object_key(album_id, user, ticket["referenceId"])
    s3().put_object(Bucket=os.environ["BUCKET_NAME"], Key=key, Body=content, ContentType="image/jpeg")
    result = call(faces, PROFILE, user=user, path={"albumId": album_id},
                  body={"referenceId": ticket["referenceId"], "consentVersion": consent, "accepted": accepted})
    if match and result[0] == 200:
        run(f"match-profile-{ticket['referenceId']}")
    return result


def matches(album_id, user=None):
    """(userId, photoId) of every stored match in the album."""
    prefix = keys.match_user_prefix(user) if user else keys.MATCH_PREFIX
    return sorted((i["userId"], i["photoId"]) for i in table().scan()["Items"]
                  if i["PK"] == keys.album_pk(album_id) and i["SK"].startswith(prefix))


def reference_versions(album_id, user):
    listing = s3().list_object_versions(Bucket=os.environ["BUCKET_NAME"], Prefix=keys.reference_prefix(album_id, user))
    return listing.get("Versions", []) + listing.get("DeleteMarkers", [])


# ---------- Worker (SD-03) ----------

def test_only_consenting_members_are_looked_for_and_nothing_else_is_kept(rekognition):
    """Consent-only matching: bob never registered, so nothing about his face is stored."""
    album_id = new_album()
    join(album_id, USER_B)
    register(album_id, face_jpeg("alice"))
    photo_id, job_id = upload(album_id, face_jpeg("alice", "bob"))
    assert run(job_id) == {job_id: "READY"}

    photo = photo_item(album_id, photo_id)
    assert (photo["status"], photo["faceCount"], photo["matchedMemberCount"]) == ("READY", 2, 1)
    assert job_item(job_id)["status"] == "SUCCEEDED"
    assert matches(album_id) == [(USER_A, photo_id)]
    # No face index, no face IDs, no Collection: only alice's reference was compared.
    assert not [c for c in rekognition.calls if c[0] in ("index_faces", "create_collection")]
    assert not [i for i in table().scan()["Items"] if i["SK"].startswith(keys.FACE_PREFIX)]
    assert rekognition.collections == {}
    assert {c[1] for c in rekognition.calls if c[0] == "compare_faces"} == {"alice"}
    album = table().get_item(Key={"PK": keys.album_pk(album_id), "SK": keys.META})["Item"]
    assert "collectionId" not in album and album["indexRevision"] == 1


def test_photo_with_faces_but_no_registered_member_is_only_counted(rekognition):
    album_id = new_album()
    photo_id, job_id = upload(album_id, face_jpeg("carol", "dave"))
    assert run(job_id)[job_id] == "READY"
    assert photo_item(album_id, photo_id)["faceCount"] == 2
    assert matches(album_id) == []
    assert not [c for c in rekognition.calls if c[0] == "compare_faces"]


def test_photo_without_faces_is_no_face_and_stays_visible(rekognition):
    album_id = new_album()
    photo_id, job_id = upload(album_id, face_jpeg())
    assert run(job_id)[job_id] == "NO_FACE"
    _, listing = call(photos, "GET /albums/{albumId}/photos", path={"albumId": album_id})
    assert [(i["photoId"], i["status"]) for i in listing["items"]] == [(photo_id, "NO_FACE")]


def test_duplicate_delivery_does_not_call_rekognition_again(rekognition):
    album_id = new_album()
    _, job_id = upload(album_id, face_jpeg("alice"))
    run(job_id)
    before = len(rekognition.calls)
    assert run(job_id) == {job_id: "already SUCCEEDED"}
    assert len(rekognition.calls) == before


def test_transient_error_is_retried_then_succeeds(rekognition):
    album_id = new_album()
    photo_id, job_id = upload(album_id, face_jpeg("alice"))
    rekognition.fail_next = ["ThrottlingException"]
    with pytest.raises(RetryLater):
        run(job_id)
    job = job_item(job_id)
    assert (job["status"], job["attemptCount"]) == ("RETRY_WAIT", 1)
    assert run(job_id)[job_id] == "READY"
    assert photo_item(album_id, photo_id)["status"] == "READY"


def test_repeated_failures_end_in_dead_and_failed_photo(rekognition):
    album_id = new_album()
    photo_id, job_id = upload(album_id, face_jpeg("alice"))
    rekognition.fail_next = ["ThrottlingException"] * 5
    for _ in range(4):
        with pytest.raises(RetryLater):
            run(job_id)
    assert run(job_id)[job_id] == "dead"
    assert job_item(job_id)["status"] == "DEAD"
    assert photo_item(album_id, photo_id)["status"] == "FAILED"


def test_unreadable_image_fails_without_retry(rekognition):
    album_id = new_album()
    photo_id, job_id = upload(album_id, face_jpeg("alice"))
    rekognition.fail_next = ["InvalidImageFormatException"]
    assert run(job_id)[job_id] == "FAILED"
    assert (photo_item(album_id, photo_id)["status"], job_item(job_id)["status"]) == ("FAILED", "FAILED")


def test_interrupted_attempt_rerun_keeps_one_match(rekognition):
    album_id = new_album()
    register(album_id, face_jpeg("alice"))
    photo_id, job_id = upload(album_id, face_jpeg("alice"))
    run(job_id)
    # Simulate a crash after matching but before READY: the job and photo are open again.
    table().update_item(Key={"PK": keys.job_pk(job_id), "SK": keys.META},
                        UpdateExpression="SET #s = :p", ExpressionAttributeNames={"#s": "status"},
                        ExpressionAttributeValues={":p": "PENDING"})
    table().update_item(Key={"PK": keys.album_pk(album_id), "SK": keys.photo_sk(photo_id)},
                        UpdateExpression="SET #s = :p", ExpressionAttributeNames={"#s": "status"},
                        ExpressionAttributeValues={":p": "PROCESSING"})
    assert run(job_id)[job_id] == "READY"
    assert matches(album_id) == [(USER_A, photo_id)]


def test_photo_changed_meanwhile_is_not_revived(rekognition):
    album_id = new_album()
    photo_id, job_id = upload(album_id, face_jpeg("alice"))
    table().update_item(Key={"PK": keys.album_pk(album_id), "SK": keys.photo_sk(photo_id)},
                        UpdateExpression="SET #s = :d", ExpressionAttributeNames={"#s": "status"},
                        ExpressionAttributeValues={":d": "DELETING"})
    assert run(job_id)[job_id] == "stale"
    assert photo_item(album_id, photo_id)["status"] == "DELETING"
    assert rekognition.calls == []



# ---------- Face profile (SD-04) ----------

def test_register_single_face_profile(rekognition):
    album_id = new_album()
    status, body = register(album_id, face_jpeg("alice"))
    assert (status, body["status"], body["consentVersion"]) == (200, "READY", CONSENT_VERSION)
    assert call(faces, "GET /albums/{albumId}/face-profile", path={"albumId": album_id})[1]["status"] == "READY"
    # The reference photo is only compared, never indexed anywhere.
    assert not [c for c in rekognition.calls if c[0] in ("index_faces", "create_collection")]


@pytest.mark.parametrize("content, code", [(face_jpeg(), "NO_FACE_FOUND"), (face_jpeg("alice", "bob"), "MULTIPLE_FACES")])
def test_register_rejects_zero_or_many_faces_and_keeps_old_profile(rekognition, content, code):
    album_id = new_album()
    register(album_id, face_jpeg("alice"))
    before = reference_versions(album_id, USER_A)
    status, error = register(album_id, content)
    assert (status, error["code"]) == (400, code)
    assert call(faces, "GET /albums/{albumId}/face-profile", path={"albumId": album_id})[1]["status"] == "READY"
    assert [v["VersionId"] for v in reference_versions(album_id, USER_A)] == [v["VersionId"] for v in before]


def test_register_requires_current_consent(rekognition):
    album_id = new_album()
    assert register(album_id, face_jpeg("alice"), accepted=False)[1]["code"] == "CONSENT_REQUIRED"
    assert register(album_id, face_jpeg("alice"), consent="old")[1]["code"] == "CONSENT_OUTDATED"


def test_replacing_profile_removes_old_reference_and_its_matches(rekognition):
    album_id = new_album()
    alice_photo, job1 = upload(album_id, face_jpeg("alice"))
    erin_photo, job2 = upload(album_id, face_jpeg("erin"))
    run(job1, job2)
    register(album_id, face_jpeg("alice"))
    assert matches(album_id) == [(USER_A, alice_photo)]
    # A different face registered by the same member replaces every earlier match.
    register(album_id, face_jpeg("erin"))
    assert len(reference_versions(album_id, USER_A)) == 1
    assert matches(album_id) == [(USER_A, erin_photo)]
    ids = [i["photoId"] for i in call(faces, SEARCH, path={"albumId": album_id}, body={})[1]["items"]]
    assert ids == [erin_photo]


def test_registering_later_finds_photos_already_in_the_album(rekognition):
    album_id = new_album()
    photo_id, job_id = upload(album_id, face_jpeg("alice"))
    run(job_id)
    assert matches(album_id) == []  # nobody had consented when it was analyzed

    register(album_id, face_jpeg("alice"), match=False)
    # Until the matching Job ends, search says those photos are still being checked.
    _, waiting = call(faces, SEARCH, path={"albumId": album_id}, body={})
    assert (waiting["items"], waiting["pendingCount"]) == ([], 1)

    profile = table().get_item(Key={"PK": keys.album_pk(album_id), "SK": keys.profile_sk(USER_A)})["Item"]
    assert run(f"match-profile-{profile['referenceId']}") == {f"match-profile-{profile['referenceId']}": "MATCHED"}
    _, found = call(faces, SEARCH, path={"albumId": album_id}, body={})
    assert ([i["photoId"] for i in found["items"]], found["pendingCount"]) == ([photo_id], 0)


def test_member_who_never_registered_is_never_matched(rekognition):
    album_id = new_album()
    join(album_id, USER_B)
    register(album_id, face_jpeg("alice"))
    _, job_id = upload(album_id, face_jpeg("alice", "bob"), user=USER_B)
    run(job_id)
    assert matches(album_id, USER_B) == []
    assert call(faces, SEARCH, user=USER_B, path={"albumId": album_id}, body={})[1]["code"] == "PROFILE_REQUIRED"


def test_no_match_is_written_after_revoking(rekognition):
    from common.matching import record_match

    album_id = new_album()
    register(album_id, face_jpeg("alice"))
    photo_id, _ = upload(album_id, face_jpeg("alice"))
    profile = table().get_item(Key={"PK": keys.album_pk(album_id), "SK": keys.profile_sk(USER_A)})["Item"]
    call(faces, "DELETE /albums/{albumId}/face-profile", path={"albumId": album_id})
    # A worker that read the profile before the revoke cannot store a match afterwards.
    assert record_match(album_id, profile, photo_item(album_id, photo_id), 99.0) is False
    assert matches(album_id) == []


def test_cannot_register_someone_elses_upload(rekognition):
    album_id = new_album()
    join(album_id, USER_B)
    _, ticket = call(faces, "POST /albums/{albumId}/face-profile/uploads", user=USER_B, path={"albumId": album_id},
                     body={"mimeType": "image/jpeg", "byteSize": 10})
    s3().put_object(Bucket=os.environ["BUCKET_NAME"], Key=keys.reference_object_key(album_id, USER_B, ticket["referenceId"]),
                    Body=face_jpeg("bob"), ContentType="image/jpeg")
    status, error = call(faces, PROFILE, user=USER_A, path={"albumId": album_id},
                         body={"referenceId": ticket["referenceId"], "consentVersion": CONSENT_VERSION, "accepted": True})
    assert (status, error["code"]) == (409, "UPLOAD_NOT_FOUND")


# ---------- Search (SD-05) ----------

def test_search_returns_my_photos_once_ranked(rekognition):
    album_id = new_album()
    join(album_id, USER_B)
    solo, job1 = upload(album_id, face_jpeg("alice"))
    group, job2 = upload(album_id, face_jpeg("bob", "alice", "alice"), user=USER_B)
    other, job3 = upload(album_id, face_jpeg("bob"))
    empty, job4 = upload(album_id, face_jpeg())
    run(job1, job2, job3, job4)
    register(album_id, face_jpeg("alice"))

    status, result = call(faces, SEARCH, path={"albumId": album_id}, body={})
    assert status == 200
    ids = [item["photoId"] for item in result["items"]]
    assert sorted(ids) == sorted([solo, group])  # each photo once (AT-07)
    assert ids == sorted(ids, key=lambda p: -next(i["similarity"] for i in result["items"] if i["photoId"] == p))
    assert all(item["displayUrl"].startswith("https://") for item in result["items"])
    assert (result["truncated"], result["pendingCount"]) == (False, 0)


def test_search_stays_inside_the_album(rekognition):
    album_a = new_album("A", "req-album-000a")
    album_b = new_album("B", "req-album-000b")
    _, job_b = upload(album_b, face_jpeg("alice"))
    run(job_b)
    register(album_a, face_jpeg("alice"))
    status, result = call(faces, SEARCH, path={"albumId": album_a}, body={})
    assert (status, result["items"]) == (200, [])


def test_search_reports_unanalyzed_photos(rekognition):
    album_id = new_album()
    done, job = upload(album_id, face_jpeg("alice"))
    run(job)
    upload(album_id, face_jpeg("alice"))  # not analyzed yet
    register(album_id, face_jpeg("alice"))
    _, result = call(faces, SEARCH, path={"albumId": album_id}, body={})
    assert [i["photoId"] for i in result["items"]] == [done]
    assert result["pendingCount"] == 1


def test_search_needs_ready_profile_and_membership(rekognition):
    album_id = new_album()
    assert call(faces, SEARCH, path={"albumId": album_id}, body={})[1]["code"] == "PROFILE_REQUIRED"
    assert call(faces, SEARCH, user=USER_C, path={"albumId": album_id}, body={})[0] == 404
    assert call(faces, "GET /albums/{albumId}/face-profile", user=USER_C, path={"albumId": album_id})[0] == 404


def test_search_skips_photos_no_longer_ready(rekognition):
    album_id = new_album()
    photo_id, job = upload(album_id, face_jpeg("alice"))
    run(job)
    register(album_id, face_jpeg("alice"))
    table().update_item(Key={"PK": keys.album_pk(album_id), "SK": keys.photo_sk(photo_id)},
                        UpdateExpression="SET #s = :d", ExpressionAttributeNames={"#s": "status"},
                        ExpressionAttributeValues={":d": "DELETING"})
    assert call(faces, SEARCH, path={"albumId": album_id}, body={})[1]["items"] == []


# ---------- Revoke (SD-06, UC-11) and leaving (UC-12) ----------

def test_revoke_blocks_search_and_deletes_reference_and_matches(rekognition):
    album_id = new_album()
    register(album_id, face_jpeg("alice"))
    _, job_id = upload(album_id, face_jpeg("alice"))
    run(job_id)
    assert len(matches(album_id, USER_A)) == 1
    assert call(faces, "DELETE /albums/{albumId}/face-profile", path={"albumId": album_id}) == (202, {"status": "REVOKED"})
    assert call(faces, SEARCH, path={"albumId": album_id}, body={})[1]["code"] == "PROFILE_REQUIRED"
    assert reference_versions(album_id, USER_A) == []
    assert matches(album_id) == []
    assert call(faces, "GET /albums/{albumId}/face-profile", path={"albumId": album_id})[1]["status"] == "REVOKED"
    # Registering again needs a new consent and works (UC-11 completion).
    assert register(album_id, face_jpeg("alice"))[1]["status"] == "READY"


def test_leaving_album_revokes_profile(rekognition):
    album_id = new_album()
    join(album_id, USER_B)
    register(album_id, face_jpeg("bob"), user=USER_B)
    _, job_id = upload(album_id, face_jpeg("bob"))
    run(job_id)
    assert len(matches(album_id, USER_B)) == 1
    assert call(albums, "DELETE /albums/{albumId}/members/me", user=USER_B, path={"albumId": album_id})[0] == 204
    profile = table().get_item(Key={"PK": keys.album_pk(album_id), "SK": keys.profile_sk(USER_B)})["Item"]
    assert profile["status"] == "REVOKED"
    assert reference_versions(album_id, USER_B) == []
    assert matches(album_id) == []
