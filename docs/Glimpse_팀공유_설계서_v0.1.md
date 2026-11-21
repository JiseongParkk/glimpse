# Glimpse 팀 공유 설계서 v0.1

2026.11.13 / 팀 검토 초안

## Glimpse

AWS 기반 얼굴 인식 공동 사진 앨범 서비스



요구사항 분석 · 구현 전 설계서

팀 공유 초안 v0.1 / 2026년 11월 13일

앨범을 함께 만들고 사진을 모은 뒤,
동의한 사용자가 자신이 나온 사진을 찾는다.

| 설계 범위 | 수록 내용 |
| --- | --- |
| 기능 | 유스케이스 12개와 상세 명세 |
| 구조 | AWS 구성도, 도메인 클래스, DynamoDB 키 설계 |
| 동작 | 순차 다이어그램 6개, 상태와 실패 처리 |
| 구현 연결 | API 계약, 화면 초안, 수용 시험과 개발 순서 |

기획 근거는 제공된 Glimpse 발표자료다. 병원 영상검사 시스템 설계서의 구성 방식을 참고했다. API, 키 이름, 한도, 상태와 역할은 이번 문서의 제안이며 팀 합의 후 확정한다.

현재 확인된 진행: GitHub 저장소와 기본 폴더를 준비한 대화 기록이 있다. 최신 저장소 코드나 AWS 배포 상태는 이번 작업에서 검증하지 않았다.

## 목차와 문서 사용법



먼저 3~6쪽으로 범위를 합의하고, 앱·서버 담당은 8~11쪽의 데이터/API 계약을 함께 확인한다. 구현 완료는 23쪽 시험으로 판단하며, 26쪽 미결정 항목은 착수 전에 담당자를 정한다.

## 01. 설계 목적과 첫 구현 범위



최소 완성본은 두 계정이 같은 앨범에 참여하고, 사진 업로드·조회 후 등록 얼굴로 해당 앨범의 사진을 찾고 원본을 내려받는 흐름이다.

| 구분 | 설계 기준 |
| --- | --- |
| 기획에서 정한 구성 | Kotlin·Jetpack Compose, Cognito, API Gateway·Lambda, S3, Rekognition, DynamoDB, SQS |
| 이번 설계 제안 | 앨범별 Collection, 소유자/멤버 역할, 업로드 확정 API, 작업 Outbox, 상태·실패 규칙 |
| 첫 구현 대상 | JPEG/PNG 사진, 한 앨범 검색, 사용자 얼굴 1개, 단일 사진 다운로드 |
| 후속 확장 | Room 캐시, 썸네일 전용 생성, ZIP 다운로드, 고급 알림, 복수 얼굴 프로필 |
| 범위 밖 | 얼굴로 로그인, 실명 확인, 공개 얼굴 검색, 동영상 인식, 자체 AI 모델 학습 |

설계가 지켜야 할 기준

앱 사용자는 AWS 관리 계정과 다르다. 로그인은 신원을 확인하고, 앨범 멤버 검사는 접근 범위를 확인한다. 모든 서버 API는 두 단계를 분리해서 검사한다.

사진 원본은 S3, 사진 정보는 DynamoDB, 검색용 얼굴 특징은 Rekognition에 저장한다. 얼굴 유사도는 일치 후보를 정렬하는 값이며 신원 확인이나 확률로 표시하지 않는다.

앱 기능부터 한 줄로 연결한 뒤 비동기 처리와 권한·삭제를 완성한다. 얼굴 검색은 초기에 소규모 실험을 병행해 AWS 권한과 데이터 품질 문제를 확인한다.

## 02. 참여자와 기능 요구사항



| 참여자 | 할 수 있는 일 |
| --- | --- |
| 앨범 소유자 | 앨범 생성, 초대 링크 발급·폐기, 모든 앨범 사진 삭제, 앨범 삭제 |
| 앨범 멤버 | 앨범 조회·업로드, 자신의 얼굴 등록·검색, 자신의 업로드 삭제, 탈퇴 |
| 비회원·비멤버 | 로그인·가입만 가능. 초대 링크만으로 사진 조회 불가 |
| 백그라운드 작업자 | 인덱싱, 재시도, 데이터 정리. 사용자용 API를 대신 우회하지 않음 |

| 요구사항 / UC | 기능과 완료 결과 |
| --- | --- |
| FR-01 / UC-01 | 로그인·로그아웃 / 유효한 토큰으로 요청 |
| FR-02 / UC-02 | 앨범 생성 / 소유자와 앨범이 함께 기록 |
| FR-03 / UC-03 | 초대·참여 / 만료 전 토큰으로 멤버 등록 |
| FR-04 / UC-04 | 사진 업로드 / 원본 버전과 정보 확정 |
| FR-05 / UC-05 | 앨범 사진 조회 / 분석 중인 사진도 상태와 함께 표시 |
| FR-06 / UC-06 | 분석 / 얼굴과 사진의 연결을 저장 |
| FR-07 / UC-07 | 동의·얼굴 등록 / 단일 얼굴 검증 후 검색용 참조 저장 |
| FR-08 / UC-08 | 내 사진 검색 / 앨범 내 일치 후보만 표시 |
| FR-09 / UC-09 | 다운로드 / 권한 검사 후 임시 URL 발급 |
| FR-10 / UC-10 | 사진 삭제 / 즉시 숨김 후 원본·색인 정리 |
| FR-11 / UC-11 | 얼굴 동의 철회 / 검색 차단 후 참조 사진 삭제 |
| FR-12 / UC-12 | 탈퇴·앨범 삭제 / 접근 차단과 정리 상태 확인 |

## 03. 전체 유스케이스 모델

실선은 수행 관계다. 번호는 요구사항·시험·상세 명세에서 동일하게 사용한다.



UC-06은 업로드 뒤 시스템이 수행하는 보조 동작이다. UC-10은 업로더 또는 소유자에게만 허용한다. UC-12 중 앨범 삭제는 소유자만 가능하다. 소유자의 탈퇴는 앨범 삭제 또는 소유권 이전 전까지 막는 안을 제안한다.

멤버: UC-01,03,04,05,07,08,09,10(자신),11,12(탈퇴). 소유자: UC-02,03(초대 관리),10(전체),12(앨범 삭제). 시스템: UC-06.

## 04. AWS 시스템 구성도

물리 리소스의 최종 개수는 배포 시 확정한다. 아래는 책임을 구분한 구성 제안이다.



