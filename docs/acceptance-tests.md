# 인수 시험 기록 (AT-01 ~ AT-12)

설계서 22절의 인수 시험을 어떻게 확인했는지 남긴다. 기준 시점은 2026-11-24, 브랜치 `feature/m5`, 배포는 AWS Academy Learner Lab `glimpse-dev`(us-east-1)다.

## 확인 수단

| 수단 | 내용 | 결과 |
| --- | --- | --- |
| 서버 단위 시험 | `backend/tests`, moto로 DynamoDB·S3·SQS, Rekognition·Cognito는 가짜 객체 | 99개 통과 |
| 앱 단위 시험 | `android/app/src/test`, 가짜 HTTP로 API·인증·업로드 순서·원본 체크섬·앨범 현황 규칙 | 56개 통과 |
| 앱 UI 자동 시험 | `android/app/src/androidTest`, API 37 에뮬레이터 | 7개 통과(2026-12-01, `feature/consent-matching`, 새로 부팅한 에뮬레이터). 2026-11-28에는 `AlbumsFlowTest` 3개가 "No compose hierarchies found"로 실패했으나 새로 부팅한 뒤 재현되지 않았다. 당시 에뮬레이터 상태 때문으로 보이며 정확한 원인은 확인하지 못했다 |
| 배포 smoke test | `infra/smoke_test.py --verify-cleanup glimpse-dev`, 실제 API·Cognito·Worker·S3·Rekognition | 44/44 통과 |
| 앱 수동 확인 | API 37 에뮬레이터, 테스트 계정, 사람이 없는 테스트 사진 | 아래 표에 기록 |

실제 얼굴이 나온 사진은 아직 쓰지 않았다. 설계서 19절에 따라 촬영·분석에 동의한 팀원 사진으로만 시험해야 하므로, 얼굴 관련 항목(AT-05·06·07)의 실제 Rekognition 매칭은 팀 일정에 맞춰 따로 한다.

## 결과

상태: ✅ 통과 · ◐ 일부 확인(남은 부분 적음) · ⏳ 팀 시험 필요

