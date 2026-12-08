"""Consent-only face matching (docs/decisions.md, design section 19).

Only members who registered a face with consent are ever recognized. For a
photo, Rekognition first counts faces (DetectFaces), then compares each
consenting member's reference photo with it (CompareFaces). Nothing about the
other faces is kept: no Collection entry, no face ID, no feature vector. The
only stored result is a MATCH record, "member X appears in photo Y", which is
written only while X's profile is still READY with the same reference photo.

Revoking, leaving or registering a new reference makes old MATCH records stop
counting at once (search checks the reference version) and they are deleted.

Three tiers (issue #22): a score at or above FACE_MATCH_THRESHOLD is "my photo";
a score between FACE_CANDIDATE_THRESHOLD and that is a candidate the member
confirms or rejects; below it nothing is stored, and the member can still add
the photo by hand. The member's decision is kept on the MATCH record, so it
goes away with it (revoke, leave, new reference, photo or album deleted).
"""

import os
from decimal import Decimal

from boto3.dynamodb.conditions import Attr, Key
from botocore.exceptions import ClientError

from . import aws, keys
from .aws import dynamodb, table, table_name, to_ddb
from .http import iso, now

MIN_FACE_CONFIDENCE = 90.0  # same bar as the reference photo check


CONFIRMED, REJECTED = "CONFIRMED", "REJECTED"
MANUAL = "MANUAL"
MINE, CANDIDATE = "MINE", "CANDIDATE"


def threshold() -> float:
    # 95 kept after the real-photo test in issue #19 (no false match, 11 of 14 found).
    return float(os.environ.get("FACE_MATCH_THRESHOLD", "95"))


def candidate_threshold() -> float:
    """Lower edge of the "is this me?" band; never above the match threshold."""
    return min(float(os.environ.get("FACE_CANDIDATE_THRESHOLD", "80")), threshold())


def tier(match: dict):
    """MINE, CANDIDATE or None for one MATCH record, from its score and the member's decision."""
    decision = match.get("decision")
    if decision == CONFIRMED:
        return MINE
    if decision == REJECTED or match.get("similarity") is None:
        return None
    similarity = float(match["similarity"])
    if similarity >= threshold():
        return MINE
    return CANDIDATE if similarity >= candidate_threshold() else None


def count_faces(content: bytes) -> int:
    details = aws.rekognition().detect_faces(Image={"Bytes": content}, Attributes=["DEFAULT"])["FaceDetails"]
    return sum(1 for face in details if face.get("Confidence", 0) >= MIN_FACE_CONFIDENCE)


def compare(reference: bytes, photo: bytes):
    """(similarity, face box) of the best match of the reference face in the photo, or None.

    The box is where that face is (ratios of the photo's width and height), so the app
    can show which face a candidate is about.
    """
    try:
        response = aws.rekognition().compare_faces(
            SourceImage={"Bytes": reference},
            TargetImage={"Bytes": photo},
            SimilarityThreshold=candidate_threshold(),
            QualityFilter="AUTO",
        )
    except ClientError as error:
        if error.response["Error"]["Code"] == "InvalidParameterException":
            return None  # no usable face on one side: simply no match
        raise
    matches = response.get("FaceMatches", [])
    if not matches:
        return None
    best = max(matches, key=lambda match: float(match.get("Similarity", 0)))
    box = best.get("Face", {}).get("BoundingBox")
    return float(best.get("Similarity", 0)), box


def ready_profiles(album_id: str) -> list:
    query = {
        "KeyConditionExpression": Key("PK").eq(keys.album_pk(album_id)) & Key("SK").begins_with("PROFILE#"),
        "FilterExpression": Attr("status").eq("READY"),
        "ConsistentRead": True,
    }
    found = []
    while True:
        page = table().query(**query)
        found += page.get("Items", [])
        if "LastEvaluatedKey" not in page:
            return found
        query["ExclusiveStartKey"] = page["LastEvaluatedKey"]


def _box(box) -> dict:
    return {side: Decimal(str(round(float(box[side]), 4))) for side in ("Left", "Top", "Width", "Height")
            if side in box}


