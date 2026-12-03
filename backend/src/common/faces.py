"""Face consent and reference cleanup (design sections 06, 19)."""

import logging

from botocore.exceptions import ClientError

from . import jobs, keys
from .aws import collection_prefix, table
from .http import iso, now
from .matching import delete_matches
from .storage import delete_all_versions

logger = logging.getLogger("glimpse")

CONSENT_VERSION = "glimpse-face-2026-11-v2"


def collection_id(album_id: str) -> str:
    # Albums analyzed before consent-only matching have a Collection of photo faces.
    # Nothing creates one any more; album deletion still removes an old one.
    return f"{collection_prefix()}-{album_id}"


def delete_reference_objects(album_id: str, user_id: str) -> int:
    """Delete every version and delete marker under the user's reference prefix."""
    return delete_all_versions(keys.reference_prefix(album_id, user_id))


def revoke_profile(album_id: str, user_id: str) -> str:
    """Stop search at once, then remove the matches and the reference photo (UC-11).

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
        # REVOKING is already set, so no new match can be written (matching.record_match).
        delete_matches(album_id, user_id=user_id)
        delete_reference_objects(album_id, user_id)
    except ClientError as error:
        logger.error('{"event":"reference_cleanup_failed","awsError":"%s"}',
                     error.response.get("Error", {}).get("Code", ""))
        # Search stays blocked; the worker retries the cleanup (UC-11, AT-06).
        jobs.enqueue(jobs.new_job(jobs.revoke_profile_job_id(album_id, user_id), jobs.REVOKE_PROFILE,
                                  album_id, userId=user_id))
        return "REVOKING"
    table().update_item(
        Key=key,
        UpdateExpression="SET #s = :revoked, revokedAt = :at REMOVE referenceKey, versionId",
        ExpressionAttributeNames={"#s": "status"},
        ExpressionAttributeValues={":revoked": "REVOKED", ":at": iso(now())},
    )
    return "REVOKED"
