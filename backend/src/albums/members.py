"""Invites, joining and leaving (design section 08, SD-01, UC-03, UC-12 member part).

POST   /albums/{albumId}/invites             owner issues a link; the raw token is returned only here
DELETE /albums/{albumId}/invites/{inviteId}  owner revokes it
POST   /invitations/accept                   signed-in user joins with the token
DELETE /albums/{albumId}/members/me          member leaves; the owner cannot
"""

import hashlib
import os
import re
import secrets
from datetime import datetime, timezone

from botocore.exceptions import ClientError

from common import keys
from common.access import require_member
from common.aws import dynamodb, table, table_name, to_ddb
from common.faces import revoke_profile
from common.http import ApiError, iso, not_found, now, string_field
from common.users import display_name

INVITE_SECONDS = 24 * 60 * 60  # proposed default, design section 08
INVITE_RECORD_DAYS = 7  # DynamoDB TTL removes expired invites after this; access never relies on TTL
INVITE_ID_PATTERN = re.compile(r"^[0-9a-f]{64}$")
TOKEN_PATTERN = re.compile(r"^[A-Za-z0-9_-]{20,128}$")


def _token_hash(token: str) -> str:
    return hashlib.sha256(token.encode("ascii")).hexdigest()


def _invite_link(token: str) -> str:
    base = os.environ.get("INVITE_LINK_BASE", "glimpse://invite")
    return f"{base}?token={token}"


def _require_owner(album_id: str, user_id: str) -> tuple:
    album, member = require_member(album_id, user_id)
    if member.get("role") != "OWNER":
        raise ApiError(403, "FORBIDDEN", "앨범 소유자만 할 수 있습니다.")
    return album, member


def create_invite(request):
    user_id = request.user_id
    album_id = request.path_id("albumId")
    _require_owner(album_id, user_id)

    token = secrets.token_urlsafe(24)
    token_hash = _token_hash(token)
    issued = now()
    expires_epoch = int(issued.timestamp()) + INVITE_SECONDS
    # Only the hash is stored, so a database read cannot be turned into a working link.
    table().put_item(
        Item={
            "PK": keys.invite_pk(token_hash),
            "SK": keys.META,
            "inviteId": token_hash,
            "albumId": album_id,
            "createdBy": user_id,
            "createdAt": iso(issued),
            "expiresAtEpoch": expires_epoch,
            "ttl": expires_epoch + INVITE_RECORD_DAYS * 24 * 60 * 60,
        },
        ConditionExpression="attribute_not_exists(PK)",
    )
    expires_at = iso(datetime.fromtimestamp(expires_epoch, tz=timezone.utc))
    return 201, {"inviteId": token_hash, "inviteUrl": _invite_link(token), "expiresAt": expires_at}


def revoke_invite(request):
    user_id = request.user_id
    album_id = request.path_id("albumId")
    invite_id = request.path_value("inviteId", INVITE_ID_PATTERN)
    _require_owner(album_id, user_id)
    key = {"PK": keys.invite_pk(invite_id), "SK": keys.META}
    try:
        table().update_item(
            Key=key,
            UpdateExpression="SET revokedAt = if_not_exists(revokedAt, :now), revokedBy = if_not_exists(revokedBy, :user)",
            ConditionExpression="attribute_exists(PK) AND albumId = :album",
            ExpressionAttributeValues={":now": iso(now()), ":user": user_id, ":album": album_id},
        )
    except ClientError as error:
        if error.response["Error"]["Code"] == "ConditionalCheckFailedException":
            raise not_found()
        raise
    return 204, None


def _invite_problem(invite, epoch_now: int) -> ApiError:
    if not invite:
        return ApiError(404, "INVITE_NOT_FOUND", "초대 링크를 찾을 수 없습니다. 링크를 다시 확인해 주세요.")
    if invite.get("revokedAt"):
        return ApiError(409, "INVITE_REVOKED", "더 이상 사용할 수 없는 초대 링크입니다. 새 링크를 요청해 주세요.")
    if int(invite["expiresAtEpoch"]) <= epoch_now:
        return ApiError(409, "INVITE_EXPIRED", "만료된 초대 링크입니다. 새 링크를 요청해 주세요.")
    return None


