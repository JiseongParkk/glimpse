"""GET /albums/{albumId}/activity: who shared photos, and who (with consent) is in them."""

from albums.handler import handler as albums
from conftest import USER_A, USER_B, call, face_jpeg
from faces.handler import handler as faces
from photos.handler import handler as photos
from test_faces import join, new_album, register, run, upload

USER_C = "33333333-cccc-4ccc-8ccc-333333333333"
ACTIVITY = "GET /albums/{albumId}/activity"


def activity(album_id, user=USER_A):
    status, body = call(albums, ACTIVITY, user=user, path={"albumId": album_id})
    assert status == 200
    return body


def row(body, name):
    return next(r for r in body["members"] if r["name"] == name)


def test_shows_who_shared_and_who_has_not(rekognition):
    album_id = new_album()
    join(album_id, USER_B)
    join(album_id, USER_C)  # FakeCognito has no email for C: name unknown
    upload(album_id, face_jpeg(), request_id="req-photo-a0000001")
    upload(album_id, face_jpeg(), request_id="req-photo-a0000002")
    body = activity(album_id)
    assert (body["memberCount"], body["sharedMemberCount"], body["photoCount"]) == (3, 1, 2)
    assert body["members"][0]["isMe"] and body["members"][0]["name"] == "alice"  # me first
    assert row(body, "alice")["uploadCount"] == 2
    assert row(body, "bob")["uploadCount"] == 0
    assert row(body, None)["uploadCount"] == 0


def test_counts_appearances_only_for_members_who_consented(rekognition):
    album_id = new_album()
    join(album_id, USER_B)
    register(album_id, face_jpeg("alice"))
    jobs = [upload(album_id, face_jpeg(*people), request_id=f"req-photo-b000000{i}")[1]
            for i, people in enumerate([("alice",), ("alice", "bob"), ("bob",)])]
    run(*jobs)
    body = activity(album_id, user=USER_B)
    alice, bob = row(body, "alice"), row(body, "bob")
    assert (alice["faceRegistered"], alice["appearanceCount"], alice["matching"]) == (True, 2, False)
    # bob is in two photos but never consented, so nobody counts him.
    assert (bob["faceRegistered"], bob["appearanceCount"]) == (False, None)


def test_deleted_photos_and_revoked_faces_stop_counting(rekognition):
    album_id = new_album()
    register(album_id, face_jpeg("alice"))
    first, job1 = upload(album_id, face_jpeg("alice"), request_id="req-photo-c0000001")
    _, job2 = upload(album_id, face_jpeg("alice"), request_id="req-photo-c0000002")
    run(job1, job2)
    assert row(activity(album_id), "alice")["appearanceCount"] == 2

    call(photos, "DELETE /albums/{albumId}/photos/{photoId}", path={"albumId": album_id, "photoId": first})
    body = activity(album_id)
    assert (body["photoCount"], row(body, "alice")["appearanceCount"]) == (1, 1)

    call(faces, "DELETE /albums/{albumId}/face-profile", path={"albumId": album_id})
    assert row(activity(album_id), "alice")["appearanceCount"] is None


def test_newly_registered_face_is_marked_while_matching(rekognition):
    album_id = new_album()
    _, job_id = upload(album_id, face_jpeg("alice"))
    run(job_id)
    register(album_id, face_jpeg("alice"), match=False)
    body = activity(album_id)
    assert (row(body, "alice")["matching"], row(body, "alice")["appearanceCount"]) == (True, 0)


def test_left_members_and_outsiders(rekognition):
    album_id = new_album()
    join(album_id, USER_B)
    call(albums, "DELETE /albums/{albumId}/members/me", user=USER_B, path={"albumId": album_id})
    assert [r["name"] for r in activity(album_id)["members"]] == ["alice"]
    assert call(albums, ACTIVITY, user=USER_B, path={"albumId": album_id})[0] == 404
