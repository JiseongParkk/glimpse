"""Issue #22: "is this you?" candidates between the candidate and the match threshold.

95+ is in my photos at once, 80-95 is asked about, below 80 is never shown but
the member can still add the photo by hand. Decisions never touch the reference.
"""

from albums.handler import handler as albums
from common import keys
from conftest import USER_A, USER_B, call, face_jpeg
from faces.handler import handler as faces
from test_faces import join, new_album, register, run, table, upload

DECIDE = "PUT /albums/{albumId}/face-profile/matches/{photoId}"
SEARCH = "POST /albums/{albumId}/searches"


def search(album_id, user=USER_A):
    status, body = call(faces, SEARCH, user=user, path={"albumId": album_id}, body={})
    assert status == 200
    return body


def decide(album_id, photo_id, decision, user=USER_A):
    return call(faces, DECIDE, user=user, path={"albumId": album_id, "photoId": photo_id},
                body={"decision": decision})


def analyzed(album_id, *contents):
    ids = []
    for content in contents:
        photo_id, job_id = upload(album_id, content)
        run(job_id)
        ids.append(photo_id)
    return ids


def test_scores_are_split_into_mine_candidates_and_nothing(rekognition):
    album_id = new_album()
    register(album_id, face_jpeg("alice"))
    sure, side, far = analyzed(album_id, face_jpeg("alice"), face_jpeg("alice~88", "bob"), face_jpeg("alice~70"))

    result = search(album_id)
    assert [i["photoId"] for i in result["items"]] == [sure]
    assert result["candidateCount"] == 1
    [candidate] = result["candidates"]
    assert candidate["photoId"] == side
    assert "similarity" not in candidate  # no score is shown for candidates
    assert candidate["faceBox"] == {"left": 0.0, "top": 0.2, "width": 0.1, "height": 0.15}
    assert far not in {i["photoId"] for i in result["items"] + result["candidates"]}


def test_candidates_are_best_first_and_capped_at_ten(rekognition):
    album_id = new_album()
    register(album_id, face_jpeg("alice"))
    scores = [81 + i for i in range(12)]
    ids = analyzed(album_id, *[face_jpeg(f"alice~{score}") for score in scores])

    result = search(album_id)
    assert result["candidateCount"] == 12
    assert [c["photoId"] for c in result["candidates"]] == list(reversed(ids))[:10]


def test_confirm_moves_a_candidate_into_my_photos_and_undo_brings_it_back(rekognition):
    album_id = new_album()
    register(album_id, face_jpeg("alice"))
    [side] = analyzed(album_id, face_jpeg("alice~85"))

    status, body = decide(album_id, side, "CONFIRMED")
    assert (status, body) == (200, {"photoId": side, "decision": "CONFIRMED", "inMyPhotos": True})
    result = search(album_id)
    assert [(i["photoId"], i["confirmed"]) for i in result["items"]] == [(side, True)]
    assert result["candidates"] == []

    assert decide(album_id, side, None)[1]["inMyPhotos"] is False
    assert [c["photoId"] for c in search(album_id)["candidates"]] == [side]


def test_reject_hides_a_candidate_and_survives_reanalysis_of_other_photos(rekognition):
    album_id = new_album()
    register(album_id, face_jpeg("alice"))
    [side] = analyzed(album_id, face_jpeg("alice~85"))

    assert decide(album_id, side, "REJECTED")[1] == {"photoId": side, "decision": "REJECTED", "inMyPhotos": False}
    analyzed(album_id, face_jpeg("alice"))
    result = search(album_id)
    assert result["candidates"] == [] and side not in {i["photoId"] for i in result["items"]}


def test_member_can_add_a_photo_the_search_missed_and_take_it_back(rekognition):
    album_id = new_album()
    register(album_id, face_jpeg("alice"))
    sure, missed = analyzed(album_id, face_jpeg("alice"), face_jpeg("alice~60"))

    assert decide(album_id, missed, "REJECTED")[0] == 404  # nothing to reject
    assert decide(album_id, missed, "CONFIRMED")[1]["inMyPhotos"] is True
    items = search(album_id)["items"]
    assert [i["photoId"] for i in items] == [sure, missed]  # added by hand: after scored ones
    assert items[1]["similarity"] is None

    assert decide(album_id, missed, None)[1] == {"photoId": missed, "decision": None, "inMyPhotos": False}
    assert [i["photoId"] for i in search(album_id)["items"]] == [sure]
    assert not table().get_item(Key={"PK": keys.album_pk(album_id), "SK": keys.match_sk(USER_A, missed)}).get("Item")


def test_decisions_never_change_the_reference_photo(rekognition):
    album_id = new_album()
    register(album_id, face_jpeg("alice"))
    profile_key = {"PK": keys.album_pk(album_id), "SK": keys.profile_sk(USER_A)}
    before = table().get_item(Key=profile_key)["Item"]
    side, missed = analyzed(album_id, face_jpeg("alice~85"), face_jpeg("alice~50"))
    decide(album_id, side, "CONFIRMED")
    decide(album_id, missed, "CONFIRMED")
    after = table().get_item(Key=profile_key)["Item"]
    assert (after["versionId"], after["referenceKey"]) == (before["versionId"], before["referenceKey"])


def test_new_reference_photo_starts_without_old_decisions(rekognition):
    album_id = new_album()
    register(album_id, face_jpeg("alice"))
    [side] = analyzed(album_id, face_jpeg("alice~85"))
    decide(album_id, side, "REJECTED")

    register(album_id, face_jpeg("alice"))  # a new reference is matched afresh
    assert [c["photoId"] for c in search(album_id)["candidates"]] == [side]


def test_decisions_need_a_profile_membership_and_a_valid_body(rekognition):
    album_id = new_album()
    [photo] = analyzed(album_id, face_jpeg("alice~85"))
    assert decide(album_id, photo, "CONFIRMED")[0] == 409  # no face registered yet
    register(album_id, face_jpeg("alice"))
    assert decide(album_id, photo, "MAYBE")[0] == 400
    assert call(faces, DECIDE, path={"albumId": album_id, "photoId": photo}, body={})[0] == 400
    assert decide(album_id, photo, "CONFIRMED", user=USER_B)[0] in (403, 404)  # not a member


def test_activity_counts_only_photos_in_my_photos(rekognition):
    album_id = new_album()
    join(album_id, USER_B)
    register(album_id, face_jpeg("alice"))
    sure, side = analyzed(album_id, face_jpeg("alice"), face_jpeg("alice~85"))

    def appearances():
        _, body = call(albums, "GET /albums/{albumId}/activity", path={"albumId": album_id})
        return next(row["appearanceCount"] for row in body["members"] if row["isMe"])

    assert appearances() == 1
    decide(album_id, side, "CONFIRMED")
    assert appearances() == 2
