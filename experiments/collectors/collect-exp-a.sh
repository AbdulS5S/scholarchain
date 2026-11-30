#!/usr/bin/env bash
# collect-exp-a.sh: read-only raw-result collector for Experiment A (Hadoop and Spark baseline).
# Owner: experiment-engineer.
#
# Usage: experiments/collectors/collect-exp-a.sh --execution-arn <Step Functions execution ARN>
#          [--region <aws-region>] [--with-cost-explorer]
#
# Read-only: every AWS call is describe-*, list-*, get-*, or sts get-caller-identity.
# Nothing in AWS is created, changed, or deleted. Downloads (s3api get-object) go only into the
# new raw-result directory.
#
# Raw directory: $SCHOLARCHAIN_EXPERIMENT_RAW_DIR when set (infra/scripts/run-experiment.sh sets
# it), otherwise experiments/results/raw/exp-a-hadoop-spark-baseline/<UTC>-<execution-name>/.
# The directory must not exist; it is never reused. Raw results are append-only: this script
# only creates new files in a new directory, writes SHA256SUMS last, and makes the files
# read-only. Failed or partial collections are kept (every call's exit code is in calls.tsv).
#
# Collected (one file per call, AWS JSON as returned):
#   execution.json, execution-history.json           Step Functions (run ids, status, start/stop)
#   emr-describe-cluster.json, emr-list-steps.json,  EMR cluster API (timeline, state reason,
#   emr-list-instance-fleets.json,                   NormalizedInstanceHours, steps, instances)
#   emr-list-instances.json, emr-list-bootstrap-actions.json
#   cloudwatch/<metric>.json                          AWS/ElasticMapReduce metrics, JobFlowId
#   s3/hadoop-out-listing.json, s3/spark-out-listing.json, s3/step-logs-listing.json
#   s3/hadoop/_pipeline.json (Hadoop job counters), _run-manifest.json, _emr-run.json
#   s3/spark/_run-manifest.json, _stage-metrics.json (Spark tasks and shuffle bytes)
#   s3/step-logs/<step-id>/{controller,stderr,stdout,syslog}.gz
#   cost-explorer.json (only with --with-cost-explorer; each call is billed by AWS, 0.01 USD)
#   collection.json, calls.tsv, SHA256SUMS
# Exit: 0 collection finished (individual calls may have failed; see calls.tsv); 2 usage;
#   5 refused (raw directory exists, missing tool).
set -euo pipefail

ID="exp-a-hadoop-spark-baseline"
COLLECTOR_VERSION="1"
EXEC_ARN="" REGION="us-east-1" WITH_CE=false
usage() { echo "usage: $0 --execution-arn <arn> [--region <r>] [--with-cost-explorer]" >&2; exit 2; }
while [ $# -gt 0 ]; do
  case "$1" in
    --execution-arn) EXEC_ARN="${2:-}"; shift ;;
    --region) REGION="${2:-}"; shift ;;
    --with-cost-explorer) WITH_CE=true ;;
    -h | --help) usage ;;
    *) echo "unknown argument: $1" >&2; usage ;;
  esac
  shift
done
printf '%s' "$EXEC_ARN" | grep -Eq '^arn:aws:states:[a-z0-9-]+:[0-9]{12}:execution:[A-Za-z0-9_-]+:[A-Za-z0-9_-]+$' ||
  { echo "--execution-arn must be a Step Functions execution ARN" >&2; usage; }
printf '%s' "$REGION" | grep -Eq '^[a-z]{2}(-[a-z]+)+-[0-9]$' || { echo "--region is invalid" >&2; usage; }
for t in aws jq shasum; do command -v "$t" > /dev/null 2>&1 || { echo "REFUSED: $t not found" >&2; exit 5; }; done

