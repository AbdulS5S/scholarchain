#!/usr/bin/env bash
# derive-exp-a.sh: derive the Experiment A summary from one raw collection. Owner: experiment-engineer.
#
# Usage: experiments/scripts/derive-exp-a.sh <raw dir from collect-exp-a.sh>
#          --ec2-usd-per-hour <rate> --emr-usd-per-hour <rate> --price-source <text>
#
# Reads only the raw directory (verifies its SHA256SUMS first; refuses on mismatch). Writes a new
# directory experiments/results/derived/exp-a-hadoop-spark-baseline/<raw dir name>/ with
# summary.json and summary.tsv. Never touches the raw directory. No AWS calls.
#
# Estimated cost = sum over EMR instances of (instance end - instance start) hours x
# (EC2 on-demand rate + EMR surcharge rate). It is an estimate: it ignores the per-second billing
# minimum, EBS, S3 requests, NAT and Step Functions charges. The rates and their source are inputs
# and are recorded in summary.json. All instances are assumed to be the same type (the dev
# cluster uses one type for primary and core); the summary lists the types seen so a mismatch
# is visible.
set -euo pipefail
RAW="" EC2="" EMR="" SRC=""
usage() { echo "usage: $0 <raw dir> --ec2-usd-per-hour <r> --emr-usd-per-hour <r> --price-source <text>" >&2; exit 2; }
while [ $# -gt 0 ]; do
  case "$1" in
    --ec2-usd-per-hour) EC2="${2:-}"; shift ;;
    --emr-usd-per-hour) EMR="${2:-}"; shift ;;
    --price-source) SRC="${2:-}"; shift ;;
    -*) usage ;;
    *) RAW="$1" ;;
  esac
  shift
