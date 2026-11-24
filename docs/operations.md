# 운영 안내: 작업 큐, DLQ, 정리

개발 스택 `glimpse-dev` 기준이다. 명령은 PowerShell에서 실행하며, Learner Lab이면 먼저 **AWS Details → AWS CLI** 키를 `~/.aws/credentials`에 넣는다([setup.md](setup.md)). 아래 `$stack`과 `$region`은 각자 환경에 맞게 바꾼다.

```powershell
$stack = "glimpse-dev"; $region = "us-east-1"
function Get-Output($key) {
  aws cloudformation describe-stacks --stack-name $stack --region $region `
    --query "Stacks[0].Outputs[?OutputKey=='$key'].OutputValue" --output text
}
```

## 작업이 흐르는 길

API가 상태 변경과 Job을 함께 기록하면 Dispatcher가 SQS(`glimpse-dev-jobs`)로 보내고 Worker가 처리한다. 자세한 규칙은 [backend/README.md](../backend/README.md#작업-전달과-삭제-m4)에 있다.

| Job 상태 | 뜻 | 할 일 |
| --- | --- | --- |
| `PENDING` / `DISPATCHED` | 큐로 가는 중 | 없음. 1분 안에 Dispatcher가 처리 |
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

1. 앱에서 소유자가 각 앨범을 **앨범 설정 → 앨범 삭제**로 지우거나, 그냥 스택을 통째로 지운다.
2. 스택 삭제 전에 버킷을 비워야 한다(버전 관리 버킷이라 모든 버전 삭제 필요):
   ```powershell
   $bucket = Get-Output PhotoBucketName
   python -c "import boto3; boto3.resource('s3').Bucket('$bucket').object_versions.delete()"
   ```
3. Rekognition Collection은 스택 밖에서 만들어졌으므로 따로 지운다:
   ```powershell
   aws rekognition list-collections --region $region --query "CollectionIds[?starts_with(@, 'glimpse-dev-')]" --output text |
     ForEach-Object { $_ -split "\s+" } | Where-Object { $_ } |
     ForEach-Object { aws rekognition delete-collection --collection-id $_ --region $region }
   ```
4. 스택 삭제: `sam delete --stack-name $stack --region $region`
5. 확인: `aws rekognition list-collections`, `aws s3 ls`, `aws cloudformation list-stacks --stack-status-filter DELETE_COMPLETE`에 남은 것이 없는지 본다.

## 비용

모두 사용량 과금이며 시연 규모에서는 대부분 프리 티어 안이다. 주의할 것은 Rekognition(사진 분석·검색 호출 수)과 Dispatcher의 1분 주기 실행(월 약 4만 3천 회, Lambda 프리 티어 안)이다. Learner Lab은 크레딧이 소진되면 계정이 멈추므로 시연이 끝나면 위 절차로 바로 지운다.
