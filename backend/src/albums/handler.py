"""Album API (design section 08): create, list and detail here; invites,
joining and leaving in albums/members.py; member activity in albums/activity.py.

Albums become ACTIVE immediately. Deleting an album marks it DELETING and queues
a cleanup Job.
"""

import uuid

from boto3.dynamodb.conditions import Attr, Key
from botocore.exceptions import ClientError

from albums import members
from albums.activity import album_activity
from common import jobs, keys
from common.access import require_member
from common.aws import dynamodb, dynamodb_resource, table, table_name, to_ddb
from common.users import display_name
from common.http import (
    ApiError,
    decode_cursor,
    encode_cursor,
    iso,
    make_handler,
    not_found,
    now,
    request_id_field,
    string_field,
)

# Album IDs are derived from (user, requestId) so a retried create returns the
# same album without a separate idempotency record.
ALBUM_NAMESPACE = uuid.UUID("6f1b8f0e-5d0c-4b8e-9c55-3f3a1c2d7e10")
TITLE_MAX_LENGTH = 50


def create_album(request):
    user_id = request.user_id
    data = request.json()
    title = string_field(data, "title", TITLE_MAX_LENGTH, strip=True)
    request_id = request_id_field(data)
    album_id = str(uuid.uuid5(ALBUM_NAMESPACE, f"album:{user_id}:{request_id}"))
    pk = keys.album_pk(album_id)
    created_at = iso(now())
    album = {
        "PK": pk,
        "SK": keys.META,
        "albumId": album_id,
        "ownerId": user_id,
        "title": title,
        "status": "ACTIVE",
        "indexRevision": 0,
        "createdAt": created_at,
    }
    owner = {
        "PK": pk,
        "SK": keys.member_sk(user_id),
        "albumId": album_id,
        "userId": user_id,
        "role": "OWNER",
        "status": "ACTIVE",
        "joinedAt": created_at,
        "GSI1PK": keys.user_gsi_pk(user_id),
        "GSI1SK": keys.album_gsi_sk(album_id),
    }
    name = display_name(request)
    if name:
        owner["displayName"] = name
    try:
        dynamodb().transact_write_items(
            TransactItems=[
                {"Put": {"TableName": table_name(), "Item": to_ddb(album),
                         "ConditionExpression": "attribute_not_exists(PK)"}},
                {"Put": {"TableName": table_name(), "Item": to_ddb(owner),
                         "ConditionExpression": "attribute_not_exists(PK)"}},
            ]
        )
    except ClientError as error:
        if error.response["Error"]["Code"] != "TransactionCanceledException":
            raise
        existing = table().get_item(Key={"PK": pk, "SK": keys.META}, ConsistentRead=True).get("Item")
        if not existing:
            raise ApiError(409, "CONFLICT", "다른 요청과 충돌했습니다. 다시 시도해 주세요.", retryable=True)
        if existing["ownerId"] != user_id or existing.get("creationTitle", existing["title"]) != title:
            raise ApiError(409, "IDEMPOTENCY_CONFLICT", "같은 requestId로 다른 내용의 요청을 보냈습니다.")
        album = existing
    return 202, {"albumId": album_id, "status": album["status"]}


def _batch_get_albums(album_ids: list) -> dict:
    if not album_ids:
        return {}
    pending = {table_name(): {
        "Keys": [{"PK": keys.album_pk(album_id), "SK": keys.META} for album_id in album_ids],
        "ConsistentRead": True,
    }}
    found = {}
    for _ in range(5):
        response = dynamodb_resource().batch_get_item(RequestItems=pending)
        for item in response.get("Responses", {}).get(table_name(), []):
            found[item["albumId"]] = item
        pending = response.get("UnprocessedKeys") or {}
        if not pending:
            return found
    raise ApiError(503, "SERVICE_UNAVAILABLE", "잠시 후 다시 시도해 주세요.", retryable=True)


def list_albums(request):
    user_id = request.user_id
    query = {
        "IndexName": "GSI1",
        "KeyConditionExpression": Key("GSI1PK").eq(keys.user_gsi_pk(user_id)),
        "Limit": request.limit(),
    }
    token = request.query("nextToken")
    if token:
        query["ExclusiveStartKey"] = decode_cursor(token, {"GSI1PK": keys.user_gsi_pk(user_id)})
    response = table().query(**query)
    memberships = [item for item in response.get("Items", []) if item.get("status") == "ACTIVE"]
    albums = _batch_get_albums([item["albumId"] for item in memberships])
    items = []
    for membership in memberships:
        album = albums.get(membership["albumId"])
        if not album or album.get("status") in ("DELETING", "DELETED"):
            continue  # a deleted album disappears from every member's list at once
        items.append({
            "albumId": album["albumId"],
            "title": album["title"],
            "status": album["status"],
            "role": membership["role"],
        })
    last_key = response.get("LastEvaluatedKey")
    return 200, {"items": items, "nextToken": encode_cursor(last_key) if last_key else None}


