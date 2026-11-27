#!/usr/bin/env bash
# cleanup.sh: destroy the course (dev) environment from a saved, approved destroy plan.
# Executed only by deploy-engineer after an explicit human approval that names the
# environment and lists every resource to destroy. No interactive prompts: the explicit
# flags below are the confirmation.
#
# Usage: infra/scripts/cleanup.sh dev --plan <dev-...-destroy.tfplan> --release-record <record>
#          --confirm-destroy dev --expect-resource-count <n> --evidence-archive <dir>
#
# Human confirmation (all required): the human's approval names the environment and lists
# every resource (the SCHOLARCHAIN_CLEANUP_DESTROY lines of a --list-only run, or the plan
# summary), --confirm-destroy repeats the environment, --expect-resource-count repeats the
# approved count, and the permission prompt approves the exact command.
#   --list-only   print every resource the plan would destroy and stop (no apply; still needs
#                 the plan and release record, not the confirmation flags)
#
# Preservation policy: the remote-state bucket and lock (bootstrap root) are never in this
# plan; local infra/plans/** (plans, checksums, deployment and pipeline records), releases/**,
# docs/**, and experiments/results/raw/** are never touched. Bucket contents (logs included)
# ARE destroyed, so --evidence-archive must name an archive-evidence.sh dev archive whose
# SHA256SUMS verifies; the human should copy any needed S3 logs into it first.
# Exit: 0 destroyed and state empty; 1 failure; 2 usage; 5 refused (count, record, checksum,
#   confirmation, evidence archive, or cleanup_mode mismatch).
#
# Refuses: any env other than dev (prod is persistent); a plan that is not destroy-only; a plan
# whose sha256 != record plan_sha256 or whose name != record plan_file; a record env != dev;
# an environment not in cleanup_mode; a resource count that differs from the approved count.
# Every resource to be destroyed is printed (SCHOLARCHAIN_CLEANUP_DESTROY) BEFORE apply.
# The remote-state bucket (bootstrap root) is never touched.
set -euo pipefail
SC_SCRIPT_NAME="cleanup.sh"
# shellcheck source=infra/scripts/lib.sh
. "$(dirname "$0")/lib.sh"

ENV_NAME="${1:-}"
sc_require_env "$ENV_NAME"
shift
[ "$ENV_NAME" = "dev" ] || sc_fail "cleanup.sh only destroys the dev course environment; prod is persistent"
PLAN="" RECORD="" CONFIRM="" EXPECT="" ARCHIVE="" LIST_ONLY=false
while [ $# -gt 0 ]; do
  case "$1" in
    --plan) PLAN="${2:-}"; shift ;;
    --release-record) RECORD="${2:-}"; shift ;;
    --confirm-destroy) CONFIRM="${2:-}"; shift ;;
    --expect-resource-count) EXPECT="${2:-}"; shift ;;
    --evidence-archive) ARCHIVE="${2:-}"; shift ;;
    --list-only) LIST_ONLY=true ;;
    -h | --help) sc_help ;;
    *) sc_usage "unknown argument: $1" ;;
  esac
  shift
done
sc_require_tools terraform jq git
[ -n "$PLAN" ] && [ -f "$PLAN" ] || sc_usage "--plan <existing destroy plan> is required"
[ -n "$RECORD" ] || sc_usage "--release-record <record> is required"
if [ "$LIST_ONLY" = false ]; then
  [ "$CONFIRM" = "$ENV_NAME" ] || sc_refuse "--confirm-destroy $ENV_NAME is required"
  printf '%s' "$EXPECT" | grep -Eq '^[0-9]+$' || sc_refuse "--expect-resource-count <n> is required"
  [ -n "$ARCHIVE" ] && [ -f "$ARCHIVE/index.json" ] && [ -f "$ARCHIVE/SHA256SUMS" ] ||
    sc_refuse "--evidence-archive <archive-evidence.sh output dir> is required (index.json and SHA256SUMS)"
  [ "$(jq -r .env "$ARCHIVE/index.json")" = "$ENV_NAME" ] || sc_refuse "evidence archive env is not $ENV_NAME"
  (cd "$ARCHIVE" && shasum -a 256 -c SHA256SUMS > /dev/null) || sc_refuse "evidence archive $ARCHIVE fails its SHA256SUMS check"
  echo "SCHOLARCHAIN_CLEANUP_PRESERVED evidence_archive=$ARCHIVE sha256sums_sha256=$(sc_sha256 "$ARCHIVE/SHA256SUMS")"
