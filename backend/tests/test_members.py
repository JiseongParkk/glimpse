import os
from datetime import datetime, timezone
from unittest import mock
from urllib.parse import parse_qs, urlparse

import boto3
import pytest

from albums.handler import handler as albums
from common import keys
from conftest import JPEG, USER_A, USER_B, call, sha256_b64
from photos.handler import handler as photos

USER_C = "33333333-cccc-4ccc-8ccc-333333333333"
INVITES = "POST /albums/{albumId}/invites"
REVOKE = "DELETE /albums/{albumId}/invites/{inviteId}"
ACCEPT = "POST /invitations/accept"
LEAVE = "DELETE /albums/{albumId}/members/me"
GET = "GET /albums/{albumId}"


@pytest.fixture
def album_id(aws):
    _, body = call(albums, "POST /albums", body={"title": "같이 쓰는 앨범", "requestId": "req-album-0001"})
    return body["albumId"]


def invite(album_id, user=USER_A):
    status, body = call(albums, INVITES, user=user, path={"albumId": album_id})
    return status, body


def token_of(body):
    return parse_qs(urlparse(body["inviteUrl"]).query)["token"][0]


def accept(token, user=USER_B):
    return call(albums, ACCEPT, user=user, body={"token": token})


def table():
    return boto3.resource("dynamodb").Table(os.environ["TABLE_NAME"])


def test_owner_invites_and_second_user_joins(album_id):
    status, body = invite(album_id)
    assert status == 201
    assert body["inviteUrl"].startswith("glimpse://invite?token=")
    token = token_of(body)

    # The stored record has only the hash, never the token itself.
    stored = table().get_item(Key={"PK": keys.invite_pk(body["inviteId"]), "SK": keys.META})["Item"]
    assert token not in str(stored)

    # The link alone gives no access (design SD-01).
    assert call(albums, GET, user=USER_B, path={"albumId": album_id})[0] == 404

    status, joined = accept(token)
    assert (status, joined) == (200, {"albumId": album_id, "title": "같이 쓰는 앨범", "role": "MEMBER"})

    status, detail = call(albums, GET, user=USER_B, path={"albumId": album_id})
    assert (status, detail["role"], detail["memberCount"]) == (200, "MEMBER", 2)
    _, listing = call(albums, "GET /albums", user=USER_B)
    assert [item["albumId"] for item in listing["items"]] == [album_id]


def test_joining_twice_creates_no_duplicate(album_id):
    token = token_of(invite(album_id)[1])
    assert accept(token)[0] == 200
    assert accept(token)[0] == 200
    members = [item for item in table().scan()["Items"] if item["SK"].startswith(keys.MEMBER_PREFIX)]
    assert len(members) == 2


def test_owner_accepting_own_link_stays_owner(album_id):
    token = token_of(invite(album_id)[1])
    assert accept(token, user=USER_A) == (200, {"albumId": album_id, "title": "같이 쓰는 앨범", "role": "OWNER"})


def test_only_owner_can_invite_or_revoke(album_id):
    token = token_of(invite(album_id)[1])
    accept(token)
    status, error = invite(album_id, user=USER_B)
    assert (status, error["code"]) == (403, "FORBIDDEN")
    assert invite(album_id, user=USER_C)[0] == 404  # not a member at all


def test_revoked_invite_is_rejected_and_revoke_is_repeatable(album_id):
    _, body = invite(album_id)
    path = {"albumId": album_id, "inviteId": body["inviteId"]}
    assert call(albums, REVOKE, path=path) == (204, None)
    assert call(albums, REVOKE, path=path) == (204, None)
    status, error = accept(token_of(body))
    assert (status, error["code"]) == (409, "INVITE_REVOKED")


def test_revoke_requires_matching_album(album_id):
    _, other = call(albums, "POST /albums", body={"title": "다른 앨범", "requestId": "req-album-0002"})
    _, body = invite(album_id)
    path = {"albumId": other["albumId"], "inviteId": body["inviteId"]}
    assert call(albums, REVOKE, path=path)[0] == 404
    assert call(albums, REVOKE, path={"albumId": album_id, "inviteId": "nothex"})[0] == 404