ROOT="$(cd "$(dirname "$0")/../.." && pwd -P)"
EXEC_NAME="${EXEC_ARN##*:}"
STAMP="$(date -u +%Y%m%dT%H%M%SZ)"
RAW_DIR="${SCHOLARCHAIN_EXPERIMENT_RAW_DIR:-$ROOT/experiments/results/raw/$ID/$STAMP-$EXEC_NAME}"
case "$RAW_DIR" in
  "$ROOT"/experiments/results/raw/*) ;;
  *) echo "REFUSED: raw directory must be under experiments/results/raw/: $RAW_DIR" >&2; exit 5 ;;
esac
# run-experiment.sh creates its directory empty; an own directory must not exist at all.
if [ -n "${SCHOLARCHAIN_EXPERIMENT_RAW_DIR:-}" ]; then
  [ -d "$RAW_DIR" ] && [ -z "$(ls -A "$RAW_DIR")" ] || { echo "REFUSED: $RAW_DIR is not a new empty directory" >&2; exit 5; }
else
  [ ! -e "$RAW_DIR" ] || { echo "REFUSED: $RAW_DIR exists (raw results are never overwritten)" >&2; exit 5; }
  mkdir -p "$RAW_DIR"
fi
mkdir -p "$RAW_DIR/cloudwatch" "$RAW_DIR/s3/hadoop" "$RAW_DIR/s3/spark" "$RAW_DIR/s3/step-logs"
export AWS_REGION="$REGION" AWS_PAGER=""
STARTED="$(date -u +%Y-%m-%dT%H:%M:%SZ)"
printf 'file\texit_code\tcommand\n' > "$RAW_DIR/calls.tsv"

# call <relative output file> <aws args...>: runs one read-only aws call, keeps stdout and stderr,
# records the exit code, never aborts the collection.
call() {
  local out="$1"; shift
  case "$1 ${2:-}" in
    "sts get-caller-identity" | *" describe-"* | *" list-"* | *" get-"*) ;;
    *) echo "collector bug: refusing non-read call: aws $*" >&2; exit 70 ;;
  esac
  local rc=0
  aws "$@" --output json > "$RAW_DIR/$out" 2> "$RAW_DIR/$out.stderr" || rc=$?
  [ -s "$RAW_DIR/$out.stderr" ] || rm -f "$RAW_DIR/$out.stderr"
  printf '%s\t%s\taws %s\n' "$out" "$rc" "$*" >> "$RAW_DIR/calls.tsv"
  return 0
}
# fetch <relative output file> <bucket> <key>: s3api get-object into the raw directory.
fetch() {
  local out="$1" bucket="$2" key="$3" rc=0
  aws s3api get-object --bucket "$bucket" --key "$key" "$RAW_DIR/$out" > "$RAW_DIR/$out.meta.json" 2> "$RAW_DIR/$out.stderr" || rc=$?
  [ -s "$RAW_DIR/$out.stderr" ] || rm -f "$RAW_DIR/$out.stderr"
  printf '%s\t%s\taws s3api get-object --bucket %s --key %s\n' "$out" "$rc" "$bucket" "$key" >> "$RAW_DIR/calls.tsv"
  return 0
}
bucket_of() { printf '%s' "$1" | sed -E 's#^s3n?a?://([^/]+)/?.*$#\1#'; }
key_of() { printf '%s' "$1" | sed -E 's#^s3n?a?://[^/]+/?##'; }

call caller-identity.json sts get-caller-identity
call execution.json stepfunctions describe-execution --execution-arn "$EXEC_ARN"
call execution-history.json stepfunctions get-execution-history --execution-arn "$EXEC_ARN"

INPUT_JSON="$(jq -r '.input // "{}"' "$RAW_DIR/execution.json" 2> /dev/null || echo '{}')"
HADOOP_OUT="$(printf '%s' "$INPUT_JSON" | jq -r '.spark.hadoopOut // empty' 2> /dev/null || true)"
SPARK_OUT="$(printf '%s' "$INPUT_JSON" | jq -r '.spark.out // empty' 2> /dev/null || true)"
CLUSTER_ID="$(jq -r '[.events[]? | (.taskSucceededEventDetails.output // .taskFailedEventDetails.cause // empty)
  | (try fromjson catch {}) | (.ClusterId? // .Cluster?.Id? // empty)] | first // empty' \
  "$RAW_DIR/execution-history.json" 2> /dev/null || true)"
EXEC_START="$(jq -r '.startDate // empty' "$RAW_DIR/execution.json" 2> /dev/null || true)"
EXEC_STOP="$(jq -r '.stopDate // empty' "$RAW_DIR/execution.json" 2> /dev/null || true)"

LOG_URI=""
STEP_IDS=""
if [ -n "$CLUSTER_ID" ]; then
  call emr-describe-cluster.json emr describe-cluster --cluster-id "$CLUSTER_ID"
  call emr-list-steps.json emr list-steps --cluster-id "$CLUSTER_ID"
  call emr-list-instance-fleets.json emr list-instance-fleets --cluster-id "$CLUSTER_ID"
  call emr-list-instances.json emr list-instances --cluster-id "$CLUSTER_ID"
  call emr-list-bootstrap-actions.json emr list-bootstrap-actions --cluster-id "$CLUSTER_ID"
  LOG_URI="$(jq -r '.Cluster.LogUri // empty' "$RAW_DIR/emr-describe-cluster.json" 2> /dev/null || true)"
  STEP_IDS="$(jq -r '.Steps[]?.Id' "$RAW_DIR/emr-list-steps.json" 2> /dev/null || true)"

  # CloudWatch window: execution start minus 10 minutes to stop plus 10 minutes (UTC).
  if [ -n "$EXEC_START" ]; then
    CW_START="$(jq -rn --arg s "$EXEC_START" '$s | sub("\\.[0-9]+"; "") | sub("(?<o>[+-][0-9]{2}):(?<m>[0-9]{2})$"; "\(.o)\(.m)")
      | strptime(if test("Z$") then "%Y-%m-%dT%H:%M:%SZ" else "%Y-%m-%dT%H:%M:%S%z" end) | mktime - 600 | todate' 2> /dev/null || true)"
    CW_END="$(jq -rn --arg s "${EXEC_STOP:-$STARTED}" '$s | sub("\\.[0-9]+"; "") | sub("(?<o>[+-][0-9]{2}):(?<m>[0-9]{2})$"; "\(.o)\(.m)")
      | strptime(if test("Z$") then "%Y-%m-%dT%H:%M:%SZ" else "%Y-%m-%dT%H:%M:%S%z" end) | mktime + 600 | todate' 2> /dev/null || true)"
    if [ -n "$CW_START" ] && [ -n "$CW_END" ]; then
      for m in IsIdle AppsCompleted AppsFailed AppsKilled ContainerAllocated ContainerPending \
        YARNMemoryAvailablePercentage MemoryAllocatedMB HDFSBytesRead HDFSBytesWritten \
        S3BytesRead S3BytesWritten CoreNodesRunning TaskNodesRunning TotalUnitsRunning; do
        call "cloudwatch/$m.json" cloudwatch get-metric-statistics --namespace AWS/ElasticMapReduce \
          --metric-name "$m" --dimensions "Name=JobFlowId,Value=$CLUSTER_ID" \
          --start-time "$CW_START" --end-time "$CW_END" --period 60 --statistics Average Maximum Sum
      done
    fi
  fi
fi

if [ -n "$HADOOP_OUT" ]; then
  HB="$(bucket_of "$HADOOP_OUT")" HK="$(key_of "$HADOOP_OUT")"
  call s3/hadoop-out-listing.json s3api list-objects-v2 --bucket "$HB" --prefix "$HK"
  for f in _pipeline.json _run-manifest.json _emr-run.json; do fetch "s3/hadoop/$f" "$HB" "$HK$f"; done
fi
if [ -n "$SPARK_OUT" ]; then
  SB="$(bucket_of "$SPARK_OUT")" SK="$(key_of "$SPARK_OUT")"
  call s3/spark-out-listing.json s3api list-objects-v2 --bucket "$SB" --prefix "$SK"
  for f in _run-manifest.json _stage-metrics.json; do fetch "s3/spark/$f" "$SB" "$SK$f"; done
fi
if [ -n "$LOG_URI" ] && [ -n "$CLUSTER_ID" ]; then
  LB="$(bucket_of "$LOG_URI")" LK="$(key_of "$LOG_URI")"
  LK="${LK%/}/"
  [ "$LK" != "/" ] || LK=""
  call s3/step-logs-listing.json s3api list-objects-v2 --bucket "$LB" --prefix "${LK}$CLUSTER_ID/steps/"
  for s in $STEP_IDS; do
    printf '%s' "$s" | grep -Eq '^s-[A-Z0-9]+$' || continue
    mkdir -p "$RAW_DIR/s3/step-logs/$s"
    for f in controller.gz stderr.gz stdout.gz syslog.gz; do
      if jq -e --arg k "${LK}$CLUSTER_ID/steps/$s/$f" '[.Contents[]?.Key] | index($k) != null' \
        "$RAW_DIR/s3/step-logs-listing.json" > /dev/null 2>&1; then
        fetch "s3/step-logs/$s/$f" "$LB" "${LK}$CLUSTER_ID/steps/$s/$f"
      fi
    done
  done
fi

if [ "$WITH_CE" = true ] && [ -n "$EXEC_START" ]; then
  D0="$(printf '%s' "$EXEC_START" | cut -c1-10)"
  D1="$(jq -rn --arg d "$D0" '$d + "T00:00:00Z" | fromdateiso8601 + 86400 | todate | .[0:10]')"
  call cost-explorer.json ce get-cost-and-usage --time-period "Start=$D0,End=$D1" --granularity DAILY \
    --metrics UnblendedCost UsageQuantity --group-by Type=DIMENSION,Key=SERVICE \
    --filter '{"Tags":{"Key":"project","Values":["scholarchain"]}}'
fi

ENDED="$(date -u +%Y-%m-%dT%H:%M:%SZ)"
FAILED_CALLS="$(awk -F'\t' 'NR > 1 && $2 != "0"' "$RAW_DIR/calls.tsv" | grep -c . || true)"
jq -n --arg id "$ID" --arg v "$COLLECTOR_VERSION" --arg arn "$EXEC_ARN" --arg name "$EXEC_NAME" \
  --arg region "$REGION" --arg cluster "$CLUSTER_ID" --arg hout "$HADOOP_OUT" --arg sout "$SPARK_OUT" \
  --arg logs "$LOG_URI" --arg start "$STARTED" --arg end "$ENDED" --argjson failed "$FAILED_CALLS" \
  --arg sha "$(git -C "$ROOT" rev-parse HEAD 2> /dev/null || echo unknown)" \
  --arg dirty "$( [ -z "$(git -C "$ROOT" status --porcelain 2> /dev/null)" ] && echo false || echo true)" \
  --arg cli "$(aws --version 2>&1)" --arg ce "$WITH_CE" \
  '{schema: "exp-a-collection.v1", experiment: $id, collector_version: $v, execution_arn: $arn,
    execution_name: $name, region: $region, emr_cluster_id: $cluster, hadoop_out: $hout,
    spark_out: $sout, emr_log_uri: $logs, collector_git_sha: $sha, collector_tree_dirty: ($dirty == "true"),
    aws_cli: $cli, cost_explorer: ($ce == "true"), collected_from: $start, collected_to: $end,
    failed_calls: $failed}' > "$RAW_DIR/collection.json"

(cd "$RAW_DIR" && find . -type f ! -name SHA256SUMS | LC_ALL=C sort | sed 's#^\./##' |
  while IFS= read -r f; do shasum -a 256 "$f"; done) > "$RAW_DIR/SHA256SUMS"
chmod -R a-w "$RAW_DIR"
echo "EXP_A_COLLECTED raw_dir=${RAW_DIR#"$ROOT"/} cluster=${CLUSTER_ID:-unknown} failed_calls=$FAILED_CALLS sha256sums=$(shasum -a 256 "$RAW_DIR/SHA256SUMS" | awk '{print $1}')"
