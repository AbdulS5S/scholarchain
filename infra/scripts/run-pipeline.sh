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
#
# Records (printed and written to infra/plans/<env>/pipeline-runs/<execution>.json,
# pipeline-run.v1; deploy-engineer copies it into releases/pipeline-runs/**):
#   dataset snapshot  input prefix, object count, total bytes, sha256 over the sorted
#                     "key etag size" listing (first 10000 keys), datasets/dataset-manifest.yaml sha256
#   run ids           execution name and ARN, EMR cluster id (from the execution history)
#   configuration     execution input, EMR ceiling, approved bound, threshold, git SHA, Region
#   output locations  Hadoop and Spark output prefixes, EMR log prefix, events queue
# Environment: AWS credentials for the pipeline operator role, SCHOLARCHAIN_MAX_EMR_INSTANCES,
#   SCHOLARCHAIN_AWS_TIMEOUT, SCHOLARCHAIN_OUT_DIR.
# Exit: 0 SUCCEEDED; 1 execution failed or wait exceeded; 2 usage; 5 refused (dirty tree,
#   bounds, missing inputs or jars).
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
    -h | --help) sc_help ;;
    *) sc_usage "unknown argument: $1" ;;
  esac
  shift
done
printf '%s' "$LABEL" | grep -Eq '^[a-z0-9][a-z0-9-]{0,39}$' || sc_usage "--run-label must match ^[a-z0-9][a-z0-9-]{0,39}$"
printf '%s' "$INPUT_PREFIX" | grep -Eq '^raw/[A-Za-z0-9._/=-]+$' || sc_usage "--input-prefix must start with raw/ and use safe characters"
printf '%s' "$MAX_INSTANCES" | grep -Eq '^[0-9]+$' || sc_usage "--max-instances <n> is required"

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
[ "$CONFIGURED" -le "$THRESHOLD" ] || sc_refuse "configured EMR ceiling $CONFIGURED > SCHOLARCHAIN_MAX_EMR_INSTANCES $THRESHOLD (expensive scale change; escalate)"
[ "$CONFIGURED" -le "$MAX_INSTANCES" ] || sc_refuse "configured EMR ceiling $CONFIGURED > approved --max-instances $MAX_INSTANCES"
[ -n "$HADOOP_MAIN" ] || sc_refuse "hadoop_main_class is empty: set it to scholarchain.hadoop.EmrPipeline (the pinned Main-Class of the hadoop jar manifest)"
TIMEOUT="${WAIT_SECONDS:-15000}"
printf '%s' "$TIMEOUT" | grep -Eq '^[0-9]+$' || sc_fail "--wait-seconds must be an integer"

sc_step "verify-deployed-revision"
FOUND="$(sc_aws_read s3api list-objects-v2 --bucket "$RAW" --prefix "$INPUT_PREFIX" --max-keys 1 --query 'length(Contents || `[]`)' --output text)"
[ "$FOUND" != "0" ] || sc_refuse "no input objects under s3://$RAW/$INPUT_PREFIX"
for jar in scholarchain-hadoop-job.jar scholarchain-spark-job.jar; do
  sc_aws_read s3api head-object --bucket "$ARTIFACTS" --key "jars/$SHA/$jar" > /dev/null || sc_refuse "s3://$ARTIFACTS/jars/$SHA/$jar missing: deploy revision $SHA first"
done
# The EMR bootstrap (node-setup-v2) installs the Spark Scala 2.13 distribution from these
# objects and fails the cluster on a checksum mismatch; refuse before a cluster is created.
SPARK213_PREFIX="$(sc_spark213_field .s3_prefix)"
SPARK213_PINS="$(sc_spark213_pins)"
while read -r f s; do
  GOT="$(sc_aws_read s3api head-object --bucket "$ARTIFACTS" --key "$SPARK213_PREFIX/$f" --query 'Metadata.sha512' --output text 2> /dev/null || true)"
  [ "$GOT" = "$s" ] || sc_refuse "s3://$ARTIFACTS/$SPARK213_PREFIX/$f missing or without the pinned sha512 metadata: run deploy.sh first"
done <<< "$SPARK213_PINS"
echo "SCHOLARCHAIN_PIPELINE_SPARK213 s3://$ARTIFACTS/$SPARK213_PREFIX/ files=$(printf '%s\n' "$SPARK213_PINS" | grep -c .) sha512=pinned"

sc_step "dataset-snapshot"
SNAP_TMP="$(mktemp "${TMPDIR:-/tmp}/scholarchain-snapshot.XXXXXX")"
sc_register_temp "$SNAP_TMP"
sc_aws_read s3api list-objects-v2 --bucket "$RAW" --prefix "$INPUT_PREFIX" --max-items 10000 \
  --query 'Contents[].[Key,ETag,Size]' --output text | LC_ALL=C sort > "$SNAP_TMP"
SNAP_OBJECTS="$(grep -c . "$SNAP_TMP" || true)"
SNAP_BYTES="$(awk '{s += $NF} END {printf "%d", s}' "$SNAP_TMP")"
SNAP_SHA="$(sc_sha256 "$SNAP_TMP")"
MANIFEST_SHA="$([ -f "$SC_REPO_ROOT/datasets/dataset-manifest.yaml" ] && sc_sha256 "$SC_REPO_ROOT/datasets/dataset-manifest.yaml" || echo none)"
echo "SCHOLARCHAIN_PIPELINE_SNAPSHOT input=s3://$RAW/$INPUT_PREFIX objects=$SNAP_OBJECTS bytes=$SNAP_BYTES listing_sha256=$SNAP_SHA dataset_manifest_sha256=$MANIFEST_SHA (listing capped at 10000 keys)"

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
    hadoop: {jar: $hjar, args: ["--input", $hin, "--out", $hout, "--run-label", $label]},
    spark: {jar: $sjar, hadoopOut: $hout, out: $sout}}')"
