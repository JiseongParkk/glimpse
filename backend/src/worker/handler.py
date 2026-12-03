"""Job worker (design SD-03, SD-06, UC-06, UC-10, UC-12, section 18).

Receives {"jobId"} messages from the SQS job queue that the Dispatcher fills.
Delivery is at least once, so every step is guarded by the Job lease and by
the state of the photo, album or profile it works on.

Job types:
  INDEX_PHOTO     count faces in a confirmed photo and match it against the
                  album's consenting members only (common/matching.py)
  MATCH_PROFILE   after a member registers, match their face against the
                  photos already in the album
  DELETE_PHOTO    remove the photo's matches and every S3 version
  DELETE_ALBUM    remove all objects, members, invites and records
  REVOKE_PROFILE  finish deleting a revoked member's matches and reference photo

A temporary failure is reported back to SQS, which delivers the message again
after the visibility timeout; after MAX_ATTEMPTS the Job becomes DEAD and the
message is left to fail once more so SQS moves it to the DLQ (alarm).
"""

import json
import logging
import uuid
from concurrent.futures import ThreadPoolExecutor

from boto3.dynamodb.conditions import Attr, Key
from botocore.exceptions import ClientError

from common import aws, jobs, keys
from common.aws import dynamodb, table, table_name, to_ddb
from common.faces import collection_id, revoke_profile
from common.http import iso, now
from common.matching import compare, count_faces, delete_matches, ready_profiles, record_match
from common.storage import MAX_PHOTO_BYTES, delete_all_versions, read_version

logger = logging.getLogger("glimpse")

LEASE_SECONDS = 120
MAX_ATTEMPTS = jobs.MAX_ATTEMPTS
# The queue redelivers a failed message after its visibility timeout (360 s);
# the Dispatcher only steps in if that message is lost.
RETRY_SECONDS = 900
# Parallel CompareFaces calls when a new member is matched against the album;
# kept low like the queue's MaximumConcurrency to stay within Rekognition limits.
MATCH_THREADS = 4
TOMBSTONE_SECONDS = 7 * 24 * 60 * 60  # deleted photo/album records then expire via TTL
# Rekognition rejects these images for good; retrying cannot help.
PERMANENT_IMAGE_ERRORS = {
    "InvalidImageFormatException",
    "ImageTooLargeException",
    "InvalidParameterException",
}


class RetryLater(Exception):
    """A temporary failure; the Job is released and the message retried."""


def _log(event: str, level: int = logging.INFO, **fields) -> None:
    logger.log(level, json.dumps({"event": event, **fields}))


def handler(event, context):
    failures = []
    for record in event.get("Records", []):
        try:
            job_id = json.loads(record["body"])["jobId"]
        except (KeyError, TypeError, ValueError):
            _log("bad_message", logging.ERROR, messageId=record.get("messageId"))
            continue  # nothing to retry; dropping it is the only safe choice
        try:
            if process_job(job_id) == "dead":
                failures.append(record["messageId"])
        except Exception:  # noqa: BLE001 - SQS redelivers, then the DLQ keeps it
            failures.append(record["messageId"])
    return {"batchItemFailures": [{"itemIdentifier": message_id} for message_id in failures]}


