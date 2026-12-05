"""Photo API (design section 09, sequence SD-02).

POST /albums/{albumId}/photos/uploads              -> presigned PUT URL
POST /albums/{albumId}/photos/{photoId}/complete   -> verify, pin VersionId, QUEUED + Job
GET  /albums/{albumId}/photos                      -> confirmed photos with display URLs
GET  /albums/{albumId}/photos/{photoId}/download   -> short-lived URL for the pinned version
DELETE /albums/{albumId}/photos/{photoId}          -> hide now, worker cleans up (uploader or owner)
POST /albums/{albumId}/photos/{photoId}/analysis   -> analyze a FAILED photo again (uploader or owner)
"""

import base64
import binascii
import hashlib
import uuid
from datetime import date

from boto3.dynamodb.conditions import Key
from botocore.exceptions import ClientError

from common import jobs, keys
from common.access import require_member
from common.aws import bucket_name, dynamodb, s3, table, table_name, to_ddb
from common.users import display_name
from common.http import (
    ApiError,
    bad_request,
    decode_cursor,
    encode_cursor,
    iso,
    iso_after,
    make_handler,
    not_found,
    now,
    request_id_field,
    string_field,
)
from common.storage import (
    FILE_EXTENSIONS,
    FILE_SIGNATURES,
    MAX_PHOTO_BYTES,
    VIEW_URL_SECONDS,
    VISIBLE_STATUSES,
    presigned_get,
)

PHOTO_NAMESPACE = uuid.UUID("b3c2a9d4-1e7f-4a60-8d2b-5c9e0f6a7b81")
FILE_NAME_MAX_LENGTH = 255
UPLOAD_URL_SECONDS = 300
IDEMPOTENT_FIELDS = ("uploaderId", "fileName", "mimeType", "byteSize", "expectedChecksumSha256")


def _photo_key(album_id: str, photo_id: str) -> dict:
    return {"PK": keys.album_pk(album_id), "SK": keys.photo_sk(photo_id)}


def _get_photo(album_id: str, photo_id: str):
    return table().get_item(Key=_photo_key(album_id, photo_id), ConsistentRead=True).get("Item")


def _checksum_field(data: dict) -> str:
    value = data.get("checksumSha256")
    invalid = bad_request("INVALID_CHECKSUM", "checksumSha256는 SHA-256 값의 Base64 문자열이어야 합니다.")
    if not isinstance(value, str):
        raise invalid
    try:
        digest = base64.b64decode(value, validate=True)
    except (binascii.Error, ValueError):
        raise invalid
    if len(digest) != 32:
        raise invalid
    return value


def _byte_size_field(data: dict) -> int:
    value = data.get("byteSize")
    if isinstance(value, bool) or not isinstance(value, int) or value <= 0:
        raise bad_request("INVALID_BYTE_SIZE", "byteSize는 1 이상의 정수여야 합니다.")
    if value > MAX_PHOTO_BYTES:
        raise ApiError(413, "PAYLOAD_TOO_LARGE", "사진은 5MB 이하만 올릴 수 있습니다.")
    return value


_presigned_get = presigned_get


def create_upload(request):
    user_id = request.user_id
    album_id = request.path_id("albumId")
    require_member(album_id, user_id)
    data = request.json()
    file_name = string_field(data, "fileName", FILE_NAME_MAX_LENGTH, strip=True)
    mime_type = data.get("mimeType")
    if mime_type not in FILE_SIGNATURES:
        raise bad_request("UNSUPPORTED_MEDIA_TYPE", "JPEG 또는 PNG 사진만 올릴 수 있습니다.")
    byte_size = _byte_size_field(data)
    checksum = _checksum_field(data)
    request_id = request_id_field(data)

    photo_id = str(uuid.uuid5(PHOTO_NAMESPACE, f"photo:{album_id}:{user_id}:{request_id}"))
    object_key = keys.photo_object_key(album_id, photo_id)
    photo = {
        **_photo_key(album_id, photo_id),
        "albumId": album_id,
        "photoId": photo_id,
        "uploaderId": user_id,
        "s3Key": object_key,
        "fileName": file_name,
        "mimeType": mime_type,
        "byteSize": byte_size,
        "expectedChecksumSha256": checksum,
        "status": "UPLOADING",
        "generation": 1,
        "createdAt": iso(now()),
    }
    try:
        table().put_item(Item=photo, ConditionExpression="attribute_not_exists(PK)")
    except ClientError as error:
        if error.response["Error"]["Code"] != "ConditionalCheckFailedException":
            raise
        existing = _get_photo(album_id, photo_id)
        if not existing:
            raise ApiError(409, "CONFLICT", "다른 요청과 충돌했습니다. 다시 시도해 주세요.", retryable=True)
        if any(existing.get(field) != photo[field] for field in IDEMPOTENT_FIELDS):
            raise ApiError(409, "IDEMPOTENCY_CONFLICT", "같은 requestId로 다른 내용의 요청을 보냈습니다.")
        if existing["status"] != "UPLOADING":
            raise ApiError(409, "ALREADY_COMPLETED", "이미 저장이 확정된 사진입니다.")
        # Same request retried before completion: issue a fresh URL for the same photo.

    upload_url = s3().generate_presigned_url(
        "put_object",
        Params={"Bucket": bucket_name(), "Key": object_key, "ContentType": mime_type},
        ExpiresIn=UPLOAD_URL_SECONDS,
    )
    return 201, {
        "photoId": photo_id,
        "uploadUrl": upload_url,
        "method": "PUT",
        "requiredHeaders": {"Content-Type": mime_type},
        "expiresAt": iso_after(UPLOAD_URL_SECONDS),
    }


