"""M4: Outbox → SQS delivery, retries/DLQ signalling, photo and album deletion (AT-09..AT-12)."""

import os
from datetime import timedelta

import boto3
import pytest
from botocore.exceptions import ClientError

from albums.handler import handler as albums
from common import faces as faces_module
from common import keys
from common.http import iso, now
from conftest import USER_A, USER_B, call, face_jpeg
from dispatcher.handler import handler as dispatcher
from faces.handler import handler as faces
from photos.handler import handler as photos
from test_faces import (SEARCH, job_item, join, matches, new_album, photo_item, reference_versions, register, run,
                        table, upload)
from worker.handler import handler as worker

DELETE_PHOTO = "DELETE /albums/{albumId}/photos/{photoId}"
DELETE_ALBUM = "DELETE /albums/{albumId}"
LIST_PHOTOS = "GET /albums/{albumId}/photos"


@pytest.fixture
def queue(aws, monkeypatch):
    url = boto3.client("sqs").create_queue(QueueName="glimpse-test-jobs")["QueueUrl"]
    monkeypatch.setenv("QUEUE_URL", url)
    return url


def receive(queue_url):
    """Take every queued message as SQS records for the worker."""
    client = boto3.client("sqs")
    records = []
    while True:
        response = client.receive_message(QueueUrl=queue_url, MaxNumberOfMessages=10)
        messages = response.get("Messages", [])
        if not messages:
            return records
        for message in messages:
            records.append({"messageId": message["MessageId"], "body": message["Body"]})
            client.delete_message(QueueUrl=queue_url, ReceiptHandle=message["ReceiptHandle"])


def stream_insert(*job_ids):
    return {"Records": [{"eventName": "INSERT",
                         "dynamodb": {"Keys": {"PK": {"S": f"JOB#{j}"}, "SK": {"S": "META"}}}} for j in job_ids]}


def set_job(job_id, **fields):
    names = {f"#{k}": k for k in fields}
    values = {f":{k}": v for k, v in fields.items()}
    table().update_item(Key={"PK": keys.job_pk(job_id), "SK": keys.META},
                        UpdateExpression="SET " + ", ".join(f"#{k} = :{k}" for k in fields),
                        ExpressionAttributeNames=names, ExpressionAttributeValues=values)


def bucket_keys(prefix=""):
    listing = boto3.client("s3").list_object_versions(Bucket=os.environ["BUCKET_NAME"], Prefix=prefix)
    return [v["Key"] for v in listing.get("Versions", []) + listing.get("DeleteMarkers", [])]


# ---------- Delivery: Outbox → Dispatcher → SQS → Worker ----------

def test_new_job_flows_through_queue_to_worker(rekognition, queue):
    album_id = new_album()
    photo_id, job_id = upload(album_id, face_jpeg("alice"))
    assert dispatcher(stream_insert(job_id), None) == {"sent": 1}
    assert job_item(job_id)["status"] == "DISPATCHED"

    records = receive(queue)
    assert len(records) == 1
    assert worker({"Records": records}, None) == {"batchItemFailures": []}
    assert photo_item(album_id, photo_id)["status"] == "READY"


def test_sweep_recovers_lost_messages_but_not_fresh_ones(rekognition, queue):
    album_id = new_album()
    _, pending = upload(album_id, face_jpeg("alice"), request_id="req-photo-pending1")
    _, fresh = upload(album_id, face_jpeg("bob"), request_id="req-photo-fresh001")
    _, lost = upload(album_id, face_jpeg("carol"), request_id="req-photo-lost0001")
    epoch = int(now().timestamp())
    set_job(fresh, status="DISPATCHED", dispatchedEpoch=epoch)
    set_job(lost, status="DISPATCHED", dispatchedEpoch=epoch - 3600)  # sent, but never picked up

    assert dispatcher({"task": "sweepJobs"}, None) == {"sent": 2, "buried": 0}
    sent = sorted(r["body"] for r in receive(queue))
    assert sent == sorted(f'{{"jobId": "{j}"}}' for j in (pending, lost))