def accept_invite(request):
    user_id = request.user_id
    token = string_field(request.json(), "token", 128)
    if not TOKEN_PATTERN.match(token):
        raise ApiError(404, "INVITE_NOT_FOUND", "초대 링크를 찾을 수 없습니다. 링크를 다시 확인해 주세요.")
    token_hash = _token_hash(token)
    invite_key = {"PK": keys.invite_pk(token_hash), "SK": keys.META}
    invite = table().get_item(Key=invite_key, ConsistentRead=True).get("Item")
    joined = now()
    epoch_now = int(joined.timestamp())
    problem = _invite_problem(invite, epoch_now)
    if problem:
        raise problem

    album_id = invite["albumId"]
    pk = keys.album_pk(album_id)
    member_key = {"PK": pk, "SK": keys.member_sk(user_id)}
    album = table().get_item(Key={"PK": pk, "SK": keys.META}, ConsistentRead=True).get("Item")
    if not album or album.get("status") != "ACTIVE":
        raise ApiError(409, "ALBUM_NOT_ACTIVE", "지금은 이 앨범에 참여할 수 없습니다.")
    existing = table().get_item(Key=member_key, ConsistentRead=True).get("Item")
    if existing and existing.get("status") == "ACTIVE":
        # Already a member (including the owner): same answer, no duplicate record.
        return 200, {"albumId": album_id, "title": album["title"], "role": existing["role"]}

    member = {
        **member_key,
        "albumId": album_id,
        "userId": user_id,
        "role": "MEMBER",
        "status": "ACTIVE",
        "joinedAt": iso(joined),
        "joinedVia": token_hash,
        "GSI1PK": keys.user_gsi_pk(user_id),
        "GSI1SK": keys.album_gsi_sk(album_id),
    }
    name = display_name(request)
    if name:
        member["displayName"] = name
    try:
        # The invite and album are re-checked inside the transaction, so a link
        # revoked or an album deleted after the reads above cannot admit anyone.
        dynamodb().transact_write_items(TransactItems=[
            {"ConditionCheck": {
                "TableName": table_name(),
                "Key": to_ddb(invite_key),
                "ConditionExpression": "attribute_exists(PK) AND attribute_not_exists(revokedAt) "
                                       "AND expiresAtEpoch > :now AND albumId = :album",
                "ExpressionAttributeValues": to_ddb({":now": epoch_now, ":album": album_id}),
            }},
            {"ConditionCheck": {
                "TableName": table_name(),
                "Key": to_ddb({"PK": pk, "SK": keys.META}),
                "ConditionExpression": "#s = :active",
                "ExpressionAttributeNames": {"#s": "status"},
                "ExpressionAttributeValues": to_ddb({":active": "ACTIVE"}),
            }},
            {"Put": {
                "TableName": table_name(),
                "Item": to_ddb(member),
                # New member, or a member who left earlier rejoining (UC-03).
                "ConditionExpression": "attribute_not_exists(PK) OR #s = :left",
                "ExpressionAttributeNames": {"#s": "status"},
                "ExpressionAttributeValues": to_ddb({":left": "LEFT"}),
            }},
        ])
    except ClientError as error:
        if error.response["Error"]["Code"] != "TransactionCanceledException":
            raise
        current = table().get_item(Key=member_key, ConsistentRead=True).get("Item")
        if current and current.get("status") == "ACTIVE":
            return 200, {"albumId": album_id, "title": album["title"], "role": current["role"]}
        reasons = [reason.get("Code") for reason in error.response.get("CancellationReasons") or []]
        if reasons[:1] == ["ConditionalCheckFailed"]:
            fresh = table().get_item(Key=invite_key, ConsistentRead=True).get("Item")
            raise _invite_problem(fresh, epoch_now) or ApiError(
                409, "CONFLICT", "다른 요청과 충돌했습니다. 다시 시도해 주세요.", retryable=True)
        if reasons[1:2] == ["ConditionalCheckFailed"]:
            raise ApiError(409, "ALBUM_NOT_ACTIVE", "지금은 이 앨범에 참여할 수 없습니다.")
        raise ApiError(409, "CONFLICT", "다른 요청과 충돌했습니다. 다시 시도해 주세요.", retryable=True)
    return 200, {"albumId": album_id, "title": album["title"], "role": "MEMBER"}


def leave_album(request):
    user_id = request.user_id
    album_id = request.path_id("albumId")
    key = {"PK": keys.album_pk(album_id), "SK": keys.member_sk(user_id)}
    member = table().get_item(Key=key, ConsistentRead=True).get("Item")
    if not member:
        raise not_found()
    if member.get("role") == "OWNER":
        raise ApiError(409, "OWNER_CANNOT_LEAVE", "앨범 소유자는 앨범을 나갈 수 없습니다.")
    if member.get("status") == "LEFT":
        revoke_profile(album_id, user_id)  # finish any cleanup an earlier attempt left
        return 204, None
    try:
        # Access ends here: every album API re-reads this record (design section 19).
        table().update_item(
            Key=key,
            UpdateExpression="SET #s = :left, leftAt = :now",
            ConditionExpression="#s = :active",
            ExpressionAttributeNames={"#s": "status"},
            ExpressionAttributeValues={":left": "LEFT", ":active": "ACTIVE", ":now": iso(now())},
        )
    except ClientError as error:
        if error.response["Error"]["Code"] != "ConditionalCheckFailedException":
            raise
    # Uploaded photos stay in the album (design section 24 proposal). The member's
    # face profile for this album is revoked and its reference photo deleted (UC-12).
    revoke_profile(album_id, user_id)
    return 204, None


ROUTES = {
    "POST /albums/{albumId}/invites": create_invite,
    "DELETE /albums/{albumId}/invites/{inviteId}": revoke_invite,
    "POST /invitations/accept": accept_invite,
    "DELETE /albums/{albumId}/members/me": leave_album,
}
