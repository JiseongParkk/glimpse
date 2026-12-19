# Glimpse

AWS 얼굴 인식 기반 공동 사진 앨범 서비스 (클라우드 수업 팀 프로젝트).

## 현재 구현

- Kotlin / Jetpack Compose Android 앱 초기 구성
- 시스템 Photo Picker로 사진 한 장 선택·미리보기·재선택·지우기
- 내 앨범 목록, 이름 입력·생성, 앨범 상세와 사진 미리보기 화면 이동
- 입력 검증, 작성 취소 확인, 화면 상태 복원

현재 앨범은 화면 확인용 임시 데이터다. 로그인, 서버 저장·공유, 사진 업로드, 얼굴 검색은 아직 연결하지 않았다.

## 실행

1. 이 저장소를 복제한 뒤 Android Studio에서 **android 폴더**를 연다.
2. SDK Manager에서 Android SDK 37을 준비하고 Gradle Sync를 완료한다. SDK 경로는 각자 PC의 `android/local.properties`로 설정하며 커밋하지 않는다.
3. Gradle Wrapper 9.6.0을 사용한다. 공유된 daemon 설정은 JDK 25이며 첫 실행 시 toolchain을 다운로드할 수 있다.
4. Android 7.0(API 24) 이상 기기 또는 에뮬레이터에서 app을 실행한다.

```powershell
cd android
.\gradlew.bat :app:assembleDebug :app:lintDebug
.\gradlew.bat :app:connectedDebugAndroidTest
```

macOS/Linux는 `./gradlew`를 사용한다. 첫 빌드에는 의존성 다운로드를 위한 인터넷 연결이 필요하다.

검증: 앱·테스트 APK 빌드 및 Lint 성공, API 37 에뮬레이터에서 사진 처리와 앨범 흐름 테스트 6개 통과. 하위 API에서의 추가 기기 검증은 남아 있다.

## 폴더

| 폴더 | 역할 |
| --- | --- |
| android | Android 앱과 자동 테스트 |
| backend | 서버 API 및 백그라운드 작업 |
| infra | AWS 인프라와 배포 설정 |
| docs | 설계, 기능 설명, 검증 기록 |

[사진 선택 기능](docs/photo-picker.md) · [앨범 화면 기능](docs/albums-ui.md)

## 팀 작업 규칙

기능 브랜치에서 작업하고 PR로 main에 반영한다. **작성자 외 팀원 1명 이상의 Approve를 받은 뒤 병합한다.** 검토 뒤 코드가 바뀌면 다시 확인을 받는다. PR에는 동작 변화, 검증 결과, 남은 작업을 적는다.

현재 비공개 저장소의 요금제에서는 GitHub 브랜치 보호 기능이 제한되어 이 규칙을 시스템으로 강제하지 못한다. 팀원이 승인 여부를 확인하고 병합한다.

빌드 결과, 개인 IDE 설정, SDK 경로, AWS 키와 서명 키는 저장소에 올리지 않는다.
