"""Single-table key contract from design v0.1 section 07."""

META = "META"
PHOTO_PREFIX = "PHOTO#"
MEMBER_PREFIX = "MEMBER#"


def album_pk(album_id: str) -> str:
    return f"ALBUM#{album_id}"


def member_sk(user_id: str) -> str:
    return f"{MEMBER_PREFIX}{user_id}"


def photo_sk(photo_id: str) -> str:
    return f"{PHOTO_PREFIX}{photo_id}"


FACE_PREFIX = "FACE#"


def face_sk(face_id: str) -> str:
    # Before consent-only matching (docs/decisions.md) every photo face was indexed and
    # mapped here. New photos never create these; they remain only so old data is cleaned up.
    return f"{FACE_PREFIX}{face_id}"


MATCH_PREFIX = "MATCH#"


def match_user_prefix(user_id: str) -> str:
    return f"{MATCH_PREFIX}{user_id}#"


def match_sk(user_id: str, photo_id: str) -> str:
    # "This consenting member appears in this photo" - the only face result kept.
    return f"{match_user_prefix(user_id)}{photo_id}"


def profile_sk(user_id: str) -> str:
    return f"PROFILE#{user_id}"


def reference_prefix(album_id: str, user_id: str) -> str:
    # Face reference photos are kept apart from album originals (design section 06):
    # a separate prefix, never indexed into the Collection, used only by their owner.
    return f"references/{album_id}/{user_id}/"


def reference_object_key(album_id: str, user_id: str, reference_id: str) -> str:
    return f"{reference_prefix(album_id, user_id)}{reference_id}"


def invite_pk(token_hash: str) -> str:
    return f"INVITE#{token_hash}"


def job_pk(job_id: str) -> str:
    return f"JOB#{job_id}"


def user_gsi_pk(user_id: str) -> str:
    return f"USER#{user_id}"


def album_gsi_sk(album_id: str) -> str:
    return f"ALBUM#{album_id}"


def album_originals_prefix(album_id: str) -> str:
    return f"originals/{album_id}/"


def album_references_prefix(album_id: str) -> str:
    return f"references/{album_id}/"


def photo_object_key(album_id: str, photo_id: str) -> str:
    # Originals live under their own prefix; face reference photos use a
    # separate prefix (design section 20) so IAM can scope each one.
    return f"{album_originals_prefix(album_id)}{photo_id}"
