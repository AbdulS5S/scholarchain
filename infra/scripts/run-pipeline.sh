#!/usr/bin/env bash
# run-pipeline.sh: one bounded cloud pipeline run (transient EMR: Hadoop then Spark).
# This is the prompt's "run-bounded-pipeline.sh"; it is named run-pipeline.sh so the
# executor binding in .claude/hooks/guard-dangerous.sh (deploy-engineer only) applies.
#
# Usage: infra/scripts/run-pipeline.sh <dev|prod> --run-label <label> --input-prefix <raw/...>
#          --max-instances <n> [--wait-seconds <s>]
#
# Bounds: --max-instances is the human-approved ceiling for this run. The script refuses if
# the environment's configured EMR ceiling (Terraform emr_max_instances, fixed in the state
# machine definition) exceeds it or exceeds SCHOLARCHAIN_MAX_EMR_INSTANCES (default 10).
# Cluster capacity is never taken from execution input. The state machine terminates the
# cluster on every exit path and has a hard timeout.
# The execution name is "<label>-<sha12>", so the same label and revision cannot start twice.
set -euo pipefail
SC_SCRIPT_NAME="run-pipeline.sh"
# shellcheck source=infra/scripts/lib.sh
. "$(dirname "$0")/lib.sh"

ENV_NAME="${1:-}"
sc_require_env "$ENV_NAME"
shift
LABEL="" INPUT_PREFIX="" MAX_INSTANCES="" WAIT_SECONDS=""
while [ $# -gt 0 ]; do
  case "$1" in
    --run-label) LABEL="${2:-}"; shift ;;
    --input-prefix) INPUT_PREFIX="${2:-}"; shift ;;
    --max-instances) MAX_INSTANCES="${2:-}"; shift ;;
    --wait-seconds) WAIT_SECONDS="${2:-}"; shift ;;
    *) sc_fail "unknown argument: $1" ;;
  esac
  shift
done
printf '%s' "$LABEL" | grep -Eq '^[a-z0-9][a-z0-9-]{0,39}$' || sc_fail "--run-label must match ^[a-z0-9][a-z0-9-]{0,39}$"
printf '%s' "$INPUT_PREFIX" | grep -Eq '^raw/[A-Za-z0-9._/=-]+$' || sc_fail "--input-prefix must start with raw/ and use safe characters"
printf '%s' "$MAX_INSTANCES" | grep -Eq '^[0-9]+$' || sc_fail "--max-instances <n> is required"

sc_require_tools terraform jq aws git
sc_require_clean_tree
SHA="$(sc_git_sha)"
THRESHOLD="${SCHOLARCHAIN_MAX_EMR_INSTANCES:-10}"

sc_tf_init "$ENV_NAME" > /dev/null
AWS_REGION="$(sc_tf_output region)"
export AWS_REGION
CONFIGURED="$(sc_tf_output emr_max_instances)"
SM="$(sc_tf_output state_machine_arn)"
HADOOP_MAIN="$(sc_tf_output hadoop_main_class)"
SPARK_MAIN="$(sc_tf_output spark_main_class)"
RAW="$(sc_tf output -json bucket_names | jq -r .raw)"
CURATED="$(sc_tf output -json bucket_names | jq -r .curated)"
ARTIFACTS="$(sc_tf output -json bucket_names | jq -r .artifacts)"
QUEUE="$(sc_tf_output pipeline_events_queue_url)"

sc_step "verify-bounds"
[ "$CONFIGURED" -le "$THRESHOLD" ] || sc_fail "configured EMR ceiling $CONFIGURED > SCHOLARCHAIN_MAX_EMR_INSTANCES $THRESHOLD (expensive scale change; escalate)"
[ "$CONFIGURED" -le "$MAX_INSTANCES" ] || sc_fail "configured EMR ceiling $CONFIGURED > approved --max-instances $MAX_INSTANCES"
[ -n "$HADOOP_MAIN" ] || sc_fail "hadoop_main_class is empty: modules/hadoop has no S3-capable EMR entrypoint yet (BLOCKED-ON hadoop-engineer)"
TIMEOUT="${WAIT_SECONDS:-15000}"
printf '%s' "$TIMEOUT" | grep -Eq '^[0-9]+$' || sc_fail "--wait-seconds must be an integer"