def test_duplicate_messages_are_harmless(rekognition, queue):
    album_id = new_album()
    _, job_id = upload(album_id, face_jpeg("alice"))
    dispatcher(stream_insert(job_id), None)
    dispatcher({"task": "sweepJobs"}, None)  # still PENDING? no: DISPATCHED and fresh, not resent
    set_job(job_id, dispatchedEpoch=0)
    dispatcher({"task": "sweepJobs"}, None)
    records = receive(queue)
    assert len(records) == 2
    assert worker({"Records": records}, None) == {"batchItemFailures": []}
    assert len([c for c in rekognition.calls if c[0] == "detect_faces"]) == 1


def test_dispatcher_dying_right_after_sending_loses_nothing(rekognition, queue, monkeypatch):
    """AT-10: SQS got the message but DISPATCHED was never recorded."""
    from dispatcher import handler as dispatcher_module

    album_id = new_album()
    photo_id, job_id = upload(album_id, face_jpeg("alice"))
    real_table = dispatcher_module.table

    class Crash(Exception):
        pass

    class DiesOnUpdate:
        def __getattr__(self, name):
            return getattr(real_table(), name)

        def update_item(self, **kwargs):
            raise Crash("process killed after send_message")

    monkeypatch.setattr(dispatcher_module, "table", lambda: DiesOnUpdate())
    with pytest.raises(Crash):
        dispatcher(stream_insert(job_id), None)
    monkeypatch.setattr(dispatcher_module, "table", real_table)
    assert job_item(job_id)["status"] == "PENDING"

    assert dispatcher({"task": "sweepJobs"}, None)["sent"] == 1  # the next minute sends it again
    records = receive(queue)
    assert len(records) == 2
    assert worker({"Records": records}, None) == {"batchItemFailures": []}
    assert photo_item(album_id, photo_id)["status"] == "READY"
    assert len([c for c in rekognition.calls if c[0] == "detect_faces"]) == 1


def test_worker_dying_mid_job_is_picked_up_after_the_lease(rekognition, queue):
    """AT-10: the worker took the lease and then vanished (timeout, crash)."""
    album_id = new_album()
    photo_id, job_id = upload(album_id, face_jpeg("alice"))
    set_job(job_id, status="RUNNING", attemptCount=1, leaseToken="gone", leaseUntil=int(now().timestamp()) + 300)
    assert dispatcher({"task": "sweepJobs"}, None)["sent"] == 0  # lease still held
    set_job(job_id, leaseUntil=int(now().timestamp()) - 61)
    assert dispatcher({"task": "sweepJobs"}, None)["sent"] == 1
    assert worker({"Records": receive(queue)}, None) == {"batchItemFailures": []}
    assert photo_item(album_id, photo_id)["status"] == "READY"
    assert job_item(job_id)["status"] == "SUCCEEDED"


def test_temporary_failure_is_reported_to_sqs_for_redelivery(rekognition, queue):
    album_id = new_album()
    photo_id, job_id = upload(album_id, face_jpeg("alice"))
    dispatcher(stream_insert(job_id), None)
    records = receive(queue)
    rekognition.fail_next = ["ThrottlingException"]
    result = worker({"Records": records}, None)
    assert result == {"batchItemFailures": [{"itemIdentifier": records[0]["messageId"]}]}
    assert job_item(job_id)["status"] == "RETRY_WAIT"
    assert worker({"Records": records}, None) == {"batchItemFailures": []}  # SQS delivers it again
    assert photo_item(album_id, photo_id)["status"] == "READY"