def _verify_uploaded_object(photo: dict) -> tuple:
    """Check the uploaded object against what the app declared and return (versionId, etag)."""
    try:
        head = s3().head_object(Bucket=bucket_name(), Key=photo["s3Key"])
    except ClientError as error:
        if error.response.get("Error", {}).get("Code") in ("404", "NoSuchKey", "NotFound"):
            raise ApiError(409, "UPLOAD_NOT_FOUND",
                           "업로드된 파일이 없습니다. 업로드를 마친 뒤 다시 시도해 주세요.", retryable=True)
        raise
    version_id = head.get("VersionId")
    if not version_id or version_id == "null":
        raise RuntimeError("Photo bucket must have versioning enabled")
    expected_size = int(photo["byteSize"])
    if head.get("ContentLength") != expected_size:
        raise bad_request("SIZE_MISMATCH", "업로드한 파일 크기가 요청과 다릅니다.")
    if head.get("ContentType") != photo["mimeType"]:
        raise bad_request("TYPE_MISMATCH", "업로드한 파일 형식이 요청과 다릅니다.")

    # Read exactly the version we are about to pin, so a later PUT to the same
    # URL cannot swap the content after verification.
    body = s3().get_object(Bucket=bucket_name(), Key=photo["s3Key"], VersionId=version_id)["Body"]
    content = body.read(MAX_PHOTO_BYTES + 1)
    if len(content) != expected_size:
        raise bad_request("SIZE_MISMATCH", "업로드한 파일 크기가 요청과 다릅니다.")
    if not content.startswith(FILE_SIGNATURES[photo["mimeType"]]):
        raise bad_request("CONTENT_MISMATCH", "파일 내용이 JPEG 또는 PNG가 아닙니다.")
    checksum = base64.b64encode(hashlib.sha256(content).digest()).decode("ascii")
    if checksum != photo["expectedChecksumSha256"]:
        raise bad_request("CHECKSUM_MISMATCH", "파일 체크섬이 요청과 다릅니다. 다시 업로드해 주세요.")
    return version_id, head.get("ETag", "").strip('"')


