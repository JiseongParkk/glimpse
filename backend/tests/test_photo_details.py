"""Screen S06 details: who uploaded a photo, and analyzing a FAILED photo again (design section 16)."""

from albums.handler import handler as albums
from common import keys
from conftest import USER_A, USER_B, call, face_jpeg
from photos.handler import handler as photos
from test_faces import job_item, join, new_album, photo_item, run, table, upload

LIST = "GET /albums/{albumId}/photos"
RETRY = "POST /albums/{albumId}/photos/{photoId}/analysis"


def member(album_id, user):
    return table().get_item(Key={"PK": keys.album_pk(album_id), "SK": keys.member_sk(user)})["Item"]


def failed_photo(rekognition, album_id, user=USER_A):
    photo_id, job_id = upload(album_id, face_jpeg("alice"), user=user)
    rekognition.fail_next = ["InvalidImageFormatException"]
    assert run(job_id)[job_id] == "FAILED"
    return photo_id


# ---------- Uploader name ----------

def test_photo_list_names_the_uploader(rekognition):
    album_id = new_album()
    join(album_id, USER_B)
    mine, _ = upload(album_id, face_jpeg("alice"))
    theirs, _ = upload(album_id, face_jpeg("bob"), user=USER_B)
    assert (member(album_id, USER_A)["displayName"], member(album_id, USER_B)["displayName"]) == ("alice", "bob")

    items = {i["photoId"]: i for i in call(photos, LIST, path={"albumId": album_id})[1]["items"]}
    assert (items[mine]["uploaderName"], items[mine]["uploadedByMe"]) == ("alice", True)
    assert (items[theirs]["uploaderName"], items[theirs]["uploadedByMe"]) == ("bob", False)


def test_uploader_name_stays_after_they_leave(rekognition):
    album_id = new_album()
    join(album_id, USER_B)
    theirs, _ = upload(album_id, face_jpeg("bob"), user=USER_B)
    call(albums, "DELETE /albums/{albumId}/members/me", user=USER_B, path={"albumId": album_id})
    items = call(photos, LIST, path={"albumId": album_id})[1]["items"]
    assert [(i["photoId"], i["uploaderName"]) for i in items] == [(theirs, "bob")]


def test_name_lookup_outage_never_blocks_and_fills_in_later(rekognition, cognito):
    cognito.down = True
    album_id = new_album()  # still created
    assert "displayName" not in member(album_id, USER_A)
    upload(album_id, face_jpeg("alice"))
    assert call(photos, LIST, path={"albumId": album_id})[1]["items"][0]["uploaderName"] is None

    cognito.down = False  # opening the album again fills the caller's own name once
    assert call(photos, LIST, path={"albumId": album_id})[1]["items"][0]["uploaderName"] == "alice"
    calls = cognito.calls
    call(photos, LIST, path={"albumId": album_id})
    assert cognito.calls == calls  # no lookup once the name is kept


def test_body_cannot_choose_a_name(rekognition):
    album_id = call(albums, "POST /albums", body={"title": "여행", "requestId": "req-album-name01",
                                                    "displayName": "someone-else"})[1]["albumId"]
    assert member(album_id, USER_A)["displayName"] == "alice"


# ---------- Analyze a FAILED photo again ----------

def test_failed_photo_can_be_analyzed_again(rekognition):
    album_id = new_album()
    photo_id = failed_photo(rekognition, album_id)
    status, body = call(photos, RETRY, path={"albumId": album_id, "photoId": photo_id})
    assert (status, body) == (202, {"photoId": photo_id, "status": "QUEUED"})
    photo = photo_item(album_id, photo_id)
    assert (photo["status"], photo["analysisRetries"]) == ("QUEUED", 1)
    assert "analysisError" not in photo

    job_id = f"index-photo-{photo_id}-1-retry-1"
    assert job_item(job_id)["status"] == "PENDING"
    assert run(job_id)[job_id] == "READY"
    # Asking again while it is queued or after it succeeded does no new work.
    assert call(photos, RETRY, path={"albumId": album_id, "photoId": photo_id})[1]["code"] == "NOT_FAILED"


def test_retry_while_queued_gives_the_same_answer(rekognition):
    album_id = new_album()
    photo_id = failed_photo(rekognition, album_id)
    call(photos, RETRY, path={"albumId": album_id, "photoId": photo_id})
    assert call(photos, RETRY, path={"albumId": album_id, "photoId": photo_id}) == \
        (202, {"photoId": photo_id, "status": "QUEUED"})
    assert photo_item(album_id, photo_id)["analysisRetries"] == 1


def test_only_failed_photos_by_uploader_or_owner(rekognition):
    album_id = new_album()
    join(album_id, USER_B)
    owners, job_id = upload(album_id, face_jpeg("alice"))
    run(job_id)
    assert call(photos, RETRY, path={"albumId": album_id, "photoId": owners})[1]["code"] == "NOT_FAILED"

    bobs = failed_photo(rekognition, album_id, user=USER_B)
    owner_failed = failed_photo(rekognition, album_id)
    assert call(photos, RETRY, user=USER_B, path={"albumId": album_id, "photoId": owner_failed})[1]["code"] == "FORBIDDEN"
    assert call(photos, RETRY, user=USER_A, path={"albumId": album_id, "photoId": bobs})[0] == 202  # owner may
    outsider = "44444444-dddd-4ddd-8ddd-444444444444"
    assert call(photos, RETRY, user=outsider, path={"albumId": album_id, "photoId": owner_failed})[0] == 404


def test_retries_are_limited(rekognition):
    album_id = new_album()
    photo_id = failed_photo(rekognition, album_id)
    for attempt in range(1, 4):
        assert call(photos, RETRY, path={"albumId": album_id, "photoId": photo_id})[0] == 202
        rekognition.fail_next = ["InvalidImageFormatException"]
        job_id = f"index-photo-{photo_id}-1-retry-{attempt}"
        assert run(job_id)[job_id] == "FAILED"
    assert call(photos, RETRY, path={"albumId": album_id, "photoId": photo_id})[1]["code"] == "RETRY_LIMIT"