def test_dead_job_is_left_failing_so_sqs_moves_it_to_the_dlq(rekognition, queue):
    album_id = new_album()
    photo_id, job_id = upload(album_id, face_jpeg("alice"))
    dispatcher(stream_insert(job_id), None)
    records = receive(queue)
    rekognition.fail_next = ["ThrottlingException"] * 5
    for _ in range(5):
        assert worker({"Records": records}, None)["batchItemFailures"]
    assert job_item(job_id)["status"] == "DEAD"
    assert photo_item(album_id, photo_id)["status"] == "FAILED"
    # A later duplicate does nothing and is acknowledged.
    assert worker({"Records": records}, None) == {"batchItemFailures": []}


def test_sweep_buries_jobs_that_used_every_attempt(rekognition, queue):
    album_id = new_album()
    photo_id, job_id = upload(album_id, face_jpeg("alice"))
    # Five timeouts: the lease expired each time without the worker recording anything.
    set_job(job_id, status="RUNNING", attemptCount=5, leaseUntil=0)
    assert dispatcher({"task": "sweepJobs"}, None) == {"sent": 0, "buried": 1}
    assert job_item(job_id)["status"] == "DEAD"
    assert photo_item(album_id, photo_id)["status"] == "FAILED"
    assert receive(queue) == []


def test_bad_message_is_dropped_not_retried(rekognition, queue):
    assert worker({"Records": [{"messageId": "m1", "body": "not json"}]}, None) == {"batchItemFailures": []}


# ---------- Photo deletion (UC-10, AT-09) ----------

def test_uploader_deletes_photo_hidden_at_once_then_fully_cleaned(rekognition, queue):
    album_id = new_album()
    register(album_id, face_jpeg("alice"))
    photo_id, index_job = upload(album_id, face_jpeg("alice", "bob"))
    run(index_job)
    assert matches(album_id) == [(USER_A, photo_id)]

    status, body = call(photos, DELETE_PHOTO, path={"albumId": album_id, "photoId": photo_id})
    assert (status, body["status"]) == (202, "DELETING")
    # Hidden from the list, download and search before any cleanup runs.
    assert call(photos, LIST_PHOTOS, path={"albumId": album_id})[1]["items"] == []
    assert call(photos, "GET /albums/{albumId}/photos/{photoId}/download",
                path={"albumId": album_id, "photoId": photo_id})[0] == 404
    assert call(faces, SEARCH, path={"albumId": album_id}, body={})[1]["items"] == []

    assert run(f"delete-photo-{photo_id}") == {f"delete-photo-{photo_id}": "DELETED"}
    assert photo_item(album_id, photo_id)["status"] == "DELETED"
    assert matches(album_id) == []
    assert bucket_keys(keys.photo_object_key(album_id, photo_id)) == []

    # Asking again gives the same answer and creates no new work.
    assert call(photos, DELETE_PHOTO, path={"albumId": album_id, "photoId": photo_id})[0] == 202


def test_only_uploader_or_owner_can_delete(rekognition, queue):
    album_id = new_album()
    join(album_id, USER_B)
    owner_photo, _ = upload(album_id, face_jpeg("alice"), request_id="req-photo-owner001")
    member_photo, _ = upload(album_id, face_jpeg("bob"), user=USER_B, request_id="req-photo-member01")
    assert call(photos, DELETE_PHOTO, user=USER_B,
                path={"albumId": album_id, "photoId": owner_photo})[1]["code"] == "FORBIDDEN"
    assert call(photos, DELETE_PHOTO, user=USER_A,
                path={"albumId": album_id, "photoId": member_photo})[0] == 202
    # The owner asking again for someone else's photo gets the same answer.
    assert call(photos, DELETE_PHOTO, user=USER_A,
                path={"albumId": album_id, "photoId": member_photo})[0] == 202
    # Another member must not learn that a hidden photo exists.
    user_c = "55555555-eeee-4eee-8eee-555555555555"
    join(album_id, user_c)
    assert call(photos, DELETE_PHOTO, user=user_c,
                path={"albumId": album_id, "photoId": member_photo})[0] == 404
    outsider = "44444444-dddd-4ddd-8ddd-444444444444"
    assert call(photos, DELETE_PHOTO, user=outsider,
                path={"albumId": album_id, "photoId": owner_photo})[0] == 404


