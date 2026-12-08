# Glimpse backend

Python 3.13 Lambda 함수. AWS 리소스 정의와 배포 방법은 [infra/README.md](../infra/README.md)에 있다.

## 구조

| 경로 | 내용 |
| --- | --- |
| `src/common/` | 인증 정보 추출, 공통 오류 형식, 입력 검증, DynamoDB 키, 멤버 권한 검사, 사진 저장 규칙, 동의한 멤버만 찾는 얼굴 비교(`matching.py`), 참조 사진 정리, Job(Outbox) 기록 |
| `src/albums/` | 앨범 생성·목록·상세·삭제, 초대·참여·나가기 |
| `src/photos/handler.py` | 업로드 URL 발급, 업로드 확정, 사진 목록, 다운로드 URL, 사진 삭제 |
| `src/faces/handler.py` | 얼굴 등록(동의·얼굴 1개 검사), 상태 조회, 철회, 내 사진 검색 |
| `src/dispatcher/handler.py` | Job을 SQS로 전달, 1분마다 누락 Job 재전달, 1시간마다 미확정 업로드 정리 예약 |
| `src/worker/handler.py` | SQS의 Job 실행: 사진 분석(동의한 멤버와 비교), 새로 등록한 멤버와 기존 사진 비교, 사진 삭제, 앨범 삭제, 철회 정리 |
| `tests/` | moto로 S3·DynamoDB를, 가짜 객체로 Rekognition을 흉내 낸 단위 테스트 |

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

## API (M1~M4)

기본 경로는 배포 출력의 `ApiUrl`(…/v1)이다. 모든 요청에 `Authorization: Bearer {accessToken}`이 필요하다. 사용자 ID는 토큰의 `sub`에서만 읽는다.

