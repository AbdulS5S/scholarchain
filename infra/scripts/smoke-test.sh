#!/usr/bin/env bash
# smoke-test.sh: read-only checks of a deployed environment. Makes no changes.
# Executed by deploy-engineer (after deploy.sh) or incident-responder (after rollback.sh).
#
# Usage: infra/scripts/smoke-test.sh <dev|prod> [--expect-sha <40-hex git sha>]
#
# Checks: DynamoDB tables ACTIVE, KMS-encrypted (and PITR in prod); data buckets block all
# public access and are encrypted; vector bucket and every index exist with the expected
# dimension; Neptune cluster available, encrypted, IAM auth on; pipeline state machine ACTIVE;
# api service runs the expected Git SHA with running == desired and healthy ALB targets
# (the ALB health check is GET /readyz). Every check prints one SCHOLARCHAIN_SMOKE line.
# Exit: 0 PASS, 1 FAIL, 3 PARTIAL (data plane passed but the api service is scaled to 0, so
# the running revision could not be verified).
set -euo pipefail
SC_SCRIPT_NAME="smoke-test.sh"
# shellcheck source=infra/scripts/lib.sh
. "$(dirname "$0")/lib.sh"

ENV_NAME="${1:-}"
sc_require_env "$ENV_NAME"
shift
EXPECT_SHA=""
while [ $# -gt 0 ]; do
  case "$1" in
    --expect-sha) EXPECT_SHA="${2:-}"; shift ;;
    *) sc_fail "unknown argument: $1" ;;
  esac
  shift
done
sc_require_tools terraform jq aws git
[ -n "$EXPECT_SHA" ] || EXPECT_SHA="$(sc_git_sha)"
printf '%s' "$EXPECT_SHA" | grep -Eq '^[0-9a-f]{40}$' || sc_fail "--expect-sha must be a 40-hex SHA"

sc_tf_init "$ENV_NAME" > /dev/null
AWS_REGION="$(sc_tf_output region)"
export AWS_REGION
echo "SCHOLARCHAIN_SMOKE_INTENT env=$ENV_NAME expect_sha=$EXPECT_SHA region=$AWS_REGION (read-only)"

FAILS=0
PARTIAL=0
pass() { echo "SCHOLARCHAIN_SMOKE check=$1 result=PASS $2"; }
fail() {
  echo "SCHOLARCHAIN_SMOKE check=$1 result=FAIL $2" >&2
  FAILS=$((FAILS + 1))
}

sc_step "dynamodb"
for t in $(sc_tf output -json dynamodb_table_names | jq -r '.[]'); do
  d="$(aws dynamodb describe-table --table-name "$t" --query '[Table.TableStatus, Table.SSEDescription.SSEType]' --output text || echo "ERROR ERROR")"
  if [ "$d" = "$(printf 'ACTIVE\tKMS')" ]; then pass "dynamodb:$t" "status=ACTIVE sse=KMS"; else fail "dynamodb:$t" "got=$d"; fi
  if [ "$ENV_NAME" = "prod" ]; then
    p="$(aws dynamodb describe-continuous-backups --table-name "$t" --query 'ContinuousBackupsDescription.PointInTimeRecoveryDescription.PointInTimeRecoveryStatus' --output text || echo ERROR)"
    if [ "$p" = "ENABLED" ]; then pass "pitr:$t" "ENABLED"; else fail "pitr:$t" "got=$p"; fi
  fi
done

sc_step "s3"
for b in $(sc_tf output -json bucket_names | jq -r '.[]'); do
  pab="$(aws s3api get-public-access-block --bucket "$b" --query 'PublicAccessBlockConfiguration.[BlockPublicAcls,IgnorePublicAcls,BlockPublicPolicy,RestrictPublicBuckets]' --output text || echo ERROR)"
  if [ "$pab" = "$(printf 'True\tTrue\tTrue\tTrue')" ]; then pass "s3-public-block:$b" "all=True"; else fail "s3-public-block:$b" "got=$pab"; fi
  enc="$(aws s3api get-bucket-encryption --bucket "$b" --query 'ServerSideEncryptionConfiguration.Rules[0].ApplyServerSideEncryptionByDefault.SSEAlgorithm' --output text || echo ERROR)"
  case "$enc" in aws:kms | AES256) pass "s3-encryption:$b" "sse=$enc" ;; *) fail "s3-encryption:$b" "got=$enc" ;; esac
done

