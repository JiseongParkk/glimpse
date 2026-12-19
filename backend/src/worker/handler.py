"""Face indexing worker (design SD-03, UC-06, section 18).

Triggered by the DynamoDB stream when a Job record is inserted (M3). Delivery
is at least once, so every step is guarded by the Job lease and the photo
generation. M4 replaces the stream trigger with Outbox → SQS → DLQ.

Direct invocation with {"reprocessPending": true} re-runs Jobs that are still
PENDING, waiting for retry, or whose lease expired (manual recovery).
"""

import json
import logging
import uuid

from boto3.dynamodb.conditions import Attr
from botocore.exceptions import ClientError

from common import aws, keys
from common.aws import dynamodb, table, table_name, to_ddb
from common.faces import ensure_collection
from common.http import iso, now
from common.storage import MAX_PHOTO_BYTES, read_version

logger = logging.getLogger("glimpse")

LEASE_SECONDS = 120
MAX_ATTEMPTS = 5
MAX_FACES_PER_PHOTO = 20  # proposed app policy, design section 24
# Rekognition rejects these images for good; retrying cannot help.
PERMANENT_IMAGE_ERRORS = {
    "InvalidImageFormatException",
    "ImageTooLargeException",
    "InvalidParameterException",
}


class RetryLater(Exception):
    """A temporary failure; the Job is released and the event retried."""


def _log(event: str, **fields) -> None:
    logger.info(json.dumps({"event": event, **fields}))


def handler(event, context):
    if event.get("reprocessPending"):
        results = {}
        for job_id in _recoverable_job_ids():
            try:
                results[job_id] = process_job(job_id)
            except RetryLater as error:
                results[job_id] = f"retry: {error}"
        return results
    job_ids = [
        record["dynamodb"]["Keys"]["PK"]["S"][len("JOB#"):]
        for record in event.get("Records", [])
        if record.get("eventName") == "INSERT"
        and record.get("dynamodb", {}).get("Keys", {}).get("PK", {}).get("S", "").startswith("JOB#")
    ]
    # A RetryLater escapes so the stream delivers the record again.
    return {job_id: process_job(job_id) for job_id in job_ids}


def _recoverable_job_ids() -> list:
    epoch = int(now().timestamp())
    scan = {
        "FilterExpression": Attr("PK").begins_with("JOB#")
        & (Attr("status").is_in(["PENDING", "RETRY_WAIT"])
           | (Attr("status").eq("RUNNING") & Attr("leaseUntil").lt(epoch))),
        "ProjectionExpression": "jobId",
    }
    ids = []
    while True:
        page = table().scan(**scan)
        ids += [item["jobId"] for item in page.get("Items", [])]
        if "LastEvaluatedKey" not in page:
            return ids
        scan["ExclusiveStartKey"] = page["LastEvaluatedKey"]


def process_job(job_id: str) -> str:
    job_key = {"PK": keys.job_pk(job_id), "SK": keys.META}
    job = table().get_item(Key=job_key, ConsistentRead=True).get("Item")
    if not job:
        return "missing"
    if job.get("status") in ("SUCCEEDED", "FAILED", "DEAD"):
        # Duplicate delivery after completion: nothing to call again (section 18).
        return f"already {job['status']}"
    if job.get("type") != "INDEX_PHOTO":
        return "unsupported"

    token = uuid.uuid4().hex
    epoch = int(now().timestamp())
    try:
        table().update_item(
            Key=job_key,
            UpdateExpression="SET #s = :running, leaseToken = :token, leaseUntil = :until, startedAt = :at "
                             "ADD attemptCount :one",
            ConditionExpression="#s IN (:pending, :retry) OR (#s = :running AND leaseUntil < :now)",
            ExpressionAttributeNames={"#s": "status"},
            ExpressionAttributeValues={
                ":running": "RUNNING", ":pending": "PENDING", ":retry": "RETRY_WAIT",
                ":token": token, ":until": epoch + LEASE_SECONDS, ":now": epoch,
                ":at": iso(now()), ":one": 1,
            },
        )
    except ClientError as error:
        if error.response["Error"]["Code"] == "ConditionalCheckFailedException":
            return "leased elsewhere"
        raise
    attempts = int(job.get("attemptCount", 0)) + 1

    try:
        return _index_photo(job, token)
    except Exception as error:  # noqa: BLE001 - every unexpected failure is retried, then DEAD
        reason = error.response["Error"]["Code"] if isinstance(error, ClientError) else type(error).__name__
        if isinstance(error, RetryLater):
            reason = str(error)
        _log("index_retry", jobId=job_id, attempt=attempts, reason=reason)
        if attempts >= MAX_ATTEMPTS:
            _fail(job, token, "DEAD", reason)
            return "dead"
        _set_job(job_key, token, "RETRY_WAIT", reason)
        raise RetryLater(reason) from error


