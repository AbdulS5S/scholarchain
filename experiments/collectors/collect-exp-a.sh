#!/usr/bin/env bash
# collect-exp-a.sh: read-only raw-result collector for Experiment A (Hadoop and Spark baseline).
# Owner: experiment-engineer.
#
# Usage: experiments/collectors/collect-exp-a.sh --execution-arn <Step Functions execution ARN>
#          [--region <aws-region>] [--with-cost-explorer] [--cluster-id <j-...>]
#          [--input-file <local file>]...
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
# Version 2 adds:
#   inputs/<name>, inputs/SOURCES.tsv                 local run evidence given with --input-file
#                                                     (run log, wait record), copied verbatim
#   stepfunctions-state-machine.json                  state machine definition used by the execution
#   emr-describe-step-<id>.json, emr-managed-scaling-policy.json
#   cloudwatch/<metric>.json                          more YARN metrics (AppsRunning, AppsPending,
#                                                     ContainerReserved, MemoryAvailableMB, MemoryTotalMB)
#   cloudwatch/ec2/<instance>-CPUUtilization-{60,300}.json  per-instance CPU (AWS/EC2, InstanceId)
#   s3/hadoop/<stage>/_counters.json                  per-job Hadoop counters under the output prefix
#   s3/step-logs/<step-id>/<every object>             all step log objects (rotated syslogs too)
#   s3/emr-log-root-listing.json, s3/containers-root-listing.json
#   s3/containers/<application>-listing.json and s3/containers/<application>/<container>/<file>
#     for every YARN application id found in the Spark step's logs (download capped by bytes;
#     a skipped application is listed in s3/containers/SKIPPED.tsv)
#   collection.json, calls.tsv, SHA256SUMS
# Exit: 0 collection finished (individual calls may have failed; see calls.tsv); 2 usage;
#   5 refused (raw directory exists, missing tool).
set -euo pipefail

ID="exp-a-hadoop-spark-baseline"
COLLECTOR_VERSION="3"
EXEC_ARN="" REGION="us-east-1" WITH_CE=false CLUSTER_OVERRIDE="" INPUT_FILES=()
CONTAINER_LOG_CAP_BYTES=67108864
usage() { echo "usage: $0 --execution-arn <arn> [--region <r>] [--with-cost-explorer] [--cluster-id <j-...>] [--input-file <f>]..." >&2; exit 2; }
while [ $# -gt 0 ]; do
  case "$1" in
    --execution-arn) EXEC_ARN="${2:-}"; shift ;;
    --region) REGION="${2:-}"; shift ;;
    --with-cost-explorer) WITH_CE=true ;;
    --cluster-id) CLUSTER_OVERRIDE="${2:-}"; shift ;;
    --input-file) INPUT_FILES+=("${2:-}"); shift ;;
    -h | --help) usage ;;
    *) echo "unknown argument: $1" >&2; usage ;;
  esac
  shift
done
printf '%s' "$EXEC_ARN" | grep -Eq '^arn:aws:states:[a-z0-9-]+:[0-9]{12}:execution:[A-Za-z0-9_-]+:[A-Za-z0-9_-]+$' ||
  { echo "--execution-arn must be a Step Functions execution ARN" >&2; usage; }
printf '%s' "$REGION" | grep -Eq '^[a-z]{2}(-[a-z]+)+-[0-9]$' || { echo "--region is invalid" >&2; usage; }
[ -z "$CLUSTER_OVERRIDE" ] || printf '%s' "$CLUSTER_OVERRIDE" | grep -Eq '^j-[A-Z0-9]+$' || { echo "--cluster-id is invalid" >&2; usage; }
for f in ${INPUT_FILES[@]+"${INPUT_FILES[@]}"}; do [ -f "$f" ] && [ -r "$f" ] || { echo "--input-file not readable: $f" >&2; usage; }; done
for t in aws jq shasum gzip; do command -v "$t" > /dev/null 2>&1 || { echo "REFUSED: $t not found" >&2; exit 5; }; done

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
mkdir -p "$RAW_DIR/cloudwatch/ec2" "$RAW_DIR/s3/hadoop" "$RAW_DIR/s3/spark" "$RAW_DIR/s3/step-logs" "$RAW_DIR/s3/containers" "$RAW_DIR/inputs"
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
  mkdir -p "$(dirname "$RAW_DIR/$out")"
  aws s3api get-object --bucket "$bucket" --key "$key" "$RAW_DIR/$out" > "$RAW_DIR/$out.meta.json" 2> "$RAW_DIR/$out.stderr" || rc=$?
  [ -s "$RAW_DIR/$out.stderr" ] || rm -f "$RAW_DIR/$out.stderr"
  printf '%s\t%s\taws s3api get-object --bucket %s --key %s\n' "$out" "$rc" "$bucket" "$key" >> "$RAW_DIR/calls.tsv"
  return 0
}
bucket_of() { printf '%s' "$1" | sed -E 's#^s3n?a?://([^/]+)/?.*$#\1#'; }
key_of() { printf '%s' "$1" | sed -E 's#^s3n?a?://[^/]+/?##'; }