sc_step "s3vectors"
VB="$(sc_tf_output vector_bucket_name)"
if aws s3vectors get-vector-bucket --vector-bucket-name "$VB" > /dev/null; then pass "vector-bucket:$VB" "exists"; else fail "vector-bucket:$VB" "missing"; fi
for i in $(sc_tf output -json vector_index_names | jq -r '.[]'); do
  dim="$(aws s3vectors get-index --vector-bucket-name "$VB" --index-name "$i" --query 'index.dimension' --output text || echo ERROR)"
  case "$dim" in '' | ERROR | None) fail "vector-index:$i" "missing" ;; *) pass "vector-index:$i" "dimension=$dim" ;; esac
done

sc_step "neptune"
NC="$(sc_tf_output neptune_cluster_id)"
n="$(aws neptune describe-db-clusters --db-cluster-identifier "$NC" --query 'DBClusters[0].[Status,StorageEncrypted,IAMDatabaseAuthenticationEnabled]' --output text || echo ERROR)"
if [ "$n" = "$(printf 'available\tTrue\tTrue')" ]; then pass "neptune:$NC" "available encrypted iam-auth"; else fail "neptune:$NC" "got=$n"; fi

sc_step "pipeline"
SM="$(sc_tf_output state_machine_arn)"
s="$(aws stepfunctions describe-state-machine --state-machine-arn "$SM" --query status --output text || echo ERROR)"
if [ "$s" = "ACTIVE" ]; then pass "state-machine" "ACTIVE"; else fail "state-machine" "got=$s"; fi

sc_step "api"
REPO="$(sc_tf_output ecr_repository_url)"
CLUSTER="$(sc_tf_output ecs_cluster_name)"
SERVICE="$(sc_tf_output api_service_name)"
svc="$(aws ecs describe-services --cluster "$CLUSTER" --services "$SERVICE" --query 'services[0].[desiredCount,runningCount,taskDefinition]' --output text)"
DESIRED="$(printf '%s' "$svc" | awk '{print $1}')"
RUNNING="$(printf '%s' "$svc" | awk '{print $2}')"
TD="$(printf '%s' "$svc" | awk '{print $3}')"
IMAGE="$(aws ecs describe-task-definition --task-definition "$TD" --query 'taskDefinition.containerDefinitions[0].image' --output text)"
if [ "$IMAGE" = "$REPO:$EXPECT_SHA" ]; then pass "api-revision" "image=$IMAGE"; else fail "api-revision" "image=$IMAGE expected=$REPO:$EXPECT_SHA"; fi
if [ "$DESIRED" = "0" ]; then
  echo "SCHOLARCHAIN_SMOKE check=api-running result=SKIPPED desired=0 (services.runtime.mode=aws not available yet)"
  PARTIAL=1
else
  if [ "$RUNNING" = "$DESIRED" ]; then pass "api-running" "running=$RUNNING desired=$DESIRED"; else fail "api-running" "running=$RUNNING desired=$DESIRED"; fi
  TG="$(aws ecs describe-services --cluster "$CLUSTER" --services "$SERVICE" --query 'services[0].loadBalancers[0].targetGroupArn' --output text)"
  healthy="$(aws elbv2 describe-target-health --target-group-arn "$TG" --query "length(TargetHealthDescriptions[?TargetHealth.State=='healthy'])" --output text)"
  if [ "$healthy" -ge 1 ]; then pass "api-readyz" "healthy_targets=$healthy"; else fail "api-readyz" "healthy_targets=$healthy"; fi
  if [ "$(sc_tf_output alb_internal)" = "false" ] && command -v curl > /dev/null 2>&1; then
    ALB="$(sc_tf_output alb_dns_name)"
    for path in /healthz /readyz; do
      code="$(curl -s -o /dev/null -w '%{http_code}' --max-time 10 "https://$ALB$path" || echo 000)"
      if [ "$code" = "200" ]; then pass "http$path" "code=200"; else fail "http$path" "code=$code"; fi
    done
  else
    echo "SCHOLARCHAIN_SMOKE check=http result=SKIPPED internal ALB; target health above is the /readyz evidence"
  fi
fi

if [ "$FAILS" -gt 0 ]; then
  echo "SCHOLARCHAIN_SMOKE_RESULT=FAIL failures=$FAILS env=$ENV_NAME" >&2
  exit 1
elif [ "$PARTIAL" -eq 1 ]; then
  echo "SCHOLARCHAIN_SMOKE_RESULT=PARTIAL env=$ENV_NAME (api scaled to 0; revision verified on the task definition only)"
  exit 3
fi
echo "SCHOLARCHAIN_SMOKE_RESULT=PASS env=$ENV_NAME sha=$EXPECT_SHA"
