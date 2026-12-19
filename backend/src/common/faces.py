"""Rekognition Collection per album and face-reference cleanup (design sections 04, 06, 19)."""

import logging

from botocore.exceptions import ClientError

from . import keys
from . import aws
from .aws import bucket_name, collection_prefix, s3, table
from .http import iso, now

logger = logging.getLogger("glimpse")

CONSENT_VERSION = "glimpse-face-2026-11-v1"


def collection_id(album_id: str) -> str:
    return f"{collection_prefix()}-{album_id}"


def ensure_collection(album: dict) -> str:
    """Return the album's Collection, creating it on first use.

    Albums are created ACTIVE without a Collection (M1); the first face
    operation creates it. Creating twice is harmless.
    """
    existing = album.get("collectionId")
    if existing:
        return existing
    album_id = album["albumId"]
    wanted = collection_id(album_id)
    try:
        aws.rekognition().create_collection(CollectionId=wanted)
    except ClientError as error:
        if error.response.get("Error", {}).get("Code") != "ResourceAlreadyExistsException":
            raise
    table().update_item(
        Key={"PK": keys.album_pk(album_id), "SK": keys.META},
        UpdateExpression="SET collectionId = if_not_exists(collectionId, :c)",
        ExpressionAttributeValues={":c": wanted},
    )
    album["collectionId"] = wanted
    return wanted


def delete_reference_objects(album_id: str, user_id: str) -> int:
    """Delete every version and delete marker under the user's reference prefix."""
    prefix = keys.reference_prefix(album_id, user_id)
    deleted = 0
    paginator = s3().get_paginator("list_object_versions")
    for page in paginator.paginate(Bucket=bucket_name(), Prefix=prefix):
        entries = page.get("Versions", []) + page.get("DeleteMarkers", [])
        targets = [{"Key": e["Key"], "VersionId": e["VersionId"]} for e in entries if e["Key"].startswith(prefix)]
        if targets:
            s3().delete_objects(Bucket=bucket_name(), Delete={"Objects": targets, "Quiet": True})
            deleted += len(targets)
    return deleted


def revoke_profile(album_id: str, user_id: str) -> str:
    """Stop search at once, then remove the reference photo (UC-11).

    Returns the final status: REVOKED, REVOKING when cleanup must be retried,
    or NONE when there was no profile.
    """
    key = {"PK": keys.album_pk(album_id), "SK": keys.profile_sk(user_id)}
    profile = table().get_item(Key=key, ConsistentRead=True).get("Item")
    if not profile:
        return "NONE"
    if profile.get("status") != "REVOKED":
        # Search reads this status first, so blocking happens before any cleanup.
        table().update_item(
            Key=key,
            UpdateExpression="SET #s = :revoking, revokeRequestedAt = :at",
            ExpressionAttributeNames={"#s": "status"},
            ExpressionAttributeValues={":revoking": "REVOKING", ":at": iso(now())},
        )
    try:
        delete_reference_objects(album_id, user_id)
    except ClientError as error:
        logger.error('{"event":"reference_cleanup_failed","awsError":"%s"}',
                     error.response.get("Error", {}).get("Code", ""))
        return "REVOKING"
    table().update_item(
        Key=key,
        UpdateExpression="SET #s = :revoked, revokedAt = :at REMOVE referenceKey, versionId",
        ExpressionAttributeNames={"#s": "status"},
        ExpressionAttributeValues={":revoked": "REVOKED", ":at": iso(now())},
    )
    return "REVOKED"
