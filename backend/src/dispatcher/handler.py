"""Outbox Dispatcher (design SD-03 steps 1-3, section 18 "누락 복구", section 20).

Three triggers:
  DynamoDB stream (new JOB# records)  send the new Job to SQS right away
  {"task": "sweepJobs"}  every minute re-send Jobs whose message may be lost:
                         PENDING, DISPATCHED for too long, RETRY_WAIT past its
                         retry time, or RUNNING with an expired lease
  {"task": "sweepUploads"} every hour hide uploads never confirmed within 24 h
                         and queue their cleanup (design section 19 proposal)

Sending first and recording DISPATCHED second may send a Job twice if we stop
in between; the worker's lease makes duplicates harmless.
"""

import json
import logging
from datetime import timedelta

from boto3.dynamodb.conditions import Attr
from botocore.exceptions import ClientError

from common import jobs, keys
from common.aws import dynamodb, queue_url, sqs, table, table_name, to_ddb
from common.http import iso, now

logger = logging.getLogger("glimpse")

REDISPATCH_SECONDS = 15 * 60  # longer than one queue delivery cycle
LEASE_GRACE_SECONDS = 60
UNCONFIRMED_UPLOAD_HOURS = 24


def _log(event: str, level: int = logging.INFO, **fields) -> None:
    logger.log(level, json.dumps({"event": event, **fields}))


def handler(event, context):
    task = event.get("task")
    if task == "sweepJobs":
        return sweep_jobs()
    if task == "sweepUploads":
        return sweep_uploads()
    job_ids = [
        record["dynamodb"]["Keys"]["PK"]["S"][len("JOB#"):]
        for record in event.get("Records", [])
        if record.get("eventName") == "INSERT"
        and record.get("dynamodb", {}).get("Keys", {}).get("PK", {}).get("S", "").startswith("JOB#")
    ]
    sent = 0
    for job_id in job_ids:
        job = table().get_item(Key=jobs.job_key(job_id), ConsistentRead=True).get("Item")
        if job and job.get("status") == "PENDING":
            sent += dispatch(job)
    return {"sent": sent}


def dispatch(job: dict) -> int:
    """Send one Job to the queue and record that it was sent."""
    sqs().send_message(QueueUrl=queue_url(), MessageBody=json.dumps({"jobId": job["jobId"]}))
    status = job.get("status")
    if status == "RUNNING":
        return 1  # the worker takes over the expired lease; status stays with it
    try:
        table().update_item(
            Key=jobs.job_key(job["jobId"]),
            UpdateExpression="SET #s = :dispatched, dispatchedEpoch = :now",
            ConditionExpression="#s = :seen",
            ExpressionAttributeNames={"#s": "status"},
            ExpressionAttributeValues={":dispatched": "DISPATCHED", ":seen": status,
                                       ":now": int(now().timestamp())},
        )
    except ClientError as error:
        if error.response["Error"]["Code"] != "ConditionalCheckFailedException":
            raise
        # The worker already picked it up: fine, the message is a harmless duplicate.
    return 1


def _open_jobs() -> list:
    scan = {
        "FilterExpression": Attr("PK").begins_with("JOB#")
        & Attr("status").is_in(["PENDING", "DISPATCHED", "RETRY_WAIT", "RUNNING"]),
    }
    found = []
    while True:
        page = table().scan(**scan)
        found += page.get("Items", [])
        if "LastEvaluatedKey" not in page:
            return found
        scan["ExclusiveStartKey"] = page["LastEvaluatedKey"]


def _needs_dispatch(job: dict, epoch: int) -> bool:
    status = job.get("status")
    if status == "PENDING":
        return True
    if status == "DISPATCHED":
        return int(job.get("dispatchedEpoch", 0)) + REDISPATCH_SECONDS <= epoch
    if status == "RETRY_WAIT":
        return int(job.get("nextAttemptEpoch", 0)) <= epoch
    if status == "RUNNING":
        return int(job.get("leaseUntil", 0)) + LEASE_GRACE_SECONDS <= epoch
    return False