| 메서드 / 경로 | 요청 → 응답 |
| --- | --- |
| `POST /albums` | `{title, requestId}` → 202 `{albumId, status}` |
| `GET /albums` | `?limit&nextToken` → 200 `{items:[{albumId,title,status,role}], nextToken}` |
| `GET /albums/{a}` | → 200 `{albumId,title,status,role,memberCount}` |
| `GET /albums/{a}/activity` | → 200 `{memberCount,sharedMemberCount,photoCount,analyzingCount,members:[{name,isMe,role,uploadCount,faceRegistered,appearanceCount,matching}]}`. 현재 멤버별 올린 사진 수와, **얼굴을 등록한 멤버만** 나온 사진 수. 등록하지 않은 멤버의 `appearanceCount`는 0이 아니라 null(세지 않음) |
| `DELETE /albums/{a}` | 소유자만 → 202 `{albumId,status:"DELETING"}`. 모든 멤버의 접근이 즉시 끊기고 Worker가 전부 정리. 반복 호출해도 202, 멤버는 403 |
| `POST /albums/{a}/invites` | 소유자만 → 201 `{inviteId,inviteUrl,expiresAt}`. 링크는 24시간 유효, 원문 토큰은 이 응답에만 있음 |
| `DELETE /albums/{a}/invites/{inviteId}` | 소유자만 → 204. 반복 호출해도 204 |
| `POST /invitations/accept` | `{token}` → 200 `{albumId,title,role}`. 이미 멤버면 같은 결과, 나갔던 멤버는 다시 참여 |
| `DELETE /albums/{a}/members/me` | → 204. 소유자는 409 `OWNER_CANNOT_LEAVE`. 올린 사진은 앨범에 남음 |
| `POST /albums/{a}/photos/uploads` | `{fileName,mimeType,byteSize,checksumSha256,requestId}` → 201 `{photoId,uploadUrl,method,requiredHeaders,expiresAt}` |
| `POST /albums/{a}/photos/{p}/complete` | `{requestId}` → 202 `{photoId,status:"QUEUED"}` |
| `GET /albums/{a}/photos` | `?limit&nextToken` → 200 `{items:[{photoId,status,createdAt,displayUrl,uploadedByMe,uploaderName}], nextToken}`. `uploaderName`은 올린 사람의 로그인 이메일 `@` 앞부분(모르면 null) |
| `POST /albums/{a}/photos/{p}/analysis` | 올린 사람 또는 소유자, `FAILED` 사진만 → 202 `{photoId,status:"QUEUED"}`. 이미 대기·분석 중이면 같은 202, 그 외 상태는 409 `NOT_FAILED`, 사진당 3번까지(넘으면 409 `RETRY_LIMIT`), 다른 멤버는 403 |
| `GET /albums/{a}/photos/{p}/download` | → 200 `{downloadUrl,expiresAt,fileName,mimeType,checksumSha256}`. 앱은 받은 파일의 SHA-256을 `checksumSha256`(확정한 버전)과 비교한 뒤 저장한다 |
| `DELETE /albums/{a}/photos/{p}` | 올린 사람 또는 소유자 → 202 `{photoId,status:"DELETING"}`. 목록·다운로드·검색에서 즉시 사라짐. 그 외 멤버는 403 `FORBIDDEN` |
| `POST /albums/{a}/face-profile/uploads` | `{mimeType,byteSize}` → 201 `{referenceId,uploadUrl,method,requiredHeaders,expiresAt}`. 본인 전용 경로 |
| `PUT /albums/{a}/face-profile` | `{referenceId,consentVersion,accepted:true}` → 200 `{status:"READY",consentVersion,consentedAt}`. 얼굴 0개 `NO_FACE_FOUND`, 여러 개 `MULTIPLE_FACES`(400), 동의 버전이 다르면 409 `CONSENT_OUTDATED` |
| `GET /albums/{a}/face-profile` | → 200 `{status:NONE/READY/REVOKING/REVOKED, currentConsentVersion, ...}` |
| `DELETE /albums/{a}/face-profile` | → 202 `{status:"REVOKED"}`. 검색 즉시 차단, 참조 사진 모든 버전 삭제 |
| `POST /albums/{a}/searches` | `{}` → 200 `{items:[{photoId,similarity,confirmed,createdAt,displayUrl}], candidates:[{photoId,createdAt,displayUrl,faceBox:{left,top,width,height}}], candidateCount, truncated, pendingCount, indexRevision}`. `items`는 유사도 `FaceMatchThreshold`(95) 이상이거나 본인이 확인한 사진(직접 추가한 사진은 `similarity:null`, 맨 뒤). `candidates`는 `FaceCandidateThreshold`(80)~95 사이의 "혹시 이 사진에도 있나요?" 후보로, 점수 높은 순 최대 10장이며 점수는 내려주지 않는다(#22). 프로필이 없으면 409 `PROFILE_REQUIRED`. `truncated`는 이제 항상 false(호환용) |
| `PUT /albums/{a}/face-profile/matches/{photoId}` | `{decision:"CONFIRMED"\|"REJECTED"\|null}` → 200 `{photoId,decision,inMyPhotos}`. 후보 확인/거절, `null`은 되돌리기. 결과가 없는 사진에 `CONFIRMED`를 보내면 "여기 나도 있어요"(직접 추가), 그 상태에서 `null`이면 다시 빠진다. 확인·거절·직접 추가는 기준 얼굴 데이터에 반영하지 않는다. 결정은 얼굴을 다시 등록하거나 사진이 바뀌면 사라진다. 프로필 없음 409 `PROFILE_REQUIRED`, 거절할 후보 없음 404 |

오류는 `{code, message, requestId, retryable}` 형식이다. 앨범이 없거나 멤버가 아니면 둘 다 404를 반환해 ID 추측을 막는다.

### 앱의 업로드 순서

1. 파일의 SHA-256을 Base64로 계산한다. 형식은 `image/jpeg` 또는 `image/png`, 크기는 5MB 이하다.
2. `uploads`를 호출하고 받은 `uploadUrl`에 `requiredHeaders`를 그대로 붙여 원본을 `PUT`한다. URL은 5분간 유효하다.
3. PUT 응답이 성공하면 `complete`를 호출한다. 앱이 종료됐다가 다시 호출해도 같은 결과를 받는다.
4. `complete`가 400(`CHECKSUM_MISMATCH` 등)이면 같은 `requestId`로 `uploads`를 다시 호출해 새 URL로 올린다. 409 `UPLOAD_NOT_FOUND`는 PUT이 끝나지 않은 상태다.

`displayUrl`과 `downloadUrl`은 1분 뒤 만료되므로 화면에 다시 표시할 때 목록을 새로 받는다. URL은 로그에 남기지 않는다.

### 얼굴 분석과 검색: 동의한 멤버만 찾는다

얼굴을 등록(동의)한 멤버만 사진에서 찾는다. 등록하지 않은 사람의 얼굴은 사진마다 개수만 세고, 얼굴 색인·FaceId·특징값 어느 것도 남기지 않는다. 남는 결과는 "멤버 X가 사진 Y에 나온다"는 `MATCH#{userId}#{photoId}` 기록뿐이다([common/matching.py](src/common/matching.py), [decisions.md](../docs/decisions.md)).

- **사진 분석(`INDEX_PHOTO`):** `complete`가 남긴 Job을 Worker가 처리한다. 고정된 원본 버전을 읽어 `DetectFaces`로 얼굴 수를 센다. 얼굴이 있으면 이 앨범에서 `READY`인 프로필마다 참조 사진과 `CompareFaces`(임계값 `FaceMatchThreshold` 기본 95)를 실행하고, 맞으면 MATCH를 기록한 뒤 사진을 `READY`로 바꾼다. 얼굴이 없으면 `NO_FACE`. 일시 오류는 5번까지 재시도하고, 그래도 실패하면 Job은 `DEAD`, 사진은 `FAILED`가 된다.
- **등록(`PUT face-profile`):** 참조 사진은 `references/{album}/{user}/`에만 저장한다. `DetectFaces`로 신뢰도 90 이상인 얼굴이 정확히 1개일 때만 `READY`가 되고, 같은 트랜잭션으로 `MATCH_PROFILE` Job을 남긴다. 실패하면 새로 올린 사진만 지우고 기존 프로필은 그대로 둔다.
- **이미 있던 사진과 맞추기(`MATCH_PROFILE`):** Worker가 앨범의 사진(`QUEUED`·`PROCESSING`·`READY`)마다 새 참조 사진과 `CompareFaces`를 4개씩 병렬로 실행한다. 아직 분석 대기인 사진도 포함해, 등록 직전·직후에 올라온 사진이 빠지지 않는다. 같은 멤버가 다른 얼굴로 다시 등록하면 이전 참조 사진으로 만든 MATCH를 지운다. 끝나면 프로필의 `matchStatus`가 `DONE`이 된다.
- **기록 조건:** MATCH는 프로필이 아직 `READY`이고 같은 참조 버전이며, 사진이 삭제되지 않은 같은 세대일 때만 한 트랜잭션으로 기록된다. 철회·나가기·사진 삭제 뒤에 늦게 도착한 작업은 아무것도 남기지 못한다.
- **검색:** Rekognition을 다시 부르지 않고 내 MATCH 기록만 읽는다. 현재 참조 버전으로 만든 것 중 `READY`이고 세대가 맞는 사진만, 사진당 한 번, 유사도 높은 순으로 돌려준다. 등록 직후 `MATCH_PROFILE`이 끝나기 전에는 비교하지 않은 사진 수를 `pendingCount`에 더한다. 응답 직전에 멤버십과 프로필을 다시 확인한다. `similarity`는 정렬용 값이며 확률이나 신원 확인으로 표시하지 않는다.
- **철회·나가기:** 프로필을 `REVOKING`으로 바꿔 검색과 새 MATCH 기록을 먼저 막고, 그 멤버의 MATCH와 참조 사진의 모든 버전을 지운 뒤 `REVOKED`로 바꾼다. 실패하면 `REVOKING`을 유지하고 `REVOKE_PROFILE` Job으로 다시 시도한다.
- **비용:** 사진 1장 분석은 `DetectFaces` 1회 + 등록한 멤버 수만큼 `CompareFaces`, 멤버 1명 등록은 앨범 사진 수만큼 `CompareFaces`다. 친구 모임 규모(멤버 10명 안팎, 사진 수백 장)를 가정했다. 그보다 커지면 등록 얼굴만 담는 Collection과 `SearchFacesByImage`로 바꾼다.
- **이전 데이터:** 이 방식 전에 분석된 사진은 Collection·FaceMap(`FACE#`)이 남아 있을 수 있다. 사진·앨범 삭제가 함께 지우고, 그 사진은 검색에 나오지 않는다. 이전에 등록한 사람은 다시 등록해야 이미 있는 사진과 맞춰진다(동의 문구도 `glimpse-face-2026-11-v2`로 바뀌었다).

### 올린 사람 표시와 다시 분석

- **올린 사람:** Glimpse는 따로 프로필을 두지 않는다. 앨범을 만들거나 참여할 때 요청에 담긴 사용자 토큰으로 Cognito `GetUser`를 불러 로그인 이메일의 `@` 앞부분을 멤버십의 `displayName`에 저장한다([common/users.py](src/common/users.py)). 본문으로 이름을 정할 수 없어 다른 사람 이름을 쓸 수 없고, 이 호출에는 IAM 권한이 따로 필요 없다. 조회가 실패해도 생성·참여는 막지 않으며, 이름이 없는 멤버는 다음에 사진 목록을 열 때 한 번 채운다. 앨범을 나간 멤버의 이름도 남는다. 서로 초대한 멤버끼리만 보이는 값이다.
- **다시 분석:** 일시 오류가 5번 반복돼 `FAILED`가 된 사진을 올린 사람이나 소유자가 다시 분석 대기로 돌린다. 사진 상태 변경과 새 Job(`index-photo-{p}-{세대}-retry-{n}`)을 한 트랜잭션으로 남겨 Dispatcher 스트림이 바로 보낸다. 같은 Job ID를 다시 쓰지 않는 이유는 스트림이 새 항목(INSERT)에만 반응하기 때문이다. 읽을 수 없는 이미지는 몇 번을 해도 같으므로 사진당 3번으로 제한한다.

### 앨범 현황: 누가 안 올렸나, 누가 덜 나왔나

친구들과 여행을 다녀온 뒤 생기는 두 가지 불편을 겨냥했다. 누가 아직 사진을 안 올렸는지 모르고, 사진을 찍어 준 사람은 정작 사진에 거의 없다. `activity`는 현재 멤버마다 올린 사진 수와, 얼굴을 등록한 멤버만 나온 사진 수를 돌려준다([albums/activity.py](src/albums/activity.py)).

- 나온 사진 수는 검색과 같은 규칙으로 센다. 현재 참조 사진으로 만든 MATCH 중 `READY`이고 세대가 맞는 사진만, 사진당 한 번이다.
- 등록하지 않은 멤버는 애초에 찾지 않으므로 세지 않는다(null). 앱은 "등록한 멤버 2명 이상, 분석 대기 사진 없음, 가장 적게 나온 사람이 가장 많이 나온 사람의 절반 미만"일 때만 "OO 님은 3장만 나왔어요"를 보여 준다.
- 개수가 다른 멤버에게 보이므로 얼굴 등록 동의 문구(v2)에 "내가 몇 장에 나왔는지 개수는 앨범 멤버에게 보여요"를 넣었다.

### 작업 전달과 삭제 (M4)

```
API ──(상태 변경 + Job을 한 트랜잭션)──▶ DynamoDB ──스트림──▶ Dispatcher ──▶ SQS ──▶ Worker
                                             ▲                    │ 1분마다 누락 재전달      │ 5번 실패
                                             └────────────────────┘                       ▼
                                                                                       DLQ + 알람
```

- **Outbox:** 사진 확정·사진 삭제·앨범 삭제 API는 상태 변경과 Job 기록을 한 트랜잭션으로 남긴다. API와 큐 사이에서 작업이 사라지지 않는다.
- **Dispatcher:** 새 Job은 스트림으로 바로 SQS에 보내고 `DISPATCHED`로 표시한다. 1분마다 `PENDING`, 15분 넘게 `DISPATCHED`인 Job, 재시도 시각이 지난 `RETRY_WAIT`, 리스가 만료된 `RUNNING`을 다시 보낸다. 시도 5번을 다 쓴 Job은 `DEAD`로 정리한다.
- **Worker:** 메시지마다 리스를 잡고 실행한다. 일시 실패는 SQS에 실패로 알려 360초(가시성 시간) 뒤 다시 받는다. 5번째에도 실패하면 Job은 `DEAD`가 되고, 메시지는 DLQ로 옮겨져 알람이 울린다. 같은 메시지가 두 번 와도 리스와 완료 상태로 한 번만 처리된다.
- **사진 삭제(`DELETE_PHOTO`):** API가 사진을 `DELETING`으로 바꿔 즉시 숨긴다. Worker는 그 사진의 MATCH(와 이전 방식의 FaceMap·Collection 얼굴), 원본의 모든 S3 버전을 지운 뒤 `DELETED`로 바꾸고 `indexRevision`을 올린다. 분석 중에 삭제되면 분석 결과는 반영되지 않는다(AT-09).
- **앨범 삭제(`DELETE_ALBUM`):** API가 앨범을 `DELETING`으로 바꾸면 모든 멤버의 목록·조회·검색·업로드·초대 참여가 즉시 막힌다. Worker는 이전 방식의 Collection(있으면), `originals/{a}/`와 `references/{a}/`의 모든 버전·삭제 마커, 초대, 사진·MATCH·프로필·멤버십 기록을 지운 뒤 앨범을 `DELETED`로 바꾼다.
- **미확정 업로드:** 1시간마다 24시간 넘게 `UPLOADING`인 사진을 `DELETING`으로 바꾸고 `DELETE_PHOTO` Job을 만든다(설계서 19절 보관 기간 제안).
- `DELETED` 사진·앨범 기록은 같은 요청이 다시 와도 같은 답을 주도록 7일간 남았다가 TTL로 지워진다.
- DLQ 확인과 재처리 방법은 [docs/operations.md](../docs/operations.md)에 있다.

## 설계서 v0.1과 다른 점

| 항목 | 설계서 | M1 구현 | 이유 |
| --- | --- | --- | --- |
| 얼굴 분석 | 앨범 사진의 모든 얼굴을 Collection에 색인(FaceMap), 검색 때 `SearchFacesByImage` | 등록한 멤버의 참조 사진과 `CompareFaces`, 결과는 MATCH만 저장. Collection을 만들지 않음 | 등록(동의)하지 않은 사람의 얼굴 특징이 서버에 남지 않게 하기 위해서다(설계서 19절의 "비동의 인물" 선결 조건). 대신 비용이 멤버 수에 비례한다 |
| 앨범 생성 상태 | PROVISIONING → Worker가 Collection 생성 후 ACTIVE | 바로 ACTIVE | 위 방식에서는 Collection이 필요 없다 |
| Dispatcher 실행 | EventBridge 1분 주기 | 1분 주기 + Job 생성 시 DynamoDB 스트림으로 즉시 실행 | 사진을 올린 뒤 분석 시작까지 최대 1분을 기다리지 않는다. 스트림을 놓쳐도 1분 주기가 복구한다 |
| Outbox 조회 | (미정) | 테이블 `Scan` + 상태 필터 | 개발 환경 데이터가 작다. 사진이 많아지면 열린 Job만 담는 희소 GSI로 바꾼다 |
| 알람 | DLQ·Lambda 오류·작업 지연 | 같은 3개. 메일은 `AlarmEmail` 파라미터를 넣을 때만 | Learner Lab에서는 CloudWatch 화면에서 확인한다 |
| 얼굴 등록 응답 | READY 또는 VALIDATING | 동기 검사 후 READY 또는 400 | `DetectFaces`가 짧아 별도 비동기 단계가 필요 없다 |
| 철회 응답 | 202 REVOKING 후 비동기 정리 | 동기 정리 후 202 REVOKED(실패 시 REVOKING 유지) | 참조 사진은 사용자당 1개라 즉시 정리할 수 있다 |
| 중복 요청 기록 | `ALBUM#{a} / REQUEST#{u}#{key}` 항목 | `(사용자, requestId)`로 albumId·photoId를 결정적으로 생성 | 별도 기록 없이 같은 요청은 같은 ID가 되고, 내용이 다르면 409 |
| 업로드 검증 | HEAD로 길이·타입·체크섬 확인 | HEAD로 길이·타입·VersionId 확인 후 그 버전을 읽어 SHA-256과 파일 서명(JPEG/PNG) 직접 검사 | presigned URL의 체크섬 헤더 처리에 의존하지 않고, 5MB 이하라 Lambda에서 읽어도 부담이 작다 |

## 아직 없는 것

인식 품질 실험과 임계값 확정(동의한 팀원 사진 필요, 설계서 21절). 회원 탈퇴(계정 삭제), 초대 목록 조회, 소유권 이전은 후속 기능이다.

초대 링크는 기본값 `glimpse://invite?token=…`이다(`InviteLinkBase` 파라미터). 메신저에 따라 이 형식의 링크를 누를 수 없을 수 있어서, 앱에 링크를 붙여 넣어 참여하는 방법도 함께 제공한다. 도메인이 생기면 https App Link로 바꾼다.