def process_job(job_id: str) -> str:
    job_key = jobs.job_key(job_id)
    job = table().get_item(Key=job_key, ConsistentRead=True).get("Item")
    if not job:
        return "missing"
    if job.get("status") in jobs.FINISHED:
        # Duplicate delivery after completion: nothing to call again (section 18).
        return f"already {job['status']}"
    runner = RUNNERS.get(job.get("type"))
    if not runner:
        return "unsupported"

    token = uuid.uuid4().hex
    epoch = int(now().timestamp())
    try:
        table().update_item(
            Key=job_key,
            UpdateExpression="SET #s = :running, leaseToken = :token, leaseUntil = :until, startedAt = :at "
                             "ADD attemptCount :one",
            ConditionExpression="#s IN (:pending, :dispatched, :retry) OR (#s = :running AND leaseUntil < :now)",
            ExpressionAttributeNames={"#s": "status"},
            ExpressionAttributeValues={
                ":running": "RUNNING", ":pending": "PENDING", ":dispatched": "DISPATCHED",
                ":retry": "RETRY_WAIT", ":token": token, ":until": epoch + LEASE_SECONDS,
                ":now": epoch, ":at": iso(now()), ":one": 1,
            },
        )
    except ClientError as error:
        if error.response["Error"]["Code"] == "ConditionalCheckFailedException":
            return "leased elsewhere"
        raise
    attempts = int(job.get("attemptCount", 0)) + 1

    try:
        return runner(job, token)
    except Exception as error:  # noqa: BLE001 - every unexpected failure is retried, then DEAD
        reason = error.response["Error"]["Code"] if isinstance(error, ClientError) else type(error).__name__
        if isinstance(error, RetryLater):
            reason = str(error)
        _log("job_retry", jobId=job_id, type=job["type"], attempt=attempts, reason=reason)
        if attempts >= MAX_ATTEMPTS:
            _log("job_dead", logging.ERROR, jobId=job_id, type=job["type"], reason=reason)
            if job["type"] == jobs.INDEX_PHOTO:
                _fail(job, token, "DEAD", reason)
            else:
                # Deletions stay hidden (DELETING/REVOKING) and are not reported as done.
                _set_job(job_key, token, "DEAD", reason)
            return "dead"
        _set_job(job_key, token, "RETRY_WAIT", reason, retry=True)
        raise RetryLater(reason) from error


def _set_job(job_key: dict, token: str, status: str, reason: str = "", retry: bool = False) -> None:
    values = {":status": status, ":reason": reason, ":at": iso(now()), ":token": token}
    update = "SET #s = :status, lastError = :reason, finishedAt = :at"
    if retry:
        update += ", nextAttemptEpoch = :next"
        values[":next"] = int(now().timestamp()) + RETRY_SECONDS
    table().update_item(
        Key=job_key,
        UpdateExpression=update + " REMOVE leaseToken, leaseUntil",
        ConditionExpression="leaseToken = :token",
        ExpressionAttributeNames={"#s": "status"},
        ExpressionAttributeValues=values,
    )


def _succeed(job: dict, token: str, note: str = "") -> None:
    _set_job(jobs.job_key(job["jobId"]), token, "SUCCEEDED", note)


def _photo_key(job: dict) -> dict:
    return {"PK": keys.album_pk(job["albumId"]), "SK": keys.photo_sk(job["photoId"])}


def _album_key(album_id: str) -> dict:
    return {"PK": keys.album_pk(album_id), "SK": keys.META}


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
    _set_job(jobs.job_key(job["jobId"]), token, job_status, reason)


def _delete_faces(collection, album_id: str, face_ids: list) -> None:
    """Remove faces from an old Collection (if any) and their FaceMap entries (legacy data)."""
    if not face_ids:
        return
    if collection:
        for start in range(0, len(face_ids), 1000):
            try:
                aws.rekognition().delete_faces(CollectionId=collection, FaceIds=face_ids[start:start + 1000])
            except ClientError as error:
                if error.response["Error"]["Code"] != "ResourceNotFoundException":
                    raise
    with table().batch_writer() as batch:
        for face_id in face_ids:
            batch.delete_item(Key={"PK": keys.album_pk(album_id), "SK": keys.face_sk(face_id)})


# ---------- INDEX_PHOTO ----------

