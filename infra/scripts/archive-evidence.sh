#!/usr/bin/env bash
# archive-evidence.sh: gather run evidence into one versioned, checksummed directory, and
# optionally copy it to an approved S3 prefix. Reads evidence; never edits or deletes it.
#
# Usage: infra/scripts/archive-evidence.sh <local|dev|prod> [--label <label>] [--out-dir <dir>]
#          [--release-record <releases/records/...>] [--cloudwatch --since <UTC ISO-8601>]
#          [--upload s3://<bucket>/evidence/<path>/ --confirm-upload s3://<bucket>/evidence/<path>/]
#
#   --label          label in the directory name (default "evidence"; ^[a-z0-9][a-z0-9-]{0,39}$)
#   --out-dir        parent directory (default infra/plans/evidence/, git-ignored)
#   --release-record copy this release record and the plan checksum files it names
#   --cloudwatch     export selected CloudWatch metrics (read-only GetMetricData; needs AWS
#                    credentials and the env's backend.hcl; dev/prod only). Without the flag,
#                    or with no credentials, the export is SKIPPED and says so.
#   --upload         copy the finished archive to this S3 prefix (an AWS write; never deletes;
#                    refused unless --confirm-upload repeats the same prefix and the prefix
#                    contains /evidence/). Not used in local testing.
#
# Collected (each section prints SCHOLARCHAIN_EVIDENCE section=<s> files=<n> or SKIPPED):
#   test-reports     modules/*/target/test-reports/*.xml, tests/ and datasets/tests/ reports,
#                    the sbt marker .claude/.last-test-run (copied, never written)
#   check-logs       latest infra/plans/check/<run>/ (check.sh)
#   plans            infra/plans/<env>/*.tfplan.sha256 and *.summary.json (checksums and
#                    summaries only; plan binaries and full plan text stay local)
#   packages         infra/plans/package/*/manifest.json and SHA256SUMS (image digests, jar sums)
#   deployments      infra/plans/<env>/deployments/*.json (deploy.sh records)
#   pipeline-runs    infra/plans/<env>/pipeline-runs/*.json (run-pipeline.sh records)
#   experiments      infra/plans/experiments/**/*.json + *.raw.sha256, and a listing with
#                    checksums of experiments/results/raw/** and load-tests/results/raw/**
#   releases         releases/records/**, releases/deployments/**, releases/pipeline-runs/**
#   cloudwatch       metrics.json (with --cloudwatch)
# Then: index.json (env, git_sha, created_at, sections) and SHA256SUMS over every file.
# Exit: 0 archived; 1 failure; 2 usage; 5 refused (target exists, upload not confirmed).
# Environment (optional): SCHOLARCHAIN_OUT_DIR, SCHOLARCHAIN_AWS_TIMEOUT, AWS_PROFILE.
set -euo pipefail
SC_SCRIPT_NAME="archive-evidence.sh"
# shellcheck source=infra/scripts/lib.sh
. "$(dirname "$0")/lib.sh"

ENV_NAME="${1:-}"
case "$ENV_NAME" in
  local | dev | prod) ;;
  -h | --help) sc_help ;;
  "") sc_usage "missing environment argument (local, dev, or prod)" ;;
  *) sc_usage "unknown environment '$ENV_NAME' (local, dev, or prod)" ;;
esac
shift
LABEL="evidence" PARENT="" RECORD="" CLOUDWATCH=false SINCE="" UPLOAD="" CONFIRM_UPLOAD=""
while [ $# -gt 0 ]; do
  case "$1" in
    --label) LABEL="${2:-}"; shift ;;
    --out-dir) PARENT="${2:-}"; shift ;;
    --release-record) RECORD="${2:-}"; shift ;;
    --cloudwatch) CLOUDWATCH=true ;;
    --since) SINCE="${2:-}"; shift ;;
    --upload) UPLOAD="${2:-}"; shift ;;
    --confirm-upload) CONFIRM_UPLOAD="${2:-}"; shift ;;
    -h | --help) sc_help ;;
    *) sc_usage "unknown argument: $1" ;;
  esac
  shift
