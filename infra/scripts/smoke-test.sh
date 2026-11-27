#!/usr/bin/env bash
# smoke-test.sh: read-only checks of a deployed environment plus a bounded API exercise.
# Executed by deploy-engineer (after deploy.sh) or incident-responder (after rollback.sh).
#
# Usage: infra/scripts/smoke-test.sh <dev|prod> [--expect-sha <40-hex git sha>]
#          [--api-url https://<host>] [--api-key-file <path>] [--question "<collaboration question>"]
#
# Infrastructure checks (read-only AWS calls, each bounded and retried): DynamoDB tables
# ACTIVE, KMS-encrypted (and PITR in prod); data buckets block all public access and are
# encrypted; vector bucket and every index exist; Neptune cluster available, encrypted, IAM auth
# on; pipeline state machine ACTIVE; api service runs the expected Git SHA with running ==
# desired and healthy ALB targets (the ALB health check is GET /readyz).
#
# API checks (need a reachable endpoint: a public ALB, or --api-url for an internal ALB through
# a tunnel the human opens; and --api-key-file, a file holding one API key with the query
# scope, created by the human from Secrets Manager; the key is sent with curl -H @file and is
# never printed):
#   http-healthz      GET /healthz -> 200, status ok
#   http-readyz       GET /readyz -> 200
#   query             POST /v1/query {question, mode: sync, constraints.timeoutMs} with an
#                     Idempotency-Key -> 200, schema query-response.v1, >= 1 claim with evidence
#                     (the "bounded collaboration query"; curl --max-time and timeoutMs bound it)
#   evidence          GET /v1/evidence/<first evidence id of the first evidenced claim> -> 200
#   idempotency       the same POST and key again -> 200, Idempotent-Replayed: true, same queryId
#   error-unauth      POST /v1/query without Authorization -> 401 (expected error path)
#   error-invalid     POST /v1/query with an unknown field -> 400 (expected error path)
# Every check prints one SCHOLARCHAIN_SMOKE line. Response bodies are not printed (only ids,
# status codes, and counts).
# Environment: AWS credentials (read-only is enough), SCHOLARCHAIN_AWS_TIMEOUT,
#   SCHOLARCHAIN_SMOKE_HTTP_TIMEOUT (s, default 30; query uses 2x).
# Exit: 0 PASS (infrastructure and API checks all passed); 1 FAIL; 2 usage; 3 PARTIAL (the api
#   service is scaled to 0, or no reachable endpoint/key/question was given, so the API checks
#   did not run; PARTIAL never satisfies the deployment gate).
set -euo pipefail
SC_SCRIPT_NAME="smoke-test.sh"
# shellcheck source=infra/scripts/lib.sh
. "$(dirname "$0")/lib.sh"

ENV_NAME="${1:-}"
sc_require_env "$ENV_NAME"
shift
EXPECT_SHA="" API_URL="" KEY_FILE="" QUESTION=""
while [ $# -gt 0 ]; do
  case "$1" in
    --expect-sha) EXPECT_SHA="${2:-}"; shift ;;
    --api-url) API_URL="${2:-}"; shift ;;
    --api-key-file) KEY_FILE="${2:-}"; shift ;;
    --question) QUESTION="${2:-}"; shift ;;
    -h | --help) sc_help ;;
    *) sc_usage "unknown argument: $1" ;;
  esac
  shift
done
sc_require_tools terraform jq aws git curl
[ -n "$EXPECT_SHA" ] || EXPECT_SHA="$(sc_git_sha)"
printf '%s' "$EXPECT_SHA" | grep -Eq '^[0-9a-f]{40}$' || sc_usage "--expect-sha must be a 40-hex SHA"
[ -z "$API_URL" ] || printf '%s' "$API_URL" | grep -Eq '^https?://[A-Za-z0-9.:-]+$' || sc_usage "--api-url must be http(s)://host[:port] with no path"
[ -z "$KEY_FILE" ] || [ -r "$KEY_FILE" ] || sc_usage "--api-key-file is not readable"
HTTP_TIMEOUT="${SCHOLARCHAIN_SMOKE_HTTP_TIMEOUT:-30}"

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

