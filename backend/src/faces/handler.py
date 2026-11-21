"""Face profile and search API (design section 09, SD-04, SD-05, UC-07, UC-08, UC-11).

POST   /albums/{albumId}/face-profile/uploads  URL for the caller's own reference photo
PUT    /albums/{albumId}/face-profile          consent + verify exactly one face → READY
GET    /albums/{albumId}/face-profile          caller's profile status
DELETE /albums/{albumId}/face-profile          revoke: search blocked at once, reference deleted
POST   /albums/{albumId}/searches              photos in this album whose faces match the profile

A profile belongs to one album and one user. The reference photo is never
indexed into the Collection and is used only for its owner's searches.
"""

import os
import re
import uuid

from boto3.dynamodb.conditions import Key
from botocore.exceptions import ClientError

from common import aws, keys
from common.access import require_member
from common.aws import bucket_name, s3, table, table_name
from common.faces import CONSENT_VERSION, revoke_profile
from common.http import ApiError, bad_request, iso, iso_after, make_handler, now
from common.storage import (
    ANALYSIS_PENDING_STATUSES,
    FILE_SIGNATURES,
    MAX_PHOTO_BYTES,
    presigned_get,
    read_version,
)

UPLOAD_URL_SECONDS = 300
MIN_FACE_CONFIDENCE = 90.0
SEARCH_MAX_FACES = 4096  # Rekognition maximum; results beyond it are reported as truncated
REFERENCE_ID_PATTERN = re.compile(r"^[0-9a-f]{32}$")


def _threshold() -> float:
    # Candidate values 90/95/99 are to be tuned by the recognition experiment (section 21).
    return float(os.environ.get("FACE_MATCH_THRESHOLD", "95"))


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
    table().put_item(Item={
        **_profile_key(album_id, user_id),
        "albumId": album_id,
        "userId": user_id,
        "status": "READY",
        "referenceKey": key,
        "versionId": version_id,
        "mimeType": mime_type,
        "consentVersion": CONSENT_VERSION,
        "consentedAt": consented_at,
    })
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


def _pending_count(album_id: str) -> int:
    query = {"KeyConditionExpression": Key("PK").eq(keys.album_pk(album_id)) & Key("SK").begins_with(keys.PHOTO_PREFIX),
             "ProjectionExpression": "#s", "ExpressionAttributeNames": {"#s": "status"}}
    count = 0
    while True:
        page = table().query(**query)
        count += sum(1 for item in page.get("Items", []) if item.get("status") in ANALYSIS_PENDING_STATUSES)
        if "LastEvaluatedKey" not in page:
            return count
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
    pending = _pending_count(album_id)
    result = {"items": [], "truncated": False, "pendingCount": pending,
              "indexRevision": int(album.get("indexRevision", 0))}
    collection = album.get("collectionId")
    if not collection:
        return 200, result  # nothing has been analyzed in this album yet

    reference = read_version(profile["referenceKey"], profile["versionId"])
    try:
        response = aws.rekognition().search_faces_by_image(
            CollectionId=collection,  # this album only (AT-07)
            Image={"Bytes": reference},
            MaxFaces=SEARCH_MAX_FACES,
            FaceMatchThreshold=_threshold(),
        )
    except ClientError as error:
        code = error.response["Error"]["Code"]
        if code == "ResourceNotFoundException":
            return 200, result
        if code == "InvalidParameterException":
            raise ApiError(409, "PROFILE_UNUSABLE", "등록한 얼굴 사진을 사용할 수 없습니다. 다시 등록해 주세요.")
        raise
    matches = response.get("FaceMatches", [])

    # Faces only count when they map to a photo that is still searchable (SD-05 step 6).
    face_maps = _batch_get([{"PK": keys.album_pk(album_id), "SK": keys.face_sk(m["Face"]["FaceId"])}
                            for m in matches])
    by_face = {item["faceId"]: item for item in face_maps}
    best = {}
    for match in matches:
        face_map = by_face.get(match["Face"]["FaceId"])
        if not face_map:
            continue
        photo_id = face_map["photoId"]
        similarity = float(match.get("Similarity", 0))
        if similarity > best.get(photo_id, (0, None))[0]:
            best[photo_id] = (similarity, int(face_map["photoGeneration"]))
    photos = _batch_get([{"PK": keys.album_pk(album_id), "SK": keys.photo_sk(photo_id)} for photo_id in best])
    usable = {
        photo["photoId"]: photo for photo in photos
        if photo.get("status") == "READY" and int(photo.get("generation", 0)) == best[photo["photoId"]][1]
    }

    # Re-check right before answering: leaving or revoking during the search wins (SD-05 step 8).
    require_member(album_id, user_id)
    _require_ready_profile(album_id, user_id)
    ranked = sorted(usable, key=lambda photo_id: best[photo_id][0], reverse=True)
    result["items"] = [
        {
            "photoId": photo_id,
            # A ranking value, not a probability or an identity check (section 01).
            "similarity": round(best[photo_id][0], 1),
            "createdAt": usable[photo_id]["createdAt"],
            "displayUrl": presigned_get(usable[photo_id]),
        }
        for photo_id in ranked
    ]
    result["truncated"] = len(matches) >= SEARCH_MAX_FACES
    return 200, result


handler = make_handler({
    "POST /albums/{albumId}/face-profile/uploads": create_reference_upload,
    "PUT /albums/{albumId}/face-profile": register_profile,
    "GET /albums/{albumId}/face-profile": get_profile,
    "DELETE /albums/{albumId}/face-profile": delete_profile,
    "POST /albums/{albumId}/searches": search,
})