def record_match(album_id: str, profile: dict, photo: dict, similarity, box=None, manual: bool = False) -> bool:
    """Store one match, but only while the profile is still READY with this reference
    and the photo is still the same, undeleted version.

    manual=True is the member saying "I am in this photo" (no score). An existing
    record is updated, not replaced, so the member's decision on it survives a
    second analysis of the same photo.

    Returns False when either changed meanwhile (revoked, left, replaced, deleted).
    """
    user_id, photo_id = profile["userId"], photo["photoId"]
    values = {
        ":album": album_id, ":user": user_id, ":photo": photo_id,
        ":generation": int(photo["generation"]), ":version": profile["versionId"], ":at": iso(now()),
    }
    sets = ["albumId = :album", "userId = :user", "photoId = :photo", "photoGeneration = :generation",
            "referenceVersionId = :version", "matchedAt = :at"]
    names = {}
    if manual:
        values.update({":decision": CONFIRMED, ":source": MANUAL})
        sets += ["#decision = :decision", "#source = :source"]
        names.update({"#decision": "decision", "#source": "source"})
    else:
        # A ranking value, not a probability or an identity check (section 01).
        values[":similarity"] = Decimal(str(round(similarity, 2)))
        sets.append("similarity = :similarity")
        if box:
            values[":box"] = _box(box)
            sets.append("faceBox = :box")
    key = {"PK": keys.album_pk(album_id), "SK": keys.match_sk(user_id, photo_id)}
    # A decision is kept only for the same reference photo and the same photo version.
    update = {"Update": {
        "TableName": table_name(),
        "Key": to_ddb(key),
        "UpdateExpression": "SET " + ", ".join(sets),
        "ConditionExpression": "attribute_not_exists(PK) OR "
                               "(referenceVersionId = :version AND photoGeneration = :generation)",
        **({"ExpressionAttributeNames": names} if names else {}),
        "ExpressionAttributeValues": to_ddb(values),
    }}
    outcome = _write_match(album_id, profile, photo, update)
    if outcome != STALE:
        return outcome == WRITTEN
    # Left over from an older reference or photo version: replace it, dropping its decision.
    fresh = {**key, "albumId": album_id, "userId": user_id, "photoId": photo_id,
             "photoGeneration": int(photo["generation"]), "referenceVersionId": profile["versionId"],
             "matchedAt": values[":at"]}
    if manual:
        fresh.update({"decision": CONFIRMED, "source": MANUAL})
    else:
        fresh["similarity"] = values[":similarity"]
        if box:
            fresh["faceBox"] = values[":box"]
    return _write_match(album_id, profile, photo, {"Put": {"TableName": table_name(), "Item": to_ddb(fresh)}}) == WRITTEN


WRITTEN, CHANGED, STALE = "WRITTEN", "CHANGED", "STALE"


def _write_match(album_id: str, profile: dict, photo: dict, write: dict) -> str:
    """One match write, guarded by the profile and photo checks.

    CHANGED: the profile or photo changed meanwhile. STALE: only the old match
    record's own condition failed (it belongs to another version)."""
    try:
        dynamodb().transact_write_items(TransactItems=[
            {"ConditionCheck": {
                "TableName": table_name(),
                "Key": to_ddb({"PK": keys.album_pk(album_id), "SK": keys.profile_sk(profile["userId"])}),
                "ConditionExpression": "#s = :ready AND versionId = :v",
                "ExpressionAttributeNames": {"#s": "status"},
                "ExpressionAttributeValues": to_ddb({":ready": "READY", ":v": profile["versionId"]}),
            }},
            {"ConditionCheck": {
                "TableName": table_name(),
                "Key": to_ddb({"PK": keys.album_pk(album_id), "SK": keys.photo_sk(photo["photoId"])}),
                "ConditionExpression": "#s IN (:queued, :processing, :ready) AND generation = :g",
                "ExpressionAttributeNames": {"#s": "status"},
                "ExpressionAttributeValues": to_ddb({":queued": "QUEUED", ":processing": "PROCESSING",
                                                     ":ready": "READY", ":g": int(photo["generation"])}),
            }},
            write,
        ])
    except ClientError as error:
        if error.response["Error"]["Code"] != "TransactionCanceledException":
            raise
        reasons = [reason.get("Code") for reason in error.response.get("CancellationReasons", [])]
        if len(reasons) == 3 and reasons[0] in (None, "None") and reasons[1] in (None, "None")                 and reasons[2] == "ConditionalCheckFailed":
            return STALE
        return CHANGED
    return WRITTEN


def delete_matches(album_id: str, user_id: str = None, photo_id: str = None, keep_version: str = None) -> int:
    """Delete MATCH records of one member, one photo, or both.

    keep_version keeps a member's records made from that reference version.
    """
    prefix = keys.match_user_prefix(user_id) if user_id else keys.MATCH_PREFIX
    query = {
        "KeyConditionExpression": Key("PK").eq(keys.album_pk(album_id)) & Key("SK").begins_with(prefix),
        "ConsistentRead": True,
    }
    doomed = []
    while True:
        page = table().query(**query)
        doomed += [
            {"PK": item["PK"], "SK": item["SK"]} for item in page.get("Items", [])
            if (photo_id is None or item.get("photoId") == photo_id)
            and (keep_version is None or item.get("referenceVersionId") != keep_version)
        ]
        if "LastEvaluatedKey" not in page:
            break
        query["ExclusiveStartKey"] = page["LastEvaluatedKey"]
    with table().batch_writer() as batch:
        for key in doomed:
            batch.delete_item(Key=key)
    return len(doomed)