done
[ -n "$RAW" ] && [ -d "$RAW" ] && [ -n "$SRC" ] || usage
printf '%s' "$EC2" | grep -Eq '^[0-9]+(\.[0-9]+)?$' || usage
printf '%s' "$EMR" | grep -Eq '^[0-9]+(\.[0-9]+)?$' || usage
ROOT="$(cd "$(dirname "$0")/../.." && pwd -P)"
RAW="$(cd "$RAW" && pwd -P)"
case "$RAW" in "$ROOT"/experiments/results/raw/*) ;; *) echo "REFUSED: not a raw result directory" >&2; exit 5 ;; esac
(cd "$RAW" && shasum -a 256 -c SHA256SUMS > /dev/null) || { echo "REFUSED: SHA256SUMS does not verify for $RAW" >&2; exit 5; }
OUT="$ROOT/experiments/results/derived/exp-a-hadoop-spark-baseline/$(basename "$RAW")"
[ ! -e "$OUT" ] || { echo "REFUSED: $OUT exists" >&2; exit 5; }

j() { if [ -s "$RAW/$1" ] && jq -e . "$RAW/$1" > /dev/null 2>&1; then cat "$RAW/$1"; else echo null; fi; }
TMP="$(mktemp -d "${TMPDIR:-/tmp}/derive-exp-a.XXXXXX")"
trap 'rm -rf "$TMP"' EXIT
j collection.json > "$TMP/collection.json"
j execution.json > "$TMP/execution.json"
j emr-describe-cluster.json > "$TMP/cluster.json"
j emr-list-steps.json > "$TMP/steps.json"
j emr-list-instances.json > "$TMP/instances.json"
j s3/hadoop/_pipeline.json > "$TMP/pipeline.json"
j s3/spark/_stage-metrics.json > "$TMP/stages.json"
j s3/spark/_run-manifest.json > "$TMP/spark-manifest.json"
j s3/hadoop-out-listing.json > "$TMP/hlist.json"
j s3/spark-out-listing.json > "$TMP/slist.json"

mkdir -p "$OUT"
jq -n --slurpfile c "$TMP/collection.json" --slurpfile e "$TMP/execution.json" \
  --slurpfile cl "$TMP/cluster.json" --slurpfile st "$TMP/steps.json" --slurpfile in "$TMP/instances.json" \
  --slurpfile p "$TMP/pipeline.json" --slurpfile sm "$TMP/stages.json" --slurpfile sr "$TMP/spark-manifest.json" \
  --slurpfile hl "$TMP/hlist.json" --slurpfile sl "$TMP/slist.json" \
  --argjson ec2 "$EC2" --argjson emr "$EMR" --arg src "$SRC" --arg raw "${RAW#"$ROOT"/}" \
  --arg rawsum "$(shasum -a 256 "$RAW/SHA256SUMS" | awk '{print $1}')" '
  # AWS CLI timestamps: epoch numbers (v1) or ISO-8601 with an offset (v2).
  def ts: if . == null then null elif type == "number" then .
    else (sub("\\.[0-9]+"; "") | if test("Z$") then strptime("%Y-%m-%dT%H:%M:%SZ") | mktime
      else (capture("^(?<d>.{19})(?<s>[+-])(?<h>[0-9]{2}):(?<m>[0-9]{2})$") as $x
        | ($x.d + "Z" | strptime("%Y-%m-%dT%H:%M:%SZ") | mktime)
          - (if $x.s == "+" then 1 else -1 end) * (($x.h | tonumber) * 3600 + ($x.m | tonumber) * 60)) end) end;
  def secs(a; b): if (a | ts) != null and (b | ts) != null then ((b | ts) - (a | ts)) else null end;
  def sumk(re): [.[]?.counters // {} | to_entries[] | select(.key | test(re)) | .value] | add // 0;
  ($c[0] // {}) as $c | ($e[0] // {}) as $e | ($cl[0].Cluster // {}) as $cl |
  [($in[0].Instances // [])[] | {id: .Ec2InstanceId, type: .InstanceType, state: .Status.State,
     hours: ((secs(.Status.Timeline.CreationDateTime; (.Status.Timeline.EndDateTime // $e.stopDate)) // 0) / 3600)}] as $inst |
  ($p[0].jobs // []) as $jobs |
  {schema: "exp-a-summary.v1", raw_results_dir: $raw, raw_sha256sums_sha256: $rawsum,
   run_ids: {execution_arn: $c.execution_arn, execution_name: $c.execution_name, emr_cluster_id: $c.emr_cluster_id,
             hadoop_run_id: ($p[0].manifest.runId // $p[0].manifest.recorded.runId // null),
             spark_run_id: ($sr[0].recorded.runId // $sr[0].runId // null)},
   region: $c.region,
   execution: {status: $e.status, start: $e.startDate, stop: $e.stopDate, duration_s: secs($e.startDate; $e.stopDate),
               error: ($e.error // null), cause: ($e.cause // null)},
   cluster: {state: $cl.Status.State, state_reason: $cl.Status.StateChangeReason, release: $cl.ReleaseLabel,
             normalized_instance_hours: $cl.NormalizedInstanceHours,
             created: $cl.Status.Timeline.CreationDateTime, ready: $cl.Status.Timeline.ReadyDateTime,
             ended: $cl.Status.Timeline.EndDateTime,
             provisioning_s: secs($cl.Status.Timeline.CreationDateTime; $cl.Status.Timeline.ReadyDateTime)},
   steps: [($st[0].Steps // [])[] | {id: .Id, name: .Name, state: .Status.State,
             failure: (.Status.FailureDetails // null),
             duration_s: secs(.Status.Timeline.StartDateTime; .Status.Timeline.EndDateTime)}],
   instances: {count: ($inst | length), types: ($inst | map(.type) | unique), instance_hours: ($inst | map(.hours) | add // 0),
               failed: ($inst | map(select(.state != "TERMINATED" and .state != "RUNNING")) | length)},
   hadoop: {jobs: ($jobs | length),
            map_input_records: ($jobs | sumk("MAP_INPUT_RECORDS$")),
            reduce_output_records: ($jobs | sumk("REDUCE_OUTPUT_RECORDS$")),
            launched_maps: ($jobs | sumk("TOTAL_LAUNCHED_MAPS$")),
            launched_reduces: ($jobs | sumk("TOTAL_LAUNCHED_REDUCES$")),
            failed_tasks: ($jobs | sumk("NUM_FAILED_(MAPS|REDUCES)$")),
            reduce_shuffle_bytes: ($jobs | sumk("REDUCE_SHUFFLE_BYTES$")),
            per_job: [$jobs[] | {job, reducers, reused, counters}],
            output_objects: (($hl[0].Contents // []) | length),
            output_bytes: (($hl[0].Contents // []) | map(.Size) | add // 0)},
   spark: {stages_observed: ($sm[0].stagesObserved // null), totals: ($sm[0].totals // null),
           failed_stages: (($sm[0].stages // []) | map(select(.failed)) | length),
           input_records: (($sm[0].stages // []) | map(.inputRecords) | add // null),
           output_records: (($sm[0].stages // []) | map(.outputRecords) | add // null),
           output_objects: (($sl[0].Contents // []) | length),
           output_bytes: (($sl[0].Contents // []) | map(.Size) | add // 0)},
   estimated_cost_usd: {value: (($inst | map(.hours) | add // 0) * ($ec2 + $emr)),
                        formula: "sum(instance hours) x (ec2_usd_per_hour + emr_usd_per_hour)",
                        ec2_usd_per_hour: $ec2, emr_usd_per_hour: $emr, price_source: $src,
                        excludes: "EBS, S3 requests, NAT, Step Functions, CloudWatch; per-second billing minimum"},
   collection: {failed_calls: $c.failed_calls, collected_to: $c.collected_to}}' > "$OUT/summary.json"
jq -r '["metric","value"], (paths(scalars) as $p | select(($p | map(tostring) | join(".")) | test("per_job") | not)
  | [($p | map(tostring) | join(".")), (getpath($p) | tostring)]) | @tsv' "$OUT/summary.json" > "$OUT/summary.tsv"
echo "EXP_A_DERIVED out=${OUT#"$ROOT"/} summary_sha256=$(shasum -a 256 "$OUT/summary.json" | awk '{print $1}')"