def complete_upload(request):
    user_id = request.user_id
    album_id = request.path_id("albumId")
    photo_id = request.path_id("photoId")
    require_member(album_id, user_id)
    request.json()  # requestId is accepted for the contract; the photo itself is the idempotency key

    photo = _get_photo(album_id, photo_id)
    if not photo or photo["uploaderId"] != user_id:
        raise not_found()
    if photo["status"] in VISIBLE_STATUSES:
        return 202, {"photoId": photo_id, "status": photo["status"]}
    if photo["status"] != "UPLOADING":
        raise not_found()

    version_id, etag = _verify_uploaded_object(photo)
    generation = int(photo["generation"])
    job_id = f"index-photo-{photo_id}-{generation}"
    confirmed_at = iso(now())
    pk = keys.album_pk(album_id)
    job = {
        "PK": keys.job_pk(job_id),
        "SK": keys.META,
        "jobId": job_id,
        "type": "INDEX_PHOTO",
        "albumId": album_id,
        "photoId": photo_id,
        "generation": generation,
        "status": "PENDING",
        "attemptCount": 0,
        "nextAttemptAt": confirmed_at,
        "createdAt": confirmed_at,
    }
    active_check = {
        "ConditionExpression": "#s = :active",
        "ExpressionAttributeNames": {"#s": "status"},
        "ExpressionAttributeValues": to_ddb({":active": "ACTIVE"}),
    }
    try:
        # Photo state and its analysis Job are written atomically (Outbox, design section 04).
        dynamodb().transact_write_items(TransactItems=[
            {"Update": {
                "TableName": table_name(),
                "Key": to_ddb(_photo_key(album_id, photo_id)),
                "UpdateExpression": "SET #s = :queued, versionId = :version, etag = :etag, confirmedAt = :at",
                "ConditionExpression": "#s = :uploading AND uploaderId = :user",
                "ExpressionAttributeNames": {"#s": "status"},
                "ExpressionAttributeValues": to_ddb({
                    ":queued": "QUEUED", ":uploading": "UPLOADING", ":user": user_id,
                    ":version": version_id, ":etag": etag, ":at": confirmed_at,
                }),
            }},
            {"Put": {"TableName": table_name(), "Item": to_ddb(job),
                     "ConditionExpression": "attribute_not_exists(PK)"}},
            # Leaving the album or deleting it between the checks above and here
            # must still reject the completion (UC-04).
            {"ConditionCheck": {"TableName": table_name(),
                                "Key": to_ddb({"PK": pk, "SK": keys.member_sk(user_id)}), **active_check}},
            {"ConditionCheck": {"TableName": table_name(),
                                "Key": to_ddb({"PK": pk, "SK": keys.META}), **active_check}},
        ])
    except ClientError as error:
        if error.response["Error"]["Code"] != "TransactionCanceledException":
            raise
        current = _get_photo(album_id, photo_id)
        if current and current["status"] in VISIBLE_STATUSES:
            return 202, {"photoId": photo_id, "status": current["status"]}
        reasons = error.response.get("CancellationReasons") or []
        if any(reason.get("Code") == "ConditionalCheckFailed" for reason in reasons[2:4]):
            raise not_found()
        raise ApiError(409, "CONFLICT", "다른 요청과 충돌했습니다. 다시 시도해 주세요.", retryable=True)
    return 202, {"photoId": photo_id, "status": "QUEUED"}


def _member_names(album_id: str) -> dict:
    """userId → displayName for everyone who was ever a member (people who left keep their name)."""
    query = {"KeyConditionExpression": Key("PK").eq(keys.album_pk(album_id))
             & Key("SK").begins_with(keys.MEMBER_PREFIX), "ConsistentRead": True}
    names = {}
    while True:
        page = table().query(**query)
        names.update({m["userId"]: m["displayName"] for m in page.get("Items", []) if m.get("displayName")})
        if "LastEvaluatedKey" not in page:
            return names
        query["ExclusiveStartKey"] = page["LastEvaluatedKey"]


def _fill_own_name(request, album_id: str, member: dict) -> None:
    """Members who joined before names were kept get one the first time they open the album."""
    if member.get("displayName"):
        return
    name = display_name(request)
    if name:
        table().update_item(
            Key={"PK": keys.album_pk(album_id), "SK": keys.member_sk(member["userId"])},
            UpdateExpression="SET displayName = if_not_exists(displayName, :n)",
            ExpressionAttributeValues={":n": name},
        )


def list_photos(request):
    user_id = request.user_id
    album_id = request.path_id("albumId")
    _, member = require_member(album_id, user_id)
    _fill_own_name(request, album_id, member)
    pk = keys.album_pk(album_id)
    query = {
        "KeyConditionExpression": Key("PK").eq(pk) & Key("SK").begins_with(keys.PHOTO_PREFIX),
        "Limit": request.limit(),
    }
    token = request.query("nextToken")
    if token:
        query["ExclusiveStartKey"] = decode_cursor(token, {"PK": pk})
    response = table().query(**query)
    names = _member_names(album_id)
    items = [
        {
            "photoId": photo["photoId"],
            "status": photo["status"],
            "createdAt": photo["createdAt"],
            "organizeDate": photo.get("organizeDate"),
            "displayUrl": _presigned_get(photo),
            "uploadedByMe": photo.get("uploaderId") == user_id,
            # None when the uploader's name is unknown (joined before names were kept).
            "uploaderName": names.get(photo.get("uploaderId")),
        }
        for photo in response.get("Items", [])
        if photo.get("status") in VISIBLE_STATUSES
    ]
    last_key = response.get("LastEvaluatedKey")
    return 200, {"items": items, "nextToken": encode_cursor(last_key) if last_key else None}


