# 개발 환경 준비

팀원이 각자 PC에서 서버를 배포하고 앱을 실행하기까지의 순서다. 2026-11-21 Windows 11 + AWS Academy Learner Lab에서 실제로 확인한 내용이다.

## 1. 설치

| 도구 | 용도 | 설치 (PowerShell) |
| --- | --- | --- |
| Python 3.13 | 서버 테스트, SAM 빌드 | `winget install -e --id Python.Python.3.13` |
| AWS CLI v2 | AWS 로그인과 조회 | `winget install -e --id Amazon.AWSCLI` |
| AWS SAM CLI | 서버 배포 | `winget install -e --id Amazon.SAM-CLI` |
| Android Studio | 앱 빌드·에뮬레이터 | https://developer.android.com/studio |

설치 후 VS Code와 터미널을 완전히 닫았다가 다시 열어야 새 명령이 인식된다. `python --version`, `aws --version`, `sam --version`으로 확인한다.

## 2. Windows 사용자 폴더에 한글이 있을 때

`C:\Users\홍길동`처럼 사용자 폴더 이름에 한글이 있으면 다음 세 가지가 실패한다. 사용자 폴더 이름 자체를 바꾸는 것은 로그인과 설치된 프로그램을 망가뜨릴 수 있어 권하지 않는다.

| 증상 | 원인 | 해결 |
| --- | --- | --- |
| Sync 오류 `Your project path contains non-ASCII characters` | 프로젝트 경로에 한글 | 저장소를 `D:\Projects`처럼 영문 경로에 clone |
| 빌드 오류 `Could not connect to Kotlin compile daemon` | Kotlin 데몬이 사용자 폴더 경로를 깨진 문자로 받음 | `%USERPROFILE%\.gradle\gradle.properties`에 `kotlin.compiler.execution.strategy=in-process` 추가 |
| 에뮬레이터 `failed to connect within 5 minutes`, 창 없이 멈춤 | 가상 기기 경로(`%USERPROFILE%\.android\avd`)가 깨짐 | 사용자 환경 변수 `ANDROID_AVD_HOME=D:\AndroidAVD` 설정 후 Android Studio 재시작, 가상 기기를 새로 만들거나 그 폴더로 옮김 |

두 번째와 세 번째 설정은 각자 PC에만 두고 저장소에는 넣지 않는다.

## 3. AWS 로그인

### AWS Academy Learner Lab

1. Learner Lab에서 **Start Lab**을 누르고 `AWS` 옆 표시가 초록색이 될 때까지 기다린다.
2. **AWS Details → AWS CLI: Show**의 내용을 `%USERPROFILE%\.aws\credentials` 파일에 붙여 넣는다. 메모장이 `.txt`를 붙이면 `Rename-Item "$env:USERPROFILE\.aws\credentials.txt" credentials`로 이름을 고친다.
3. `aws configure set region us-east-1` 후 `aws sts get-caller-identity`에 `voclabs`가 보이면 된다.

키는 세션이 끝나면 만료되므로 새 세션마다 2번을 반복한다. 키는 저장소, 채팅, 캡처에 올리지 않는다.

### 개인 AWS 계정

루트 계정 키를 쓰지 않는다. 루트에 MFA를 켜고 IAM 사용자를 만들어 `aws configure`로 로그인한다. 리전 기본값은 `ap-northeast-2`다.

## 4. 서버 배포

[infra/README.md](../infra/README.md)를 따른다. Learner Lab은 `--config-env learnerlab`을 붙인다.

```powershell
cd infra
sam validate --config-env learnerlab
sam build
sam deploy --config-env learnerlab
```

끝에 나오는 `ApiUrl`, `UserPoolClientId`는 앱 설정에 쓴다. 비밀 값이 아니다.

## 5. 앱 실행

1. `android/local.properties`에 배포 값을 넣는다. 이 파일은 커밋하지 않는다.

   ```properties
   glimpse.apiBaseUrl=https://xxxx.execute-api.us-east-1.amazonaws.com/v1
   glimpse.cognitoRegion=us-east-1
   glimpse.cognitoClientId=xxxx
   ```

2. Android Studio에서 `android` 폴더를 열고 Sync 후 실행한다. 로그인 화면이 나오면 서버 모드다. 값이 비어 있으면 미리보기 모드로 실행된다.
3. 가입 인증 메일은 Cognito 기본 발송이라 스팸함으로 갈 수 있고 하루 발송량이 적다. Gmail은 `이름+a@gmail.com`, `이름+b@gmail.com`처럼 한 메일함으로 계정 여러 개를 만들 수 있다.

### 에뮬레이터에 테스트 사진 넣기

새 가상 기기는 갤러리가 비어 있다. JPG/PNG 파일을 에뮬레이터 화면에 끌어다 놓거나, 아래처럼 넣는다.

```powershell
adb shell mkdir -p /sdcard/Pictures/GlimpseTest
adb push .\photo.jpg /sdcard/Pictures/GlimpseTest/
```

얼굴이 나온 사진은 촬영·분석에 동의한 팀원의 사진만 쓴다(설계서 19절).

## 6. 정리

검증이 끝나면 [infra/README.md](../infra/README.md)의 "정리"로 스택을 지운다. Learner Lab 예산을 넘기면 실습 환경이 막힐 수 있다.
