import os
from urllib.parse import parse_qs, urlparse

import boto3
import pytest

from albums.handler import handler as albums
from common import keys
from common.http import encode_cursor
from conftest import JPEG, PNG, USER_A, USER_B, call, sha256_b64
from photos.handler import handler as photos

UPLOADS = "POST /albums/{albumId}/photos/uploads"
COMPLETE = "POST /albums/{albumId}/photos/{photoId}/complete"
LIST = "GET /albums/{albumId}/photos"
DOWNLOAD = "GET /albums/{albumId}/photos/{photoId}/download"


@pytest.fixture
def album_id(aws):
    _, body = call(albums, "POST /albums", body={"title": "테스트", "requestId": "req-album-0001"})
    return body["albumId"]


def request_upload(album_id, content=JPEG, mime="image/jpeg", request_id="req-photo-0001", user=USER_A, **over):
    body = {
        "fileName": "beach.jpg",
        "mimeType": mime,
        "byteSize": len(content),
        "checksumSha256": sha256_b64(content),
        "requestId": request_id,
        **over,
    }
    return call(photos, UPLOADS, user=user, path={"albumId": album_id}, body=body)


def put_object(album_id, photo_id, content, mime="image/jpeg"):
    """Stand-in for the app's PUT to the presigned URL."""
    response = boto3.client("s3").put_object(
        Bucket=os.environ["BUCKET_NAME"],
        Key=keys.photo_object_key(album_id, photo_id),
        Body=content,
        ContentType=mime,
    )
    return response["VersionId"]


def complete(album_id, photo_id, user=USER_A):
    return call(photos, COMPLETE, user=user, path={"albumId": album_id, "photoId": photo_id},
                body={"requestId": "req-complete-0001"})


def jobs_for(photo_id):
    table = boto3.resource("dynamodb").Table(os.environ["TABLE_NAME"])
    return [item for item in table.scan()["Items"] if item.get("type") == "INDEX_PHOTO"
            and item["photoId"] == photo_id]


def photo_item(album_id, photo_id):
    table = boto3.resource("dynamodb").Table(os.environ["TABLE_NAME"])
    return table.get_item(Key={"PK": keys.album_pk(album_id), "SK": keys.photo_sk(photo_id)})["Item"]


def test_upload_complete_and_list(album_id):
    status, upload = request_upload(album_id)
    assert status == 201
    assert upload["requiredHeaders"] == {"Content-Type": "image/jpeg"}
    assert upload["method"] == "PUT"
    photo_id = upload["photoId"]

    # Not listed until the upload is confirmed.
    assert call(photos, LIST, path={"albumId": album_id})[1]["items"] == []

    version = put_object(album_id, photo_id, JPEG)
    status, body = complete(album_id, photo_id)
    assert (status, body) == (202, {"photoId": photo_id, "status": "QUEUED"})

    stored = photo_item(album_id, photo_id)
    assert stored["versionId"] == version
    [job] = jobs_for(photo_id)
    assert job["status"] == "PENDING"
    assert job["generation"] == 1

    status, listing = call(photos, LIST, path={"albumId": album_id})
    assert status == 200
    [item] = listing["items"]
    assert item["photoId"] == photo_id
    assert item["status"] == "QUEUED"
    assert parse_qs(urlparse(item["displayUrl"]).query)["versionId"] == [version]


def test_complete_retry_returns_same_result_without_second_job(album_id):
    _, upload = request_upload(album_id)
    put_object(album_id, upload["photoId"], JPEG)
    first = complete(album_id, upload["photoId"])
    second = complete(album_id, upload["photoId"])
    assert first == second == (202, {"photoId": upload["photoId"], "status": "QUEUED"})
    assert len(jobs_for(upload["photoId"])) == 1


def test_upload_request_retry_reuses_photo_until_completed(album_id):
    _, first = request_upload(album_id)
    status, second = request_upload(album_id)
    assert status == 201
    assert second["photoId"] == first["photoId"]

    status, error = request_upload(album_id, fileName="other.jpg")
    assert (status, error["code"]) == (409, "IDEMPOTENCY_CONFLICT")

    put_object(album_id, first["photoId"], JPEG)
    complete(album_id, first["photoId"])
    status, error = request_upload(album_id)
    assert (status, error["code"]) == (409, "ALREADY_COMPLETED")


@pytest.mark.parametrize("override, expected", [
    ({"mimeType": "image/gif"}, (400, "UNSUPPORTED_MEDIA_TYPE")),
    ({"byteSize": 5 * 1024 * 1024 + 1}, (413, "PAYLOAD_TOO_LARGE")),
    ({"byteSize": 0}, (400, "INVALID_BYTE_SIZE")),
    ({"checksumSha256": "not-base64!"}, (400, "INVALID_CHECKSUM")),
    ({"checksumSha256": "AAAA"}, (400, "INVALID_CHECKSUM")),
])
def test_upload_request_validation(album_id, override, expected):
    status, error = request_upload(album_id, **override)
    assert (status, error["code"]) == expected


def test_complete_before_upload_is_retryable_conflict(album_id):
    _, upload = request_upload(album_id)
    status, error = complete(album_id, upload["photoId"])
    assert (status, error["code"], error["retryable"]) == (409, "UPLOAD_NOT_FOUND", True)


