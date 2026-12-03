from albums.handler import handler
from conftest import USER_A, USER_B, call
from common.http import encode_cursor


def create(title="제주 여행", request_id="req-album-0001", user=USER_A):
    return call(handler, "POST /albums", user=user, body={"title": title, "requestId": request_id})


def test_create_album_records_owner_and_is_idempotent(aws):
    status, body = create(title="  제주 여행  ")
    assert status == 202
    assert body["status"] == "ACTIVE"

    again_status, again = create()
    assert again_status == 202
    assert again["albumId"] == body["albumId"]

    status, listing = call(handler, "GET /albums")
    assert status == 200
    assert listing["items"] == [
        {"albumId": body["albumId"], "title": "제주 여행", "status": "ACTIVE", "role": "OWNER"}
    ]
    assert listing["nextToken"] is None


def test_same_request_id_with_different_title_conflicts(aws):
    create()
    status, body = create(title="다른 이름")
    assert status == 409
    assert body["code"] == "IDEMPOTENCY_CONFLICT"


def test_user_id_in_body_is_ignored(aws):
    """AT-01: identity comes from the token only, never from the request body."""
    status, body = call(handler, "POST /albums", user=USER_A,
                        body={"title": "주입 시도", "requestId": "req-album-inject1",
                              "userId": USER_B, "ownerId": USER_B})
    assert status == 202
    assert call(handler, "GET /albums", user=USER_A)[1]["items"][0]["role"] == "OWNER"
    assert call(handler, "GET /albums", user=USER_B)[1]["items"] == []
    assert call(handler, "GET /albums/{albumId}", user=USER_B, path={"albumId": body["albumId"]})[0] == 404


def test_rejects_invalid_title_and_request_id(aws):
    assert create(title="   ")[0] == 400
    assert create(title="가" * 51)[0] == 400
    assert create(request_id="short")[0] == 400


def test_get_album_only_for_members(aws):
    _, body = create()
    path = {"albumId": body["albumId"]}
    status, album = call(handler, "GET /albums/{albumId}", path=path)
    assert status == 200
    assert album["role"] == "OWNER"

    status, error = call(handler, "GET /albums/{albumId}", user=USER_B, path=path)
    assert status == 404
    assert set(error) == {"code", "message", "requestId", "retryable"}

    status, listing = call(handler, "GET /albums", user=USER_B)
    assert listing["items"] == []


def test_unknown_or_malformed_album_id_is_not_found(aws):
    assert call(handler, "GET /albums/{albumId}", path={"albumId": "not-a-uuid"})[0] == 404
    missing = {"albumId": "00000000-0000-4000-8000-000000000000"}
    assert call(handler, "GET /albums/{albumId}", path=missing)[0] == 404


def test_missing_token_claims_is_unauthorized(aws):
    status, body = call(handler, "GET /albums", user=None)
    assert status == 401
    assert body["code"] == "UNAUTHORIZED"


def test_cursor_for_another_user_is_rejected(aws):
    token = encode_cursor({"GSI1PK": f"USER#{USER_B}", "GSI1SK": "ALBUM#x", "PK": "x", "SK": "y"})
    status, body = call(handler, "GET /albums", query={"nextToken": token})
    assert status == 400
    assert body["code"] == "INVALID_CURSOR"


def test_pagination_returns_every_album_once(aws):
    created = {create(title=f"앨범 {i}", request_id=f"req-album-{i:04d}")[1]["albumId"] for i in range(5)}
    seen, token = [], None
    while True:
        query = {"limit": "2", **({"nextToken": token} if token else {})}
        status, page = call(handler, "GET /albums", query=query)
        assert status == 200
        seen += [item["albumId"] for item in page["items"]]
        token = page["nextToken"]
        if not token:
            break
    assert sorted(seen) == sorted(created)


def test_rename_accepts_mixed_titles_and_preserves_create_retries(aws):
    status, album = create(title="  전주 Trip 2026  ")
    assert status == 202
    path = {"albumId": album["albumId"]}
    route = "PUT /albums/{albumId}/title"
    for title in ("Trip", "2027", "전주 Trip 2027", "전주 Trip 2027"):
        assert call(handler, route, path=path, body={"title": " " + title + " "}) == (
            200, {**path, "title": title})
        assert call(handler, "GET /albums/{albumId}", path=path)[1]["title"] == title
    assert create(title="전주 Trip 2026") == (202, album)
    assert create(title="전주 Trip 2027")[0] == 409
    for invalid in ("  ", "가" * 51, 123):
        assert call(handler, route, path=path, body={"title": invalid})[0] == 400
    assert call(handler, "GET /albums")[1]["items"][0]["title"] == "전주 Trip 2027"
