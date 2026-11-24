"""Remove everything Glimpse created after the demo, then prove nothing is left (M5).

Without --yes this only reports what exists, so it is safe to run any time:

    python infra/teardown.py --stack glimpse-dev --region us-east-1
    python infra/teardown.py --stack glimpse-dev --region us-east-1 --yes

What --yes does, in order (a versioned bucket and Collections made at run time
would otherwise block or outlive `sam delete`):
  1. delete every object version and delete marker in the photo bucket
  2. delete every Rekognition Collection named <prefix>-*
  3. delete the CloudFormation stack and wait for it
  4. check again: stack, bucket, table, queues, user pool, log groups, Collections
"""

import argparse
import sys

import boto3
from botocore.exceptions import ClientError


def stack_info(cfn, stack):
    try:
        found = cfn.describe_stacks(StackName=stack)["Stacks"][0]
    except ClientError as error:
        if "does not exist" in str(error):
            return None
        raise
    outputs = {o["OutputKey"]: o["OutputValue"] for o in found.get("Outputs", [])}
    params = {p["ParameterKey"]: p.get("ParameterValue") for p in found.get("Parameters", [])}
    return {"status": found["StackStatus"], "outputs": outputs, "stage": params.get("Stage", "dev")}


def bucket_versions(s3, bucket):
    """Yield {Key, VersionId} for every version and delete marker; nothing if the bucket is gone."""
    try:
        for page in s3.get_paginator("list_object_versions").paginate(Bucket=bucket):
            for item in page.get("Versions", []) + page.get("DeleteMarkers", []):
                yield {"Key": item["Key"], "VersionId": item["VersionId"]}
    except ClientError as error:
        if error.response["Error"]["Code"] != "NoSuchBucket":
            raise


def collections(rek, prefix):
    found = []
    for page in rek.get_paginator("list_collections").paginate():
        found += [c for c in page["CollectionIds"] if c.startswith(prefix + "-")]
    return found


def leftovers(session, stack, prefix, bucket):
    """Everything with this stack's names that still exists."""
    left = []
    info = stack_info(session.client("cloudformation"), stack)
    if info:
        left.append(f"stack {stack} ({info['status']})")
    if bucket:
        try:
            session.client("s3").head_bucket(Bucket=bucket)
            left.append(f"bucket {bucket}")
        except ClientError:
            pass
    try:
        session.client("dynamodb").describe_table(TableName=prefix)
        left.append(f"table {prefix}")
    except ClientError:
        pass
    sqs = session.client("sqs")
    left += [f"queue {u}" for u in sqs.list_queues(QueueNamePrefix=prefix).get("QueueUrls", [])]
    pools = session.client("cognito-idp").list_user_pools(MaxResults=60)["UserPools"]
    left += [f"user pool {p['Name']}" for p in pools if p["Name"].startswith(prefix)]
    logs = session.client("logs")
    for log_prefix in (f"/aws/lambda/{stack}-", f"/aws/lambda/{prefix}-"):
        groups = logs.describe_log_groups(logGroupNamePrefix=log_prefix)["logGroups"]
        left += [f"log group {g['logGroupName']}" for g in groups]
    left += [f"collection {c}" for c in collections(session.client("rekognition"), prefix)]
    return sorted(set(left))


def main():
    parser = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    parser.add_argument("--stack", default="glimpse-dev")
    parser.add_argument("--region", required=True)
    parser.add_argument("--yes", action="store_true", help="actually delete (irreversible)")
    args = parser.parse_args()
    session = boto3.Session(region_name=args.region)
    cfn, s3, rek = session.client("cloudformation"), session.client("s3"), session.client("rekognition")

    info = stack_info(cfn, args.stack)
    prefix = f"glimpse-{info['stage']}" if info else args.stack
    bucket = info["outputs"].get("PhotoBucketName") if info else None
    versions = list(bucket_versions(s3, bucket)) if bucket else []
    found_collections = collections(rek, prefix)

    print(f"stack       {args.stack}: {info['status'] if info else 'not found'}")
    print(f"bucket      {bucket or '-'}: {len(versions)} object versions / delete markers")
    print(f"collections {len(found_collections)}: {', '.join(found_collections) or '-'}")

    if not args.yes:
        print("\nNothing deleted. Run again with --yes to remove all of the above.")
        return 0

    for start in range(0, len(versions), 1000):
        result = s3.delete_objects(Bucket=bucket, Delete={"Objects": versions[start:start + 1000], "Quiet": True})
        if result.get("Errors"):
            raise SystemExit(f"S3 delete failed: {result['Errors'][:3]}")
    print(f"deleted {len(versions)} object versions")

    for collection in found_collections:
        try:
            rek.delete_collection(CollectionId=collection)
        except rek.exceptions.ResourceNotFoundException:
            pass
    print(f"deleted {len(found_collections)} collections")

    if info:
        cfn.delete_stack(StackName=args.stack)
        print("deleting stack (a few minutes)...")
        cfn.get_waiter("stack_delete_complete").wait(StackName=args.stack,
                                                     WaiterConfig={"Delay": 15, "MaxAttempts": 80})

    left = leftovers(session, args.stack, prefix, bucket)
    if left:
        print("\nStill present:")
        for item in left:
            print(f"  {item}")
        return 1
    print("\nNothing left: stack, bucket, table, queues, user pool, log groups and collections are gone.")
    return 0


if __name__ == "__main__":
    sys.exit(main())
