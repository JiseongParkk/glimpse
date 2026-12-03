"""Request parsing, validation and the common error format (design section 08)."""

import base64
import binascii
import json
import logging
import os
import re
import uuid
from datetime import datetime, timedelta, timezone

from botocore.exceptions import ClientError

logger = logging.getLogger("glimpse")
logger.setLevel(os.environ.get("LOG_LEVEL", "INFO"))

ID_PATTERN = re.compile(r"^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$")
REQUEST_ID_PATTERN = re.compile(r"^[A-Za-z0-9_-]{8,64}$")
CURSOR_KEYS = {"PK", "SK", "GSI1PK", "GSI1SK"}
DEFAULT_LIMIT = 20
MAX_LIMIT = 100
THROTTLE_CODES = {
    "ThrottlingException",
    "ProvisionedThroughputExceededException",
    "RequestLimitExceeded",
    "SlowDown",
    "ServiceUnavailable",
    "InternalServerError",
}


class ApiError(Exception):
    def __init__(self, status: int, code: str, message: str, retryable: bool = False):
        super().__init__(message)
        self.status = status
        self.code = code
        self.message = message
        self.retryable = retryable


def not_found() -> ApiError:
    # Missing objects and objects outside the caller's albums get the same
    # answer, so identifiers cannot be probed (design section 08).
    return ApiError(404, "NOT_FOUND", "요청한 대상을 찾을 수 없습니다.")


def bad_request(code: str, message: str) -> ApiError:
    return ApiError(400, code, message)


def now() -> datetime:
    return datetime.now(timezone.utc)


def iso(moment: datetime) -> str:
    return moment.strftime("%Y-%m-%dT%H:%M:%SZ")


def iso_after(seconds: int) -> str:
    return iso(now() + timedelta(seconds=seconds))


class Request:
    def __init__(self, event: dict):
        self.event = event
        self._body = None

    @property
    def user_id(self) -> str:
        # The user always comes from the verified token, never from the body.
        context = self.event.get("requestContext") or {}
        claims = ((context.get("authorizer") or {}).get("jwt") or {}).get("claims") or {}
        sub = claims.get("sub")
        if not isinstance(sub, str) or not sub:
            raise ApiError(401, "UNAUTHORIZED", "로그인이 필요합니다.")
        return sub

    @property
    def access_token(self):
        """The caller's bearer token, already verified by the API Gateway JWT authorizer."""
        headers = {key.lower(): value for key, value in (self.event.get("headers") or {}).items()}
        value = headers.get("authorization") or ""
        return value[7:].strip() if value[:7].lower() == "bearer " else None

    def path_id(self, name: str) -> str:
        value = (self.event.get("pathParameters") or {}).get(name)
        if not isinstance(value, str) or not ID_PATTERN.match(value):
            raise not_found()
        return value

    def path_value(self, name: str, pattern: "re.Pattern") -> str:
        value = (self.event.get("pathParameters") or {}).get(name)
        if not isinstance(value, str) or not pattern.match(value):
            raise not_found()
        return value

    def query(self, name: str):
        return (self.event.get("queryStringParameters") or {}).get(name)

    def limit(self) -> int:
        raw = self.query("limit")
        if raw is None:
            return DEFAULT_LIMIT
        try:
            value = int(raw)
        except ValueError:
            raise bad_request("INVALID_LIMIT", f"limit은 1~{MAX_LIMIT} 사이 정수여야 합니다.")
        if not 1 <= value <= MAX_LIMIT:
            raise bad_request("INVALID_LIMIT", f"limit은 1~{MAX_LIMIT} 사이 정수여야 합니다.")
        return value

    def json(self) -> dict:
        if self._body is not None:
            return self._body
        raw = self.event.get("body")
        if raw is None or raw == "":
            self._body = {}
            return self._body
        try:
            if self.event.get("isBase64Encoded"):
                raw = base64.b64decode(raw).decode("utf-8")
            data = json.loads(raw)
        except (ValueError, binascii.Error, UnicodeDecodeError):
            raise bad_request("INVALID_JSON", "요청 본문이 올바른 JSON이 아닙니다.")
        if not isinstance(data, dict):
            raise bad_request("INVALID_JSON", "요청 본문은 JSON 객체여야 합니다.")
        self._body = data
        return data