def test_expired_invite_is_rejected(album_id):
    _, body = invite(album_id)
    later = datetime.fromtimestamp(datetime.now(timezone.utc).timestamp() + 24 * 3600 + 1, tz=timezone.utc)
    with mock.patch("albums.members.now", return_value=later):
        status, error = accept(token_of(body))
    assert (status, error["code"]) == (409, "INVITE_EXPIRED")


@pytest.mark.parametrize("token", ["short", "x" * 20, "has spaces in the token value"])
def test_unknown_or_malformed_token(album_id, token):
    status, error = accept(token)
    assert (status, error["code"]) == (404, "INVITE_NOT_FOUND")


def test_deleting_album_blocks_joining_even_with_valid_link(album_id):
    token = token_of(invite(album_id)[1])
    table().update_item(
        Key={"PK": keys.album_pk(album_id), "SK": keys.META},
        UpdateExpression="SET #s = :deleting",
        ExpressionAttributeNames={"#s": "status"},
        ExpressionAttributeValues={":deleting": "DELETING"},
    )
    status, error = accept(token)
    assert (status, error["code"]) == (409, "ALBUM_NOT_ACTIVE")


def test_member_leaves_and_loses_access(album_id):
    token = token_of(invite(album_id)[1])
    accept(token)
    assert call(albums, LEAVE, user=USER_B, path={"albumId": album_id}) == (204, None)
    assert call(albums, LEAVE, user=USER_B, path={"albumId": album_id}) == (204, None)

    assert call(albums, GET, user=USER_B, path={"albumId": album_id})[0] == 404
    assert call(photos, "GET /albums/{albumId}/photos", user=USER_B, path={"albumId": album_id})[0] == 404
    _, listing = call(albums, "GET /albums", user=USER_B)
    assert listing["items"] == []
    assert call(albums, GET, path={"albumId": album_id})[1]["memberCount"] == 1

    # A valid link lets them back in.
    assert accept(token)[1]["role"] == "MEMBER"


def test_owner_cannot_leave(album_id):
    status, error = call(albums, LEAVE, path={"albumId": album_id})
    assert (status, error["code"]) == (409, "OWNER_CANNOT_LEAVE")


def test_non_member_leave_is_not_found(album_id):
    assert call(albums, LEAVE, user=USER_C, path={"albumId": album_id})[0] == 404


def test_two_accounts_see_each_others_uploads(album_id):
    """M2 completion: two accounts share one album (design section 23)."""
    accept(token_of(invite(album_id)[1]))
    _, upload = call(photos, "POST /albums/{albumId}/photos/uploads", user=USER_B, path={"albumId": album_id},
                     body={"fileName": "b.jpg", "mimeType": "image/jpeg", "byteSize": len(JPEG),
                           "checksumSha256": sha256_b64(JPEG), "requestId": "req-photo-b001"})
    boto3.client("s3").put_object(Bucket=os.environ["BUCKET_NAME"],
                                  Key=keys.photo_object_key(album_id, upload["photoId"]),
                                  Body=JPEG, ContentType="image/jpeg")
    assert call(photos, "POST /albums/{albumId}/photos/{photoId}/complete", user=USER_B,
                path={"albumId": album_id, "photoId": upload["photoId"]}, body={})[0] == 202

    _, listing = call(photos, "GET /albums/{albumId}/photos", user=USER_A, path={"albumId": album_id})
    assert [item["photoId"] for item in listing["items"]] == [upload["photoId"]]


def test_only_owner_renames_and_member_sees_new_title(album_id):
    path = {"albumId": album_id}
    route = "PUT /albums/{albumId}/title"
    payload = {"title": "전주 Trip 2027"}
    token = token_of(invite(album_id)[1])
    assert accept(token)[0] == 200
    assert call(albums, route, user=USER_B, path=path, body=payload)[0] == 403
    assert call(albums, route, user=USER_C, path=path, body=payload)[0] == 404
    assert call(albums, route, user=USER_A, path=path, body=payload)[0] == 200
    assert call(albums, GET, user=USER_B, path=path)[1]["title"] == payload["title"]
    assert call(albums, "GET /albums", user=USER_B)[1]["items"][0]["title"] == payload["title"]
