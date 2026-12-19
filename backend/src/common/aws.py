"""AWS clients shared by the Lambda handlers.

Clients are created lazily and cached per Lambda container. Tests call reset()
so every test gets clients bound to its own mocked AWS environment.
"""

import os
from functools import lru_cache

import boto3
from boto3.dynamodb.types import TypeSerializer
from botocore.config import Config

_serializer = TypeSerializer()


def table_name() -> str:
    return os.environ["TABLE_NAME"]


def bucket_name() -> str:
    return os.environ["BUCKET_NAME"]


@lru_cache(maxsize=None)
def dynamodb_resource():
    return boto3.resource("dynamodb")


@lru_cache(maxsize=None)
def table():
    return dynamodb_resource().Table(table_name())


@lru_cache(maxsize=None)
def dynamodb():
    return boto3.client("dynamodb")


@lru_cache(maxsize=None)
def s3():
    # "when_required" keeps the SDK from adding its own checksum parameters to
    # presigned PUT URLs; the app only has to send the headers we return.
    return boto3.client(
        "s3",
        config=Config(
            signature_version="s3v4",
            s3={"addressing_style": "virtual"},
            request_checksum_calculation="when_required",
            response_checksum_validation="when_required",
        ),
    )


@lru_cache(maxsize=None)
def rekognition():
    return boto3.client("rekognition")


@lru_cache(maxsize=None)
def sqs():
    return boto3.client("sqs")


@lru_cache(maxsize=None)
def cognito():
    return boto3.client("cognito-idp")


def queue_url() -> str:
    return os.environ["QUEUE_URL"]


def collection_prefix() -> str:
    return os.environ.get("COLLECTION_PREFIX", "glimpse-dev")


def to_ddb(item: dict) -> dict:
    """Serialize a plain dict to the low-level DynamoDB format used by transactions."""
    return {key: _serializer.serialize(value) for key, value in item.items()}


def reset() -> None:
    for factory in (dynamodb_resource, table, dynamodb, s3, rekognition, sqs, cognito):
        clear = getattr(factory, "cache_clear", None)  # tests may have swapped in a fake
        if clear:
            clear()