def _index_photo(job: dict, token: str) -> str:
    album_id, photo_id, generation = job["albumId"], job["photoId"], int(job["generation"])
    photo =table().get_item(Key=_photo_key(job), ConsistentRead=True).get("Item")
    album = table().get_item(Key=_album_key(album_id), ConsistentRead=True).get("Item")
    stale = (
        not photo or not album or album.get("status") != "ACTIVE"
        or int(photo.get("generation", 0)) != generation
        or photo.get("status") not in ("QUEUED", "PROCESSING")
    )
    if stale:
        # Deleted, replaced or already finished: never bring a photo back (AT-09).
        _succeed(job, token, "stale")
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
            _succeed(job, token, "stale")
            return "stale"
        raise

    content = read_version(photo["s3Key"], photo["versionId"])
    if len(content) > MAX_PHOTO_BYTES:
        _fail(job, token, "FAILED", "TooLarge")
        return "FAILED"
    try:
        face_count = count_faces(content)
    except ClientError as error:
        code = error.response["Error"]["Code"]
        if code in PERMANENT_IMAGE_ERRORS:
            _fail(job, token, "FAILED", code)
            return "FAILED"
        raise RetryLater(code) from error

    # Only members who registered with consent are looked for; other faces are
    # counted above and otherwise never analyzed or stored.
    matched = 0
    if face_count:
        for profile in ready_profiles(album_id):
            reference = read_version(profile["referenceKey"], profile["versionId"])
            similarity = compare(reference, content)
            if similarity is not None and record_match(album_id, profile, photo, similarity):
                matched += 1

    status = "READY" if face_count else "NO_FACE"
    finished = iso(now())
    try:
        # READY only after every match is stored (section 18).
        dynamodb().transact_write_items(TransactItems=[
            {"Update": {
                "TableName": table_name(),
                "Key": to_ddb(_photo_key(job)),
                "UpdateExpression": "SET #s = :status, faceCount = :faces, matchedMemberCount = :matched, "
                                    "analyzedAt = :at",
                "ConditionExpression": "#s = :processing AND generation = :g",
                "ExpressionAttributeNames": {"#s": "status"},
                "ExpressionAttributeValues": to_ddb({
                    ":status": status, ":faces": face_count, ":matched": matched, ":at": finished,
                    ":processing": "PROCESSING", ":g": generation,
                }),
            }},
            {"Update": {
                "TableName": table_name(),
                "Key": to_ddb(_album_key(album_id)),
                "UpdateExpression": "SET indexRevision = if_not_exists(indexRevision, :zero) + :one",
                "ConditionExpression": "#s = :active",
                "ExpressionAttributeNames": {"#s": "status"},
                "ExpressionAttributeValues": to_ddb({":zero": 0, ":one": 1, ":active": "ACTIVE"}),
            }},
            {"Update": {
                "TableName": table_name(),
                "Key": to_ddb(jobs.job_key(job["jobId"])),
                "UpdateExpression": "SET #s = :done, finishedAt = :at REMOVE leaseToken, leaseUntil",
                "ConditionExpression": "leaseToken = :token",
                "ExpressionAttributeNames": {"#s": "status"},
                "ExpressionAttributeValues": to_ddb({":done": "SUCCEEDED", ":at": finished, ":token": token}),
            }},
        ])
    except ClientError as error:
        if error.response["Error"]["Code"] != "TransactionCanceledException":
            raise
        # The photo or album changed while we worked (for example deleted): undo our matches.
        delete_matches(album_id, photo_id=photo_id)
        _succeed(job, token, "superseded")
        return "superseded"
    _log("indexed", jobId=job["jobId"], status=status, faces=face_count, matched=matched)
    return status


# ---------- MATCH_PROFILE (UC-07: a new member face against existing photos) ----------

# Photos that may hold faces; NO_FACE and FAILED photos have nothing to compare.
MATCHABLE_STATUSES = ("QUEUED", "PROCESSING", "READY")


def _matchable_photos(album_id: str) -> list:
    query = {
        "KeyConditionExpression": Key("PK").eq(keys.album_pk(album_id)) & Key("SK").begins_with(keys.PHOTO_PREFIX),
        "FilterExpression": Attr("status").is_in(list(MATCHABLE_STATUSES)) & Attr("versionId").exists(),
    }
    found = []
    while True:
        page = table().query(**query)
        found += page.get("Items", [])
        if "LastEvaluatedKey" not in page:
            return found
        query["ExclusiveStartKey"] = page["LastEvaluatedKey"]