@pytest.mark.parametrize("uploaded, mime, code", [
    (JPEG[:-1] + b"x", "image/jpeg", "CHECKSUM_MISMATCH"),
    (JPEG + b"extra", "image/jpeg", "SIZE_MISMATCH"),
    (JPEG, "image/png", "TYPE_MISMATCH"),
])
def test_complete_rejects_mismatched_object_and_allows_reupload(album_id, uploaded, mime, code):
    _, upload = request_upload(album_id)
    put_object(album_id, upload["photoId"], uploaded, mime=mime)
    status, error = complete(album_id, upload["photoId"])
    assert (status, error["code"]) == (400, code)
    assert photo_item(album_id, upload["photoId"])["status"] == "UPLOADING"
    assert jobs_for(upload["photoId"]) == []

    put_object(album_id, upload["photoId"], JPEG)
    assert complete(album_id, upload["photoId"])[0] == 202


def test_complete_rejects_content_that_is_not_the_declared_format(album_id):
    fake = b"GIF89a" + b"0" * 100
    _, upload = request_upload(album_id, content=fake)
    put_object(album_id, upload["photoId"], fake)
    status, error = complete(album_id, upload["photoId"])
    assert (status, error["code"]) == (400, "CONTENT_MISMATCH")


def test_png_upload(album_id):
    _, upload = request_upload(album_id, content=PNG, mime="image/png", fileName="a.png")
    put_object(album_id, upload["photoId"], PNG, mime="image/png")
    assert complete(album_id, upload["photoId"]) == (202, {"photoId": upload["photoId"], "status": "QUEUED"})


def test_download_stays_on_pinned_version(album_id):
    _, upload = request_upload(album_id)
    photo_id = upload["photoId"]
    confirmed = put_object(album_id, photo_id, JPEG)
    complete(album_id, photo_id)
    # Reusing the upload URL creates a new version; the photo keeps the confirmed one.
    put_object(album_id, photo_id, PNG, mime="image/png")

    status, body = call(photos, DOWNLOAD, path={"albumId": album_id, "photoId": photo_id})
    assert status == 200
    query = parse_qs(urlparse(body["downloadUrl"]).query)
    assert query["versionId"] == [confirmed]
    assert query["response-content-disposition"] == [f'attachment; filename="{photo_id}.jpg"']
    assert body["fileName"] == f"glimpse-{photo_id}.jpg"
    assert body["mimeType"] == "image/jpeg"
    assert body["checksumSha256"] == sha256_b64(JPEG)

    stored = boto3.client("s3").get_object(
        Bucket=os.environ["BUCKET_NAME"], Key=keys.photo_object_key(album_id, photo_id), VersionId=confirmed
    )["Body"].read()
    assert sha256_b64(stored) == sha256_b64(JPEG)


def test_non_member_gets_no_urls(album_id):
    _, upload = request_upload(album_id)
    photo_id = upload["photoId"]
    put_object(album_id, photo_id, JPEG)
    complete(album_id, photo_id)
    path = {"albumId": album_id, "photoId": photo_id}

    assert call(photos, LIST, user=USER_B, path={"albumId": album_id})[0] == 404
    assert call(photos, DOWNLOAD, user=USER_B, path=path)[0] == 404
    assert request_upload(album_id, user=USER_B, request_id="req-photo-b001")[0] == 404
    assert complete(album_id, photo_id, user=USER_B)[0] == 404


def test_unconfirmed_photo_cannot_be_downloaded(album_id):
    _, upload = request_upload(album_id)
    put_object(album_id, upload["photoId"], JPEG)
    status, _ = call(photos, DOWNLOAD, path={"albumId": album_id, "photoId": upload["photoId"]})
    assert status == 404


def test_member_who_left_cannot_complete(album_id):
    _, upload = request_upload(album_id)
    put_object(album_id, upload["photoId"], JPEG)
    table = boto3.resource("dynamodb").Table(os.environ["TABLE_NAME"])
    table.update_item(
        Key={"PK": keys.album_pk(album_id), "SK": keys.member_sk(USER_A)},
        UpdateExpression="SET #s = :left",
        ExpressionAttributeNames={"#s": "status"},
        ExpressionAttributeValues={":left": "LEFT"},
    )
    assert complete(album_id, upload["photoId"])[0] == 404
    assert jobs_for(upload["photoId"]) == []


def test_photo_cursor_from_another_album_is_rejected(album_id):
    token = encode_cursor({"PK": "ALBUM#other", "SK": "PHOTO#x"})
    status, error = call(photos, LIST, path={"albumId": album_id}, query={"nextToken": token})
    assert (status, error["code"]) == (400, "INVALID_CURSOR")


def test_photo_organize_date_edit_and_reset(album_id):
    _, upload = request_upload(album_id)
    photo_id = upload["photoId"]
    put_object(album_id, photo_id, JPEG)
    complete(album_id, photo_id)
    before = photo_item(album_id, photo_id)
    route = "PUT /albums/{albumId}/photos/{photoId}/date"
    path = {"albumId": album_id, "photoId": photo_id}
    assert call(photos, route, user=USER_B, path=path, body={"organizeDate": None})[0] == 404
    assert call(photos, route, path=path, body={"organizeDate": "2025-02-29"})[0] == 400
    table = boto3.resource("dynamodb").Table(os.environ["TABLE_NAME"])
    table.put_item(Item={"PK": keys.album_pk(album_id), "SK": keys.member_sk(USER_B),
                         "status": "ACTIVE", "role": "MEMBER", "userId": USER_B})
    assert call(photos, route, user=USER_B, path=path, body={"organizeDate": None})[0] == 403
    for day in ("2024-02-29", None):
        assert call(photos, route, path=path, body={"organizeDate": day})[0] == 200
        [row] = call(photos, LIST, path={"albumId": album_id})[1]["items"]
        assert row["organizeDate"] == day
        assert row["createdAt"] == before["createdAt"]
        assert photo_item(album_id, photo_id)["versionId"] == before["versionId"]
