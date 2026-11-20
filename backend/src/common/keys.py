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


def invite_pk(token_hash: str) -> str:
    return f"INVITE#{token_hash}"


def job_pk(job_id: str) -> str:
    return f"JOB#{job_id}"


def user_gsi_pk(user_id: str) -> str:
    return f"USER#{user_id}"


def album_gsi_sk(album_id: str) -> str:
    return f"ALBUM#{album_id}"


def photo_object_key(album_id: str, photo_id: str) -> str:
    # Originals live under their own prefix; face reference photos will use a
    # separate prefix (design section 20) so IAM can scope each one.
    return f"originals/{album_id}/{photo_id}"