# The Spark main class and spark-submit command line are pinned in the state machine (review m5);
# the Hadoop step runs the hadoop jar's manifest Main-Class (no MainClass is passed, or hadoop jar
# would hand the class name to EmrPipeline as an argument). HADOOP_MAIN and SPARK_MAIN are read
# above only to refuse a run without a pinned entrypoint.
# Both steps receive the execution name as --run-label (EmrPipeline requires it and records it
# in _emr-run.json; CollaborationJob records it in its run and load manifests). The label
# matches ^[a-z0-9][a-z0-9-]{0,63}$ (at most 40 + 1 + 12 characters here).
# After SUCCEEDED, the storage load is a separate on-demand loader task (see the loader task
# definition in infra/terraform/modules/compute/main.tf):
#   load --spark-out <SPARK_OUT> --run-id <Spark runId from SPARK_OUT/_run-manifest.json>
echo "SCHOLARCHAIN_PIPELINE_ENTRYPOINTS hadoop_main=$HADOOP_MAIN spark_main=$SPARK_MAIN (pinned in the state machine)"

echo "SCHOLARCHAIN_PIPELINE_INTENT env=$ENV_NAME execution=$NAME git_sha=$SHA max_instances=$CONFIGURED approved=$MAX_INSTANCES threshold=$THRESHOLD wait_seconds=$TIMEOUT"
printf '%s\n' "$INPUT" | sed 's/^/SCHOLARCHAIN_PIPELINE_INPUT /'

sc_step "start-execution"
RUN_START="$(sc_now)"
# Not retried: a second StartExecution with the same name is rejected by Step Functions anyway.
EXEC="$(sc_aws_mutate stepfunctions start-execution --state-machine-arn "$SM" --name "$NAME" --input "$INPUT" --query executionArn --output text)"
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
  STATUS="$(sc_aws_read stepfunctions describe-execution --execution-arn "$EXEC" --query status --output text)"
  echo "SCHOLARCHAIN_PIPELINE_STATUS execution=$NAME status=$STATUS elapsed=$(($(date +%s) - START))s"
done

sc_step "run-record"
LOGS="$(sc_tf output -json bucket_names | jq -r .logs)"
CLUSTER_ID="$(sc_aws_read stepfunctions get-execution-history --execution-arn "$EXEC" --max-items 200 --output json |
  jq -r '[.events[]? | (.taskSucceededEventDetails.output // empty) | (try fromjson catch {}) | .ClusterId? // empty] | first // "unknown"')"
RUN_DIR="$SC_OUT_ROOT/$ENV_NAME/pipeline-runs"
mkdir -p "$RUN_DIR"
jq -n --arg env "$ENV_NAME" --arg name "$NAME" --arg exec "$EXEC" --arg status "$STATUS" --arg sha "$SHA" \
  --arg region "$AWS_REGION" --arg start "$RUN_START" --arg end "$(sc_now)" --arg cluster "$CLUSTER_ID" \
  --arg input "s3://$RAW/$INPUT_PREFIX" --argjson objects "${SNAP_OBJECTS:-0}" --argjson bytes "${SNAP_BYTES:-0}" \
  --arg listing "$SNAP_SHA" --arg dmanifest "$MANIFEST_SHA" \
  --argjson configured "$CONFIGURED" --argjson approved "$MAX_INSTANCES" --argjson threshold "$THRESHOLD" \
  --argjson exec_input "$INPUT" --arg hout "$HADOOP_OUT" --arg sout "$SPARK_OUT" \
  --arg emr_logs "s3://$LOGS/emr/" --arg queue "$QUEUE" \
  '{schema: "pipeline-run.v1", env: $env, execution_name: $name, execution_arn: $exec, status: $status,
    emr_cluster_id: $cluster, git_sha: $sha, region: $region, started_at: $start, ended_at: $end,
    dataset_snapshot: {input: $input, objects: $objects, bytes: $bytes, listing_sha256: $listing,
                       listing_cap: 10000, dataset_manifest_sha256: $dmanifest},
    configuration: {emr_max_instances: $configured, approved_max_instances: $approved, threshold: $threshold,
                    execution_input: $exec_input},
    outputs: {hadoop: $hout, spark: $sout, emr_logs: $emr_logs, events_queue: $queue}}' > "$RUN_DIR/$NAME.json"
echo "SCHOLARCHAIN_PIPELINE_RECORD $RUN_DIR/$NAME.json emr_cluster_id=$CLUSTER_ID status=$STATUS"

if [ "$STATUS" != "SUCCEEDED" ]; then
  sc_step "failure-evidence"
  sc_aws_read stepfunctions get-execution-history --execution-arn "$EXEC" --reverse-order --max-items 25 \
    --query 'events[?contains(type, `Failed`) || contains(type, `TimedOut`) || contains(type, `Aborted`)]' --output json
  echo "SCHOLARCHAIN_PIPELINE_EVIDENCE events_queue=$QUEUE emr_logs=s3://$LOGS/emr/"
  sc_fail "pipeline execution $NAME ended $STATUS"
fi
echo "SCHOLARCHAIN_PIPELINE_SUCCEEDED execution=$NAME hadoop_out=$HADOOP_OUT spark_out=$SPARK_OUT git_sha=$SHA"