# Local run evidence (run log, wait record): copied verbatim, recorded with its source path.
printf 'file\tsource\n' > "$RAW_DIR/inputs/SOURCES.tsv"
for f in ${INPUT_FILES[@]+"${INPUT_FILES[@]}"}; do
  b="$(basename "$f")"
  [ ! -e "$RAW_DIR/inputs/$b" ] || { echo "REFUSED: duplicate input file name $b" >&2; exit 5; }
  cp "$f" "$RAW_DIR/inputs/$b"
  printf 'inputs/%s\t%s\n' "$b" "$f" >> "$RAW_DIR/inputs/SOURCES.tsv"
done

call caller-identity.json sts get-caller-identity
call execution.json stepfunctions describe-execution --execution-arn "$EXEC_ARN"
call execution-history.json stepfunctions get-execution-history --execution-arn "$EXEC_ARN"

INPUT_JSON="$(jq -r '.input // "{}"' "$RAW_DIR/execution.json" 2> /dev/null || echo '{}')"
HADOOP_OUT="$(printf '%s' "$INPUT_JSON" | jq -r '.spark.hadoopOut // empty' 2> /dev/null || true)"
SPARK_OUT="$(printf '%s' "$INPUT_JSON" | jq -r '.spark.out // empty' 2> /dev/null || true)"
CLUSTER_ID="$(jq -r '[.events[]? | (.taskSucceededEventDetails.output // .taskFailedEventDetails.cause // empty)
  | (try fromjson catch {}) | (.ClusterId? // .Cluster?.Id? // empty)] | first // empty' \
  "$RAW_DIR/execution-history.json" 2> /dev/null || true)"
CLUSTER_SOURCE="execution-history"
if [ -z "$CLUSTER_ID" ]; then
  CLUSTER_ID="$(jq -r '[.events[]? | (.taskSucceededEventDetails.output // .taskFailedEventDetails.cause //
    .taskSubmittedEventDetails.output // .taskStartedEventDetails.output // empty) | tostring
    | scan("j-[A-Z0-9]{8,}")] | first // empty' "$RAW_DIR/execution-history.json" 2> /dev/null || true)"
  CLUSTER_SOURCE="execution-history-scan"
fi
if [ -n "$CLUSTER_OVERRIDE" ]; then
  if [ -n "$CLUSTER_ID" ] && [ "$CLUSTER_ID" != "$CLUSTER_OVERRIDE" ]; then
    echo "WARNING: --cluster-id $CLUSTER_OVERRIDE differs from execution history $CLUSTER_ID; using the override" >&2
  fi
  CLUSTER_ID="$CLUSTER_OVERRIDE"; CLUSTER_SOURCE="--cluster-id"