done
printf '%s' "$LABEL" | grep -Eq '^[a-z0-9][a-z0-9-]{0,39}$' || sc_usage "--label must match ^[a-z0-9][a-z0-9-]{0,39}$"
[ -z "$RECORD" ] || [ -f "$RECORD" ] || sc_usage "release record not found: $RECORD"
if [ "$CLOUDWATCH" = true ]; then
  [ "$ENV_NAME" != local ] || sc_usage "--cloudwatch needs dev or prod"
  printf '%s' "$SINCE" | grep -Eq '^[0-9]{4}-[0-9]{2}-[0-9]{2}T[0-9]{2}:[0-9]{2}:[0-9]{2}Z$' || sc_usage "--cloudwatch needs --since <YYYY-MM-DDTHH:MM:SSZ>"
fi
if [ -n "$UPLOAD" ]; then
  printf '%s' "$UPLOAD" | grep -Eq '^s3://[a-z0-9.-]{3,63}/([A-Za-z0-9._=-]+/)*evidence/([A-Za-z0-9._=-]+/)*$' ||
    sc_usage "--upload must be s3://<bucket>/.../evidence/.../ ending in /"
  [ "$CONFIRM_UPLOAD" = "$UPLOAD" ] || sc_refuse "--confirm-upload must repeat the --upload prefix exactly"
fi
sc_require_tools git jq

SHA="$(sc_git_sha)"
DIRTY="$(git -C "$SC_REPO_ROOT" status --porcelain | wc -l | tr -d ' ')"
STAMP="$(date -u +%Y%m%dT%H%M%SZ)"
[ -n "$PARENT" ] || PARENT="$SC_OUT_ROOT/evidence"
DEST="$PARENT/$ENV_NAME-$LABEL-$STAMP-${SHA:0:12}"
[ ! -e "$DEST" ] || sc_refuse "$DEST already exists (archives are never overwritten)"
echo "SCHOLARCHAIN_EVIDENCE_INTENT env=$ENV_NAME git_sha=$SHA dirty_paths=$DIRTY dest=$DEST cloudwatch=$CLOUDWATCH upload=${UPLOAD:-none}"
echo "SCHOLARCHAIN_EVIDENCE_INTENT reads local evidence only$([ "$CLOUDWATCH" = true ] && printf ', CloudWatch GetMetricData (read)')$([ -n "$UPLOAD" ] && printf ', then copies the archive to S3 (write, no delete)')"
mkdir -p "$DEST"
SECTIONS="[]"

# copy_into <section> <file>...: copies files keeping their repo-relative path.
copy_into() {
  local section="$1" f rel
  shift
  for f in "$@"; do
    [ -f "$f" ] || continue
    rel="${f#"$SC_REPO_ROOT"/}"
    mkdir -p "$DEST/$section/$(dirname "$rel")"
    cp -p "$f" "$DEST/$section/$rel"
  done
}

finish_section() {
  local section="$1" n=0
  if [ -d "$DEST/$section" ]; then n="$(find "$DEST/$section" -type f | wc -l | tr -d ' ')"; fi
  if [ "$n" -gt 0 ]; then
    echo "SCHOLARCHAIN_EVIDENCE section=$section result=COLLECTED files=$n"
    SECTIONS="$(jq -c --arg s "$section" --argjson n "$n" '. + [{section: $s, result: "COLLECTED", files: $n}]' <<< "$SECTIONS")"
  else
    echo "SCHOLARCHAIN_EVIDENCE section=$section result=SKIPPED reason=\"${2:-no files found}\""
    SECTIONS="$(jq -c --arg s "$section" --arg r "${2:-no files found}" '. + [{section: $s, result: "SKIPPED", reason: $r}]' <<< "$SECTIONS")"
  fi
}

find_files() {
  # find_files <dir> <find args...>; prints nothing when <dir> is absent.
  local d="$1"
  shift
  [ -d "$d" ] || return 0
  find "$d" "$@" -type f -print
}

