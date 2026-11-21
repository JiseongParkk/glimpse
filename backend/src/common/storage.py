"""Photo object rules shared by the photo, face and worker functions."""

from .aws import bucket_name, s3

MAX_PHOTO_BYTES = 5 * 1024 * 1024  # proposed app policy, design section 09
VIEW_URL_SECONDS = 60
FILE_SIGNATURES = {
    "image/jpeg": b"\xff\xd8\xff",
    "image/png": b"\x89PNG\r\n\x1a\n",
}
FILE_EXTENSIONS = {"image/jpeg": ".jpg", "image/png": ".png"}
# UPLOADING is not confirmed yet; DELETING/DELETED are hidden (design section 18).
VISIBLE_STATUSES = {"QUEUED", "PROCESSING", "READY", "NO_FACE", "FAILED"}
ANALYSIS_PENDING_STATUSES = {"QUEUED", "PROCESSING"}


def presigned_get(photo: dict, download: bool = False) -> str:
    """Short-lived URL for the pinned original version of a photo."""
    params = {"Bucket": bucket_name(), "Key": photo["s3Key"], "VersionId": photo["versionId"]}
    if download:
        # The stored file name is user input, so the attachment name is built from the ID.
        name = f"{photo['photoId']}{FILE_EXTENSIONS[photo['mimeType']]}"
        params["ResponseContentDisposition"] = f'attachment; filename="{name}"'
    return s3().generate_presigned_url("get_object", Params=params, ExpiresIn=VIEW_URL_SECONDS)


def read_version(key: str, version_id: str, limit: int = MAX_PHOTO_BYTES) -> bytes:
    """Read one pinned object version, never more than limit + 1 bytes."""
    body = s3().get_object(Bucket=bucket_name(), Key=key, VersionId=version_id)["Body"]
    return body.read(limit + 1)
