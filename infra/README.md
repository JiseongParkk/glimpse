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

`PhotosFunction`의 S3 권한은 `originals/*` 경로의 읽기와 업로드 URL 서명으로만 제한했다.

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

## 동작 확인 (smoke test)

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

S3 버킷에 버전이 남아 있으면 스택을 삭제할 수 없다. 모든 버전을 먼저 지운 뒤 스택을 삭제한다.

```powershell
$Bucket = aws cloudformation describe-stacks --stack-name glimpse-dev `
  --query "Stacks[0].Outputs[?OutputKey=='PhotoBucketName'].OutputValue" --output text
python -c "import boto3,sys; boto3.resource('s3').Bucket(sys.argv[1]).object_versions.delete()" $Bucket
sam delete --stack-name glimpse-dev
```

삭제 후 Cognito 사용자, DynamoDB 테이블, 로그 그룹도 함께 사라진다. 코드 롤백만으로는 데이터가 되돌아가지 않는다(설계서 20절).