def _set_job(job_key: dict, token: str, status: str, reason: str = "") -> None:
    table().update_item(
        Key=job_key,
        UpdateExpression="SET #s = :status, lastError = :reason, finishedAt = :at REMOVE leaseToken, leaseUntil",
        ConditionExpression="leaseToken = :token",
        ExpressionAttributeNames={"#s": "status"},
        ExpressionAttributeValues={":status": status, ":reason": reason, ":at": iso(now()), ":token": token},
    )


def _photo_key(job: dict) -> dict:
    return {"PK": keys.album_pk(job["albumId"]), "SK": keys.photo_sk(job["photoId"])}


def _job_key(job: dict) -> dict:
    return {"PK": keys.job_pk(job["jobId"]), "SK": keys.META}


def _fail(job: dict, token: str, job_status: str, reason: str) -> None:
    """Mark the photo FAILED (if still ours) and close the Job."""
    try:
        table().update_item(
            Key=_photo_key(job),
            UpdateExpression="SET #s = :failed, analysisError = :reason, analyzedAt = :at",
            ConditionExpression="#s IN (:queued, :processing) AND generation = :g",
            ExpressionAttributeNames={"#s": "status"},
            ExpressionAttributeValues={":failed": "FAILED", ":reason": reason, ":at": iso(now()),
                                       ":queued": "QUEUED", ":processing": "PROCESSING",
                                       ":g": int(job["generation"])},
        )
    except ClientError as error:
        if error.response["Error"]["Code"] != "ConditionalCheckFailedException":
            raise
    _set_job(_job_key(job), token, job_status, reason)


def _delete_faces(collection: str, album_id: str, face_ids: list) -> None:
    if not face_ids:
        return
    for start in range(0, len(face_ids), 1000):
        try:
            aws.rekognition().delete_faces(CollectionId=collection, FaceIds=face_ids[start:start + 1000])
        except ClientError as error:
            if error.response["Error"]["Code"] != "ResourceNotFoundException":
                raise
    with table().batch_writer() as batch:
        for face_id in face_ids:
            batch.delete_item(Key={"PK": keys.album_pk(album_id), "SK": keys.face_sk(face_id)})