def _bury(job: dict) -> None:
    """A Job that used every attempt without finishing (for example repeated timeouts)."""
    try:
        table().update_item(
            Key=jobs.job_key(job["jobId"]),
            UpdateExpression="SET #s = :dead, lastError = :reason REMOVE leaseToken, leaseUntil",
            ConditionExpression="#s = :seen",
            ExpressionAttributeNames={"#s": "status"},
            ExpressionAttributeValues={":dead": "DEAD", ":seen": job["status"], ":reason": "AttemptsExhausted"},
        )
    except ClientError as error:
        if error.response["Error"]["Code"] != "ConditionalCheckFailedException":
            raise
        return
    if job.get("type") == jobs.INDEX_PHOTO:
        try:
            table().update_item(
                Key={"PK": keys.album_pk(job["albumId"]), "SK": keys.photo_sk(job["photoId"])},
                UpdateExpression="SET #s = :failed, analysisError = :reason",
                ConditionExpression="#s IN (:queued, :processing) AND generation = :g",
                ExpressionAttributeNames={"#s": "status"},
                ExpressionAttributeValues={":failed": "FAILED", ":reason": "AttemptsExhausted",
                                           ":queued": "QUEUED", ":processing": "PROCESSING",
                                           ":g": int(job["generation"])},
            )
        except ClientError as error:
            if error.response["Error"]["Code"] != "ConditionalCheckFailedException":
                raise
    _log("job_dead", logging.ERROR, jobId=job["jobId"], type=job.get("type"), reason="AttemptsExhausted")


def sweep_jobs() -> dict:
    epoch = int(now().timestamp())
    sent = buried = 0
    for job in _open_jobs():
        if not _needs_dispatch(job, epoch):
            continue
        if int(job.get("attemptCount", 0)) >= jobs.MAX_ATTEMPTS:
            _bury(job)
            buried += 1
            continue
        try:
            sent += dispatch(job)
        except ClientError as error:  # one failure must not stop the rest of the sweep
            _log("dispatch_failed", logging.ERROR, jobId=job["jobId"],
                 awsError=error.response["Error"]["Code"])
    if sent or buried:
        _log("sweep_jobs", sent=sent, buried=buried)
    return {"sent": sent, "buried": buried}


def sweep_uploads() -> dict:
    cutoff = iso(now() - timedelta(hours=UNCONFIRMED_UPLOAD_HOURS))
    scan = {
        "FilterExpression": Attr("SK").begins_with(keys.PHOTO_PREFIX)
        & Attr("status").eq("UPLOADING") & Attr("createdAt").lt(cutoff),
    }
    queued = 0
    while True:
        page = table().scan(**scan)
        for photo in page.get("Items", []):
            queued += _queue_upload_cleanup(photo)
        if "LastEvaluatedKey" not in page:
            break
        scan["ExclusiveStartKey"] = page["LastEvaluatedKey"]
    if queued:
        _log("sweep_uploads", queued=queued)
    return {"queued": queued}


def _queue_upload_cleanup(photo: dict) -> int:
    job = jobs.new_job(jobs.delete_photo_job_id(photo["photoId"]), jobs.DELETE_PHOTO,
                       photo["albumId"], photoId=photo["photoId"], reason="UNCONFIRMED_UPLOAD")
    try:
        dynamodb().transact_write_items(TransactItems=[
            {"Update": {
                "TableName": table_name(),
                "Key": to_ddb({"PK": photo["PK"], "SK": photo["SK"]}),
                "UpdateExpression": "SET #s = :deleting, deleteRequestedAt = :at",
                "ConditionExpression": "#s = :uploading",
                "ExpressionAttributeNames": {"#s": "status"},
                "ExpressionAttributeValues": to_ddb({":deleting": "DELETING", ":uploading": "UPLOADING",
                                                     ":at": iso(now())}),
            }},
            jobs.put_in_transaction(job, table_name()),
        ])
    except ClientError as error:
        if error.response["Error"]["Code"] != "TransactionCanceledException":
            raise
        return 0  # confirmed or deleted meanwhile
    return 1
