"""Job records: the Outbox that the Dispatcher delivers to SQS (design sections 04, 18).

A Job is written in the same transaction as the state change it follows up
(photo confirmed, photo or album deleted), so no work is lost between the API
and the queue. Lifecycle: PENDING → DISPATCHED → RUNNING → SUCCEEDED, with
RETRY_WAIT for temporary failures and DEAD after MAX_ATTEMPTS.
"""

from botocore.exceptions import ClientError

from . import keys
from .aws import table, to_ddb
from .http import iso, now

MAX_ATTEMPTS = 5
FINISHED = ("SUCCEEDED", "FAILED", "DEAD")

INDEX_PHOTO = "INDEX_PHOTO"
DELETE_PHOTO = "DELETE_PHOTO"
DELETE_ALBUM = "DELETE_ALBUM"
REVOKE_PROFILE = "REVOKE_PROFILE"
MATCH_PROFILE = "MATCH_PROFILE"


def job_key(job_id: str) -> dict:
    return {"PK": keys.job_pk(job_id), "SK": keys.META}


def new_job(job_id: str, job_type: str, album_id: str, **fields) -> dict:
    created = iso(now())
    return {
        **job_key(job_id),
        "jobId": job_id,
        "type": job_type,
        "albumId": album_id,
        "status": "PENDING",
        "attemptCount": 0,
        "createdAt": created,
        **fields,
    }


def put_in_transaction(job: dict, table_name: str) -> dict:
    """TransactItems entry that creates the Job only once."""
    return {"Put": {"TableName": table_name, "Item": to_ddb(job),
                    "ConditionExpression": "attribute_not_exists(PK)"}}


def enqueue(job: dict) -> bool:
    """Create the Job, or restart it if an earlier run of the same Job already ended.

    Returns False when the same Job is still open; it will do the work anyway.
    """
    try:
        table().put_item(
            Item=job,
            ConditionExpression="attribute_not_exists(PK) OR #s IN (:done, :dead, :failed)",
            ExpressionAttributeNames={"#s": "status"},
            ExpressionAttributeValues={":done": "SUCCEEDED", ":dead": "DEAD", ":failed": "FAILED"},
        )
        return True
    except ClientError as error:
        if error.response["Error"]["Code"] != "ConditionalCheckFailedException":
            raise
        return False


def delete_photo_job_id(photo_id: str) -> str:
    return f"delete-photo-{photo_id}"


def delete_album_job_id(album_id: str) -> str:
    return f"delete-album-{album_id}"


def revoke_profile_job_id(album_id: str, user_id: str) -> str:
    return f"revoke-profile-{album_id}-{user_id}"


def match_profile_job_id(reference_id: str) -> str:
    # One per registered reference photo, so registering again starts a new match.
    return f"match-profile-{reference_id}"