def _index_photo(job: dict, token: str) -> str:
    album_id, photo_id, generation = job["albumId"], job["photoId"], int(job["generation"])
    album_pk = keys.album_pk(album_id)
    photo = table().get_item(Key=_photo_key(job), ConsistentRead=True).get("Item")
    album = table().get_item(Key={"PK": album_pk, "SK": keys.META}, ConsistentRead=True).get("Item")
    stale = (
        not photo or not album or album.get("status") != "ACTIVE"
        or int(photo.get("generation", 0)) != generation
        or photo.get("status") not in ("QUEUED", "PROCESSING")
    )
    if stale:
        # Deleted, replaced or already finished: never bring a photo back (AT-09).
        _set_job(_job_key(job), token, "SUCCEEDED", "stale")
        return "stale"

    try:
        table().update_item(
            Key=_photo_key(job),
            UpdateExpression="SET #s = :processing",
            ConditionExpression="#s IN (:queued, :processing) AND generation = :g",
            ExpressionAttributeNames={"#s": "status"},
            ExpressionAttributeValues={":processing": "PROCESSING", ":queued": "QUEUED", ":g": generation},
        )
    except ClientError as error:
        if error.response["Error"]["Code"] == "ConditionalCheckFailedException":
            _set_job(_job_key(job), token, "SUCCEEDED", "stale")
            return "stale"
        raise

    collection = ensure_collection(album)
    # An earlier attempt may have indexed faces and then stopped (SD-03 note).
    _delete_faces(collection, album_id, list(job.get("indexedFaceIds") or []))

    content = read_version(photo["s3Key"], photo["versionId"])
    if len(content) > MAX_PHOTO_BYTES:
        _fail(job, token, "FAILED", "TooLarge")
        return "FAILED"
    try:
        response = aws.rekognition().index_faces(
            CollectionId=collection,
            Image={"Bytes": content},
            ExternalImageId=f"{photo_id}_{generation}",
            MaxFaces=MAX_FACES_PER_PHOTO,
            QualityFilter="AUTO",
            DetectionAttributes=["DEFAULT"],
        )
    except ClientError as error:
        code = error.response["Error"]["Code"]
        if code in PERMANENT_IMAGE_ERRORS:
            _fail(job, token, "FAILED", code)
            return "FAILED"
        raise RetryLater(code) from error

    face_ids = [record["Face"]["FaceId"] for record in response.get("FaceRecords", [])]
    unindexed = len(response.get("UnindexedFaces", []))
    # Record the faces first, so a crash below can be cleaned up on retry.
    table().update_item(
        Key=_job_key(job),
        UpdateExpression="SET indexedFaceIds = :ids",
        ConditionExpression="leaseToken = :token",
        ExpressionAttributeValues={":ids": face_ids, ":token": token},
    )
    with table().batch_writer() as batch:
        for face_id in face_ids:
            batch.put_item(Item={
                "PK": album_pk, "SK": keys.face_sk(face_id), "albumId": album_id,
                "faceId": face_id, "photoId": photo_id, "photoGeneration": generation,
            })

    status = "READY" if face_ids else "NO_FACE"
    finished = iso(now())
    try:
        # READY only after every FaceMap entry exists (section 18).
        dynamodb().transact_write_items(TransactItems=[
            {"Update": {
                "TableName": table_name(),
                "Key": to_ddb(_photo_key(job)),
                "UpdateExpression": "SET #s = :status, faceCount = :faces, unindexedFaceCount = :skipped, "
                                    "analyzedAt = :at",
                "ConditionExpression": "#s = :processing AND generation = :g",
                "ExpressionAttributeNames": {"#s": "status"},
                "ExpressionAttributeValues": to_ddb({
                    ":status": status, ":faces": len(face_ids), ":skipped": unindexed, ":at": finished,
                    ":processing": "PROCESSING", ":g": generation,
                }),
            }},
            {"Update": {
                "TableName": table_name(),
                "Key": to_ddb({"PK": album_pk, "SK": keys.META}),
                "UpdateExpression": "SET indexRevision = if_not_exists(indexRevision, :zero) + :one",
                "ExpressionAttributeValues": to_ddb({":zero": 0, ":one": 1}),
            }},
            {"Update": {
                "TableName": table_name(),
                "Key": to_ddb(_job_key(job)),
                "UpdateExpression": "SET #s = :done, finishedAt = :at REMOVE leaseToken, leaseUntil",
                "ConditionExpression": "leaseToken = :token",
                "ExpressionAttributeNames": {"#s": "status"},
                "ExpressionAttributeValues": to_ddb({":done": "SUCCEEDED", ":at": finished, ":token": token}),
            }},
        ])
    except ClientError as error:
        if error.response["Error"]["Code"] != "TransactionCanceledException":
            raise
        # The photo changed while we worked (for example deleted): undo our index entries.
        _delete_faces(collection, album_id, face_ids)
        _set_job(_job_key(job), token, "SUCCEEDED", "superseded")
        return "superseded"
    _log("indexed", jobId=job["jobId"], status=status, faces=len(face_ids), unindexed=unindexed)
    return status
