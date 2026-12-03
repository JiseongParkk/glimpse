# Glimpse

AWS 얼굴 인식 기반 공동 사진 앨범 서비스 (클라우드 수업 팀 프로젝트).

여러 사람이 한 앨범에 사진을 모으고, 각자 등록한 얼굴로 **그 앨범 안에서** 자기가 나온 사진만 찾는다. 설계는 [docs/Glimpse_팀공유_설계서_v0.1.md](docs/Glimpse_팀공유_설계서_v0.1.md)를 따른다.

## 현재 구현 (M1 ~ M5)

| 화면 | 기능 |
| --- | --- |
| S01 로그인 | 이메일 가입·인증·로그인, 비밀번호 재설정 (Cognito) |
| S02 내 앨범 | 앨범 목록·생성, 초대 링크로 참여 |
| S03 앨범 상세 | 전체 사진·분석 상태, "내 사진" 얼굴 검색, 앨범 현황(아직 안 올린 사람, 사진에 덜 나온 친구) |
| S04 업로드 | 사진 최대 20장 선택, 동의 확인, 사진별 진행·재시도 |
| S05 얼굴 등록 | 동의 후 정면 사진 1장 등록, 교체·철회 |
| S06 사진 상세 | 크게 보기, 올린 사람 표시, 원본 저장(체크섬 확인 후 원하는 위치에), 분석 실패 사진 다시 분석, 올린 사람·소유자의 삭제 |
| S07 앨범 설정 | 소유자: 초대 발급·폐기, 앨범 삭제 / 멤버: 나가기 |

서버는 API Gateway(JWT) → Lambda(Python 3.13) → DynamoDB 단일 테이블·S3(버전 관리)·Rekognition으로 동작한다. 얼굴 분석과 삭제 정리는 Outbox → Dispatcher → SQS → Worker로 전달하고, 5번 실패하면 DLQ와 알람으로 넘긴다.

**동의한 사람만 찾는다:** 사진 속 얼굴은 개수만 세고, 얼굴을 등록(동의)한 멤버의 사진과만 비교한다. 저장되는 것은 "멤버 X가 사진 Y에 나온다"는 기록뿐이라, 등록하지 않은 사람의 얼굴 정보는 서버에 남지 않는다([decisions.md](docs/decisions.md)).

검증(2026-11-24): 서버 단위 시험 99개, 앱 단위 시험 56개, Learner Lab 배포 smoke test 44개 통과. 인수 시험 AT-01~12의 상태는 [docs/acceptance-tests.md](docs/acceptance-tests.md)에 있다.

## 실행

처음이면 [docs/setup.md](docs/setup.md)를 따른다. 사용자 폴더 이름에 한글이 있는 Windows에서 필요한 설정도 거기 있다.

```powershell
# 서버 배포 (AWS Academy Learner Lab)
cd infra; sam build; sam deploy --config-env learnerlab

# 서버 시험
cd backend; python -m pytest -q

# 앱 빌드·시험 (android/local.properties에 배포 주소 설정, 영문 경로에서)
cd android; .\gradlew.bat :app:assembleDebug :app:testDebugUnitTest :app:lintDebug
```

앱은 Android 7.0(API 24) 이상에서 동작한다. `local.properties`에 서버 주소가 없으면 서버 없이 화면만 보는 미리보기 모드로 실행된다.

## 문서

| 문서 | 내용 |
| --- | --- |
| [setup.md](docs/setup.md) | 개발 환경, AWS 로그인, 배포, 앱 실행 |
| [backend/README.md](backend/README.md) | API 목록, 상태 규칙, 작업 전달과 삭제, 설계서와 다른 점 |
| [infra/README.md](infra/README.md) | 배포, smoke test, 전체 삭제 |
| [operations.md](docs/operations.md) | Job 상태, 알람, DLQ 처리, 비용 통제와 실제 비용 |
| [acceptance-tests.md](docs/acceptance-tests.md) | 인수 시험 결과와 남은 시험 |
| [demo.md](docs/demo.md) | 시연 준비·순서, 발표 구성, 예상 질문 |
| [decisions.md](docs/decisions.md) | 팀 결정 사항 |

## 폴더

| 폴더 | 역할 |
| --- | --- |
| android | Android 앱과 자동 테스트 |
| backend | 서버 API, Worker, Dispatcher와 시험 |
| infra | SAM 템플릿, smoke test, 전체 삭제 스크립트 |
| docs | 설계, 기능 설명, 운영·시험 기록 |

## 팀 작업 규칙

기능 브랜치에서 작업하고 PR로 반영한다. **작성자 외 팀원 1명 이상의 Approve를 받은 뒤 병합한다.** 검토 뒤 코드가 바뀌면 다시 확인을 받는다. PR에는 동작 변화, 검증 결과, 남은 작업을 적는다.

현재 비공개 저장소의 요금제에서는 GitHub 브랜치 보호 기능이 제한되어 이 규칙을 시스템으로 강제하지 못한다. 팀원이 승인 여부를 확인하고 병합한다.

빌드 결과, 개인 IDE 설정, SDK 경로, AWS 키와 서명 키, 테스트 계정 비밀번호는 저장소에 올리지 않는다.