fi
echo "SCHOLARCHAIN_CLEANUP_PRESERVED never_touched=\"bootstrap state bucket and lock, infra/plans/**, releases/**, docs/**, experiments/results/raw/**\""

sc_step "verify-release-record"
REC_ENV="$(sc_require_record_field "$RECORD" env)"
REC_PLAN="$(sc_require_record_field "$RECORD" plan_file)"
REC_SUM="$(sc_require_record_field "$RECORD" plan_sha256)"
ACTUAL_SUM="$(sc_sha256 "$PLAN")"
[ "$REC_ENV" = "$ENV_NAME" ] || sc_refuse "record env '$REC_ENV' != '$ENV_NAME'"
[ "$REC_PLAN" = "$(basename "$PLAN")" ] || sc_refuse "record plan_file '$REC_PLAN' != '$(basename "$PLAN")'"
[ "$REC_SUM" = "$ACTUAL_SUM" ] || sc_refuse "plan checksum $ACTUAL_SUM != approved $REC_SUM"

sc_tf_init "$ENV_NAME"
[ "$(sc_tf_output cleanup_mode)" = "true" ] || sc_refuse "environment is not in cleanup_mode; deletion protection would block (and must stay)"

sc_step "list-resources-to-destroy"
PLAN_JSON="$(sc_plan_json "$PLAN")"
PLAN_CHANGES="$PLAN_JSON.changes"
sc_register_temp "$PLAN_JSON" "$PLAN_CHANGES"
sc_plan_changes_to "$PLAN_JSON" "$PLAN_CHANGES"
sc_plan_json_cleanup "$PLAN_JSON"
COUNT=0
OTHER=0
while read -r actions address type; do
  [ -n "$actions" ] || continue
  if [ "$actions" = "delete" ]; then
    COUNT=$((COUNT + 1))
    echo "SCHOLARCHAIN_CLEANUP_DESTROY address=$address type=$type"
  else
    OTHER=$((OTHER + 1))
    echo "SCHOLARCHAIN_CLEANUP_UNEXPECTED actions=$actions address=$address" >&2
  fi
done < "$PLAN_CHANGES"
rm -f "$PLAN_CHANGES"
echo "SCHOLARCHAIN_CLEANUP_SUMMARY destroy=$COUNT other=$OTHER expected=${EXPECT:-none}"
[ "$OTHER" -eq 0 ] || sc_refuse "plan is not destroy-only"
[ "$COUNT" -gt 0 ] || sc_refuse "plan destroys nothing"
if [ "$LIST_ONLY" = true ]; then
  echo "SCHOLARCHAIN_CLEANUP_LIST_ONLY env=$ENV_NAME destroy=$COUNT (nothing applied)"
  exit 0
fi
[ "$COUNT" -eq "$EXPECT" ] || sc_refuse "plan destroys $COUNT resources but approval lists $EXPECT"

echo "SCHOLARCHAIN_CLEANUP_INTENT env=$ENV_NAME applying destroy plan $(basename "$PLAN") ($COUNT resources, including bucket contents: buckets are force_destroy in cleanup mode)"
sc_step "terraform-apply-destroy"
sc_tf apply -input=false -no-color "$PLAN"

sc_step "verify-empty-state"
LEFT="$(sc_tf state list | wc -l | tr -d ' ')"
[ "$LEFT" = "0" ] || sc_fail "$LEFT resources remain in state after destroy"
echo "SCHOLARCHAIN_CLEANED env=$ENV_NAME destroyed=$COUNT"