def set_organize_date(request):
    album_id = request.path_id("albumId")
    photo_id = request.path_id("photoId")
    user_id = request.user_id
    _, member = require_member(album_id, user_id)
    photo = _get_photo(album_id, photo_id)
    if not photo or photo.get("status") not in VISIBLE_STATUSES:
        raise not_found()
    if member.get("role") != "OWNER" and photo.get("uploaderId") != user_id:
        raise ApiError(403, "FORBIDDEN", "올린 사람이나 앨범 소유자만 날짜를 변경할 수 있습니다.")
    data = request.json()
    if "organizeDate" not in data:
        raise bad_request("INVALID_DATE", "정리 날짜를 입력해 주세요.")
    value = data["organizeDate"]
    if value is not None:
        try:
            if date.fromisoformat(value).isoformat() != value:
                raise ValueError()
        except (TypeError, ValueError):
            raise bad_request("INVALID_DATE", "날짜는 YYYY-MM-DD 형식이어야 합니다.")

    values = {f":s{i}": status for i, status in enumerate(sorted(VISIBLE_STATUSES))}
    visible = "#s IN (" + ", ".join(values) + ")"
    if value is not None:
        values[":day"] = value
    pk = keys.album_pk(album_id)
    # Check membership and the active album again in the same write as the metadata change.
    def active(sk):
        return {"ConditionCheck": {"TableName": table_name(), "Key": to_ddb({"PK": pk, "SK": sk}),
                                  "ConditionExpression": "#s = :a", "ExpressionAttributeNames": {"#s": "status"},
                                  "ExpressionAttributeValues": to_ddb({":a": "ACTIVE"})}}
    try:
        dynamodb().transact_write_items(TransactItems=[
            active(keys.META), active(keys.member_sk(user_id)),
            {"Update": {"TableName": table_name(), "Key": to_ddb(_photo_key(album_id, photo_id)),
                        "UpdateExpression": "REMOVE organizeDate" if value is None else "SET organizeDate = :day",
                        "ConditionExpression": visible, "ExpressionAttributeNames": {"#s": "status"},
                        "ExpressionAttributeValues": to_ddb(values)}},
        ])
    except ClientError as error:
        if error.response["Error"]["Code"] != "TransactionCanceledException":
            raise
        raise ApiError(409, "CONFLICT", "앨범이나 사진 상태가 변경됐어요. 새로고침해 주세요.", retryable=True)
    return 200, {"photoId": photo_id, "organizeDate": value}


def download_photo(request):
    user_id = request.user_id
    album_id = request.path_id("albumId")
    photo_id = request.path_id("photoId")
    require_member(album_id, user_id)
    photo = _get_photo(album_id, photo_id)
    if not photo or photo.get("status") not in VISIBLE_STATUSES:
        raise not_found()
    return 200, {
        "downloadUrl": _presigned_get(photo, download=True),
        "expiresAt": iso_after(VIEW_URL_SECONDS),
        # Lets the app name the saved file and check it received the confirmed original (AT-08).
        "fileName": f"glimpse-{photo_id}{FILE_EXTENSIONS[photo['mimeType']]}",
        "mimeType": photo["mimeType"],
        "checksumSha256": photo["expectedChecksumSha256"],
    }


def delete_photo(request):
    """Hide the photo at once, then let the worker remove faces and every version (UC-10)."""
    user_id = request.user_id
    album_id = request.path_id("albumId")
    photo_id = request.path_id("photoId")
    _, member = require_member(album_id, user_id)
    photo = _get_photo(album_id, photo_id)
    is_uploader = bool(photo) and photo.get("uploaderId") == user_id
    can_delete = is_uploader or member.get("role") == "OWNER"
    if photo and can_delete and photo["status"] in ("DELETING", "DELETED"):
        return 202, {"photoId": photo_id, "status": "DELETING"}  # repeated request, same result
    if not photo or (photo.get("status") not in VISIBLE_STATUSES and not is_uploader):
        raise not_found()
    if not can_delete:
        raise ApiError(403, "FORBIDDEN", "사진을 올린 사람이나 앨범 소유자만 삭제할 수 있습니다.")

    job = jobs.new_job(jobs.delete_photo_job_id(photo_id), jobs.DELETE_PHOTO, album_id,
                       photoId=photo_id, requestedBy=user_id)
    try:
        dynamodb().transact_write_items(TransactItems=[
            {"Update": {
                "TableName": table_name(),
                "Key": to_ddb(_photo_key(album_id, photo_id)),
                "UpdateExpression": "SET #s = :deleting, deleteRequestedAt = :at, deletedBy = :user",
                "ConditionExpression": "#s = :seen",
                "ExpressionAttributeNames": {"#s": "status"},
                "ExpressionAttributeValues": to_ddb({":deleting": "DELETING", ":seen": photo["status"],
                                                     ":at": iso(now()), ":user": user_id}),
            }},
            jobs.put_in_transaction(job, table_name()),
        ])
    except ClientError as error:
        if error.response["Error"]["Code"] != "TransactionCanceledException":
            raise
        current = _get_photo(album_id, photo_id)
        if current and current["status"] in ("DELETING", "DELETED"):
            return 202, {"photoId": photo_id, "status": "DELETING"}
        raise ApiError(409, "CONFLICT", "다른 요청과 충돌했습니다. 다시 시도해 주세요.", retryable=True)
    return 202, {"photoId": photo_id, "status": "DELETING"}