def test_delete_while_indexing_never_revives_photo(rekognition, queue):
    album_id = new_album()
    photo_id, index_job = upload(album_id, face_jpeg("alice"))
    call(photos, DELETE_PHOTO, path={"albumId": album_id, "photoId": photo_id})
    assert run(index_job)[index_job] == "stale"
    run(f"delete-photo-{photo_id}")
    assert photo_item(album_id, photo_id)["status"] == "DELETED"


def test_faces_indexed_before_consent_only_matching_are_removed(rekognition, queue):
    """Photos analyzed by the old design have Collection faces and FaceMap entries."""
    album_id = new_album()
    photo_id, index_job = upload(album_id, face_jpeg("alice"))
    run(index_job)
    collection = f"glimpse-dev-{album_id}"
    rekognition.collections[collection] = {"old-face-1": ("alice", photo_id), "old-face-2": ("bob", photo_id)}
    table().update_item(Key={"PK": keys.album_pk(album_id), "SK": keys.META},
                        UpdateExpression="SET collectionId = :c", ExpressionAttributeValues={":c": collection})
    table().put_item(Item={"PK": keys.album_pk(album_id), "SK": keys.face_sk("old-face-1"), "faceId": "old-face-1",
                           "photoId": photo_id})
    # old-face-2 stands for a face an interrupted attempt indexed but never mapped.
    table().update_item(Key={"PK": keys.job_pk(index_job), "SK": keys.META},
                        UpdateExpression="SET indexedFaceIds = :ids", ExpressionAttributeValues={":ids": ["old-face-2"]})

    call(photos, DELETE_PHOTO, path={"albumId": album_id, "photoId": photo_id})
    run(f"delete-photo-{photo_id}")
    assert rekognition.collections[collection] == {}
    assert not [i for i in table().scan()["Items"] if i["SK"].startswith(keys.FACE_PREFIX)]


def test_new_member_matching_flows_through_the_queue(rekognition, queue):
    album_id = new_album()
    photo_id, index_job = upload(album_id, face_jpeg("alice"))
    run(index_job)
    register(album_id, face_jpeg("alice"), match=False)
    profile = table().get_item(Key={"PK": keys.album_pk(album_id), "SK": keys.profile_sk(USER_A)})["Item"]
    job_id = f"match-profile-{profile['referenceId']}"
    assert dispatcher(stream_insert(job_id), None) == {"sent": 1}
    assert worker({"Records": receive(queue)}, None) == {"batchItemFailures": []}
    assert matches(album_id) == [(USER_A, photo_id)]


def test_unconfirmed_uploads_are_cleaned_after_a_day(rekognition, queue):
    album_id = new_album()
    _, ticket = call(photos, "POST /albums/{albumId}/photos/uploads", path={"albumId": album_id},
                     body={"fileName": "p.jpg", "mimeType": "image/jpeg", "byteSize": 10,
                           "checksumSha256": "47DEQpj8HBSa+/TImW+5JCeuQeRkm5NMpJWZG3hSuFU=",
                           "requestId": "req-never-finished"})
    photo_id = ticket["photoId"]
    boto3.client("s3").put_object(Bucket=os.environ["BUCKET_NAME"], Key=keys.photo_object_key(album_id, photo_id),
                                  Body=b"partial", ContentType="image/jpeg")
    assert dispatcher({"task": "sweepUploads"}, None) == {"queued": 0}  # too recent

    table().update_item(Key={"PK": keys.album_pk(album_id), "SK": keys.photo_sk(photo_id)},
                        UpdateExpression="SET createdAt = :old",
                        ExpressionAttributeValues={":old": iso(now() - timedelta(hours=25))})
    assert dispatcher({"task": "sweepUploads"}, None) == {"queued": 1}
    run(f"delete-photo-{photo_id}")
    assert photo_item(album_id, photo_id)["status"] == "DELETED"
    assert bucket_keys(keys.photo_object_key(album_id, photo_id)) == []


