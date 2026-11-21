# 앱 로그인과 사진 업로드 (M1)

설계서 S01·S03·S04, FR-01·FR-04·FR-05의 첫 연결이다. 서버 계약은 [backend/README.md](../backend/README.md)를 따른다.

## 서버 모드로 실행하기

1. `infra/`를 배포하고 출력값 `ApiUrl`, `UserPoolClientId`를 받는다([infra/README.md](../infra/README.md)).
2. `android/local.properties`에 아래 세 줄을 추가한다. 이 파일은 커밋하지 않는다. 값은 비밀이 아니지만 PC마다 다를 수 있다.

   ```properties
   glimpse.apiBaseUrl=https://xxxx.execute-api.ap-northeast-2.amazonaws.com/v1
   glimpse.cognitoRegion=ap-northeast-2
   glimpse.cognitoClientId=xxxx
   ```

3. Gradle Sync 후 앱을 실행한다. 로그인 화면이 나오면 서버 모드다.
4. 계정은 `infra/README.md`의 `sign-up`·`admin-confirm-sign-up` 명령으로 만든다.

세 값 중 하나라도 비어 있으면 앱은 기존 미리보기 모드로 동작한다. 앨범은 메모리에만 있고 업로드 버튼 대신 사진 미리보기만 제공한다. 기기 테스트(`AlbumsFlowTest`)는 이 모드를 사용한다.

## 동작

| 화면 | 동작 |
| --- | --- |
| 로그인 | 이메일·비밀번호로 Cognito 로그인. 오류는 잘못된 비밀번호, 미인증 계정, 네트워크 문제를 구분해 표시 |
| 내 앨범 | `GET /albums` 결과, 앨범 만들기, 로그아웃 |
| 앨범 상세 | 확정된 사진 썸네일과 상태(분석 대기·분석 중·검색 가능·얼굴 없음·분석 실패), 새로고침 |
| 사진 올리기 | 사진 선택 → JPEG/PNG·5MB 확인 → URL 요청 → S3 PUT → 확정. 단계별 진행과 실패 시 다시 시도 |

- 토큰은 메모리에만 있다. 앱을 다시 실행하면 다시 로그인한다. 로그아웃하면 토큰과 썸네일 캐시를 지운다.
- 같은 사진 선택의 재시도는 같은 requestId를 쓰므로 사진이 두 장 생기지 않는다. 새 사진을 고르면 새 requestId를 쓴다.
- 표시 URL은 1분 뒤 만료된다. 받은 썸네일은 로그아웃 전까지 메모리에 보관하고, 만료 후에는 새로고침으로 다시 받는다.

## 다음 단계로 남긴 것

- 가입·비밀번호 찾기 화면, SRP 또는 Hosted UI로 로그인 방식 전환
- 토큰 안전 저장(재실행 후 로그인 유지)
- 업로드 중 앱이 종료된 경우 이어서 확정하기
- 사진 원본의 위치 정보(EXIF) 처리 방침
- 100장 넘는 목록의 페이지 넘기기, 사진 상세·다운로드 화면(S06)

## 검증

- CI(`.github/workflows/android.yml`): 빌드, JVM 단위 테스트 20개(로그인·API 호출·토큰 갱신·업로드 순서·파일 규칙), Lint, 테스트 APK
- 기기: `gradlew.bat :app:connectedDebugAndroidTest`
- 배포 후 수동 확인: 로그인 → 앨범 생성 → 사진 업로드 → 앱 재실행·재로그인 → 같은 사진 표시. 다른 계정에서는 그 앨범이 보이지 않아야 한다.
