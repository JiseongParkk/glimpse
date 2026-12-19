import base64
import hashlib
import json
import os
import sys
import uuid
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


def face_jpeg(*people: str) -> bytes:
    """A JPEG-looking test image whose 'faces' the fake Rekognition can read back."""
    return b"\xff\xd8\xff\xe0" + b"PEOPLE:" + ",".join(people).encode() + b";" + os.urandom(16)


def _people(image_bytes: bytes) -> list:
    if b"PEOPLE:" not in image_bytes:
        return []
    raw = image_bytes.split(b"PEOPLE:", 1)[1].split(b";", 1)[0].decode()
    return [name for name in raw.split(",") if name]


class FakeRekognition:
    """In-memory stand-in for the Rekognition calls Glimpse uses.

    A face is a person label embedded in the image (see face_jpeg); searching
    for a person returns every indexed face with the same label.
    """

    def __init__(self):
        from botocore.exceptions import ClientError
        self._error = ClientError
        self.collections = {}  # collection -> {face_id: (person, external_id)}
        self.fail_next = []  # error codes to raise on the next index_faces calls
        self.calls = []

    def _raise(self, code):
        raise self._error({"Error": {"Code": code, "Message": code}}, "Fake")

    def create_collection(self, CollectionId):
        self.calls.append(("create_collection", CollectionId))
        if CollectionId in self.collections:
            self._raise("ResourceAlreadyExistsException")
        self.collections[CollectionId] = {}
        return {"StatusCode": 200}

    def index_faces(self, CollectionId, Image, ExternalImageId, MaxFaces, **_):
        self.calls.append(("index_faces", CollectionId, ExternalImageId))
        if self.fail_next:
            self._raise(self.fail_next.pop(0))
        if CollectionId not in self.collections:
            self._raise("ResourceNotFoundException")
        records = []
        for person in _people(Image["Bytes"])[:MaxFaces]:
            face_id = str(uuid.uuid4())
            self.collections[CollectionId][face_id] = (person, ExternalImageId)
            records.append({"Face": {"FaceId": face_id, "ExternalImageId": ExternalImageId}})
        return {"FaceRecords": records, "UnindexedFaces": []}

    def detect_faces(self, Image, **_):
        self.calls.append(("detect_faces",))
        return {"FaceDetails": [{"Confidence": 99.5} for _ in _people(Image["Bytes"])]}

    def search_faces_by_image(self, CollectionId, Image, MaxFaces, FaceMatchThreshold):
        self.calls.append(("search_faces_by_image", CollectionId))
        if CollectionId not in self.collections:
            self._raise("ResourceNotFoundException")
        people = _people(Image["Bytes"])
        if not people:
            self._raise("InvalidParameterException")
        wanted = people[0]
        matches = [
            {"Similarity": 99.0 - index * 0.5, "Face": {"FaceId": face_id}}
            for index, (face_id, (person, _)) in enumerate(self.collections[CollectionId].items())
            if person == wanted
        ]
        return {"FaceMatches": matches[:MaxFaces]}

    def delete_collection(self, CollectionId):
        self.calls.append(("delete_collection", CollectionId))
        if CollectionId not in self.collections:
            self._raise("ResourceNotFoundException")
        del self.collections[CollectionId]
        return {"StatusCode": 200}

    def delete_faces(self, CollectionId, FaceIds):
        self.calls.append(("delete_faces", CollectionId, tuple(FaceIds)))
        for face_id in FaceIds:
            self.collections.get(CollectionId, {}).pop(face_id, None)
        return {"DeletedFaces": FaceIds}


@pytest.fixture
def rekognition(aws, monkeypatch):
    fake = FakeRekognition()
    monkeypatch.setattr(aws_clients, "rekognition", lambda: fake)
    return fake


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