# ---------- Album deletion (UC-12, AT-11, AT-12) ----------

def test_owner_deletes_album_and_everything_is_removed(rekognition, queue):
    album_id = new_album()
    join(album_id, USER_B)
    register(album_id, face_jpeg("bob"), user=USER_B)
    _, index_job = upload(album_id, face_jpeg("alice", "bob"))
    run(index_job)
    _, invite = call(albums, "POST /albums/{albumId}/invites", path={"albumId": album_id})
    token = invite["inviteUrl"].split("token=")[1]
    other_album = new_album(title="남는 앨범", request_id="req-album-keep001")

    assert call(albums, DELETE_ALBUM, user=USER_B, path={"albumId": album_id})[1]["code"] == "FORBIDDEN"
    status, body = call(albums, DELETE_ALBUM, path={"albumId": album_id})
    assert (status, body["status"]) == (202, "DELETING")

    # Access ends before cleanup: lists, photos, search and new joins.
    for user in (USER_A, USER_B):
        listed = [a["albumId"] for a in call(albums, "GET /albums", user=user)[1]["items"]]
        assert album_id not in listed
    assert call(photos, LIST_PHOTOS, user=USER_B, path={"albumId": album_id})[0] == 404
    assert call(faces, SEARCH, user=USER_B, path={"albumId": album_id}, body={})[0] == 404
    assert call(albums, "POST /invitations/accept", user="55555555-eeee-4eee-8eee-555555555555",
                body={"token": token})[1]["code"] == "ALBUM_NOT_ACTIVE"
    assert call(albums, DELETE_ALBUM, path={"albumId": album_id})[0] == 202  # repeated

    assert run(f"delete-album-{album_id}")[f"delete-album-{album_id}"] == "DELETED"
    assert f"glimpse-dev-{album_id}" not in rekognition.collections
    assert bucket_keys(keys.album_originals_prefix(album_id)) == []
    assert bucket_keys(keys.album_references_prefix(album_id)) == []
    left = [i for i in table().scan()["Items"]
            if i["PK"] == keys.album_pk(album_id) or i.get("albumId") == album_id and i["PK"].startswith("INVITE#")]
    assert [(i["SK"], i["status"]) for i in left] == [("META", "DELETED")]
    assert [a["albumId"] for a in call(albums, "GET /albums")[1]["items"]] == [other_album]


def test_member_cannot_see_album_deleting(rekognition, queue):
    album_id = new_album()
    call(albums, DELETE_ALBUM, path={"albumId": album_id})
    assert call(albums, "GET /albums/{albumId}", path={"albumId": album_id})[0] == 404
    assert call(albums, DELETE_ALBUM, user=USER_B, path={"albumId": album_id})[0] == 404


# ---------- Revocation retry (UC-11) ----------

def test_failed_reference_cleanup_is_retried_by_a_job(rekognition, queue, monkeypatch):
    album_id = new_album()
    register(album_id, face_jpeg("alice"))
    original = faces_module.delete_reference_objects

    def broken(*_):
        raise ClientError({"Error": {"Code": "SlowDown", "Message": "x"}}, "DeleteObjects")

    monkeypatch.setattr(faces_module, "delete_reference_objects", broken)
    status, body = call(faces, "DELETE /albums/{albumId}/face-profile", path={"albumId": album_id})
    assert body["status"] == "REVOKING"
    assert call(faces, SEARCH, path={"albumId": album_id}, body={})[1]["code"] == "PROFILE_REQUIRED"

    monkeypatch.setattr(faces_module, "delete_reference_objects", original)
    job_id = f"revoke-profile-{album_id}-{USER_A}"
    assert run(job_id) == {job_id: "REVOKED"}
    assert reference_versions(album_id, USER_A) == []