sc_step "test-reports"
FILES=()
while IFS= read -r f; do FILES+=("$f"); done < <(
  for d in "$SC_REPO_ROOT"/modules/*/target/test-reports "$SC_REPO_ROOT/tests/target/test-reports" "$SC_REPO_ROOT/datasets/tests/target/test-reports"; do
    find_files "$d" -name '*.xml'
  done
  [ ! -f "$SC_REPO_ROOT/.claude/.last-test-run" ] || printf '%s\n' "$SC_REPO_ROOT/.claude/.last-test-run"
)
copy_into test-reports "${FILES[@]+"${FILES[@]}"}"
finish_section test-reports "no sbt test reports (run infra/scripts/check.sh first)"

sc_step "check-logs"
LATEST_CHECK="$(find_files "$SC_OUT_ROOT/check" -name summary.txt | sort | tail -n 1)"
if [ -n "$LATEST_CHECK" ]; then
  mkdir -p "$DEST/check-logs"
  cp -Rp "$(dirname "$LATEST_CHECK")" "$DEST/check-logs/"
fi
finish_section check-logs "no infra/scripts/check.sh run found"

sc_step "plans"
if [ "$ENV_NAME" != local ]; then
  FILES=()
  while IFS= read -r f; do FILES+=("$f"); done < <(find_files "$SC_OUT_ROOT/$ENV_NAME" -maxdepth 1 \( -name '*.tfplan.sha256' -o -name '*.tfplan.summary.json' \))
  copy_into plans "${FILES[@]+"${FILES[@]}"}"
fi
finish_section plans "no saved plan checksums for $ENV_NAME"

sc_step "packages"
FILES=()
while IFS= read -r f; do FILES+=("$f"); done < <(find_files "$SC_OUT_ROOT/package" \( -name manifest.json -o -name SHA256SUMS \))
copy_into packages "${FILES[@]+"${FILES[@]}"}"
finish_section packages "no package.sh manifests"

sc_step "deployments"
if [ "$ENV_NAME" != local ]; then
  FILES=()
  while IFS= read -r f; do FILES+=("$f"); done < <(find_files "$SC_OUT_ROOT/$ENV_NAME/deployments" -name '*.json')
  copy_into deployments "${FILES[@]+"${FILES[@]}"}"
fi
finish_section deployments "no deploy.sh records for $ENV_NAME"

sc_step "pipeline-runs"
if [ "$ENV_NAME" != local ]; then
  FILES=()
  while IFS= read -r f; do FILES+=("$f"); done < <(find_files "$SC_OUT_ROOT/$ENV_NAME/pipeline-runs" -name '*.json')
  copy_into pipeline-runs "${FILES[@]+"${FILES[@]}"}"
fi
finish_section pipeline-runs "no run-pipeline.sh records for $ENV_NAME"

sc_step "experiments"
FILES=()
while IFS= read -r f; do FILES+=("$f"); done < <(find_files "$SC_OUT_ROOT/experiments" \( -name '*.json' -o -name '*.raw.sha256' \))
copy_into experiments "${FILES[@]+"${FILES[@]}"}"
RAW_LIST="$(for d in "$SC_REPO_ROOT/experiments/results/raw" "$SC_REPO_ROOT/load-tests/results/raw"; do
  find_files "$d" ! -name .gitkeep | sort | while read -r f; do printf '%s  %s\n' "$(sc_sha256 "$f")" "${f#"$SC_REPO_ROOT"/}"; done
done)"
if [ -n "$RAW_LIST" ]; then
  mkdir -p "$DEST/experiments"
  printf '%s\n' "$RAW_LIST" > "$DEST/experiments/raw-results.sha256"
fi
finish_section experiments "no experiment run records or raw results"

sc_step "releases"
FILES=()
while IFS= read -r f; do FILES+=("$f"); done < <(
  for d in records deployments pipeline-runs; do find_files "$SC_REPO_ROOT/releases/$d" ! -name .gitkeep; done
  [ -z "$RECORD" ] || printf '%s\n' "$(cd "$(dirname "$RECORD")" && pwd -P)/$(basename "$RECORD")"
)
copy_into releases "${FILES[@]+"${FILES[@]}"}"
if [ -n "$RECORD" ] && [ "$ENV_NAME" != local ]; then
  PF="$(sc_record_field "$RECORD" plan_file)"
  if [ -n "$PF" ] && [ -f "$SC_OUT_ROOT/$ENV_NAME/$PF.sha256" ]; then
    copy_into plans "$SC_OUT_ROOT/$ENV_NAME/$PF.sha256"
    echo "SCHOLARCHAIN_EVIDENCE plan_checksum plan_file=$PF sha256=$(cat "$SC_OUT_ROOT/$ENV_NAME/$PF.sha256") record_sha256=$(sc_record_field "$RECORD" plan_sha256)"
  fi
fi
finish_section releases "no release records"

sc_step "cloudwatch"
if [ "$CLOUDWATCH" = true ]; then
  sc_require_tools aws terraform
  if ACCOUNT="$(sc_aws_account optional)" && [ "$ACCOUNT" != unknown ]; then
    sc_tf_init "$ENV_NAME" > /dev/null
    AWS_REGION="$(sc_tf_output region)"
    export AWS_REGION
    CLUSTER="$(sc_tf_output ecs_cluster_name)"
    SERVICE="$(sc_tf_output api_service_name)"
    SM="$(sc_tf_output state_machine_arn)"
    QUERIES="$(jq -n --arg c "$CLUSTER" --arg s "$SERVICE" --arg sm "$SM" '[
      {Id: "api_cpu", MetricStat: {Metric: {Namespace: "AWS/ECS", MetricName: "CPUUtilization", Dimensions: [{Name: "ClusterName", Value: $c}, {Name: "ServiceName", Value: $s}]}, Period: 300, Stat: "Average"}},
      {Id: "api_mem", MetricStat: {Metric: {Namespace: "AWS/ECS", MetricName: "MemoryUtilization", Dimensions: [{Name: "ClusterName", Value: $c}, {Name: "ServiceName", Value: $s}]}, Period: 300, Stat: "Average"}},
      {Id: "sfn_started", MetricStat: {Metric: {Namespace: "AWS/States", MetricName: "ExecutionsStarted", Dimensions: [{Name: "StateMachineArn", Value: $sm}]}, Period: 300, Stat: "Sum"}},
      {Id: "sfn_failed", MetricStat: {Metric: {Namespace: "AWS/States", MetricName: "ExecutionsFailed", Dimensions: [{Name: "StateMachineArn", Value: $sm}]}, Period: 300, Stat: "Sum"}}]')"
    mkdir -p "$DEST/cloudwatch"
    sc_aws_read cloudwatch get-metric-data --metric-data-queries "$QUERIES" \
      --start-time "$SINCE" --end-time "$(sc_now)" --output json > "$DEST/cloudwatch/metrics.json"
    finish_section cloudwatch
  else
    finish_section cloudwatch "no AWS credentials (read-only export skipped)"
  fi
else
  finish_section cloudwatch "--cloudwatch not requested"
fi

sc_step "index"
jq -n --arg env "$ENV_NAME" --arg sha "$SHA" --argjson dirty "$DIRTY" --arg created "$(sc_now)" \
  --arg label "$LABEL" --argjson sections "$SECTIONS" \
  '{schema: "evidence-archive.v1", env: $env, label: $label, git_sha: $sha, dirty_paths: $dirty, created_at: $created, sections: $sections}' \
  > "$DEST/index.json"
(cd "$DEST" && find . -type f ! -name SHA256SUMS | sort | while read -r f; do printf '%s  %s\n' "$(sc_sha256 "$f")" "${f#./}"; done) > "$DEST/SHA256SUMS"
echo "SCHOLARCHAIN_EVIDENCE_ARCHIVE dir=$DEST files=$(wc -l < "$DEST/SHA256SUMS" | tr -d ' ') sha256sums_sha256=$(sc_sha256 "$DEST/SHA256SUMS")"

if [ -n "$UPLOAD" ]; then
  sc_step "upload"
  sc_require_tools aws
  TARGET="$UPLOAD$(basename "$DEST")/"
  EXISTING="$(sc_aws_read s3api list-objects-v2 --bucket "$(printf '%s' "${TARGET#s3://}" | cut -d/ -f1)" \
    --prefix "$(printf '%s' "${TARGET#s3://}" | cut -d/ -f2-)" --max-keys 1 --query 'length(Contents || `[]`)' --output text)"
  [ "$EXISTING" = "0" ] || sc_refuse "$TARGET already has objects (archives are never overwritten)"
  # s3 cp of the same files is idempotent, so one retry of the whole copy is safe.
  sc_retry_read 2 sc_with_timeout "${SCHOLARCHAIN_AWS_WAIT_TIMEOUT:-1800}" aws s3 cp --recursive --only-show-errors "$DEST/" "$TARGET"
  echo "SCHOLARCHAIN_EVIDENCE_UPLOADED target=$TARGET"
fi
echo "SCHOLARCHAIN_EVIDENCE_DONE dir=$DEST"
