"""Album membership check shared by every album-scoped API (design section 19)."""

from . import keys
from .aws import table
from .http import not_found


def require_member(album_id: str, user_id: str) -> tuple:
    """Return (album, membership) for an ACTIVE member of an ACTIVE album.

    Reads use the base table with strong consistency; a GSI result is never
    enough to grant access.
    """
    pk = keys.album_pk(album_id)
    member = table().get_item(
        Key={"PK": pk, "SK": keys.member_sk(user_id)}, ConsistentRead=True
    ).get("Item")
    if not member or member.get("status") != "ACTIVE":
        raise not_found()
    album = table().get_item(Key={"PK": pk, "SK": keys.META}, ConsistentRead=True).get("Item")
    if not album or album.get("status") != "ACTIVE":
        raise not_found()
    return album, member