def _match_profile(job: dict, token: str) -> str:
    album_id, user_id, version = job["albumId"], job["userId"], job["referenceVersionId"]
    profile_key = {"PK": keys.album_pk(album_id), "SK": keys.profile_sk(user_id)}
    profile = table().get_item(Key=profile_key, ConsistentRead=True).get("Item")
    album = table().get_item(Key=_album_key(album_id), ConsistentRead=True).get("Item")
    if not profile or profile.get("status") != "READY" or profile.get("versionId") != version \
            or not album or album.get("status") != "ACTIVE":
        # Revoked, replaced, left or album deleted: the newer state has its own cleanup.
        _succeed(job, token, "stale")
        return "stale"

    # Matches from this member's previous reference photo no longer count; remove them.
    delete_matches(album_id, user_id=user_id, keep_version=version)
    reference = read_version(profile["referenceKey"], version)
    photos = _matchable_photos(album_id)

    def score(photo):
        return photo, compare(reference, read_version(photo["s3Key"], photo["versionId"]))

    # Photos indexed after this profile became READY are matched by their own INDEX_PHOTO
    # job; photos still QUEUED are included here too, so no photo falls between the two.
    matched = 0
    with ThreadPoolExecutor(max_workers=MATCH_THREADS) as pool:
        for photo, similarity in pool.map(score, photos):
            if similarity is None:
                continue
            if record_match(album_id, profile, photo, similarity):
                matched += 1
                continue
            current = table().get_item(Key=profile_key, ConsistentRead=True).get("Item") or {}
            if current.get("status") != "READY" or current.get("versionId") != version:
                _succeed(job, token, "stale")
                return "stale"
            # Otherwise only that photo changed (deleted or replaced): skip it.

    try:
        table().update_item(
            Key=profile_key,
            UpdateExpression="SET matchStatus = :done, matchedAt = :at",
            ConditionExpression="#s = :ready AND versionId = :v",
            ExpressionAttributeNames={"#s": "status"},
            ExpressionAttributeValues={":done": "DONE", ":at": iso(now()), ":ready": "READY", ":v": version},
        )
    except ClientError as error:
        if error.response["Error"]["Code"] != "ConditionalCheckFailedException":
            raise
    _succeed(job, token)
    _log("profile_matched", jobId=job["jobId"], photos=len(photos), matched=matched)
    return "MATCHED"


# ---------- DELETE_PHOTO (UC-10) ----------

def _photo_face_ids(album_id: str, photo_id: str) -> list:
    query = {
        "KeyConditionExpression": Key("PK").eq(keys.album_pk(album_id)) & Key("SK").begins_with(keys.FACE_PREFIX),
        "FilterExpression": Attr("photoId").eq(photo_id),
        "ProjectionExpression": "faceId",
    }
    face_ids = []
    while True:
        page = table().query(**query)
        face_ids += [item["faceId"] for item in page.get("Items", [])]
        if "LastEvaluatedKey" not in page:
            return face_ids
        query["ExclusiveStartKey"] = page["LastEvaluatedKey"]


def _delete_photo(job: dict, token: str) -> str:
    album_id, photo_id = job["albumId"], job["photoId"]
    photo = table().get_item(Key=_photo_key(job), ConsistentRead=True).get("Item")
    if not photo or photo.get("status") == "DELETED":
        _succeed(job, token, "gone")
        return "gone"
    if photo.get("status") != "DELETING":
        _succeed(job, token, "stale")
        return "stale"
    album = table().get_item(Key=_album_key(album_id), ConsistentRead=True).get("Item") or {}

    # The photo is DELETING, so no new match for it can be written (matching.record_match).
    matches = delete_matches(album_id, photo_id=photo_id)
    # Photos analyzed before consent-only matching also have Collection faces and FaceMap.
    face_ids = set(_photo_face_ids(album_id, photo_id))
    index_job_id = f"index-photo-{photo_id}-{int(photo.get('generation', 1))}"
    index_job = table().get_item(Key=jobs.job_key(index_job_id), ConsistentRead=True).get("Item") or {}
    face_ids.update(index_job.get("indexedFaceIds") or [])
    _delete_faces(album.get("collectionId"), album_id, sorted(face_ids))

    delete_all_versions(photo["s3Key"], exact=True)

    deleted_at = now()
    table().update_item(
        Key=_photo_key(job),
        UpdateExpression="SET #s = :deleted, deletedAt = :at, #ttl = :ttl REMOVE versionId, etag",
        ConditionExpression="#s = :deleting",
        ExpressionAttributeNames={"#s": "status", "#ttl": "ttl"},
        ExpressionAttributeValues={":deleted": "DELETED", ":deleting": "DELETING", ":at": iso(deleted_at),
                                   ":ttl": int(deleted_at.timestamp()) + TOMBSTONE_SECONDS},
    )
    if album:
        table().update_item(
            Key=_album_key(album_id),
            UpdateExpression="SET indexRevision = if_not_exists(indexRevision, :zero) + :one",
            ExpressionAttributeValues={":zero": 0, ":one": 1},
        )
    _succeed(job, token)
    _log("photo_deleted", jobId=job["jobId"], matches=matches, legacyFaces=len(face_ids))
    return "DELETED"