MAX_ANALYSIS_RETRIES = 3  # an image Rekognition cannot read will not get better by asking forever


def retry_analysis(request):
    """Queue a FAILED photo for analysis again (design section 16: retry only what failed)."""
    user_id = request.user_id
    album_id = request.path_id("albumId")
    photo_id = request.path_id("photoId")
    _, member = require_member(album_id, user_id)
    photo = _get_photo(album_id, photo_id)
    if not photo or photo.get("status") not in VISIBLE_STATUSES:
        raise not_found()
    if photo.get("uploaderId") != user_id and member.get("role") != "OWNER":
        raise ApiError(403, "FORBIDDEN", "사진을 올린 사람이나 앨범 소유자만 다시 분석할 수 있습니다.")
    if photo["status"] in ("QUEUED", "PROCESSING"):
        return 202, {"photoId": photo_id, "status": photo["status"]}  # already on its way
    if photo["status"] != "FAILED":
        raise ApiError(409, "NOT_FAILED", "분석에 실패한 사진만 다시 분석할 수 있습니다.")
    retries = int(photo.get("analysisRetries", 0))
    if retries >= MAX_ANALYSIS_RETRIES:
        raise ApiError(409, "RETRY_LIMIT", "이 사진은 더 이상 분석할 수 없습니다. 다른 사진을 올려 주세요.")

    generation = int(photo["generation"])
    # A new Job ID (not the old one restarted) so the Dispatcher's stream picks it up at once.
    job = jobs.new_job(f"index-photo-{photo_id}-{generation}-retry-{retries + 1}", jobs.INDEX_PHOTO, album_id,
                       photoId=photo_id, generation=generation)
    try:
        dynamodb().transact_write_items(TransactItems=[
            {"Update": {
                "TableName": table_name(),
                "Key": to_ddb(_photo_key(album_id, photo_id)),
                "UpdateExpression": "SET #s = :queued, analysisRetries = :n REMOVE analysisError",
                "ConditionExpression": "#s = :failed AND generation = :g",
                "ExpressionAttributeNames": {"#s": "status"},
                "ExpressionAttributeValues": to_ddb({":queued": "QUEUED", ":failed": "FAILED",
                                                     ":n": retries + 1, ":g": generation}),
            }},
            jobs.put_in_transaction(job, table_name()),
            {"ConditionCheck": {
                "TableName": table_name(),
                "Key": to_ddb({"PK": keys.album_pk(album_id), "SK": keys.META}),
                "ConditionExpression": "#s = :active",
                "ExpressionAttributeNames": {"#s": "status"},
                "ExpressionAttributeValues": to_ddb({":active": "ACTIVE"}),
            }},
        ])
    except ClientError as error:
        if error.response["Error"]["Code"] != "TransactionCanceledException":
            raise
        current = _get_photo(album_id, photo_id) or {}
        if current.get("status") in ("QUEUED", "PROCESSING"):
            return 202, {"photoId": photo_id, "status": current["status"]}  # a parallel retry won
        raise ApiError(409, "CONFLICT", "다른 요청과 충돌했습니다. 다시 시도해 주세요.", retryable=True)
    return 202, {"photoId": photo_id, "status": "QUEUED"}


handler = make_handler({
    "POST /albums/{albumId}/photos/uploads": create_upload,
    "POST /albums/{albumId}/photos/{photoId}/complete": complete_upload,
    "GET /albums/{albumId}/photos": list_photos,
    "PUT /albums/{albumId}/photos/{photoId}/date": set_organize_date,
    "GET /albums/{albumId}/photos/{photoId}/download": download_photo,
    "DELETE /albums/{albumId}/photos/{photoId}": delete_photo,
    "POST /albums/{albumId}/photos/{photoId}/analysis": retry_analysis,
})
