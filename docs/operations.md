# 운영 안내: 작업 큐, DLQ, 정리

개발 스택 `glimpse-dev` 기준이다. 명령은 PowerShell에서 실행하며, Learner Lab이면 먼저 **AWS Details → AWS CLI** 키를 `~/.aws/credentials`에 넣는다([setup.md](setup.md)). 아래 `$stack`과 `$region`은 각자 환경에 맞게 바꾼다.

```powershell
$stack = "glimpse-dev"; $region = "us-east-1"
function Get-Output($key) {
  aws cloudformation describe-stacks --stack-name $stack --region $region `
    --query "Stacks[0].Outputs[?OutputKey=='$key'].OutputValue" --output text
}
```

## Learner Lab 세션을 다시 켰을 때

Lab 세션이 끝났다가 다시 켜지면 스택은 남아 있어도 아래 두 가지가 바뀌어 있을 수 있다(2026-12-06 확인). 둘 다 CloudFormation 기록과 실제 상태가 달라진 것이라 `sam deploy`가 "변경 없음"으로 보고 고쳐 주지 않는다.

| 증상 | 원인 | 확인 |
| --- | --- | --- |
| `sam deploy`가 `S3 Bucket does not exist`로 실패 | SAM이 코드를 올리는 버킷(`aws-sam-cli-managed-default` 스택의 `SourceBucket`)이 사라짐 | `aws s3api head-bucket --bucket <이름>` |
| 사진이 계속 `QUEUED`, 삭제한 앨범이 계속 `DELETING`, Job이 `DISPATCHED`에서 멈춤, smoke test의 Worker·AT-10·AT-12 항목만 실패 | Worker(SQS)와 Dispatcher(DynamoDB 스트림) 트리거가 `Disabled`로 바뀜. 메시지는 큐에 쌓여만 있다 | 아래 1번 |

세션을 켠 뒤 배포나 시연 전에 다음을 한 번 실행한다.

1. 트리거 상태 확인. 둘 다 `Enabled`여야 한다:
   ```powershell
   aws lambda list-event-source-mappings --region $region `
     --query "EventSourceMappings[?contains(FunctionArn, '$stack')].[FunctionArn, State]" --output text
   ```
2. `Disabled`가 있으면 다시 켠다. 켜지면 쌓여 있던 메시지를 바로 처리한다:
   ```powershell
   aws lambda list-event-source-mappings --region $region `
     --query "EventSourceMappings[?contains(FunctionArn, '$stack') && State=='Disabled'].UUID" --output text |
     ForEach-Object { $_ -split "\s+" } | Where-Object { $_ -and $_ -ne "None" } |
     ForEach-Object { aws lambda update-event-source-mapping --uuid $_ --enabled --region $region --query State --output text }
   ```
3. 배포할 때 버킷이 없다는 오류가 나면 같은 이름으로 다시 만든 뒤 `sam deploy`를 다시 실행한다:
   ```powershell
   $bucket = aws cloudformation describe-stacks --stack-name aws-sam-cli-managed-default --region $region `
     --query "Stacks[0].Outputs[?OutputKey=='SourceBucket'].OutputValue" --output text
   aws s3api create-bucket --bucket $bucket --region $region
   aws s3api put-bucket-versioning --bucket $bucket --versioning-configuration Status=Enabled
   aws s3api put-public-access-block --bucket $bucket --public-access-block-configuration `
     BlockPublicAcls=true,IgnorePublicAcls=true,BlockPublicPolicy=true,RestrictPublicBuckets=true
   ```
   `us-east-1`이 아닌 리전이면 `create-bucket`에 `--create-bucket-configuration LocationConstraint=$region`을 더한다.

## 작업이 흐르는 길

API가 상태 변경과 Job을 함께 기록하면 Dispatcher가 SQS(`glimpse-dev-jobs`)로 보내고 Worker가 처리한다. 자세한 규칙은 [backend/README.md](../backend/README.md#작업-전달과-삭제-m4)에 있다.

| Job 상태 | 뜻 | 할 일 |
| --- | --- | --- |
| `PENDING` / `DISPATCHED` | 큐로 가는 중 | 없음. 1분 안에 Dispatcher가 처리. 몇 분 넘게 그대로면 [트리거가 꺼졌는지](#learner-lab-세션을-다시-켰을-때) 확인 |
| `RUNNING` | Worker가 처리 중 | 없음. 리스가 끝나면 자동 재전달 |
| `RETRY_WAIT` | 일시 오류, 다시 시도 예정 | 없음. 원인은 `lastError` |
| `SUCCEEDED` / `FAILED` | 완료. `FAILED`는 이미지 자체 문제(재시도해도 같음) | 없음 |
| `DEAD` | 5번 모두 실패 | 아래 "DLQ" 절차 |

## 알람

| 알람 | 울리는 때 | 먼저 볼 것 |
| --- | --- | --- |
| `glimpse-dev-jobs-dlq-not-empty` | Job이 5번 모두 실패해 DLQ에 들어감 | Worker 로그의 `job_dead` |
| `glimpse-dev-jobs-delayed` | 큐에서 15분 넘게 기다린 메시지가 있음 | Worker 오류, Rekognition 제한 |
| `glimpse-dev-lambda-errors` | Worker·Dispatcher가 시간 초과나 예외로 끝남 | 두 함수의 로그 |

메일로 받으려면 배포할 때 `--parameter-overrides AlarmEmail=주소`를 더하고 받은 확인 메일의 링크를 누른다. 비우면 CloudWatch → 경보 화면에서만 보인다.

## DLQ

1. 실패한 Job 확인:
   ```powershell
   aws dynamodb scan --table-name glimpse-dev --region $region `
     --filter-expression "begins_with(PK, :j) AND #s = :d" `
     --expression-attribute-names '{\"#s\":\"status\"}' `
     --expression-attribute-values '{\":j\":{\"S\":\"JOB#\"},\":d\":{\"S\":\"DEAD\"}}' `
     --query "Items[].[jobId.S, type.S, lastError.S]" --output table
   ```
2. 원인을 고친 뒤(권한, 서비스 제한 등) Job을 다시 열고 Dispatcher를 바로 실행:
   ```powershell
   $job = "index-photo-...-1"   # 1번에서 확인한 jobId
   aws dynamodb update-item --table-name glimpse-dev --region $region `
     --key "{\`"PK\`":{\`"S\`":\`"JOB#$job\`"},\`"SK\`":{\`"S\`":\`"META\`"}}" `
     --update-expression "SET #s = :p, attemptCount = :z" `
     --expression-attribute-names '{\"#s\":\"status\"}' `
     --expression-attribute-values '{\":p\":{\"S\":\"PENDING\"},\":z\":{\"N\":\"0\"}}'
   aws lambda invoke --function-name (Get-Output DispatcherFunctionName) --region $region `
     --cli-binary-format raw-in-base64-out --payload '{\"task\":\"sweepJobs\"}' out.json
   ```
   `INDEX_PHOTO`가 `DEAD`였다면 사진은 이미 `FAILED`라서 다시 분석하지 않는다. 그 사진은 지우고 다시 올리는 것이 간단하다. 삭제 Job(`DELETE_PHOTO`, `DELETE_ALBUM`)은 대상이 계속 `DELETING`이라 위 방법으로 다시 실행하면 된다.