# ---------- DELETE_ALBUM (UC-12) ----------

def _delete_keys(item_keys: list) -> None:
    with table().batch_writer() as batch:
        for key in item_keys:
            batch.delete_item(Key=key)


def _album_record_keys(album_id: str) -> list:
    query = {
        "KeyConditionExpression": Key("PK").eq(keys.album_pk(album_id)),
        "ProjectionExpression": "PK, SK",
    }
    found = []
    while True:
        page = table().query(**query)
        found += [{"PK": item["PK"], "SK": item["SK"]} for item in page.get("Items", []) if item["SK"] != keys.META]
        if "LastEvaluatedKey" not in page:
            return found
        query["ExclusiveStartKey"] = page["LastEvaluatedKey"]


def _album_invite_keys(album_id: str) -> list:
    # Invites are keyed by token hash; a scan is acceptable for this dev-sized table.
    scan = {
        "FilterExpression": Attr("PK").begins_with("INVITE#") & Attr("albumId").eq(album_id),
        "ProjectionExpression": "PK, SK",
    }
    found = []
    while True:
        page = table().scan(**scan)
        found += [{"PK": item["PK"], "SK": item["SK"]} for item in page.get("Items", [])]
        if "LastEvaluatedKey" not in page:
            return found
        scan["ExclusiveStartKey"] = page["LastEvaluatedKey"]


def _delete_album(job: dict, token: str) -> str:
    album_id = job["albumId"]
    album = table().get_item(Key=_album_key(album_id), ConsistentRead=True).get("Item")
    if not album or album.get("status") == "DELETED":
        _succeed(job, token, "gone")
        return "gone"
    if album.get("status") != "DELETING":
        _succeed(job, token, "stale")
        return "stale"

    # Done only when every S3 version is gone (design section 18), and the Collection of an
    # album analyzed before consent-only matching. MATCH records go with the partition below.
    for collection in {album.get("collectionId"), collection_id(album_id)} - {None}:
        try:
            aws.rekognition().delete_collection(CollectionId=collection)
        except ClientError as error:
            if error.response["Error"]["Code"] != "ResourceNotFoundException":
                raise
    delete_all_versions(keys.album_originals_prefix(album_id))
    delete_all_versions(keys.album_references_prefix(album_id))
    _delete_keys(_album_invite_keys(album_id))
    # Photos, FaceMap, profiles and memberships (which also leave every member's album list).
    _delete_keys(_album_record_keys(album_id))

    deleted_at = now()
    table().update_item(
        Key=_album_key(album_id),
        UpdateExpression="SET #s = :deleted, deletedAt = :at, #ttl = :ttl REMOVE collectionId",
        ConditionExpression="#s = :deleting",
        ExpressionAttributeNames={"#s": "status", "#ttl": "ttl"},
        ExpressionAttributeValues={":deleted": "DELETED", ":deleting": "DELETING", ":at": iso(deleted_at),
                                   ":ttl": int(deleted_at.timestamp()) + TOMBSTONE_SECONDS},
    )
    _succeed(job, token)
    _log("album_deleted", jobId=job["jobId"])
    return "DELETED"


# ---------- REVOKE_PROFILE (UC-11) ----------

def _revoke_profile(job: dict, token: str) -> str:
    status = revoke_profile(job["albumId"], job["userId"])
    if status == "REVOKING":
        raise RetryLater("ReferenceCleanupFailed")
    _succeed(job, token)
    return status


RUNNERS = {
    jobs.INDEX_PHOTO: _index_photo,
    jobs.MATCH_PROFILE: _match_profile,
    jobs.DELETE_PHOTO: _delete_photo,
    jobs.DELETE_ALBUM: _delete_album,
    jobs.REVOKE_PROFILE: _revoke_profile,
}