| AT | 설계서 기준 | 확인한 것 | 상태 |
| --- | --- | --- | --- |
| AT-01 인증 | 유효 토큰 성공, 만료·잘못된 토큰 401, 다른 사용자 ID 주입 불가 | smoke: 토큰 없음·잘못된 토큰 401. 단위: 클레임 없는 요청 401, 본문의 `userId`·`ownerId` 무시(`test_user_id_in_body_is_ignored`), 다른 사용자의 페이지 커서 거절 | ◐ 만료 토큰은 API Gateway JWT 검증에 맡기며 직접 만들어 보지는 않음 |
| AT-02 생성·참여 | 두 계정 참여, 만료·폐기 초대 거절, 반복 참여 중복 없음 | smoke: B 참여(MEMBER), 재참여 200, 멤버 초대 403, 폐기 링크 409. 단위: 만료 초대, 잘못된 토큰, 중복 없음, 소유자가 자기 링크 수락 | ✅ |
| AT-03 업로드 | 5MB 이하 JPEG/PNG 업로드 후 다시 실행해 조회, 잘못된 형식·체크섬·크기 거절 | smoke: 업로드·확정·목록, 5MB 초과 413, 형식 400. 단위: 체크섬·형식 위장·PNG. 앱: 5장 한 번에 선택 → 4장 성공, 12MB PNG만 따로 "5MB 이하" 실패, 앱 재설치·재로그인 뒤 목록 5장 확인 | ✅ |
| AT-04 업로드 복구 | PUT 후 앱 종료 → complete 재시도 성공, 확정 재시도에 Job 중복 없음 | smoke: 확정 재시도 같은 결과. 단위: 확정 재시도 Job 1개, 업로드 URL 재요청 시 같은 사진 재사용, PUT 전 확정은 재시도 가능한 409. 앱: 실패한 사진만 같은 `requestId`로 다시 올림(`UploadQueueTest`) | ◐ 앱 프로세스가 완전히 종료되면 고른 목록이 사라져 다시 고르면 새 업로드가 된다. 확정되지 않은 이전 업로드는 24시간 뒤 자동 정리 |
| AT-05 분석 | 단독·단체·얼굴 없는 사진의 READY/NO_FACE와 FaceMap. 2026-11-24부터 FaceMap 대신 "동의한 멤버만 찾기"(decisions.md) | 배포: 사람 없는 사진 → `NO_FACE`(앱 5장 모두). 단위: 등록한 alice와 등록 안 한 bob이 함께 나온 사진 → READY·얼굴 2개·일치 1개, 저장된 기록은 alice의 MATCH뿐이고 얼굴 색인·FaceMap·Collection 없음. 등록한 멤버가 없으면 얼굴 수만 셈, 얼굴 없음 NO_FACE, 중단 뒤 재실행해도 MATCH 1개 | ⏳ 팀원 단독·단체 사진으로 실제 확인 필요 |
| AT-06 등록·철회 | 얼굴 0개·복수 거절, 본인 1개 허용, 철회 직후 검색 차단, 참조 버전 삭제 | smoke: 얼굴 없는 사진 등록 거절(NO_FACE_FOUND), 프로필 없이 검색 409, 철회 202 REVOKED. 단위: 0개·복수 거절과 기존 프로필 유지, 1개 허용, 철회·나가기 후 검색 차단과 그 멤버의 MATCH·참조 사진 모든 버전 삭제, 철회 뒤 늦은 작업이 MATCH를 남기지 못함, 다른 얼굴로 다시 등록하면 이전 MATCH 교체, 실패 시 REVOKE_PROFILE Job 재시도 | ⏳ 실제 얼굴 1개 등록은 팀원 사진으로 확인 필요 |
| AT-07 검색 | 앨범 A 검색에 B 사진 없음, 한 사진의 여러 얼굴 후보는 한 번 표시 | 단위: 앨범 밖 결과 제외(`test_search_stays_inside_the_album`), 한 사진 한 번·유사도 순, 분석 안 된 사진과 등록 직후 아직 비교하지 않은 사진 수 안내, 늦게 등록해도 이미 있던 사진을 찾음, READY 아닌 사진 제외, 등록하지 않은 멤버는 찾지 않음 | ⏳ 실제 매칭과 유사도 기준값은 팀원 사진으로 결정 필요 |
| AT-08 원본 | 다운로드 파일 체크섬이 확정 S3 버전과 같음, 비멤버 URL 발급 불가 | smoke: 내려받은 원본 SHA-256 일치, 나간 멤버 다운로드 404. 단위: 고정 VersionId, 비멤버 URL 없음, 미확정 사진 다운로드 불가, 앱이 체크섬이 다른 파일을 거절(`DownloadApiTest`). 앱: 사진 상세 → 원본 저장 → 저장 위치 선택 → "저장했어요", 기기에 저장된 파일과 올린 파일의 SHA-256 일치 | ✅ |
| AT-09 삭제 충돌 | PROCESSING 중 삭제 후 되살아나지 않음, 원본·FaceMap·외부 FaceId 정리 | smoke: 삭제 202, 목록에서 즉시 사라짐, 다운로드 404, 반복 삭제 202. 단위: 분석 중 삭제 → 분석 Job `stale`·사진 DELETED, FaceMap·Collection 얼굴·모든 S3 버전 삭제, 올린 사람·소유자만 삭제. 앱: 사진 상세 → 삭제 → 즉시 목록에서 사라짐 | ✅ |
| AT-10 전달·실패 | 같은 메시지 2회, 전송 직후 프로세스 종료, 외부 오류에서 누락 없이 복구·DLQ 관찰 | 단위: 같은 메시지 2회 → Rekognition 1회, Dispatcher가 보낸 직후 죽음 → 다음 주기 재전송 후 1회 처리, Worker가 리스 중 죽음 → 리스 만료 후 재처리, 일시 오류 → RETRY_WAIT 뒤 성공, 5회 실패 → DEAD·DLQ로 이동. smoke: 앨범의 모든 Job `SUCCEEDED`, DLQ 비어 있음 | ◐ 실제 DLQ 이동(360초×5회)과 알람은 배포 환경에서 일부러 일으켜 보지 않음 |
| AT-11 탈퇴·경계 | 탈퇴 후 조회·검색·다운로드 차단, 소유자 탈퇴 409, 삭제 중 앨범 가입 차단 | smoke: 나간 뒤 앨범 404·다운로드 404, 소유자 나가기 409. 단위: 나가면 얼굴 프로필도 철회, 삭제 중 앨범은 유효한 링크로도 참여 불가 | ✅ |
| AT-12 정리 | 앨범 삭제 후 Collection·모든 S3 버전·참조·멤버 데이터가 남지 않음 | smoke `--verify-cleanup`: 앨범 DELETED, 파티션에 META만 남음, `originals/`·`references/` 버전·삭제 마커 0개, Collection 없음, 초대 없음. 앱: 앨범 설정 → 삭제 후 같은 항목을 서버에서 확인 | ✅ |

## 시험 중 발견해 고친 것

- 2026-11-24 첫 배포 smoke test에서, 소유자가 남이 올린 사진을 다시 삭제하면 202 대신 404가 나왔다. 숨긴 사진을 404로 막는 검사가 반복 요청 검사보다 먼저 실행돼, 올린 사람만 202를 받았기 때문이다. 순서를 바꾸고 일반 멤버는 계속 404를 받는지 단위 시험을 더했다(커밋 `80a9dcd`).

## 다시 실행하는 법

```powershell
# 서버 단위 시험
cd backend; python -m pytest -q

# 앱 단위 시험 (영문 경로에서)
cd android; .\gradlew.bat testDebugUnitTest

# 배포 smoke test (계정 정보는 환경 변수로, infra/README.md 참고)
python infra\smoke_test.py --api $Api --region us-east-1 --client-id $Client --photo .\photo.jpg --verify-cleanup glimpse-dev
```

## 남은 시험

1. 동의한 팀원 사진으로 AT-05·06·07: 단독 사진, 단체 사진, 얼굴 등록, 다른 앨범과 섞이지 않는지, 유사도 기준값 결정(현재 `FACE_MATCH_THRESHOLD` 기본 95).
2. 시연이 끝난 뒤 `infra/teardown.py --yes`로 전체 삭제를 실행하고 `Nothing left`를 기록한다. 지금은 보기 모드로만 실행해 스택·버킷 버전 2개·Collection 2개가 있음을 확인했다.
