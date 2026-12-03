# 내 앨범 · 앨범 만들기 (프론트엔드)

설계서 S02 / FR-02의 화면 흐름을 구현한 단계다. 실제 생성·권한·공유를 검증하는 AT-02는 서버 연동 후 진행한다.

## 동작

- 첫 화면은 빈 앨범 목록. 생성한 앨범을 최신순으로 표시하고 누르면 앨범 상세로 이동한다.
- 이름은 앞뒤 공백을 제거한다. 공백만 있거나 입력이 50자를 넘으면 생성할 수 없다. 50자는 이번 UI의 제안값이며 API 연동 시 서버 정책과 맞춘다.
- 작성 중 뒤로 가면 계속 작성/작성 취소를 선택한다. 생성하면 목록으로 돌아온다.
- 앨범 상세에서 기존 Photo Picker 미리보기로 이동한다. 미리보기 사진은 앨범에 저장하지 않으며 사진 수는 0장이다.
- 목록·작성 중 이름·화면 위치·앨범별 사진 선택은 화면 회전과 saved instance state 복원 시 유지한다.
- 앨범 데이터는 `rememberSaveable` 기반 임시 상태이며 DB가 없다. 프로세스가 종료돼도 Android가 task 상태를 복원하면 남을 수 있지만 영구 저장은 보장하지 않는다. 앱 데이터 삭제/새 task에서는 초기화된다.

## 연결할 서버 계약

- `GET /albums`: 현재 사용자의 목록을 받아 표시.
- `POST /albums {title,requestId}`: 202 응답의 PROVISIONING/ACTIVE/FAILED를 반영. 현재 화면은 요청을 전송하지 않는다.
- 로그인, 초대, 멤버 관리, 사진 업로드는 이번 범위 밖이다.
- `ui/album/AlbumsApp.kt`의 임시 상태를 API 기반 상태로 교체한다. 앱 실행용 라이브러리는 추가하지 않았다.
- 기존 Espresso 3.5.1의 `InputManager.getInstance` 사용은 API 37에서 UI 테스트 시작 시 실패했다. 안정 버전 Espresso 3.7.0, AndroidX Test JUnit 1.3.0으로 테스트 도구만 갱신했다. [AndroidX Test 공식 변경 기록](https://developer.android.com/jetpack/androidx/releases/test#espresso-3.7.0)에 해당 입력 처리 수정이 명시돼 있다.

## 검증

`gradlew.bat :app:assembleDebug :app:assembleDebugAndroidTest :app:lintDebug`

기기 테스트 클래스: `com.example.glimpse.ui.album.AlbumsFlowTest`

검증 항목: 공백·51자 이름 거절, 이름 trim과 생성, 상세/사진 미리보기/목록 왕복, 초안 취소, 작성 중 이름과 생성 목록·상세의 상태 복원. 사진 디코딩 회귀는 기존 PhotoPreviewLoaderTest로 확인한다.

### 2026-11-16 확인 결과

- 앱·테스트 APK 빌드 및 Lint: 성공. 기존 의존성 관련 경고는 남아 있으며 오류는 없다.
- API 37 Glimpse_Test 에뮬레이터: AlbumsFlowTest 3개 + PhotoPreviewLoaderTest 3개, 총 6개 통과 (34.676초).
- 실제 화면 조작: 빈 목록 → 이름 입력 → 생성 → 목록 1개 → 앨범 상세 → 사진 미리보기 → 목록 복귀 확인.
- 부팅 직후 시스템 UI 지연과 첫 테스트 프로세스 시작 시간 초과가 있었고, 기기가 안정화된 후 재실행했다. 구버전 Espresso의 입력 API 오류는 위 테스트 도구 갱신으로 해결했다.
- 화면 UI는 이번 기기에서 검증했다. 실제 계정 간 저장·공유·API 실패 처리는 서버 연동 단계에서 검증한다.
