"""Consent-only face matching (docs/decisions.md, design section 19).

Only members who registered a face with consent are ever recognized. For a
photo, Rekognition first counts faces (DetectFaces), then compares each
consenting member's reference photo with it (CompareFaces). Nothing about the
other faces is kept: no Collection entry, no face ID, no feature vector. The
only stored result is a MATCH record, "member X appears in photo Y", which is
written only while X's profile is still READY with the same reference photo.

Revoking, leaving or registering a new reference makes old MATCH records stop
counting at once (search checks the reference version) and they are deleted.
"""

import os
from decimal import Decimal

from boto3.dynamodb.conditions import Attr, Key
from botocore.exceptions import ClientError

from . import aws, keys
from .aws import dynamodb, table, table_name, to_ddb
from .http import iso, now

MIN_FACE_CONFIDENCE = 90.0  # same bar as the reference photo check


def threshold() -> float:
    # Candidate values 90/95/99 are to be tuned by the recognition experiment (section 21).
    return float(os.environ.get("FACE_MATCH_THRESHOLD", "95"))


def count_faces(content: bytes) -> int:
    details = aws.rekognition().detect_faces(Image={"Bytes": content}, Attributes=["DEFAULT"])["FaceDetails"]
    return sum(1 for face in details if face.get("Confidence", 0) >= MIN_FACE_CONFIDENCE)


def compare(reference: bytes, photo: bytes):
    """Best similarity of the reference face among the photo's faces, or None."""
    try:
        response = aws.rekognition().compare_faces(
            SourceImage={"Bytes": reference},
            TargetImage={"Bytes": photo},
            SimilarityThreshold=threshold(),
            QualityFilter="AUTO",
        )
    except ClientError as error:
        if error.response["Error"]["Code"] == "InvalidParameterException":
            return None  # no usable face on one side: simply no match
        raise
    scores = [float(match.get("Similarity", 0)) for match in response.get("FaceMatches", [])]
    return max(scores) if scores else None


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


def record_match(album_id: str, profile: dict, photo: dict, similarity: float) -> bool:
    """Store one match, but only while the profile is still READY with this reference
    and the photo is still the same, undeleted version.

    Returns False when either changed meanwhile (revoked, left, replaced, deleted).
    """
    user_id, photo_id = profile["userId"], photo["photoId"]
    try:
        dynamodb().transact_write_items(TransactItems=[
            {"ConditionCheck": {
                "TableName": table_name(),
                "Key": to_ddb({"PK": keys.album_pk(album_id), "SK": keys.profile_sk(user_id)}),
                "ConditionExpression": "#s = :ready AND versionId = :v",
                "ExpressionAttributeNames": {"#s": "status"},
                "ExpressionAttributeValues": to_ddb({":ready": "READY", ":v": profile["versionId"]}),
            }},
            {"ConditionCheck": {
                "TableName": table_name(),
                "Key": to_ddb({"PK": keys.album_pk(album_id), "SK": keys.photo_sk(photo_id)}),
                "ConditionExpression": "#s IN (:queued, :processing, :ready) AND generation = :g",
                "ExpressionAttributeNames": {"#s": "status"},
                "ExpressionAttributeValues": to_ddb({":queued": "QUEUED", ":processing": "PROCESSING",
                                                     ":ready": "READY", ":g": int(photo["generation"])}),
            }},
            {"Put": {
                "TableName": table_name(),
                "Item": to_ddb({
                    "PK": keys.album_pk(album_id),
                    "SK": keys.match_sk(user_id, photo_id),
                    "albumId": album_id,
                    "userId": user_id,
                    "photoId": photo_id,
                    "photoGeneration": int(photo["generation"]),
                    "referenceVersionId": profile["versionId"],
                    # A ranking value, not a probability or an identity check (section 01).
                    "similarity": Decimal(str(round(similarity, 2))),
                    "matchedAt": iso(now()),
                }),
            }},
        ])
    except ClientError as error:
        if error.response["Error"]["Code"] != "TransactionCanceledException":
            raise
        return False
    return True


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