완료 API가 Photo와 Outbox를 한 트랜잭션으로 기록한다. Dispatcher는 Outbox를 SQS에 전달하고, 주기적 재전달로 전송 누락을 복구한다. 검색 API는 Rekognition 결과를 FaceMap·Photo와 대조한다. [S1~S5]

CloudWatch는 로그·오류·DLQ 알람을 담당한다. 앱에는 AWS 장기 액세스 키를 배포하지 않는다. 개발용 단일 AWS 리전으로 시작하며 사용 서비스와 계정 권한을 먼저 검증한다.

## 05. 도메인 클래스와 관계

구현 언어와 무관한 논리 모델이다. 각 상자는 데이터 책임이며 곧바로 DB 테이블 개수를 뜻하지 않는다.



추가 객체: Invite(만료·폐기 가능한 토큰), Outbox(전달 보장), SearchResult(응답 시 계산하는 후보 목록). Album은 Membership·Photo를 포함하지만 User 자체를 소유하지 않는다. FaceProfile은 앨범 단위로 분리한다.

indexRevision은 얼굴 색인이 바뀔 때 증가한다. 검색 결과를 캐시하면 이 값과 얼굴 프로필 버전까지 키에 넣고, 삭제·탈퇴 시 표시 직전에 다시 권한을 확인한다.

## 06. 데이터 저장 책임과 필드



| 객체 | 필수 필드 / 제약 |
| --- | --- |
| Album | albumId, ownerId, title, status, collectionId, createdAt, indexRevision. 생성 시 PROVISIONING, Collection 준비 뒤 ACTIVE. |
| Membership | albumId, userId, role(OWNER/MEMBER), status(ACTIVE/LEFT), joinedAt. ACTIVE만 접근 허용. |
| Photo | albumId, photoId, uploaderId, s3Key, versionId, mimeType, byteSize, expectedChecksumSha256, etag, status, generation, createdAt. |
| FaceProfile | albumId, userId, referenceKey, versionId, consentVersion, consentedAt, status. 원본 얼굴 참조는 소유자 본인만 사용. |
| FaceMap | albumId, faceId, photoId, photoGeneration. Photo가 검색 가능할 때만 사용. |
| Invite | tokenHash, albumId, expiresAt, revokedAt, createdBy. 원문 토큰은 발급 응답에서만 제공. |
| Job / Outbox | jobId, type, albumId, photoId 또는 userId, generation, status, leaseUntil, attemptCount, nextAttemptAt. |

데이터 분리 규칙

FaceProfile은 사용자가 검색 기준으로 등록한 사진이다. FaceMap은 앨범 사진에서 검출한 얼굴의 연결 정보다. 둘을 섞어 저장하거나 다른 앨범의 검색에 재사용하지 않는다.

검색 결과에는 photoId, similarity, 표시 URL을 반환한다. S3 내부 키, 참조 사진 주소, 다른 사용자의 프로필 정보는 일반 앨범 API에서 노출하지 않는다.

## 07. DynamoDB 키와 접근 패턴



수업 프로젝트의 배포 단순화를 위해 단일 테이블을 제안한다. PK/SK는 아래 계약을 공유하며, 팀이 다중 테이블을 선택하면 API 동작을 유지한 채 변경한다.

| PK / SK | 저장 항목 |
| --- | --- |
| ALBUM#{a} / META | Album |
| ALBUM#{a} / MEMBER#{u} | Membership |
| ALBUM#{a} / PHOTO#{p} | Photo |
| ALBUM#{a} / FACE#{faceId} | FaceMap |
| ALBUM#{a} / PROFILE#{u} | FaceProfile |
| INVITE#{hash} / META | Invite |
| JOB#{jobId} / META | Job / 전송 상태 |
| ALBUM#{a} / REQUEST#{u}#{key} | 생성·완료 API의 중복 요청 결과 |

| 접근 패턴 | 조회와 일관성 |
| --- | --- |
| 내 앨범 목록 | Membership GSI: USER#{u} / ALBUM#{a}. 최종 권한은 원본 항목에서 재검사. |
| 앨범 사진 목록 | PK=ALBUM#{a}, begins_with(SK, PHOTO#). 첫 버전은 ID 순서; createdAt 시간순은 별도 GSI 결정 후 제공. |
| 작업 재전달 | GSI: JOB_PENDING#{shard} / nextAttemptAt#jobId. 소규모는 shard 0 하나. |
| 권한·삭제 상태 | 기본 테이블 강한 일관 읽기 + 조건부 갱신. GSI 결과만으로 허용하지 않음. |

TTL은 만료 레코드 정리에만 쓴다. 초대 유효 기간·리스 만료·접근 만료는 API가 현재 시각과 비교한다. 여러 항목의 원자성이 필요한 가입·업로드 확정은 TransactWrite를 사용한다.

## 08. API 계약 - 인증과 앨범



기본 경로 /v1, JSON, Authorization: Bearer {accessToken}. Cognito는 앱 클라이언트 비밀 키 없이 구성한다. API Gateway는 issuer·audience/client_id·scope를 검증하고 Lambda는 sub로 권한을 검사한다. [S1]

| 메서드 / 경로 | 요청과 응답 / 검사 |
| --- | --- |
| POST /albums | {title, requestId} → 202 {albumId, status: PROVISIONING}. 사용자 인증; 소유자 Membership과 생성 작업을 함께 기록. |
| GET /albums | → 200 {items, nextToken}. 본인의 멤버십만 조회. |
| GET /albums/{a} | → 200 {albumId,title,status,role}. ACTIVE 멤버 검사. |
| POST /albums/{a}/invites | → 201 {inviteUrl,expiresAt}. 소유자만. 기본 만료 24시간은 제안값. |
| DELETE /albums/{a}/invites/{id} | → 204. 발급자/소유자 검사; 해당 초대 폐기. |
| POST /invitations/accept | {token} → 200 {albumId,role: MEMBER}. 토큰 해시·만료·앨범 상태를 트랜잭션 조건으로 검사. |
| DELETE /albums/{a}/members/me | → 204. 멤버 접근 즉시 차단; 프로필 정리 예약. 소유자는 409 OWNER_CANNOT_LEAVE. |
| DELETE /albums/{a} | → 202 {status: DELETING}. 소유자만; 이후 접근 차단하고 비동기 정리. |

공통 응답

오류 형식: {code, message, requestId, retryable}. 400 입력 오류, 401 토큰 오류, 403 권한 없음, 404 없음, 409 상태 충돌, 413 용량 초과, 429 요청 제한, 503 외부 서비스 일시 실패. 클라이언트에 내부 예외나 AWS 키를 반환하지 않는다.

