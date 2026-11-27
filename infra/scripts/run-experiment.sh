#!/usr/bin/env bash
# run-experiment.sh: run ONE approved experiment manifest and record how it ran.
#
# Usage: infra/scripts/run-experiment.sh <experiments/manifests/<id>.json>
#          --approved-sha256 <sha256> [--dry-run]
#
# Approval mechanism (both are required; either alone is refused, exit 5):
#   1. The manifest carries an "approval" object written by the human:
#        {"approved": true, "approved_by": "<name>", "approved_at": "<UTC ISO-8601>",
#         "manifest_sha256": "<sha256 of the manifest without its approval object>"}
#      The checksum is `jq -S -c 'del(.approval)' <manifest> | shasum -a 256` (printed by
#      --dry-run as manifest_sha256), so any edit to the experiment after approval breaks it.
#   2. The same checksum is given on the command line (--approved-sha256), at the permission
#      prompt, by the human who approved it. Agents never write the approval object.
#
# Manifest (JSON, schema experiment-manifest.v1, under experiments/manifests/** only):
#   id            ^[a-z0-9][a-z0-9-]{0,63}$
#   environment   local | dev        (prod experiments are not run by this script)
#   region        AWS Region the experiment targets (recorded; "none" for local)
#   command       argv array; argv[0] must be "sbt" or a repo path under experiments/ or
#                 load-tests/. Run from the repo root with no shell interpretation.
#   limits        {timeout_seconds (required, <= 21600), max_emr_instances, max_cost_usd, ...}
#                 max_emr_instances must be <= SCHOLARCHAIN_MAX_EMR_INSTANCES (default 10).
#   metrics       array of metric locations (CloudWatch namespaces/metric names, S3 prefixes,
#                 or repo paths) recorded with the run
#   approval      see above
#
# Raw results: the command receives SCHOLARCHAIN_EXPERIMENT_RAW_DIR =
# experiments/results/raw/<id>/<run_id>/ (new; refused if it exists). After the command ends,
# every file there is checksummed and made read-only. Existing raw results are never edited.
# Run record: infra/plans/experiments/<id>/<run_id>.json (git-ignored; archive-evidence.sh
# collects it): commit SHA, dirty flag, manifest checksum, limits, start/end UTC, exit code,
# Region, metric locations, raw-result checksums.
# Environment: SCHOLARCHAIN_MAX_EMR_INSTANCES (default 10), SCHOLARCHAIN_OUT_DIR,
#   SC_EXPERIMENT_MANIFEST_ROOT (honored ONLY with --dry-run, for testing this script).
# Exit: 0 run succeeded (or dry run valid); otherwise the experiment command's exit code; 2 usage;
#   5 refused (unapproved, checksum mismatch, outside experiments/manifests, bounds exceeded,
#   dirty tree for a real run); 124 the experiment hit timeout_seconds.
set -euo pipefail
SC_SCRIPT_NAME="run-experiment.sh"
# shellcheck source=infra/scripts/lib.sh
. "$(dirname "$0")/lib.sh"

MANIFEST="" APPROVED_SUM="" DRY_RUN=false
while [ $# -gt 0 ]; do
  case "$1" in
    --approved-sha256) APPROVED_SUM="${2:-}"; shift ;;
    --dry-run) DRY_RUN=true ;;
    -h | --help) sc_help ;;
    -*) sc_usage "unknown argument: $1" ;;
    *) [ -z "$MANIFEST" ] || sc_usage "only one manifest per run"; MANIFEST="$1" ;;
  esac
  shift
done
[ -n "$MANIFEST" ] || sc_usage "missing manifest path"
[ -f "$MANIFEST" ] || sc_usage "manifest not found: $MANIFEST"
sc_require_tools git jq

sc_step "verify-location"
ROOT="$SC_REPO_ROOT/experiments/manifests"
if [ "$DRY_RUN" = true ] && [ -n "${SC_EXPERIMENT_MANIFEST_ROOT:-}" ]; then
  ROOT="$(cd "$SC_EXPERIMENT_MANIFEST_ROOT" && pwd -P)"
  echo "SCHOLARCHAIN_EXPERIMENT_TEST_ROOT manifest_root=$ROOT (dry run only)"