3. DLQ 메시지 비우기(Job 상태는 DynamoDB에 있으므로 메시지는 알람 표시용일 뿐이다):
   ```powershell
   aws sqs purge-queue --queue-url (Get-Output JobDeadLetterQueueUrl) --region $region
   ```

## 시연 후 전체 삭제 (M5)

설계서 19절 제안대로 시연이 끝나면 모든 데이터를 지운다.

버전 관리 버킷의 모든 버전과 실행 중에 만든 Rekognition Collection은 `sam delete`만으로 지워지지 않는다. [infra/teardown.py](../infra/teardown.py)가 순서대로 처리하고 확인까지 한다.

1. 먼저 무엇이 있는지 본다(삭제하지 않음):
   ```powershell
   python infra\teardown.py --stack $stack --region $region
   ```
2. 팀원과 시연 종료를 확인한 뒤 삭제한다. 되돌릴 수 없다:
   ```powershell
   python infra\teardown.py --stack $stack --region $region --yes
   ```
   S3 모든 버전·삭제 마커 → Collection → 스택 순으로 지우고, 스택·버킷·테이블·큐·사용자 풀·로그 그룹·Collection이 모두 없으면 `Nothing left`를 출력한다. 하나라도 남으면 목록을 보여 주고 1로 끝난다.
3. 다시 시연하려면 `sam deploy`부터 새로 한다. 사용자 풀이 새로 만들어지므로 앱의 `glimpse.cognitoClientId`와 API 주소를 바꾸고 계정을 다시 만든다.

## 비용

모두 사용량 과금이며 시연 규모에서는 대부분 프리 티어 안이다. 주의할 것은 Rekognition(사진 분석·검색 호출 수)과 Dispatcher의 1분 주기 실행(월 약 4만 3천 회, Lambda 프리 티어 안)이다. Learner Lab은 크레딧이 소진되면 계정이 멈추므로 시연이 끝나면 위 절차로 바로 지운다.

### 비용 통제 (설계서 20절)

| 장치 | 설정 | 위치 |
| --- | --- | --- |
| 예산 | 계정 월 `MonthlyBudgetUsd`(기본 10달러). `AlarmEmail`이 있으면 실제 80%, 예상 100%에 메일. 0이면 만들지 않음 | `CostBudget` |
| API 제한 | 초당 10건, 순간 20건 | `HttpApi` 기본 경로 설정 |
| Worker 동시 실행 | SQS 이벤트 최대 동시 5개(Rekognition 호출량 제한) | `WorkerFunction` 이벤트 |
| 로그 보관 | 모든 함수 14일 | `*LogGroup` |

예산은 알림만 보내고 사용을 멈추지 않는다. Worker는 SQS 최대 동시 실행 5로 이미 묶여 있어 예약 동시 실행을 따로 두지 않았다. API 함수는 API 제한이 호출 수를 막는다.

### 실제 사용량 (2026-11-24, Cost Explorer)

11월 1~24일 계정 전체 약 0.28달러. 그중 Glimpse 스택(Lambda, API Gateway, DynamoDB, S3, Rekognition, CloudWatch, KMS)은 0.01달러 미만이다(Rekognition 0.005, S3 0.0012, CloudWatch 0.0015). 나머지 EC2·VPC·EFS 0.26달러는 이 계정의 다른 실습에서 나온 것으로 Glimpse와 무관하며, 확인 시점에 실행 중인 인스턴스·볼륨은 없었다.

```powershell
aws ce get-cost-and-usage --time-period Start=2026-11-01,End=2026-11-25 --granularity MONTHLY `
  --metrics UnblendedCost --group-by Type=DIMENSION,Key=SERVICE --region us-east-1 `
  --query "ResultsByTime[0].Groups[].[Keys[0],Metrics.UnblendedCost.Amount]" --output text
```