# ---------------------------------------------------------------- API checks
# http <name> <method> <path> <auth yes|no> [body] [idempotency key]; sets HTTP_CODE, HTTP_BODY
# (file), HTTP_HEADERS (file). Bodies stay in private temp files and are not printed.
http() {
  local name="$1" method="$2" path="$3" auth="$4" body="${5:-}" key="${6:-}" max="$HTTP_TIMEOUT"
  HTTP_BODY="$API_TMP/$name.body"
  HTTP_HEADERS="$API_TMP/$name.headers"
  local args=(-sS -o "$HTTP_BODY" -D "$HTTP_HEADERS" -w '%{http_code}' -X "$method" --max-time "$max")
  [ "$auth" = no ] || args+=(-H "@$API_TMP/auth.header")
  [ -z "$key" ] || args+=(-H "Idempotency-Key: $key")
  if [ -n "$body" ]; then
    args+=(-H 'Content-Type: application/json' --data-binary "$body")
    [ "$method" != POST ] || args+=(--max-time $((max * 2)))
  fi
  HTTP_CODE="$(curl "${args[@]}" "$API_URL$path" 2> "$API_TMP/$name.err" || echo 000)"
}

header_value() {
  tr -d '\r' < "$HTTP_HEADERS" | awk -v k="$(printf '%s' "$1" | tr '[:upper:]' '[:lower:]')" -F': ' 'tolower($1) == k {print $2}' | tail -n 1
}

api_checks() {
  API_TMP="$(mktemp -d "${TMPDIR:-/tmp}/scholarchain-smoke.XXXXXX")"
  sc_register_temp "$API_TMP"
  chmod 700 "$API_TMP"
  # The key never appears on a command line or in output.
  { printf 'Authorization: Bearer '; tr -d '\r\n' < "$KEY_FILE"; printf '\n'; } > "$API_TMP/auth.header"
  chmod 600 "$API_TMP/auth.header"
  echo "SCHOLARCHAIN_SMOKE_API endpoint=$API_URL question_chars=${#QUESTION} http_timeout=${HTTP_TIMEOUT}s"

  sc_step "api-health"
  http healthz GET /healthz no
  if [ "$HTTP_CODE" = 200 ] && [ "$(jq -r '.status // empty' "$HTTP_BODY" 2> /dev/null)" = ok ]; then pass http-healthz "code=200"; else fail http-healthz "code=$HTTP_CODE"; fi
  http readyz GET /readyz no
  if [ "$HTTP_CODE" = 200 ]; then pass http-readyz "code=200"; else fail http-readyz "code=$HTTP_CODE"; fi

  sc_step "api-query"
  local key qbody qid claims eid
  key="smoke-${EXPECT_SHA:0:12}-$(date -u +%Y%m%dT%H%M%SZ)"
  qbody="$(jq -c -n --arg q "$QUESTION" --argjson t $((HTTP_TIMEOUT * 1000)) '{question: $q, mode: "sync", constraints: {timeoutMs: $t}}')"
  http query POST /v1/query yes "$qbody" "$key"
  qid="$(jq -r '.queryId // empty' "$HTTP_BODY" 2> /dev/null || true)"
  claims="$(jq -r '[.claims[]? | select((.evidenceIds // []) | length > 0)] | length' "$HTTP_BODY" 2> /dev/null || echo 0)"
  eid="$(jq -r '[.claims[]? | select((.evidenceIds // []) | length > 0)][0].evidenceIds[0] // empty' "$HTTP_BODY" 2> /dev/null || true)"
  if [ "$HTTP_CODE" = 200 ] && [ "$(jq -r '.schema // empty' "$HTTP_BODY" 2> /dev/null)" = query-response.v1 ] && [ "$claims" -ge 1 ] && [ -n "$eid" ]; then
    pass query "code=200 query_id=$qid status=$(jq -r '.status' "$HTTP_BODY") evidenced_claims=$claims"
  else
    fail query "code=$HTTP_CODE query_id=${qid:-none} evidenced_claims=$claims (needs >= 1 claim with evidence)"
  fi

  sc_step "api-evidence"
  if [ -n "$eid" ]; then
    http evidence GET "/v1/evidence/$(jq -rn --arg e "$eid" '$e | @uri')" yes
    if [ "$HTTP_CODE" = 200 ] && jq -e 'type == "object"' "$HTTP_BODY" > /dev/null 2>&1; then pass evidence "code=200 evidence_id=$eid"; else fail evidence "code=$HTTP_CODE evidence_id=$eid"; fi
  else
    fail evidence "no evidence id returned by the query"
  fi

  sc_step "api-idempotency"
  http replay POST /v1/query yes "$qbody" "$key"
  local rqid replayed
  rqid="$(jq -r '.queryId // empty' "$HTTP_BODY" 2> /dev/null || true)"
  replayed="$(header_value Idempotent-Replayed)"
  if [ "$HTTP_CODE" = 200 ] && [ "$replayed" = true ] && [ -n "$qid" ] && [ "$rqid" = "$qid" ]; then
    pass idempotency "code=200 replayed=true query_id=$rqid"
  else
    fail idempotency "code=$HTTP_CODE replayed=${replayed:-absent} query_id=${rqid:-none} first=${qid:-none}"
  fi

  sc_step "api-error-paths"
  http unauth POST /v1/query no "$qbody"
  if [ "$HTTP_CODE" = 401 ]; then pass error-unauth "code=401"; else fail error-unauth "code=$HTTP_CODE expected=401"; fi
  http invalid POST /v1/query yes "$(jq -c -n --arg q "$QUESTION" '{question: $q, smokeUnknownField: true}')"
  if [ "$HTTP_CODE" = 400 ]; then pass error-invalid "code=400"; else fail error-invalid "code=$HTTP_CODE expected=400"; fi
}