def string_field(data: dict, name: str, max_length: int, strip: bool = False) -> str:
    value = data.get(name)
    if not isinstance(value, str):
        raise bad_request("INVALID_FIELD", f"{name} 값이 필요합니다.")
    if strip:
        value = value.strip()
    if not value or len(value) > max_length:
        raise bad_request("INVALID_FIELD", f"{name}은(는) 1~{max_length}자여야 합니다.")
    return value


def request_id_field(data: dict) -> str:
    value = data.get("requestId")
    if not isinstance(value, str) or not REQUEST_ID_PATTERN.match(value):
        raise bad_request("INVALID_REQUEST_ID", "requestId는 영문·숫자·-·_ 8~64자여야 합니다.")
    return value


def encode_cursor(last_key: dict) -> str:
    raw = json.dumps(last_key, separators=(",", ":"), sort_keys=True).encode("utf-8")
    return base64.urlsafe_b64encode(raw).decode("ascii").rstrip("=")


def decode_cursor(token: str, expected: dict) -> dict:
    """Decode a nextToken and make sure it stays inside the caller's own scope."""
    invalid = bad_request("INVALID_CURSOR", "nextToken이 올바르지 않습니다.")
    try:
        padded = token + "=" * (-len(token) % 4)
        data = json.loads(base64.urlsafe_b64decode(padded.encode("ascii")))
    except (ValueError, binascii.Error, UnicodeEncodeError):
        raise invalid
    if not isinstance(data, dict) or not data or not set(data) <= CURSOR_KEYS:
        raise invalid
    if any(not isinstance(value, str) for value in data.values()):
        raise invalid
    if any(data.get(key) != value for key, value in expected.items()):
        raise invalid
    return data


def _response(status: int, body) -> dict:
    return {
        "statusCode": status,
        "headers": {"content-type": "application/json; charset=utf-8"},
        "body": "" if body is None else json.dumps(body, ensure_ascii=False),
    }


def _error(status: int, code: str, message: str, request_id: str, retryable: bool) -> dict:
    return _response(
        status,
        {"code": code, "message": message, "requestId": request_id, "retryable": retryable},
    )


def _log(level: int, route: str, request_id: str, status: int, **extra) -> None:
    # Never log tokens, presigned URLs or request bodies (design section 19).
    logger.log(level, json.dumps({"route": route, "requestId": request_id, "status": status, **extra}))


def make_handler(routes: dict):
    def handler(event, context):
        request_id = (event.get("requestContext") or {}).get("requestId") or str(uuid.uuid4())
        route = event.get("routeKey", "")
        try:
            action = routes.get(route)
            if action is None:
                raise not_found()
            status, body = action(Request(event))
            _log(logging.INFO, route, request_id, status)
            return _response(status, body)
        except ApiError as error:
            _log(logging.INFO, route, request_id, error.status, code=error.code)
            return _error(error.status, error.code, error.message, request_id, error.retryable)
        except ClientError as error:
            aws_code = error.response.get("Error", {}).get("Code", "")
            retryable = aws_code in THROTTLE_CODES
            status = 503 if retryable else 500
            _log(logging.ERROR, route, request_id, status, awsError=aws_code)
            if retryable:
                return _error(503, "SERVICE_UNAVAILABLE", "잠시 후 다시 시도해 주세요.", request_id, True)
            return _error(500, "INTERNAL", "서버 오류가 발생했습니다.", request_id, False)
        except Exception:
            logger.exception(json.dumps({"route": route, "requestId": request_id, "status": 500}))
            return _error(500, "INTERNAL", "서버 오류가 발생했습니다.", request_id, False)

    return handler