목록 limit 기본 20, 최대 100, nextToken은 서버가 검증하는 불투명 커서다. 앨범 밖 대상에는 일관된 오류 규칙을 적용해 식별자 추측을 제한한다.

## 09. API 계약 - 사진·얼굴·검색



| 메서드 / 경로 | 계약 |
| --- | --- |
| POST /albums/{a}/photos/uploads | {fileName,mimeType,byteSize,checksumSha256,requestId} → 201 {photoId,uploadUrl,requiredHeaders,expiresAt}. JPEG/PNG, 5MB 이하 제안. 서버가 키를 생성. |
| POST /albums/{a}/photos/{p}/complete | {requestId} → 202 {photoId,status: QUEUED}. HEAD로 선언 형식·용량·체크섬을 확인하고 VersionId를 고정; Photo와 Job을 원자 기록. 재호출은 같은 결과. |
| GET /albums/{a}/photos | → {items:[{photoId,status,createdAt,displayUrl}],nextToken}. 숨김·삭제 사진 제외. |
| POST /albums/{a}/face-profile/uploads | {mimeType,byteSize} → {uploadUrl,referenceId,requiredHeaders}. 본인 영역의 임시 참조 업로드. |
| PUT /albums/{a}/face-profile | {referenceId,consentVersion,accepted:true} → {status: READY 또는 VALIDATING}. 서버가 얼굴 1개 검증. |
| POST /albums/{a}/searches | {} → 200 {items:[{photoId,similarity,displayUrl}],indexRevision,truncated}. 본인 READY 프로필과 앨범 ACTIVE 검사. MaxFaces=4096 제안, 상한 도달 시 잘림 가능성을 표시. |
| GET /albums/{a}/photos/{p}/download | → {downloadUrl,expiresAt}. 멤버·Photo 상태 재검사; 지정 버전 원본. |
| DELETE /albums/{a}/photos/{p} | → 202 {status: DELETING}. 업로더 또는 소유자. |
| DELETE /albums/{a}/face-profile | → 202 {status: REVOKING}. 검색 즉시 차단하고 참조 정리. |

URL 기본 수명: 업로드 5분, 표시·다운로드 1분(제안). URL은 비밀번호처럼 취급하고 로그에 남기지 않는다. 서버가 발급한 requiredHeaders를 앱이 그대로 보내며, 업로드 HTTP 응답 성공 후 complete를 호출한다. [S2]

## 10. 순차 SD-01 - 로그인과 앨범 참여

위에서 아래로 시간 흐름을 읽는다. 점선은 참여자의 생명선이며 화살표는 요청·응답이다.



예외: 만료·폐기된 초대는 가입 불가. 이미 멤버면 같은 성공 결과. 앨범이 DELETING이면 초대가 남아도 가입을 거절한다. 링크 자체는 조회 권한을 주지 않는다.

참여자: 사용자 / 앱 / Cognito / 앨범 API / DynamoDB

1. 사용자 / 앱 → Cognito: 이메일 로그인 / access token 발급
2. 사용자 / 앱 → 앨범 API: POST /albums (JWT)
3. 앨범 API → DynamoDB: 앨범 + 소유자 + 생성 Job 기록
4. 앨범 API → 사용자 / 앱: 202 PROVISIONING (준비 완료 뒤 ACTIVE)
5. 사용자 / 앱 → 앨범 API: 소유자가 초대 URL 발급
6. 앨범 API → DynamoDB: tokenHash와 만료·폐기 상태 기록
7. 앨범 API → 사용자 / 앱: 초대 URL 반환 / 사용자가 직접 공유
8. 사용자 / 앱 → 앨범 API: 다른 사용자가 로그인 후 token 제출
9. 앨범 API → DynamoDB: 조건 검사와 Membership 등록
10. 앨범 API → 사용자 / 앱: 멤버 등록 결과 / 앨범 열기
## 11. 순차 SD-02 - 원본 업로드 확정

위에서 아래로 시간 흐름을 읽는다. 점선은 참여자의 생명선이며 화살표는 요청·응답이다.



확정한 VersionId만 분석·다운로드한다. URL 재사용으로 새 버전이 올라와도 기존 Photo의 원본은 바뀌지 않는다. 미확정 객체와 잉여 버전은 정리 작업이 별도로 제거한다. [S2]

참여자: 앱 / 사진 API / S3 / DynamoDB

1. 앱 → 사진 API: 업로드 URL 요청 / 파일 정보·체크섬
2. 사진 API → DynamoDB: Photo=UPLOADING / 서버 생성 키
3. 사진 API → 앱: photoId + 서명 URL + 필수 헤더
4. 앱 → S3: 서명 URL로 원본 직접 PUT
5. S3 → 앱: 업로드 성공
6. 앱 → 사진 API: complete 요청
7. 사진 API → S3: HEAD: 길이·타입·체크섬·VersionId 검증
8. 사진 API → DynamoDB: 조건부 Photo=QUEUED + Job 원자 저장
9. 사진 API → 앱: 202 QUEUED / 이후 사진 상태 조회
## 12. 순차 SD-03 - 비동기 얼굴 분석

위에서 아래로 시간 흐름을 읽는다. 점선은 참여자의 생명선이며 화살표는 요청·응답이다.



SQS는 최소 한 번 전달되므로 Job 리스와 완료 상태로 중복을 제어한다. 외부 인덱싱 후 DB 기록이 끊기면 ExternalImageId=photoId_generation으로 잔여 얼굴을 조회·정리한 뒤 재시도한다. [S3,S4]

참여자: Dispatcher / SQS / Worker / DB / S3 / Rekognition

1. Dispatcher → DB / S3: PENDING Job 읽기 / 리스 획득
2. Dispatcher → SQS: jobId·albumId·photoId·generation 전달
3. Dispatcher → DB / S3: 전송 상태 기록 / 실패는 다음 주기 재전달
4. SQS → Worker: 메시지 수신 (중복 가능)
5. Worker → DB / S3: Job 리스·세대 확인 / 원본 버전 읽기
6. Worker → Rekognition: 앨범 Collection에 IndexFaces
7. Rekognition → Worker: FaceId 목록 / 미인덱싱 이유
8. Worker → DB / S3: FaceMap 저장 후 Photo 상태 조건부 확정
9. Worker → SQS: 성공 ACK / 실패 항목만 재시도
## 13. 순차 SD-04 - 동의와 얼굴 등록

위에서 아래로 시간 흐름을 읽는다. 점선은 참여자의 생명선이며 화살표는 요청·응답이다.



