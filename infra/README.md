# Glimpse infra

AWS SAM 템플릿([template.yaml](template.yaml))으로 개발 환경 하나(`glimpse-dev`)를 배포한다.

## M1 리소스

| 리소스 | 설정 |
| --- | --- |
| Cognito User Pool / App Client | 이메일 로그인, 클라이언트 비밀 키 없음, access token 60분 |
| HTTP API (`/v1`) | Cognito JWT 검증, 기본 요청 제한 초당 10건·버스트 20 |
| Lambda 2개 | `AlbumsFunction`, `PhotosFunction` (Python 3.13, arm64), 로그 14일 보관 |
| DynamoDB `glimpse-dev` | 온디맨드, 단일 테이블 + `GSI1`(사용자별 앨범) |
| S3 사진 버킷 | 비공개, 버전 관리, SSE-S3 암호화, HTTPS 외 접근 거부 |

일반 계정에서는 함수마다 역할(`AlbumsRole`, `PhotosRole`)을 만들고 필요한 테이블·버킷 경로만 허용한다. `PhotosFunction`의 S3 권한은 `originals/*` 경로의 읽기와 업로드 URL 서명으로만 제한했다. Learner Lab에서는 새 역할을 만들 수 없어 두 함수가 `LabRole`을 함께 쓴다. 이 경우 권한은 `LabRole`의 범위를 따르므로 함수별 최소 권한은 적용되지 않는다.

## 준비