fi
ABS="$(cd "$(dirname "$MANIFEST")" && pwd -P)/$(basename "$MANIFEST")"
case "$ABS" in
  "$ROOT"/*.json) ;;
  *) sc_refuse "manifest $ABS is not a .json file under experiments/manifests/" ;;
esac

sc_step "verify-manifest"
jq -e 'type == "object"' "$ABS" > /dev/null 2>&1 || sc_refuse "manifest is not a JSON object"
COMPUTED="$(jq -S -c 'del(.approval)' "$ABS" | shasum -a 256 | awk '{print $1}')"
echo "SCHOLARCHAIN_EXPERIMENT_MANIFEST path=${ABS#"$SC_REPO_ROOT"/} manifest_sha256=$COMPUTED"
field() { jq -r "$1 // empty" "$ABS"; }
[ "$(field .schema)" = "experiment-manifest.v1" ] || sc_refuse "schema must be experiment-manifest.v1"
ID="$(field .id)"
printf '%s' "$ID" | grep -Eq '^[a-z0-9][a-z0-9-]{0,63}$' || sc_refuse "id must match ^[a-z0-9][a-z0-9-]{0,63}$"
ENV_NAME="$(field .environment)"
case "$ENV_NAME" in local | dev) ;; *) sc_refuse "environment must be local or dev (got '$ENV_NAME')" ;; esac
REGION="$(field .region)"
[ -n "$REGION" ] || sc_refuse "region is required (use \"none\" for local)"
TIMEOUT_S="$(field .limits.timeout_seconds)"
printf '%s' "$TIMEOUT_S" | grep -Eq '^[0-9]+$' || sc_refuse "limits.timeout_seconds (integer) is required"
[ "$TIMEOUT_S" -ge 1 ] && [ "$TIMEOUT_S" -le 21600 ] || sc_refuse "limits.timeout_seconds must be 1..21600"
MAX_EMR="$(field .limits.max_emr_instances)"
THRESHOLD="${SCHOLARCHAIN_MAX_EMR_INSTANCES:-10}"
if [ -n "$MAX_EMR" ]; then
  printf '%s' "$MAX_EMR" | grep -Eq '^[0-9]+$' || sc_refuse "limits.max_emr_instances must be an integer"
  [ "$MAX_EMR" -le "$THRESHOLD" ] || sc_refuse "limits.max_emr_instances $MAX_EMR > SCHOLARCHAIN_MAX_EMR_INSTANCES $THRESHOLD (expensive scale change; escalate)"
fi
jq -e '(.command | type) == "array" and (.command | length) > 0 and all(.command[]; type == "string")' "$ABS" > /dev/null ||
  sc_refuse "command must be a non-empty array of strings"
jq -e '(.metrics // []) | type == "array"' "$ABS" > /dev/null || sc_refuse "metrics must be an array"
ARGV0="$(jq -r '.command[0]' "$ABS")"
case "$ARGV0" in
  sbt) ;;
  experiments/* | load-tests/*)
    case "$ARGV0" in *..*) sc_refuse "command[0] must not contain '..'" ;; esac
    [ -f "$SC_REPO_ROOT/$ARGV0" ] || sc_refuse "command[0] $ARGV0 not found in the repository"
    ;;
  *) sc_refuse "command[0] must be sbt or a repo path under experiments/ or load-tests/ (got '$ARGV0')" ;;
esac

sc_step "verify-approval"
APPROVED="$(jq -r '.approval.approved // false' "$ABS")"
REC_SUM="$(field .approval.manifest_sha256)"
APPROVED_BY="$(field .approval.approved_by)"
APPROVED_AT="$(field .approval.approved_at)"
APPROVAL_OK=true
REASONS=""
[ "$APPROVED" = "true" ] || { APPROVAL_OK=false; REASONS="$REASONS approval.approved!=true"; }
[ -n "$APPROVED_BY" ] && [ -n "$APPROVED_AT" ] || { APPROVAL_OK=false; REASONS="$REASONS approval.approved_by/approved_at missing"; }
[ "$REC_SUM" = "$COMPUTED" ] || { APPROVAL_OK=false; REASONS="$REASONS approval.manifest_sha256!=computed"; }
[ "$APPROVED_SUM" = "$COMPUTED" ] || { APPROVAL_OK=false; REASONS="$REASONS --approved-sha256!=computed"; }
if [ "$APPROVAL_OK" = false ]; then
  sc_refuse "manifest $ID is not approved for execution:$REASONS"
fi
echo "SCHOLARCHAIN_EXPERIMENT_APPROVED id=$ID approved_by=$APPROVED_BY approved_at=$APPROVED_AT manifest_sha256=$COMPUTED"

SHA="$(sc_git_sha)"
RUN_ID="$ID-$(date -u +%Y%m%dT%H%M%SZ)-${SHA:0:12}"
RAW_DIR="$SC_REPO_ROOT/experiments/results/raw/$ID/$RUN_ID"
REC_DIR="$SC_OUT_ROOT/experiments/$ID"
CMD_PRINT="$(jq -r '.command | map(@sh) | join(" ")' "$ABS")"
echo "SCHOLARCHAIN_EXPERIMENT_INTENT id=$ID run_id=$RUN_ID env=$ENV_NAME region=$REGION git_sha=$SHA timeout_s=$TIMEOUT_S max_emr_instances=${MAX_EMR:-none} raw_dir=${RAW_DIR#"$SC_REPO_ROOT"/}"
echo "SCHOLARCHAIN_EXPERIMENT_INTENT command: $CMD_PRINT"
jq -c '.limits' "$ABS" | sed 's/^/SCHOLARCHAIN_EXPERIMENT_LIMITS /'
jq -c '.metrics // []' "$ABS" | sed 's/^/SCHOLARCHAIN_EXPERIMENT_METRICS /'

if [ "$DRY_RUN" = true ]; then
  echo "SCHOLARCHAIN_EXPERIMENT_DRY_RUN id=$ID result=VALID (nothing executed, nothing written)"
  exit 0
fi

sc_step "verify-tree"
sc_require_clean_tree
[ ! -e "$RAW_DIR" ] || sc_refuse "raw result directory already exists: $RAW_DIR (raw results are never overwritten)"
mkdir -p "$RAW_DIR" "$REC_DIR"

sc_step "run"
START="$(sc_now)"
CMD=()
while IFS= read -r -d '' a; do CMD+=("$a"); done < <(jq -j '.command[] | ., "\u0000"' "$ABS")
RC=0
(cd "$SC_REPO_ROOT" && sc_with_timeout "$TIMEOUT_S" \
  env SCHOLARCHAIN_EXPERIMENT_RAW_DIR="$RAW_DIR" SCHOLARCHAIN_EXPERIMENT_RUN_ID="$RUN_ID" "${CMD[@]}") || RC=$?
END="$(sc_now)"
echo "SCHOLARCHAIN_EXPERIMENT_FINISHED id=$ID run_id=$RUN_ID exit=$RC start=$START end=$END"

sc_step "seal-raw-results"
SUMS="$(cd "$RAW_DIR" && find . -type f | sort | while read -r f; do printf '%s  %s\n' "$(sc_sha256 "$f")" "${f#./}"; done)"
printf '%s\n' "$SUMS" | grep -v '^$' > "$REC_DIR/$RUN_ID.raw.sha256" || true
chmod -R a-w "$RAW_DIR"
FILES="$(printf '%s\n' "$SUMS" | grep -c . || true)"

sc_step "record"
jq -n \
  --arg id "$ID" --arg run "$RUN_ID" --arg sha "$SHA" --arg env "$ENV_NAME" --arg region "$REGION" \
  --arg manifest "${ABS#"$SC_REPO_ROOT"/}" --arg msum "$COMPUTED" --arg by "$APPROVED_BY" --arg at "$APPROVED_AT" \
  --arg start "$START" --arg end "$END" --argjson rc "$RC" --arg raw "${RAW_DIR#"$SC_REPO_ROOT"/}" \
  --arg sums "${REC_DIR#"$SC_REPO_ROOT"/}/$RUN_ID.raw.sha256" --argjson files "$FILES" \
  --slurpfile m "$ABS" \
  '{schema: "experiment-run.v1", id: $id, run_id: $run, git_sha: $sha, environment: $env, region: $region,
    manifest: $manifest, manifest_sha256: $msum, approved_by: $by, approved_at: $at,
    command: $m[0].command, limits: $m[0].limits, metrics: ($m[0].metrics // []),
    started_at: $start, ended_at: $end, exit_code: $rc,
    raw_results_dir: $raw, raw_results_sha256: $sums, raw_result_files: $files}' > "$REC_DIR/$RUN_ID.json"
echo "SCHOLARCHAIN_EXPERIMENT_RECORD $REC_DIR/$RUN_ID.json"
[ "$RC" -eq 0 ] || exit "$RC"
echo "SCHOLARCHAIN_EXPERIMENT_DONE id=$ID run_id=$RUN_ID raw_files=$FILES"