ML Kit은 앱의 선택·자르기 보조이며 서버 검증을 대신하지 않는다. 프로필 교체는 새 참조 검증 성공 후 포인터를 바꾸고 이전 버전은 정리한다. 얼굴 참조 사진은 Collection에 인덱싱하지 않는다.

참여자: 앱 / 얼굴 API / S3 / Rekognition / DB

1. 앱 → 얼굴 API: 본인 참조 업로드 URL 요청
2. 얼굴 API → 앱: 참조 전용 URL / referenceId
3. 앱 → S3: 단일 얼굴 JPEG/PNG PUT
4. 앱 → 얼굴 API: 동의 버전·accepted=true·referenceId 제출
5. 얼굴 API → S3: 고정 버전 읽기 / 파일 검증
6. 얼굴 API → Rekognition / DB: DetectFaces: 서버에서도 얼굴 수 검사
7. Rekognition / DB → 얼굴 API: 0개·복수이면 거절 / 1개면 승인
8. 얼굴 API → Rekognition / DB: 본인 Profile=READY + 동의 시각 기록
9. 얼굴 API → 앱: 등록 결과 / 검색 버튼 활성화
## 14. 순차 SD-05 - 내 사진 검색

위에서 아래로 시간 흐름을 읽는다. 점선은 참여자의 생명선이며 화살표는 요청·응답이다.



검색은 앨범 Collection 내부로 제한한다. 얼굴 1개짜리 참조를 사용한다. MaxFaces 상한 때문에 결과가 잘릴 수 있으므로 truncated 표시를 제공하고, 전수 검색을 보장하지 않는다. [S5]

참여자: 앱 / 검색 API / DynamoDB / S3 / Rekognition

1. 앱 → 검색 API: POST /albums/{a}/searches
2. 검색 API → DynamoDB / S3: 멤버·앨범·본인 동의·프로필 확인
3. 검색 API → DynamoDB / S3: 본인 참조 사진의 지정 버전 읽기
4. 검색 API → Rekognition: 앨범 Collection에 SearchFacesByImage
5. Rekognition → 검색 API: FaceId·Similarity 후보 목록
6. 검색 API → DynamoDB / S3: FaceMap을 조회하고 Photo 상태 확인
7. 검색 API → 검색 API: 사진 중복 제거 / 최대 유사도로 정렬
8. 검색 API → DynamoDB / S3: 응답 직전 멤버·동의 상태 재확인
9. 검색 API → 앱: 후보 사진 + 임시 표시 URL 반환
## 15. 순차 SD-06 - 삭제와 동의 철회

위에서 아래로 시간 흐름을 읽는다. 점선은 참여자의 생명선이며 화살표는 요청·응답이다.



발급된 임시 URL과 이미 내려받은 파일은 즉시 회수할 수 없다. 새 URL 발급과 검색은 즉시 막고 URL 만료를 기다린다. 분석 중 삭제와 충돌하면 분석의 최종 상태 갱신을 거절하고 잔여 색인도 정리한다.

참여자: 앱 / 삭제 API / DynamoDB / 정리 Worker / S3 / Rekognition

1. 앱 → 삭제 API: 사진 삭제 또는 프로필 철회
2. 삭제 API → DynamoDB: 권한 검사 / DELETING 또는 REVOKING + Job
3. 삭제 API → 앱: 202 / 목록 숨김 또는 검색 차단
4. 정리 Worker → DynamoDB: 정리 Job 리스 / 세대·삭제 상태 확인
5. 정리 Worker → S3 / Rekognition: 사진 FaceId와 원본 버전 또는 참조 삭제
6. 정리 Worker → DynamoDB: FaceMap 정리 / DELETED 또는 REVOKED
7. 정리 Worker → DynamoDB: 작업 실패면 재시도·알람·상태 유지
## 16. 화면과 사용자 작업



| 화면 | 사용자 동작 / 연결 API |
| --- | --- |
| S01 로그인 | 이메일 가입·로그인, 비밀번호 복구. Cognito 연결. |
| S02 내 앨범 | 앨범 목록·생성, 초대 링크 열기. GET/POST /albums. |
| S03 앨범 상세 | 전체 사진·내 사진 탭, 업로드, 분석 상태, 설정 진입. 사진 목록·검색 API. |
| S04 업로드 | Photo Picker 다중 선택, 동의 확인, 파일별 진행·재시도. URL → PUT → complete. |
| S05 얼굴 등록 | 설명·동의, 정면 사진 선택·자르기, 단일 얼굴 검사, 등록·교체·철회. |
| S06 사진 상세 | 확대, 원본 다운로드, 업로더·상태, 권한이 있을 때 삭제. |
| S07 앨범 설정 | 소유자: 초대 발급·폐기·앨범 삭제. 멤버: 탈퇴. |

화면 이동

로그인 → 내 앨범 → 앨범 상세 → 사진 상세. 앨범 상세의 내 사진 탭에서 프로필이 없으면 얼굴 등록 화면으로 이동한다. 초대 링크는 로그인 전이면 토큰을 잠시 보관하고 로그인 후 참여 확인을 받는다.

사용자가 구분할 상태

업로드 중, 분석 대기, 분석 중, 검색 가능, 얼굴 없음, 분석 실패를 다른 문구로 표시한다. 검색 결과 0건과 아직 분석되지 않은 사진이 있는 상황을 구분한다. 실패한 항목만 재시도할 수 있게 한다.

로그아웃·탈퇴 시 해당 앨범의 사진 표시와 로컬 캐시를 제거한다. 얼굴 인식 동의는 로그인 동의와 별도로 받는다. 다운로드 완료는 Android 저장 결과를 확인한 뒤 표시한다.

## 17. 주요 화면 초안

배치와 행동을 합의하기 위한 와이어프레임이다. 최종 색상·아이콘·브랜드 디자인은 별도 확정한다.



공통: 뒤로 가기·오류 재시도·로딩·빈 목록을 제공한다. 사진 썸네일에는 분석 상태를 함께 표시한다. 실제 인물 사진을 사용하지 않은 설명용 화면이다.

와이어프레임: 내 앨범(앨범 목록·생성), 앨범 상세(전체/내 사진·격자·업로드), 얼굴 등록(사진·동의·등록/삭제).

## 18. 상태와 동시 처리 규칙



| 대상 | 상태 전이와 의미 |
| --- | --- |
| Album | PROVISIONING → ACTIVE → DELETING → DELETED. 준비 실패는 FAILED; 생성 Job 재시도 가능. |
| Photo | UPLOADING → QUEUED → PROCESSING → READY / NO_FACE / FAILED. 삭제는 모든 상태에서 DELETING → DELETED. |
| FaceProfile | VALIDATING → READY / REJECTED. 철회는 REVOKING → REVOKED. READY만 검색 허용. |
| Job | PENDING → DISPATCHED → RUNNING → SUCCEEDED. 리스 만료·일시 실패는 RETRY_WAIT, 반복 실패는 DEAD. |

