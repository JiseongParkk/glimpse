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


# call() sends "Bearer token-<userId>"; FakeCognito answers with these emails.
EMAILS = {USER_A: "alice@example.com", USER_B: "bob@example.com"}


class FakeCognito:
    """GetUser with the caller's access token, as common/users.py uses it."""

    def __init__(self):
        from botocore.exceptions import ClientError
        self._error = ClientError
        self.calls = 0
        self.down = False  # True: every call fails like an outage

    def get_user(self, AccessToken):
        self.calls += 1
        user = AccessToken.removeprefix("token-")
        if self.down or user not in EMAILS:
            raise self._error({"Error": {"Code": "NotAuthorizedException", "Message": "x"}}, "GetUser")
        return {"Username": user, "UserAttributes": [{"Name": "sub", "Value": user},
                                                      {"Name": "email", "Value": EMAILS[user]}]}


@pytest.fixture
def cognito(aws):
    return aws_clients.cognito()


@pytest.fixture
def aws(monkeypatch):
    with mock_aws():
        aws_clients.reset()
        fake_cognito = FakeCognito()
        monkeypatch.setattr(aws_clients, "cognito", lambda: fake_cognito)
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
    """A JPEG-looking test image whose 'faces' the fake Rekognition can read back.

    "alice~85" is alice's face, but one CompareFaces scores at 85 (a side view)."""
    return b"\xff\xd8\xff\xe0" + b"PEOPLE:" + ",".join(people).encode() + b";" + os.urandom(16)


def _faces(image_bytes: bytes) -> list:
    """[(name, fixed score or None)] for each face in a face_jpeg image."""
    if b"PEOPLE:" not in image_bytes:
        return []
    raw = image_bytes.split(b"PEOPLE:", 1)[1].split(b";", 1)[0].decode()
    faces = []
    for label in raw.split(","):
        if label:
            name, _, score = label.partition("~")
            faces.append((name, float(score) if score else None))
    return faces


def _people(image_bytes: bytes) -> list:
    return [name for name, _ in _faces(image_bytes)]


class FakeRekognition:
    """In-memory stand-in for the Rekognition calls Glimpse uses.

    A face is a person label embedded in the image (see face_jpeg). CompareFaces
    finds the source's person among the target's labels. Only the Collection
    deletions remain, for albums analyzed before consent-only matching; there is
    deliberately no IndexFaces or CreateCollection, so any call to them fails.
    """

    def __init__(self):
        from botocore.exceptions import ClientError
        self._error = ClientError
        self.collections = {}  # collection -> {face_id: (person, external_id)}
        self.fail_next = []  # error codes to raise on the next analysis calls
        self.calls = []

    def _raise(self, code):
        raise self._error({"Error": {"Code": code, "Message": code}}, "Fake")

    def detect_faces(self, Image, **_):
        self.calls.append(("detect_faces",))
        if self.fail_next:
            self._raise(self.fail_next.pop(0))
        return {"FaceDetails": [{"Confidence": 99.5} for _ in _people(Image["Bytes"])]}

    def compare_faces(self, SourceImage, TargetImage, SimilarityThreshold, **_):
        """The source's person is found among the target's people; fewer people, higher score."""
        source, target = _people(SourceImage["Bytes"]), _people(TargetImage["Bytes"])
        self.calls.append(("compare_faces", source[0] if source else None, tuple(target)))
        if self.fail_next:
            self._raise(self.fail_next.pop(0))
        if not source:
            self._raise("InvalidParameterException")
        faces = _faces(TargetImage["Bytes"])
        default = 99.0 - 0.5 * (len(target) - 1)
        matches, unmatched = [], []
        for index, (person, score) in enumerate(faces):
            box = {"Left": 0.1 * index, "Top": 0.2, "Width": 0.1, "Height": 0.15}
            similarity = score if score is not None else default
            if person == source[0] and similarity >= SimilarityThreshold:
                matches.append({"Similarity": similarity, "Face": {"Confidence": 99.0, "BoundingBox": box}})
            else:
                unmatched.append({"Confidence": 99.0, "BoundingBox": box})
        return {"FaceMatches": matches, "UnmatchedFaces": unmatched}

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
    headers = {}
    if user is not None:
        context["authorizer"] = {"jwt": {"claims": {"sub": user}}}
        headers["authorization"] = f"Bearer token-{user}"
    event = {
        "routeKey": route,
        "headers": headers,
        "pathParameters": path,
        "queryStringParameters": query,
        "body": None if body is None else json.dumps(body),
        "isBase64Encoded": False,
        "requestContext": context,
    }
    response = handler(event, None)
    payload = json.loads(response["body"]) if response["body"] else None
    return response["statusCode"], payload
