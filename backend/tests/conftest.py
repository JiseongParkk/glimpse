import base64
import hashlib
import json
import os
import sys
from pathlib import Path

import boto3
import pytest
from moto import mock_aws

sys.path.insert(0, str(Path(__file__).resolve().parents[1] / "src"))

REGION = "ap-northeast-2"
os.environ.update({
    "AWS_DEFAULT_REGION": REGION,
    "AWS_REGION": REGION,
    "AWS_ACCESS_KEY_ID": "testing",
    "AWS_SECRET_ACCESS_KEY": "testing",
    "AWS_SESSION_TOKEN": "testing",
    "TABLE_NAME": "glimpse-test",
    "BUCKET_NAME": "glimpse-test-photos",
})

from common import aws as aws_clients  # noqa: E402

USER_A = "11111111-aaaa-4aaa-8aaa-111111111111"
USER_B = "22222222-bbbb-4bbb-8bbb-222222222222"
JPEG = b"\xff\xd8\xff\xe0" + b"glimpse-test-jpeg" * 20
PNG = b"\x89PNG\r\n\x1a\n" + b"glimpse-test-png" * 20


def sha256_b64(content: bytes) -> str:
    return base64.b64encode(hashlib.sha256(content).digest()).decode("ascii")


@pytest.fixture
def aws():
    with mock_aws():
        aws_clients.reset()
        boto3.client("dynamodb").create_table(
            TableName=os.environ["TABLE_NAME"],
            BillingMode="PAY_PER_REQUEST",
            AttributeDefinitions=[
                {"AttributeName": name, "AttributeType": "S"}
                for name in ("PK", "SK", "GSI1PK", "GSI1SK")
            ],
            KeySchema=[
                {"AttributeName": "PK", "KeyType": "HASH"},
                {"AttributeName": "SK", "KeyType": "RANGE"},
            ],
            GlobalSecondaryIndexes=[{
                "IndexName": "GSI1",
                "KeySchema": [
                    {"AttributeName": "GSI1PK", "KeyType": "HASH"},
                    {"AttributeName": "GSI1SK", "KeyType": "RANGE"},
                ],
                "Projection": {"ProjectionType": "ALL"},
            }],
        )
        s3 = boto3.client("s3")
        s3.create_bucket(
            Bucket=os.environ["BUCKET_NAME"],
            CreateBucketConfiguration={"LocationConstraint": REGION},
        )
        s3.put_bucket_versioning(
            Bucket=os.environ["BUCKET_NAME"], VersioningConfiguration={"Status": "Enabled"}
        )
        yield s3
        aws_clients.reset()


def call(handler, route, user=USER_A, path=None, query=None, body=None):
    """Invoke a handler with an API Gateway HTTP API (payload v2) event."""
    context = {"requestId": "test-request"}
    if user is not None:
        context["authorizer"] = {"jwt": {"claims": {"sub": user}}}
    event = {
        "routeKey": route,
        "pathParameters": path,
        "queryStringParameters": query,
        "body": None if body is None else json.dumps(body),
        "isBase64Encoded": False,
        "requestContext": context,
    }
    response = handler(event, None)
    payload = json.loads(response["body"]) if response["body"] else None
    return response["statusCode"], payload