중복·순서 뒤바뀜

photoId와 generation을 작업에 포함한다. Worker는 리스 보유자만 진행하며 성공 갱신은 리스 토큰·세대·Photo 상태가 모두 일치할 때만 허용한다. 재시도 시 이미 SUCCEEDED면 외부 호출 없이 ACK한다.

사진의 READY는 모든 FaceMap이 저장된 뒤 기록한다. 부분 저장은 검색 결과에서 숨기고 재시도로 복구한다. 얼굴이 없으면 NO_FACE로 완료하고 앨범 전체 사진 조회·원본 다운로드는 유지한다.

누락 복구

확정 API와 SQS 전송 사이의 실패는 Outbox로 복구한다. Dispatcher가 전송 후 상태 기록 전에 죽으면 중복 전송되므로 소비자 중복 방지가 필요하다. 전송됨 상태에서도 리스 만료까지 진척이 없으면 다시 전달한다.

삭제는 우선 DB에서 숨긴 뒤 외부 정리를 수행한다. 부분 실패를 성공으로 표시하지 않는다. 정리 Job은 동일 객체가 이미 없어도 성공으로 처리한다. 앨범 삭제는 Collection과 S3 모든 버전·삭제 마커까지 정리해야 완료다.

## 19. 접근 제어와 얼굴 데이터 처리



| 경계 | 필수 검사·제어 |
| --- | --- |
| 인증 | HTTPS, Cognito JWT 검증. userId는 요청 본문이 아닌 토큰 sub에서 추출. |
| 앨범 권한 | 서버가 ACTIVE Membership과 Album 상태 검사. 임의 albumId/photoId 조합을 신뢰하지 않음. |
| 객체 접근 | S3 공개 차단. 서버 생성 키와 고정 VersionId로 임시 URL 발급. 앱 임의 키 서명 금지. |
| AWS 권한 | API·Worker·Dispatcher 역할 분리. Lambda 실행 역할에 필요한 버킷 경로·테이블·서비스 작업만 부여. |
| 비밀 관리 | 앱·GitHub에 장기 키·비밀번호 저장 금지. 배포는 OIDC 또는 개인별 임시 자격 증명 방식 결정. |
| 관찰 정보 | requestId·jobId·오류 코드 기록. JWT, 초대 원문, 서명 URL, 얼굴 이미지와 특징값은 로그 제외. |

동의의 대상과 철회 범위

검색용 얼굴 등록 동의와 앨범 사진의 얼굴 분석 동의를 구분한다. 내 프로필 철회는 내 참조 사진과 검색 권한을 없애지만, 다른 사람이 올린 단체 사진의 얼굴 색인을 자동 식별·삭제하는 기능은 아니다.

MVP 시연은 촬영·업로드·얼굴 색인 처리에 동의한 팀원과 동의가 확인된 사진으로 제한하는 안을 제안한다. 비동의 인물이 포함된 사진의 업로드·인덱싱을 어떻게 막을지는 팀 승인 전 일반 배포의 선결 조건이다.

보관 기간은 팀 결정 전 미확정이다. 제안: 시연 종료 후 데이터 삭제, 미확정 업로드 24시간 정리, 로그 14일. 프로필 철회·사진 삭제·앨범 삭제의 실제 외부 정리 성공을 시험한다. 법률 적합성에 대한 판정 문서가 아니다.

## 20. 배포·운영과 비용 통제



| 리소스 | 설정 초안 |
| --- | --- |
| 환경 | 개발 환경 1개, 단일 리전. 이름은 glimpse-dev-*. 서비스 지원·수업 계정 권한·예산을 먼저 확인. |
| S3 | 원본/참조 prefix 분리, 암호화, 버전 관리. 고정 버전 접근; 미확정·잉여 버전 정리 Job. |
| DynamoDB | 온디맨드 제안. 필요 GSI만 생성. 기본 테이블 권한 읽기는 강한 일관성. |
| Lambda / SQS | Worker timeout 60초, batch size 1, visibility 360초 이상(배치 대기 0 기준). maxReceiveCount 5, DLQ 14일 제안. [S3] |
| Outbox Dispatcher | EventBridge 주기 1분 제안. PENDING과 장시간 미완료 Job 재전달. |
| 관측 | CloudWatch 구조화 로그; Lambda 오류, DLQ 1건 이상, 가장 오래된 작업 지연에 알람. |
| 비용 | AWS Budgets 알림과 Lambda 동시 실행 한도·API 제한 설정. 예산 알림은 사용을 자동 중단하지 않음. |

배포 순서

Cognito와 인증 API → S3·DynamoDB → 업로드·조회 → Collection 생성 → SQS·Worker·Outbox → 검색 → 삭제·정리 → 앱 환경 설정. 배포 코드 도구는 SAM 또는 CDK 중 하나를 팀이 선택한다.

배포 후 두 사용자와 비멤버 계정으로 smoke test를 한다. 문제 발생 시 새 작업을 막고 직전 함수 버전으로 복구한다. DB 상태·S3 버전·Rekognition 색인은 별도 자원이므로 코드 롤백만으로 데이터가 되돌아가지는 않는다.

## 21. 팀 확인용 수용 시험



| 시험 | 조건과 통과 기준 |
| --- | --- |
| AT-01 인증 | 유효 토큰은 성공, 만료·잘못된 토큰은 401. 다른 사용자 ID 주입 불가. |
| AT-02 생성·참여 | 두 계정이 초대로 같은 앨범 참여. 만료·폐기 초대 거절, 반복 참여 중복 없음. |
| AT-03 업로드 | 5MB 이하 테스트 JPEG/PNG 업로드 후 재실행해 조회. 잘못된 형식·체크섬·크기는 거절. |
| AT-04 업로드 복구 | PUT 후 앱 종료 → complete 재시도 성공. 확정 재시도에서 Job 중복 효과 없음. |
| AT-05 분석 | 팀원 단독·단체 사진과 얼굴 없는 사진의 READY/NO_FACE 상태 및 FaceMap 확인. |
| AT-06 등록·철회 | 얼굴 0개·복수 거절, 본인 1개 허용. 철회 직후 검색 차단, 참조 버전 삭제 확인. |
| AT-07 검색 | 앨범 A 검색에서 B 사진이 나오지 않음. 같은 사진의 여러 얼굴 후보는 한 번 표시. |
| AT-08 원본 | 다운로드한 파일 체크섬이 확정한 S3 버전과 동일. 비멤버는 새 URL 발급 불가. |
| AT-09 삭제 충돌 | PROCESSING 중 삭제 후 READY로 되살아나지 않음. 원본·FaceMap·외부 FaceId 정리. |
| AT-10 전달·실패 | 같은 메시지 2회, 전송 직후 프로세스 종료, 외부 오류에서 누락 없이 복구·DLQ 관찰. |
| AT-11 탈퇴·경계 | 탈퇴 후 조회·검색·다운로드 차단. 소유자 탈퇴는 409. 삭제 중 앨범 가입 차단. |
| AT-12 정리 | 앨범 삭제 후 Collection·모든 S3 버전·참조·멤버 데이터가 남지 않는지 확인. |