def _active_member_count(album_id: str) -> int:
    query = {
        "KeyConditionExpression": Key("PK").eq(keys.album_pk(album_id))
        & Key("SK").begins_with(keys.MEMBER_PREFIX),
        "FilterExpression": Attr("status").eq("ACTIVE"),
        "Select": "COUNT",
    }
    count = 0
    while True:
        response = table().query(**query)
        count += response.get("Count", 0)
        if "LastEvaluatedKey" not in response:
            return count
        query["ExclusiveStartKey"] = response["LastEvaluatedKey"]


def get_album(request):
    album, membership = require_member(request.path_id("albumId"), request.user_id)
    return 200, {
        "albumId": album["albumId"],
        "title": album["title"],
        "status": album["status"],
        "role": membership["role"],
        "memberCount": _active_member_count(album["albumId"]),
    }


def rename_album(request):
    album_id = request.path_id("albumId")
    _, member = require_member(album_id, request.user_id)
    if member["role"] != "OWNER":
        raise ApiError(403, "FORBIDDEN", "앨범 소유자만 이름을 변경할 수 있습니다.")
    title = string_field(request.json(), "title", TITLE_MAX_LENGTH, strip=True)
    try:
        # Preserve the original title for retries of POST /albums, including older albums.
        table().update_item(
            Key={"PK": keys.album_pk(album_id), "SK": keys.META},
            UpdateExpression="SET creationTitle = if_not_exists(creationTitle, #t), #t = :title",
            ConditionExpression="#s = :active AND ownerId = :owner",
            ExpressionAttributeNames={"#t": "title", "#s": "status"},
            ExpressionAttributeValues={":title": title, ":active": "ACTIVE", ":owner": request.user_id},
        )
    except ClientError as error:
        if error.response["Error"]["Code"] == "ConditionalCheckFailedException":
            raise not_found() from error
        raise
    return 200, {"albumId": album_id, "title": title}


def delete_album(request):
    """Owner only. Access ends at once; the worker removes everything (UC-12, AT-12)."""
    user_id = request.user_id
    album_id = request.path_id("albumId")
    pk = keys.album_pk(album_id)
    member = table().get_item(Key={"PK": pk, "SK": keys.member_sk(user_id)}, ConsistentRead=True).get("Item")
    album = table().get_item(Key={"PK": pk, "SK": keys.META}, ConsistentRead=True).get("Item")
    if not member or member.get("status") != "ACTIVE" or not album or album.get("status") == "DELETED":
        raise not_found()
    if member.get("role") != "OWNER":
        raise ApiError(403, "FORBIDDEN", "앨범 소유자만 삭제할 수 있습니다.")
    if album["status"] == "DELETING":
        return 202, {"albumId": album_id, "status": "DELETING"}

    job = jobs.new_job(jobs.delete_album_job_id(album_id), jobs.DELETE_ALBUM, album_id, requestedBy=user_id)
    try:
        dynamodb().transact_write_items(TransactItems=[
            {"Update": {
                "TableName": table_name(),
                "Key": to_ddb({"PK": pk, "SK": keys.META}),
                "UpdateExpression": "SET #s = :deleting, deleteRequestedAt = :at",
                "ConditionExpression": "#s = :active AND ownerId = :user",
                "ExpressionAttributeNames": {"#s": "status"},
                "ExpressionAttributeValues": to_ddb({":deleting": "DELETING", ":active": "ACTIVE",
                                                     ":user": user_id, ":at": iso(now())}),
            }},
            jobs.put_in_transaction(job, table_name()),
        ])
    except ClientError as error:
        if error.response["Error"]["Code"] != "TransactionCanceledException":
            raise
        current = table().get_item(Key={"PK": pk, "SK": keys.META}, ConsistentRead=True).get("Item")
        if current and current.get("status") in ("DELETING", "DELETED"):
            return 202, {"albumId": album_id, "status": "DELETING"}
        raise ApiError(409, "CONFLICT", "다른 요청과 충돌했습니다. 다시 시도해 주세요.", retryable=True)
    return 202, {"albumId": album_id, "status": "DELETING"}


handler = make_handler({
    "POST /albums": create_album,
    "GET /albums": list_albums,
    "GET /albums/{albumId}": get_album,
    "GET /albums/{albumId}/activity": album_activity,
    "PUT /albums/{albumId}/title": rename_album,
    "DELETE /albums/{albumId}": delete_album,
    **members.ROUTES,
})