fi
[ -n "$CLUSTER_ID" ] || CLUSTER_SOURCE="not-found"
call stepfunctions-state-machine.json stepfunctions describe-state-machine-for-execution --execution-arn "$EXEC_ARN"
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
  call emr-managed-scaling-policy.json emr get-managed-scaling-policy --cluster-id "$CLUSTER_ID"
  LOG_URI="$(jq -r '.Cluster.LogUri // empty' "$RAW_DIR/emr-describe-cluster.json" 2> /dev/null || true)"
  STEP_IDS="$(jq -r '.Steps[]?.Id' "$RAW_DIR/emr-list-steps.json" 2> /dev/null || true)"
  SPARK_STEP_IDS="$(jq -r '.Steps[]? | select(.Name | test("spark"; "i")) | .Id' "$RAW_DIR/emr-list-steps.json" 2> /dev/null || true)"
  INSTANCE_IDS="$(jq -r '.Instances[]?.Ec2InstanceId // empty' "$RAW_DIR/emr-list-instances.json" 2> /dev/null || true)"
  for s in $STEP_IDS; do
    printf '%s' "$s" | grep -Eq '^s-[A-Z0-9]+$' || continue
    call "emr-describe-step-$s.json" emr describe-step --cluster-id "$CLUSTER_ID" --step-id "$s"
  done

  # CloudWatch window: execution start minus 10 minutes to stop plus 10 minutes (UTC).
  # Version 3 fix: the AWS CLI returns local-offset timestamps (for example -06:00). Version 2
  # parsed them with strptime %z, which jq ignores, so the window was shifted by the offset and
  # returned no datapoints. The offset is now applied explicitly.
  UTC_EPOCH='sub("\\.[0-9]+"; "") | if test("Z$") then fromdateiso8601
    else (capture("^(?<d>.{19})(?<s>[+-])(?<h>[0-9]{2}):?(?<m>[0-9]{2})$") as $x
      | ($x.d + "Z" | fromdateiso8601)
        - (if $x.s == "+" then 1 else -1 end) * (($x.h | tonumber) * 3600 + ($x.m | tonumber) * 60)) end'
  if [ -n "$EXEC_START" ]; then
    CW_START="$(jq -rn --arg s "$EXEC_START" "\$s | $UTC_EPOCH | . - 600 | todate" 2> /dev/null || true)"
    CW_END="$(jq -rn --arg s "${EXEC_STOP:-$STARTED}" "\$s | $UTC_EPOCH | . + 600 | todate" 2> /dev/null || true)"
    if [ -n "$CW_START" ] && [ -n "$CW_END" ]; then
      for m in IsIdle AppsCompleted AppsFailed AppsKilled ContainerAllocated ContainerPending \
        YARNMemoryAvailablePercentage MemoryAllocatedMB HDFSBytesRead HDFSBytesWritten \
        S3BytesRead S3BytesWritten CoreNodesRunning TaskNodesRunning TotalUnitsRunning \
        AppsRunning AppsPending ContainerReserved MemoryAvailableMB MemoryTotalMB; do
        call "cloudwatch/$m.json" cloudwatch get-metric-statistics --namespace AWS/ElasticMapReduce \
          --metric-name "$m" --dimensions "Name=JobFlowId,Value=$CLUSTER_ID" \
          --start-time "$CW_START" --end-time "$CW_END" --period 60 --statistics Average Maximum Sum
      done
      for i in $INSTANCE_IDS; do
        printf '%s' "$i" | grep -Eq '^i-[0-9a-f]+$' || continue
        for p in 60 300; do
          call "cloudwatch/ec2/$i-CPUUtilization-$p.json" cloudwatch get-metric-statistics --namespace AWS/EC2 \
            --metric-name CPUUtilization --dimensions "Name=InstanceId,Value=$i" \
            --start-time "$CW_START" --end-time "$CW_END" --period "$p" --statistics Average Maximum
        done
      done
    fi
  fi
fi