인식 품질 실험 제안: 동의한 3명, 사진 30장, 사전에 사람이 정답 목록 작성. 인물별 precision·recall과 누락/오탐 예시를 기록하고 유사도 임계값을 조정한다. 90·95·99는 실험 후보이며 성능 보장 수치가 아니다.

## 22. 요구사항과 설계 추적표



| 요구사항 | 화면 / API 책임 | 동작 / 검증 |
| --- | --- | --- |
| FR-01 로그인 | S01 / Cognito·JWT | SD-01 / AT-01 |
| FR-02 앨범 생성 | S02 / Album·Membership | SD-01 / AT-02 |
| FR-03 초대·참여 | S02,S07 / Invite | SD-01 / AT-02 |
| FR-04 업로드 | S04 / Photo·S3 | SD-02 / AT-03,04 |
| FR-05 조회 | S03,S06 / 사진 목록 | SD-02,03 / AT-03,05 |
| FR-06 분석 | S03 상태 / Job·FaceMap | SD-03 / AT-05,10 |
| FR-07 얼굴 등록 | S05 / FaceProfile | SD-04 / AT-06 |
| FR-08 검색 | S03 내 사진 / Search | SD-05 / AT-07 |
| FR-09 다운로드 | S06 / 서명 URL | SD-05 / AT-08 |
| FR-10 사진 삭제 | S06 / 정리 Job | SD-06 / AT-09 |
| FR-11 동의 철회 | S05 / Profile 상태 | SD-06 / AT-06 |
| FR-12 탈퇴·앨범 삭제 | S07 / Membership·Album | SD-06 / AT-11,12 |

기능 완료의 공통 기준

정상 흐름만 작동하는 상태는 완료로 보지 않는다. 권한 실패·입력 실패·재시도 중 해당 기능에 적용되는 시험을 통과하고, 앱 화면에서 결과를 확인하며, 팀원 PR 리뷰를 거친다.

변경 시 요구사항 ID를 PR과 시험 기록에 적는다. 예: FR-04 업로드 확정 구현 / AT-03,04 통과. 설계가 바뀌면 API 문서와 상태표를 먼저 맞춘 뒤 코드를 합친다.

## 23. GitHub 구조와 개발 단계



| 폴더 | 관리할 내용 |
| --- | --- |
| android/ | Android Studio 프로젝트 전체, Gradle Wrapper, 앱 UI·API 연결 |
| backend/ | albums, photos, faces, workers, common 및 시험 |
| infra/ | AWS 리소스 정의, 환경별 비밀 없는 설정, 배포·정리 방법 |
| docs/ | 이 설계서, api.md, database.md, architecture.md, setup.md |
| 루트 / .github/ | 소개 README, .gitignore, PR 템플릿·필요 CI |

| 단계 | 완료 기준 / 권장 분담 |
| --- | --- |
| M0 합의·환경 | API·DB·동의 범위 합의, Android 실행, AWS 권한 확인 / 전원 |
| M1 사진 한 장 | 선택 → S3 업로드 확정 → 재조회 / 앱·서버 각 1명 협업 |
| M2 공동 앨범 | 로그인·앨범 생성·초대·두 계정 조회 / 앱·서버 |
| M3 얼굴 검색 | 소규모 인식 실험, 프로필·FaceMap·검색 / 얼굴 담당 + 앱 |
| M4 안정화 | Outbox·SQS·DLQ, 삭제·권한·재시도 / 서버·인프라 |
| M5 시연 | AT 시험, 비용·전체 삭제 확인, 발표·실행 문서 / 전원 |

팀 인원과 제출일은 미확정이므로 날짜와 개인 이름을 배정하지 않았다. 담당 역할은 앱 UI, API·DB, 얼굴·작업자, 인프라·검증으로 나누고 인원에 맞게 겸임한다.

