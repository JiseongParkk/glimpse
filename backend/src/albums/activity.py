"""Who has shared photos and who is in them (GET /albums/{albumId}/activity).

Two problems after a trip with friends:
  - photos stay on someone's phone because nobody knows who has not shared yet
  - the person who took the pictures is in almost none of them

For every current member this returns how many photos they uploaded and, only
for members who registered a face with consent, how many photos they appear in.
Nobody else is counted: faces of members without a profile are never matched
(common/matching.py), and the consent text says the count is shown to members.
"""

from boto3.dynamodb.conditions import Key

from common import keys
from common.access import require_member
from common.aws import table
from common.matching import MINE, tier
from common.storage import VISIBLE_STATUSES


def _album_items(album_id: str) -> list:
    query = {"KeyConditionExpression": Key("PK").eq(keys.album_pk(album_id)), "ConsistentRead": True}
    items = []
    while True:
        page = table().query(**query)
        items += page.get("Items", [])
        if "LastEvaluatedKey" not in page:
            return items
        query["ExclusiveStartKey"] = page["LastEvaluatedKey"]


def album_activity(request):
    user_id = request.user_id
    album_id = request.path_id("albumId")
    require_member(album_id, user_id)

    members, photos, profiles, matches = [], {}, {}, []
    for item in _album_items(album_id):
        sk = item["SK"]
        if sk.startswith(keys.MEMBER_PREFIX) and item.get("status") == "ACTIVE":
            members.append(item)
        elif sk.startswith(keys.PHOTO_PREFIX) and item.get("status") in VISIBLE_STATUSES:
            photos[item["photoId"]] = item
        elif sk.startswith("PROFILE#") and item.get("status") == "READY":
            profiles[item["userId"]] = item
        elif sk.startswith(keys.MATCH_PREFIX):
            matches.append(item)

    uploads = {}
    for photo in photos.values():
        uploads[photo.get("uploaderId")] = uploads.get(photo.get("uploaderId"), 0) + 1

    # Same rule as search: the current reference photo, a READY photo of the same generation.
    appears = {}
    for match in matches:
        profile = profiles.get(match.get("userId"))
        photo = photos.get(match.get("photoId"))
        if not profile or not photo or photo.get("status") != "READY" \
                or match.get("referenceVersionId") != profile.get("versionId") \
                or int(match.get("photoGeneration", -1)) != int(photo.get("generation", 0)) \
                or tier(match) != MINE:  # unconfirmed candidates are not counted (issue #22)
            continue
        appears.setdefault(match["userId"], set()).add(match["photoId"])

    rows = []
    for member in members:
        member_id = member["userId"]
        profile = profiles.get(member_id)
        rows.append({
            "name": member.get("displayName"),
            "isMe": member_id == user_id,
            "role": member.get("role"),
            "uploadCount": uploads.get(member_id, 0),
            "faceRegistered": profile is not None,
            # Only for members who consented; None means "not counted", not zero.
            "appearanceCount": len(appears.get(member_id, ())) if profile else None,
            # Still comparing a newly registered face with older photos.
            "matching": bool(profile and profile.get("matchStatus") == "MATCHING"),
        })
    rows.sort(key=lambda row: (not row["isMe"], row["name"] or "￿"))
    return 200, {
        "memberCount": len(members),
        "sharedMemberCount": sum(1 for row in rows if row["uploadCount"]),
        "photoCount": len(photos),
        # Photos still waiting for analysis cannot be counted for anyone yet.
        "analyzingCount": sum(1 for p in photos.values() if p.get("status") in ("QUEUED", "PROCESSING")),
        "members": rows,
    }