sc_step "verify-deployed-revision"
FOUND="$(aws s3api list-objects-v2 --bucket "$RAW" --prefix "$INPUT_PREFIX" --max-keys 1 --query 'length(Contents || `[]`)' --output text)"
[ "$FOUND" != "0" ] || sc_fail "no input objects under s3://$RAW/$INPUT_PREFIX"
for jar in scholarchain-hadoop-job.jar scholarchain-spark-job.jar; do
  aws s3api head-object --bucket "$ARTIFACTS" --key "jars/$SHA/$jar" > /dev/null || sc_fail "s3://$ARTIFACTS/jars/$SHA/$jar missing: deploy revision $SHA first"
done

NAME="$LABEL-${SHA:0:12}"
HADOOP_OUT="s3://$CURATED/curated/hadoop/v1/run=$NAME/"
SPARK_OUT="s3://$CURATED/graph/spark/v1/run=$NAME/"
INPUT="$(jq -n \
  --arg label "$NAME" \
  --arg hjar "s3://$ARTIFACTS/jars/$SHA/scholarchain-hadoop-job.jar" \
  --arg hin "s3://$RAW/$INPUT_PREFIX" \
  --arg hout "$HADOOP_OUT" \
  --arg sjar "s3://$ARTIFACTS/jars/$SHA/scholarchain-spark-job.jar" \
  --arg sout "$SPARK_OUT" \
  '{runLabel: $label,
    hadoop: {jar: $hjar, args: ["--input", $hin, "--out", $hout]},
    spark: {jar: $sjar, hadoopOut: $hout, out: $sout}}')"
# Main classes and the spark-submit command line are pinned in the state machine (review m5);
# HADOOP_MAIN and SPARK_MAIN are read above only to refuse a run before an entrypoint exists.
echo "SCHOLARCHAIN_PIPELINE_ENTRYPOINTS hadoop_main=$HADOOP_MAIN spark_main=$SPARK_MAIN (pinned in the state machine)"

echo "SCHOLARCHAIN_PIPELINE_INTENT env=$ENV_NAME execution=$NAME git_sha=$SHA max_instances=$CONFIGURED approved=$MAX_INSTANCES threshold=$THRESHOLD wait_seconds=$TIMEOUT"
printf '%s\n' "$INPUT" | sed 's/^/SCHOLARCHAIN_PIPELINE_INPUT /'

sc_step "start-execution"
EXEC="$(aws stepfunctions start-execution --state-machine-arn "$SM" --name "$NAME" --input "$INPUT" --query executionArn --output text)"
echo "SCHOLARCHAIN_PIPELINE_STARTED execution=$EXEC"

sc_step "wait-execution"
START="$(date +%s)"
STATUS="RUNNING"
while [ "$STATUS" = "RUNNING" ]; do
  if [ $(($(date +%s) - START)) -gt "$TIMEOUT" ]; then
    echo "SCHOLARCHAIN_PIPELINE_WAIT_EXCEEDED execution=$EXEC after=${TIMEOUT}s (the state machine timeout still terminates the cluster)" >&2
    exit 1
  fi
  sleep 30
  STATUS="$(aws stepfunctions describe-execution --execution-arn "$EXEC" --query status --output text)"
  echo "SCHOLARCHAIN_PIPELINE_STATUS execution=$NAME status=$STATUS elapsed=$(($(date +%s) - START))s"
done

if [ "$STATUS" != "SUCCEEDED" ]; then
  sc_step "failure-evidence"
  aws stepfunctions get-execution-history --execution-arn "$EXEC" --reverse-order --max-items 25 \
    --query 'events[?contains(type, `Failed`) || contains(type, `TimedOut`) || contains(type, `Aborted`)]' --output json
  echo "SCHOLARCHAIN_PIPELINE_EVIDENCE events_queue=$QUEUE emr_logs=s3://$(sc_tf output -json bucket_names | jq -r .logs)/emr/"
  sc_fail "pipeline execution $NAME ended $STATUS"
fi
echo "SCHOLARCHAIN_PIPELINE_SUCCEEDED execution=$NAME hadoop_out=$HADOOP_OUT spark_out=$SPARK_OUT git_sha=$SHA"