if [ -n "$HADOOP_OUT" ]; then
  HB="$(bucket_of "$HADOOP_OUT")" HK="$(key_of "$HADOOP_OUT")"
  call s3/hadoop-out-listing.json s3api list-objects-v2 --bucket "$HB" --prefix "$HK"
  for f in _pipeline.json _run-manifest.json _emr-run.json; do fetch "s3/hadoop/$f" "$HB" "$HK$f"; done
  # Per-job counters: <hadoop_out><stage>/_counters.json.
  for k in $(jq -r --arg p "$HK" '.Contents[]?.Key | select(startswith($p) and endswith("/_counters.json"))' \
    "$RAW_DIR/s3/hadoop-out-listing.json" 2> /dev/null || true); do
    rel="${k#"$HK"}"
    printf '%s' "$rel" | grep -Eq '^[A-Za-z0-9._=-]+/_counters\.json$' || continue
    fetch "s3/hadoop/$rel" "$HB" "$k"
  done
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
  call s3/emr-log-root-listing.json s3api list-objects-v2 --bucket "$LB" --prefix "${LK}$CLUSTER_ID/" --delimiter /
  call s3/step-logs-listing.json s3api list-objects-v2 --bucket "$LB" --prefix "${LK}$CLUSTER_ID/steps/"
  call s3/containers-root-listing.json s3api list-objects-v2 --bucket "$LB" --prefix "${LK}$CLUSTER_ID/containers/" --delimiter /
  for s in $STEP_IDS; do
    printf '%s' "$s" | grep -Eq '^s-[A-Z0-9]+$' || continue
    mkdir -p "$RAW_DIR/s3/step-logs/$s"
    # Every object of the step (controller, stderr, stdout, syslog and rotated syslog.<date>.gz).
    for k in $(jq -r --arg p "${LK}$CLUSTER_ID/steps/$s/" '.Contents[]?.Key | select(startswith($p))' \
      "$RAW_DIR/s3/step-logs-listing.json" 2> /dev/null || true); do
      f="${k##*/}"
      printf '%s' "$f" | grep -Eq '^[A-Za-z0-9._-]+$' || continue
      fetch "s3/step-logs/$s/$f" "$LB" "$k"
    done
  done
  # YARN application ids named in the Spark step's logs; their container logs are listed and fetched.
  APP_IDS=""
  for s in $SPARK_STEP_IDS; do
    [ -d "$RAW_DIR/s3/step-logs/$s" ] || continue
    for g in "$RAW_DIR/s3/step-logs/$s"/*.gz; do
      [ -f "$g" ] || continue
      APP_IDS="$APP_IDS $(gzip -dc "$g" 2> /dev/null | grep -Eo 'application_[0-9]+_[0-9]+' || true)"
    done
  done
  APP_IDS="$(printf '%s\n' $APP_IDS | grep -E '^application_[0-9]+_[0-9]+$' | LC_ALL=C sort -u || true)"
  for a in $APP_IDS; do
    call "s3/containers/$a-listing.json" s3api list-objects-v2 --bucket "$LB" --prefix "${LK}$CLUSTER_ID/containers/$a/"
    total="$(jq '[.Contents[]?.Size] | add // 0' "$RAW_DIR/s3/containers/$a-listing.json" 2> /dev/null || echo 0)"
    if [ "$total" -gt "$CONTAINER_LOG_CAP_BYTES" ]; then
      printf '%s\t%s\t%s\n' "$a" "$total" "skipped: above cap $CONTAINER_LOG_CAP_BYTES bytes" >> "$RAW_DIR/s3/containers/SKIPPED.tsv"
      continue
    fi
    for k in $(jq -r --arg p "${LK}$CLUSTER_ID/containers/$a/" '.Contents[]?.Key | select(startswith($p))' \
      "$RAW_DIR/s3/containers/$a-listing.json" 2> /dev/null || true); do
      rel="${k#"${LK}$CLUSTER_ID/containers/"}"
      printf '%s' "$rel" | grep -Eq '^application_[0-9_]+/container_[0-9_e]+/[A-Za-z0-9._-]+$' || continue
      fetch "s3/containers/$rel" "$LB" "$k"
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
  --arg cli "$(aws --version 2>&1)" --arg ce "$WITH_CE" --arg csrc "$CLUSTER_SOURCE" \
  --arg jqv "$(jq --version 2>&1)" --arg profile "${AWS_PROFILE:-}" \
  '{schema: "exp-a-collection.v1", experiment: $id, collector_version: $v, execution_arn: $arn,
    execution_name: $name, region: $region, emr_cluster_id: $cluster, emr_cluster_id_source: $csrc,
    aws_profile: $profile, jq: $jqv, hadoop_out: $hout,
    spark_out: $sout, emr_log_uri: $logs, collector_git_sha: $sha, collector_tree_dirty: ($dirty == "true"),
    aws_cli: $cli, cost_explorer: ($ce == "true"), collected_from: $start, collected_to: $end,
    failed_calls: $failed}' > "$RAW_DIR/collection.json"

(cd "$RAW_DIR" && find . -type f ! -name SHA256SUMS | LC_ALL=C sort | sed 's#^\./##' |
  while IFS= read -r f; do shasum -a 256 "$f"; done) > "$RAW_DIR/SHA256SUMS"
chmod -R a-w "$RAW_DIR"
echo "EXP_A_COLLECTED raw_dir=${RAW_DIR#"$ROOT"/} cluster=${CLUSTER_ID:-unknown} failed_calls=$FAILED_CALLS sha256sums=$(shasum -a 256 "$RAW_DIR/SHA256SUMS" | awk '{print $1}')"