sc_step "dynamodb"
for t in $(sc_tf output -json dynamodb_table_names | jq -r '.[]'); do
  d="$(sc_aws_read dynamodb describe-table --table-name "$t" --query '[Table.TableStatus, Table.SSEDescription.SSEType]' --output text || echo "ERROR ERROR")"
  if [ "$d" = "$(printf 'ACTIVE\tKMS')" ]; then pass "dynamodb:$t" "status=ACTIVE sse=KMS"; else fail "dynamodb:$t" "got=$d"; fi
  if [ "$ENV_NAME" = "prod" ]; then
    p="$(sc_aws_read dynamodb describe-continuous-backups --table-name "$t" --query 'ContinuousBackupsDescription.PointInTimeRecoveryDescription.PointInTimeRecoveryStatus' --output text || echo ERROR)"
    if [ "$p" = "ENABLED" ]; then pass "pitr:$t" "ENABLED"; else fail "pitr:$t" "got=$p"; fi
  fi
done

sc_step "s3"
for b in $(sc_tf output -json bucket_names | jq -r '.[]'); do
  pab="$(sc_aws_read s3api get-public-access-block --bucket "$b" --query 'PublicAccessBlockConfiguration.[BlockPublicAcls,IgnorePublicAcls,BlockPublicPolicy,RestrictPublicBuckets]' --output text || echo ERROR)"
  if [ "$pab" = "$(printf 'True\tTrue\tTrue\tTrue')" ]; then pass "s3-public-block:$b" "all=True"; else fail "s3-public-block:$b" "got=$pab"; fi
  enc="$(sc_aws_read s3api get-bucket-encryption --bucket "$b" --query 'ServerSideEncryptionConfiguration.Rules[0].ApplyServerSideEncryptionByDefault.SSEAlgorithm' --output text || echo ERROR)"
  case "$enc" in aws:kms | AES256) pass "s3-encryption:$b" "sse=$enc" ;; *) fail "s3-encryption:$b" "got=$enc" ;; esac
done

sc_step "s3vectors"
VB="$(sc_tf_output vector_bucket_name)"
if sc_aws_read s3vectors get-vector-bucket --vector-bucket-name "$VB" > /dev/null; then pass "vector-bucket:$VB" "exists"; else fail "vector-bucket:$VB" "missing"; fi
for i in $(sc_tf output -json vector_index_names | jq -r '.[]'); do
  dim="$(sc_aws_read s3vectors get-index --vector-bucket-name "$VB" --index-name "$i" --query 'index.dimension' --output text || echo ERROR)"
  case "$dim" in '' | ERROR | None) fail "vector-index:$i" "missing" ;; *) pass "vector-index:$i" "dimension=$dim" ;; esac