- [AWS CLI](https://docs.aws.amazon.com/cli/latest/userguide/getting-started-install.html), [SAM CLI](https://docs.aws.amazon.com/serverless-application-model/latest/developerguide/install-sam-cli.html), Python 3.13
- 각자 개인 IAM 사용자 또는 SSO의 **임시 자격 증명**으로 로그인한다. 액세스 키를 저장소나 앱에 넣지 않는다.
- 리전 기본값은 `ap-northeast-2`(서울)다. 수업 계정에서 다른 리전을 써야 하면 `samconfig.toml`의 `region`을 바꾼다.
- 처음 배포하기 전에 AWS Budgets에서 월 예산 알림을 만든다.

## 배포

```powershell
cd infra
sam validate
sam build
sam deploy
```

`sam deploy`는 변경 내용을 보여 주고 확인을 받은 뒤 적용한다. 끝나면 출력되는 `ApiUrl`, `UserPoolId`, `UserPoolClientId`를 팀에 공유한다. 이 값들은 비밀이 아니다.

### AWS Academy Learner Lab에서 배포

Learner Lab은 `us-east-1`·`us-west-2` 리전만 쓸 수 있고 IAM 역할을 새로 만들 수 없다. `samconfig.toml`의 `learnerlab` 설정이 리전을 `us-east-1`로, 함수 역할을 `LabRole`로 맞춘다.

1. Learner Lab에서 **Start Lab**을 누르고 `AWS` 옆 표시가 초록색이 될 때까지 기다린다.
2. **AWS Details → AWS CLI: Show**의 내용을 `%USERPROFILE%\.aws\credentials`에 붙여 넣는다. 이 키는 세션이 끝나면 만료되므로 새 세션마다 다시 붙여 넣는다. 저장소나 채팅에 올리지 않는다.
3. `aws sts get-caller-identity`로 로그인을 확인한다.
4. 배포한다.

```powershell
cd infra
sam validate --config-env learnerlab
sam build
sam deploy --config-env learnerlab
```

- 사용하는 서비스(Cognito, API Gateway HTTP API, Lambda, DynamoDB, S3, CloudWatch Logs)가 Learner Lab Readme의 **Service usage and other restrictions**에 허용돼 있는지 먼저 확인한다. M3에는 Rekognition도 필요하다.
- Learner Lab 예산(50달러)을 넘기면 실습 환경이 막힐 수 있다. 검증이 끝나면 아래 "정리"로 스택을 지운다.
- 이후 `aws` 명령에도 `--region us-east-1`을 붙이거나 `aws configure set region us-east-1`로 기본 리전을 맞춘다.

## 동작 확인 (smoke test)

### 자동 확인 스크립트

[smoke_test.py](smoke_test.py)는 배포된 API에 두 계정으로 M1~M4 흐름 37개를 확인한다. 토큰 검사(401), 앨범 생성, 초대·참여, 업로드·확정·원본 체크섬, Worker 분석 완료, 얼굴 등록 검사·검색·철회, 5MB·형식 거절, 나가기 후 차단, 폐기한 링크 거절, 사진·앨범 삭제가 포함된다. 사진은 사람이 없거나 촬영·분석에 동의한 사람만 나온 것을 쓴다. 기본은 Python 표준 라이브러리만 쓴다.

`--verify-cleanup glimpse-dev`를 붙이면 AWS 키로 서버 쪽도 7개 더 확인한다(AT-10, AT-12): 앨범 삭제 Job이 끝날 때까지 기다린 뒤 기록·S3 모든 버전·Collection·초대가 남지 않았는지, 모든 Job이 `SUCCEEDED`인지, DLQ가 비었는지 본다. 이때는 boto3가 필요하다.

메일을 보내지 않는 테스트 계정 두 개를 만든다(관리자 권한 필요). 비밀번호는 8자 이상, 소문자와 숫자를 포함한다.

```powershell
$Pool = "us-east-1_xxxx"
foreach ($n in 'a','b') {
  aws cognito-idp admin-create-user --user-pool-id $Pool --username "glimpse-smoke-$n@example.com" `
    --user-attributes Name=email,Value="glimpse-smoke-$n@example.com" Name=email_verified,Value=true --message-action SUPPRESS
  aws cognito-idp admin-set-user-password --user-pool-id $Pool --username "glimpse-smoke-$n@example.com" `
    --password "<비밀번호>" --permanent
}
```

계정 정보는 환경 변수로만 넘긴다. 사진은 5MB 이하 JPEG이면 된다.

```powershell
$env:GLIMPSE_SMOKE_A_EMAIL = "glimpse-smoke-a@example.com"; $env:GLIMPSE_SMOKE_A_PASSWORD = "<비밀번호>"
$env:GLIMPSE_SMOKE_B_EMAIL = "glimpse-smoke-b@example.com"; $env:GLIMPSE_SMOKE_B_PASSWORD = "<비밀번호>"
python infra\smoke_test.py --api $Api --region us-east-1 --client-id $Client --photo .\photo.jpg --verify-cleanup glimpse-dev
```

만든 앨범은 마지막에 스스로 삭제한다. 2026-11-24 Learner Lab 배포에서 44/44 통과했다(사람이 없는 사진: 분석 NO_FACE, 등록 NO_FACE_FOUND). 결과는 [docs/acceptance-tests.md](../docs/acceptance-tests.md)에 정리했다.

### 수동 확인

PowerShell 예시다. `$Pool`, `$Client`, `$Api`는 배포 출력값으로 바꾼다.

```powershell
$Pool = "ap-northeast-2_xxxx"; $Client = "xxxx"; $Api = "https://xxxx.execute-api.ap-northeast-2.amazonaws.com/v1"

# 테스트 계정 만들기 (관리자 확인으로 이메일 인증 생략)
aws cognito-idp sign-up --client-id $Client --username test-a@example.com --password "Glimpse123"
aws cognito-idp admin-confirm-sign-up --user-pool-id $Pool --username test-a@example.com

# access token 받기
$Token = aws cognito-idp initiate-auth --client-id $Client --auth-flow USER_PASSWORD_AUTH `
  --auth-parameters USERNAME=test-a@example.com,PASSWORD=Glimpse123 `
  --query "AuthenticationResult.AccessToken" --output text
$H = @{ Authorization = "Bearer $Token" }

# 앨범 만들기
$Album = Invoke-RestMethod -Method Post -Uri "$Api/albums" -Headers $H -ContentType "application/json" `
  -Body '{"title":"smoke test","requestId":"smoke-album-0001"}'

# 사진 업로드 → 확정 → 목록
$File = "C:\path\to\test.jpg"
$Sha = [Convert]::ToBase64String([Security.Cryptography.SHA256]::Create().ComputeHash([IO.File]::ReadAllBytes($File)))
$Body = @{ fileName = "test.jpg"; mimeType = "image/jpeg"; byteSize = (Get-Item $File).Length;
           checksumSha256 = $Sha; requestId = "smoke-photo-0001" } | ConvertTo-Json
$Up = Invoke-RestMethod -Method Post -Uri "$Api/albums/$($Album.albumId)/photos/uploads" -Headers $H `
  -ContentType "application/json" -Body $Body
Invoke-WebRequest -Method Put -Uri $Up.uploadUrl -InFile $File -ContentType "image/jpeg" | Out-Null
Invoke-RestMethod -Method Post -Uri "$Api/albums/$($Album.albumId)/photos/$($Up.photoId)/complete" -Headers $H `
  -ContentType "application/json" -Body '{"requestId":"smoke-complete-0001"}'
Invoke-RestMethod -Uri "$Api/albums/$($Album.albumId)/photos" -Headers $H
```

두 번째 계정(test-b)으로 같은 앨범의 목록이나 다운로드를 요청하면 404가 나와야 한다. 토큰 없이 요청하면 401이 나와야 한다.

## 정리

S3 버킷에 버전이 남아 있으면 스택을 삭제할 수 없고, Rekognition Collection은 실행 중에 만들어져 스택이 지우지 않는다. [teardown.py](teardown.py)가 둘을 먼저 지우고 스택을 삭제한 뒤, 남은 것이 없는지 확인한다.

```powershell
python infra\teardown.py --stack glimpse-dev --region us-east-1        # 무엇이 있는지 보기만 함
python infra\teardown.py --stack glimpse-dev --region us-east-1 --yes  # 실제 삭제(되돌릴 수 없음)
```

마지막에 스택·버킷·테이블·큐·사용자 풀·로그 그룹·Collection이 모두 없으면 `Nothing left`를 출력한다. Cognito 사용자도 함께 사라진다. 코드 롤백만으로는 데이터가 되돌아가지 않는다(설계서 20절).