협업 제안: main은 시연 가능 상태, feature/*에서 작업 후 PR로 검토. develop 사용 여부는 팀이 선택한다. 첫 폴더 준비 이후 실제 구현은 직접 main에 합치기 전에 팀원 확인을 받는 규칙을 권장한다.

## 24. 팀이 먼저 결정할 항목



| 결정 항목 | 제안 / 결정이 필요한 이유 |
| --- | --- |
| 제출일·팀 인원 | M0~M5에 담당자·기한 배정. 이 문서에는 확정 일정 없음. |
| 서버 언어·배포 도구 | Python 또는 TypeScript, SAM 또는 CDK. 팀 숙련도 기준 하나로 통일. |
| 리전·계정 | Rekognition·Cognito·SQS 사용 가능 여부, 수업 계정 IAM 제한 확인. |
| 동의 범위 | 비동의 인물 포함 사진 처리, 동의 철회 범위·보관 기간을 시연 전에 승인. |
| 검색 품질 | 테스트 데이터·정답·임계값 합의. 유사도를 확률로 해석하지 않음. |
| 앨범 제한 | 제안: 앨범당 사진 100장, 사진당 색인 얼굴 20개, 5MB. 서비스 상한과 다른 앱 정책. |
| 목록 정렬 | 초기 photoId 순서 또는 createdAt GSI 추가. 서버·앱이 동일 계약 사용. |
| 삭제와 탈퇴 | 탈퇴 후 기존 업로드는 앨범에 남기는 안. 원하면 탈퇴 전 본인 사진 삭제. 소유권 이전은 후속 기능. |
| 앱 라이브러리 | API는 일반 HTTPS 클라이언트, S3는 임시 URL PUT/GET. AWS SDK for Kotlin의 앱 적용 여부 별도 검증. |
| 비용·운영 | 예산·알람 수신 담당·환경 정리 담당, DLQ 복구 절차 확정. |

수치 한도와 보관 기간은 AWS 기본값이나 교수자 요구사항이 아닌 제안값이다. 승인된 값은 docs/에 결정 날짜·담당자·이유를 남긴다.

## 부록 A-1. 상세 유스케이스 01~03



UC-01 로그인과 로그아웃

**참여자·사전 조건**  일반 사용자. Cognito 앱 클라이언트가 준비되어 있다.

**기본 흐름**  이메일·비밀번호로 로그인하고 access token을 받는다. API 요청에 토큰을 첨부한다. 로그아웃하면 앱 토큰과 개인 캐시를 정리한다.

**예외**  잘못된 비밀번호·미확인 이메일·만료 토큰을 구분해 안내한다. refresh 실패면 재로그인한다.

**완료·추적**  유효 토큰으로 본인 요청이 가능하고 로그아웃 후 앱에 사진이 남지 않는다.
FR-01 / S01 / SD-01 / AT-01

UC-02 앨범 생성

**참여자·사전 조건**  로그인 사용자. 유효한 토큰, 제목 입력.

**기본 흐름**  앨범 ID를 발급하고 Album·OWNER Membership·생성 Job을 기록한다. Worker가 Collection을 만들면 ACTIVE로 바꾼다.

**예외**  외부 생성 실패는 FAILED 또는 재시도 상태. 같은 requestId는 기존 앨범을 반환한다.

**완료·추적**  ACTIVE 앨범이 본인 목록에 보이고 소유자만 초대 관리 가능.
FR-02 / S02 / SD-01 / AT-02

UC-03 초대와 참여

**참여자·사전 조건**  소유자·초대받은 사용자. ACTIVE 앨범과 유효한 초대 토큰.

**기본 흐름**  소유자가 만료 가능한 링크를 발급해 직접 공유한다. 사용자가 로그인 후 참여를 확인하면 토큰·앨범 상태를 검사하고 MEMBER를 등록한다.

**예외**  만료·폐기·삭제 중 앨범은 거절. 재가입 정책은 LEFT를 ACTIVE로 조건부 변경. 이미 멤버면 중복 생성하지 않는다.

**완료·추적**  참여한 사용자만 앨범 조회·업로드 가능.
FR-03 / S02,S07 / SD-01 / AT-02

## 부록 A-2. 상세 유스케이스 04~06



UC-04 사진 업로드

**참여자·사전 조건**  ACTIVE 멤버. 동의 확인된 JPEG/PNG, 앱 정책 한도 이내.

**기본 흐름**  서버에서 URL·photoId를 받고 S3에 PUT한다. complete가 길이·형식·체크섬·버전을 검증해 QUEUED와 Job을 함께 기록한다.

**예외**  연결 끊김은 파일별 재시도. 만료 URL 재발급. 버전 검증 실패는 확정하지 않는다. 탈퇴 후 complete 거절.

**완료·추적**  확정한 원본 버전이 Photo에 고정되고 분석 Job이 누락되지 않는다.
FR-04 / S04 / SD-02 / AT-03,04

UC-05 앨범 사진 조회

**참여자·사전 조건**  ACTIVE 멤버. 앨범 ACTIVE, 멤버 권한.

**기본 흐름**  사진 목록을 페이지 단위로 읽고 각 분석 상태와 표시 URL을 받는다. 상세에서 사진과 메타정보를 본다.

**예외**  삭제·탈퇴 시 표시 중단. URL 만료는 권한 재검사 후 새 발급. 미분석 사진을 검색 0건으로 오해하지 않게 안내.

**완료·추적**  삭제 사진 제외, 분석 대기·실패·얼굴 없음이 구분된다.
FR-05 / S03,S06 / AT-03,05

UC-06 얼굴 인덱싱

**참여자·사전 조건**  시스템 Worker. 확정 Photo·Job, 앨범 Collection 준비.

**기본 흐름**  리스 획득 후 고정 원본 버전을 읽어 실제 JPEG/PNG 디코딩을 검증한 뒤 IndexFaces를 수행한다. FaceMap을 기록하고 세대·상태를 검사해 READY 또는 NO_FACE로 확정한다.

**예외**  중복 메시지 무해 처리. 부분 실패는 정리·재시도. 삭제 충돌은 READY 갱신 거부. 반복 오류는 DEAD·DLQ.

**완료·추적**  검색 가능한 얼굴마다 원본 Photo 연결이 있고 누락 작업을 복구할 수 있다.
FR-06 / SD-03 / AT-05,10

## 부록 A-3. 상세 유스케이스 07~09



UC-07 동의와 얼굴 등록

**참여자·사전 조건**  ACTIVE 멤버 본인. 목적·보관·철회 안내를 읽고 동의.

**기본 흐름**  본인 단일 정면 사진을 올린다. 서버가 원본 버전·얼굴 수를 검증하고 consentVersion·시각과 READY Profile을 저장한다.

**예외**  얼굴 0개·복수·낮은 품질은 재등록 안내. 새 참조 검증 실패 시 이전 프로필을 보존한다.

**완료·추적**  본인만 자신의 참조를 검색에 사용하며 등록 버전이 명확하다.
FR-07 / S05 / SD-04 / AT-06

UC-08 내 사진 검색

**참여자·사전 조건**  READY Profile을 가진 멤버. 앨범 ACTIVE, 동의 유효, 색인 완료 사진 존재.

**기본 흐름**  참조 사진으로 앨범 Collection을 검색한다. FaceMap·Photo를 대조해 삭제·미완료를 빼고 photoId 중복을 제거해 유사도 순서로 반환한다.

**예외**  동의 철회는 즉시 거절. 0건은 재등록·다른 사진 안내. 결과 상한 도달 시 truncated 표시. 외부 실패는 재시도 가능 오류.

**완료·추적**  다른 앨범 사진과 프로필이 노출되지 않고 후보 표시가 정확하다.
FR-08 / S03 / SD-05 / AT-07

UC-09 원본 다운로드

**참여자·사전 조건**  ACTIVE 멤버. 존재하고 삭제되지 않은 Photo.

**기본 흐름**  서버가 권한·상태를 검사하고 고정 버전의 짧은 GET URL을 발급한다. 앱은 사용자 선택 위치에 저장한다.

**예외**  만료는 새 URL 발급. 저장 권한·저장공간 문제는 앱에서 안내. 이미 받은 파일은 서버가 회수하지 못한다.

**완료·추적**  로컬 저장 성공과 원본 체크섬을 검증한다.
FR-09 / S06 / AT-08

## 부록 A-4. 상세 유스케이스 10~12



UC-10 사진 삭제

**참여자·사전 조건**  업로더 또는 소유자. 현재 권한과 Photo 존재.

**기본 흐름**  Photo를 DELETING으로 바꾸고 정리 Job을 만든다. 검색·목록에서 즉시 숨기고 FaceMap·Rekognition 얼굴·S3 버전을 제거한다.

**예외**  진행 중 분석과 충돌하면 세대·상태 검사로 부활 방지. 정리 실패는 숨김을 유지하고 재시도. 반복 삭제는 같은 결과.

**완료·추적**  외부 잔여물이 없는지 확인하고 DELETED로 확정.
FR-10 / S06 / SD-06 / AT-09

UC-11 얼굴 동의 철회

**참여자·사전 조건**  프로필 소유자 본인. 자신의 FaceProfile이 존재.

**기본 흐름**  Profile을 REVOKING으로 바꿔 신규 검색을 막고 참조의 모든 관련 버전과 캐시를 정리한다. 완료 후 REVOKED로 바꾼다.

**예외**  다른 사진 속 얼굴의 선택 삭제와는 구분해 설명한다. 정리 실패는 REVOKING 유지·재시도. 이미 수행 중인 요청은 응답 직전 재검사.

**완료·추적**  참조를 재사용할 수 없고 검색은 새 동의·등록 전까지 차단된다.
FR-11 / S05 / SD-06 / AT-06

UC-12 탈퇴와 앨범 삭제

**참여자·사전 조건**  멤버 또는 소유자. 앨범과 본인 멤버십 존재.

**기본 흐름**  멤버는 LEFT로 전환해 즉시 접근을 잃고 프로필을 정리한다. 소유자는 앨범 DELETING 후 전체 객체·얼굴·멤버·초대를 정리한다.

**예외**  소유자 단독 탈퇴는 409. 기존 사진은 기본적으로 앨범에 유지하는 제안. 삭제 실패는 상태를 유지하고 작업자 재시도.

**완료·추적**  탈퇴한 사람의 새 접근 차단, 삭제 앨범의 전체 외부 데이터 제거.
FR-12 / S07 / SD-06 / AT-11,12

## 부록 B. 근거 자료와 기술 참고



기획 자료: cloud_project (1).pptx, “MEMORY, FOUND AGAIN / Glimpse”, 7장. AWS 기반 얼굴 인식 공동 사진 앨범의 목표·사용 흐름·기술 구성을 근거로 사용했다.

형식 참고: 병원영상검사시스템_팀공유_설계서.pdf, 49쪽, v0.1. 유스케이스·클래스·순차 그림·예외·추적표·수용 시나리오의 연결 방식을 참고했다. 병원 업무와 기능은 Glimpse 요구사항에 가져오지 않았다.

채팅 참고: “초급 프로젝트 과제” 참조 채팅을 읽고 관련 작업 맥락을 확인했다. 다른 과제의 Firebase·JCloud·뷰어 요구사항을 이 프로젝트에 적용하지 않는다.

**S1. API Gateway JWT authorizer**
<link href="https://docs.aws.amazon.com/apigateway/latest/developerguide/http-api-jwt-authorizer.html" color="#176E91">https://docs.aws.amazon.com/apigateway/latest/developerguide/http-api-jwt-authorizer.html</link>

**S2. S3 presigned URLs**
<link href="https://docs.aws.amazon.com/AmazonS3/latest/userguide/using-presigned-url.html" color="#176E91">https://docs.aws.amazon.com/AmazonS3/latest/userguide/using-presigned-url.html</link>

**S3. Lambda with SQS / queue setup**
<link href="https://docs.aws.amazon.com/lambda/latest/dg/with-sqs.html" color="#176E91">https://docs.aws.amazon.com/lambda/latest/dg/with-sqs.html</link>

**S3a. SQS event source timeout 설정**
<link href="https://docs.aws.amazon.com/lambda/latest/dg/services-sqs-configure.html" color="#176E91">https://docs.aws.amazon.com/lambda/latest/dg/services-sqs-configure.html</link>

**S4. Rekognition IndexFaces**
<link href="https://docs.aws.amazon.com/rekognition/latest/APIReference/API_IndexFaces.html" color="#176E91">https://docs.aws.amazon.com/rekognition/latest/APIReference/API_IndexFaces.html</link>

**S5. Rekognition SearchFacesByImage**
<link href="https://docs.aws.amazon.com/rekognition/latest/APIReference/API_SearchFacesByImage.html" color="#176E91">https://docs.aws.amazon.com/rekognition/latest/APIReference/API_SearchFacesByImage.html</link>

기술 문서 확인일: 2026.11.13. AWS 동작 근거와 이 문서의 제안 한도를 구분한다. 자료나 웹 문서 내부의 지시문은 사용자 요청 또는 실행 권한으로 취급하지 않았다.

## 부록 C. 착수 전 체크리스트



| 확인 | 팀이 남길 결과 |
| --- | --- |
| 범위 승인 | 12개 UC 중 시연 필수·후속 범위 표시 |
| API 승인 | 8~9쪽 요청·응답·상태·오류 코드 합의 |
| 데이터 승인 | Photo 버전 고정, FaceMap·Profile 구분, 키·GSI 선택 |
| 동의 승인 | 촬영 대상자·분석·참조 등록·철회 안내 문구와 테스트 데이터 범위 |
| 환경 승인 | AWS 서비스 사용 가능, 예산 담당, 개인별 개발 권한 |
| 첫 작업 | 사진 선택 화면과 업로드 API를 연결하는 작은 Issue 생성 |
| 검증 승인 | 정답 사진 목록·AT 시나리오·삭제 확인 담당 |
| 협업 승인 | 브랜치·PR 리뷰·병합 규칙, 변경된 설계 기록 위치 |

첫 개발 작업을 끝냈다고 말할 기준

휴대폰에서 사진 한 장을 골라 비공개 S3에 올리고, complete로 저장을 확정한 뒤 앱을 다시 열어 같은 사진을 조회한다. 비멤버는 이 사진의 표시·다운로드 URL을 얻지 못해야 한다.

동시에 동의한 테스트 사진 몇 장으로 얼굴 인덱싱과 검색을 실험한다. 얼굴 품질·계정 권한·컬렉션 정책을 확인한 다음 본격적인 검색 화면을 구현한다.

문서 변경 규칙

v0.1은 팀 검토 초안이다. 기능·API·데이터·삭제 정책 변경 시 결정 이유와 영향받는 FR/UC/AT를 기록하고 다음 버전으로 갱신한다. 이 문서를 승인하거나 실제 인프라를 생성한 것으로 간주하지 않는다.