done

sc_step "neptune"
NC="$(sc_tf_output neptune_cluster_id)"
n="$(sc_aws_read neptune describe-db-clusters --db-cluster-identifier "$NC" --query 'DBClusters[0].[Status,StorageEncrypted,IAMDatabaseAuthenticationEnabled]' --output text || echo ERROR)"
if [ "$n" = "$(printf 'available\tTrue\tTrue')" ]; then pass "neptune:$NC" "available encrypted iam-auth"; else fail "neptune:$NC" "got=$n"; fi

sc_step "pipeline"
SM="$(sc_tf_output state_machine_arn)"
s="$(sc_aws_read stepfunctions describe-state-machine --state-machine-arn "$SM" --query status --output text || echo ERROR)"
if [ "$s" = "ACTIVE" ]; then pass "state-machine" "ACTIVE"; else fail "state-machine" "got=$s"; fi

sc_step "api"
REPO="$(sc_tf_output ecr_repository_url)"
CLUSTER="$(sc_tf_output ecs_cluster_name)"
SERVICE="$(sc_tf_output api_service_name)"
svc="$(sc_aws_read ecs describe-services --cluster "$CLUSTER" --services "$SERVICE" --query 'services[0].[desiredCount,runningCount,taskDefinition]' --output text)"
DESIRED="$(printf '%s' "$svc" | awk '{print $1}')"
RUNNING="$(printf '%s' "$svc" | awk '{print $2}')"
TD="$(printf '%s' "$svc" | awk '{print $3}')"
IMAGE="$(sc_aws_read ecs describe-task-definition --task-definition "$TD" --query 'taskDefinition.containerDefinitions[0].image' --output text)"
if [ "$IMAGE" = "$REPO:$EXPECT_SHA" ]; then pass "api-revision" "image=$IMAGE"; else fail "api-revision" "image=$IMAGE expected=$REPO:$EXPECT_SHA"; fi
if [ "$DESIRED" = "0" ]; then
  echo "SCHOLARCHAIN_SMOKE check=api-running result=SKIPPED desired=0 (services.runtime.mode=aws not available yet)"
  PARTIAL=1
else
  if [ "$RUNNING" = "$DESIRED" ]; then pass "api-running" "running=$RUNNING desired=$DESIRED"; else fail "api-running" "running=$RUNNING desired=$DESIRED"; fi
  TG="$(sc_aws_read ecs describe-services --cluster "$CLUSTER" --services "$SERVICE" --query 'services[0].loadBalancers[0].targetGroupArn' --output text)"
  healthy="$(sc_aws_read elbv2 describe-target-health --target-group-arn "$TG" --query "length(TargetHealthDescriptions[?TargetHealth.State=='healthy'])" --output text)"
  if [ "$healthy" -ge 1 ]; then pass "api-readyz" "healthy_targets=$healthy"; else fail "api-readyz" "healthy_targets=$healthy"; fi
  if [ -z "$API_URL" ] && [ "$(sc_tf_output alb_internal)" = "false" ]; then
    API_URL="https://$(sc_tf_output alb_dns_name)"
  fi
  if [ -z "$API_URL" ] || [ -z "$KEY_FILE" ] || [ -z "$QUESTION" ]; then
    echo "SCHOLARCHAIN_SMOKE check=api result=SKIPPED reason=\"needs a reachable endpoint (public ALB or --api-url), --api-key-file, and --question\""
    PARTIAL=1
  else
    api_checks
  fi
fi

if [ "$FAILS" -gt 0 ]; then
  echo "SCHOLARCHAIN_SMOKE_RESULT=FAIL failures=$FAILS env=$ENV_NAME" >&2
  exit 1
elif [ "$PARTIAL" -eq 1 ]; then
  echo "SCHOLARCHAIN_SMOKE_RESULT=PARTIAL env=$ENV_NAME (API checks did not run; see SKIPPED lines; not a deployment pass)"
  exit 3
fi
echo "SCHOLARCHAIN_SMOKE_RESULT=PASS env=$ENV_NAME sha=$EXPECT_SHA"
