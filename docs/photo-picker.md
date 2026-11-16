# 사진 선택과 미리보기

첫 구현 범위: Android 시스템 Photo Picker로 사진 한 장을 선택하고 화면에서 확인한다.

## 구현 위치

- `android/app/src/main/java/com/example/glimpse/ui/photo/PhotoPickerScreen.kt`: 선택, 로딩, 미리보기, 재선택과 지우기
- `android/app/src/main/java/com/example/glimpse/ui/photo/PhotoPreviewLoader.kt`: 백그라운드 디코딩, 긴 변 1600px 이하 미리보기, EXIF 방향 처리
- `android/app/src/main/res/values/strings.xml`: 한국어 화면 문구

사진 원본을 수정하거나 업로드하지 않는다. 미리보기 URI는 화면 회전 시 복원하며 앱을 새로 실행한 뒤의 영구 보관 기능은 포함하지 않는다. 권한이 만료되거나 사진이 손상된 경우 다른 사진을 선택하도록 안내한다.

갤러리 전체 읽기 권한은 추가하지 않는다. 기존 Activity 라이브러리의 `PickVisualMedia`를 사용하고 지원되지 않는 환경에서는 해당 계약의 파일 선택 대체 동작을 따른다. Android 7~8.1에서는 BitmapFactory와 EXIF 처리, Android 9 이상에서는 ImageDecoder를 사용한다.

## 실행과 확인

Android Studio에서 `android/` 폴더를 열고 연결된 기기로 앱을 실행한다. 가상 기기는 각자 PC의 Device Manager에서 생성한다. 특수 문자가 포함된 사용자 경로에서 에뮬레이터가 실행되지 않으면 별도 영문 경로를 사용할 수 있다.

1. 첫 화면에 Glimpse와 `사진 선택` 버튼, 빈 미리보기 영역이 표시된다.
2. 선택 버튼을 누르면 시스템 사진 선택기가 열린다.
3. 사진 한 장을 고르면 원본 비율을 유지한 미리보기와 파일명이 보인다.
4. 다시 선택 창을 열었다가 취소하면 기존 사진을 유지한다.
5. 다른 사진이나 같은 사진을 다시 선택할 수 있다.
6. 화면을 회전해도 선택 상태가 유지된다.
7. `선택 지우기`를 누르면 빈 화면으로 돌아간다.

## 자동 검증

프로젝트의 Gradle Wrapper를 사용한다.

```text
gradlew.bat :app:assembleDebug :app:lintDebug
gradlew.bat :app:connectedDebugAndroidTest -Pandroid.testInstrumentationRunnerArguments.class=com.example.glimpse.ui.photo.PhotoPreviewLoaderTest
```

검증 대상: 큰 사진 다운샘플링과 원본 유지, JPEG EXIF 90도 회전, 손상된 이미지 거절. 실제 Photo Picker 선택·취소·지우기와 화면 회전은 가상 기기에서 별도로 확인한다. API 24~27의 대체 디코딩은 해당 버전 기기에서도 추가 검증이 필요하다.

공식 참고: [Android Photo Picker](https://developer.android.com/training/data-storage/shared/photo-picker), [ImageDecoder](https://developer.android.com/reference/android/graphics/ImageDecoder).
