# Glimpse backend

Python 3.13 Lambda 함수. AWS 리소스 정의와 배포 방법은 [infra/README.md](../infra/README.md)에 있다.

## 구조

| 경로 | 내용 |
| --- | --- |
| `src/common/` | 인증 정보 추출, 공통 오류 형식, 입력 검증, DynamoDB 키, 멤버 권한 검사 |
| `src/albums/handler.py` | 앨범 생성·목록·상세 |
| `src/photos/handler.py` | 업로드 URL 발급, 업로드 확정, 사진 목록, 다운로드 URL |
| `tests/` | moto로 S3·DynamoDB를 흉내 낸 단위 테스트 |

boto3는 Lambda 런타임에 포함되어 있어 함수 패키지에 의존성을 넣지 않는다.

## 테스트

```powershell
cd backend
python -m venv .venv
.\.venv\Scripts\Activate.ps1      # macOS/Linux: source .venv/bin/activate
pip install -r requirements-dev.txt
pytest tests -q
cfn-lint ..\infra\template.yaml
```

PR마다 GitHub Actions(`.github/workflows/backend.yml`)가 같은 테스트와 템플릿 검사를 실행한다.

## API (M1·M2)

기본 경로는 배포 출력의 `ApiUrl`(…/v1)이다. 모든 요청에 `Authorization: Bearer {accessToken}`이 필요하다. 사용자 ID는 토큰의 `sub`에서만 읽는다.

| 메서드 / 경로 | 요청 → 응답 |
| --- | --- |
| `POST /albums` | `{title, requestId}` → 202 `{albumId, status}` |
| `GET /albums` | `?limit&nextToken` → 200 `{items:[{albumId,title,status,role}], nextToken}` |
| `GET /albums/{a}` | → 200 `{albumId,title,status,role,memberCount}` |
| `POST /albums/{a}/invites` | 소유자만 → 201 `{inviteId,inviteUrl,expiresAt}`. 링크는 24시간 유효, 원문 토큰은 이 응답에만 있음 |
| `DELETE /albums/{a}/invites/{inviteId}` | 소유자만 → 204. 반복 호출해도 204 |
| `POST /invitations/accept` | `{token}` → 200 `{albumId,title,role}`. 이미 멤버면 같은 결과, 나갔던 멤버는 다시 참여 |
| `DELETE /albums/{a}/members/me` | → 204. 소유자는 409 `OWNER_CANNOT_LEAVE`. 올린 사진은 앨범에 남음 |
| `POST /albums/{a}/photos/uploads` | `{fileName,mimeType,byteSize,checksumSha256,requestId}` → 201 `{photoId,uploadUrl,method,requiredHeaders,expiresAt}` |
| `POST /albums/{a}/photos/{p}/complete` | `{requestId}` → 202 `{photoId,status:"QUEUED"}` |
| `GET /albums/{a}/photos` | `?limit&nextToken` → 200 `{items:[{photoId,status,createdAt,displayUrl}], nextToken}` |
| `GET /albums/{a}/photos/{p}/download` | → 200 `{downloadUrl,expiresAt}` |

오류는 `{code, message, requestId, retryable}` 형식이다. 앨범이 없거나 멤버가 아니면 둘 다 404를 반환해 ID 추측을 막는다.

### 앱의 업로드 순서

1. 파일의 SHA-256을 Base64로 계산한다. 형식은 `image/jpeg` 또는 `image/png`, 크기는 5MB 이하다.
2. `uploads`를 호출하고 받은 `uploadUrl`에 `requiredHeaders`를 그대로 붙여 원본을 `PUT`한다. URL은 5분간 유효하다.
3. PUT 응답이 성공하면 `complete`를 호출한다. 앱이 종료됐다가 다시 호출해도 같은 결과를 받는다.
4. `complete`가 400(`CHECKSUM_MISMATCH` 등)이면 같은 `requestId`로 `uploads`를 다시 호출해 새 URL로 올린다. 409 `UPLOAD_NOT_FOUND`는 PUT이 끝나지 않은 상태다.

`displayUrl`과 `downloadUrl`은 1분 뒤 만료되므로 화면에 다시 표시할 때 목록을 새로 받는다. URL은 로그에 남기지 않는다.

## 설계서 v0.1과 다른 점

| 항목 | 설계서 | M1 구현 | 이유 |
| --- | --- | --- | --- |
| 앨범 생성 상태 | PROVISIONING → Worker가 Collection 생성 후 ACTIVE | 바로 ACTIVE | Collection과 Worker는 M3·M4 범위. 그때 PROVISIONING 단계를 추가한다 |
| 중복 요청 기록 | `ALBUM#{a} / REQUEST#{u}#{key}` 항목 | `(사용자, requestId)`로 albumId·photoId를 결정적으로 생성 | 별도 기록 없이 같은 요청은 같은 ID가 되고, 내용이 다르면 409 |
| 업로드 검증 | HEAD로 길이·타입·체크섬 확인 | HEAD로 길이·타입·VersionId 확인 후 그 버전을 읽어 SHA-256과 파일 서명(JPEG/PNG) 직접 검사 | presigned URL의 체크섬 헤더 처리에 의존하지 않고, 5MB 이하라 Lambda에서 읽어도 부담이 작다 |
| Job 전달 | Outbox → Dispatcher → SQS | Job을 PENDING으로 기록만 함 | Dispatcher·SQS·Worker는 M4. 기록 형식은 설계서 06절을 따른다 |

## 아직 없는 것

얼굴 등록·분석·검색(M3), 사진·앨범 삭제와 정리 Job·Dispatcher(M4). 확정되지 않은 업로드 객체를 지우는 정리 작업도 M4에서 추가한다. 초대 목록 조회와 소유권 이전은 후속 기능이다.

초대 링크는 기본값 `glimpse://invite?token=…`이다(`InviteLinkBase` 파라미터). 메신저에 따라 이 형식의 링크를 누를 수 없을 수 있어서, 앱에 링크를 붙여 넣어 참여하는 방법도 함께 제공한다. 도메인이 생기면 https App Link로 바꾼다.
