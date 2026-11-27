#!/usr/bin/env bash
# cleanup.sh: destroy the course (dev) environment from a saved, approved destroy plan.
# Executed only by deploy-engineer after an explicit human approval that names the
# environment and lists every resource to destroy. No interactive prompts: the explicit
# flags below are the confirmation.
#
# Usage: infra/scripts/cleanup.sh dev --plan <dev-...-destroy.tfplan> --release-record <record>
#          --confirm-destroy dev --expect-resource-count <n>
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
PLAN="" RECORD="" CONFIRM="" EXPECT=""
while [ $# -gt 0 ]; do
  case "$1" in
    --plan) PLAN="${2:-}"; shift ;;
    --release-record) RECORD="${2:-}"; shift ;;
    --confirm-destroy) CONFIRM="${2:-}"; shift ;;
    --expect-resource-count) EXPECT="${2:-}"; shift ;;
    *) sc_fail "unknown argument: $1" ;;
  esac
  shift
done
[ "$CONFIRM" = "$ENV_NAME" ] || sc_fail "--confirm-destroy $ENV_NAME is required"
[ -n "$PLAN" ] && [ -f "$PLAN" ] || sc_fail "--plan <existing destroy plan> is required"
[ -n "$RECORD" ] || sc_fail "--release-record <record> is required"
printf '%s' "$EXPECT" | grep -Eq '^[0-9]+$' || sc_fail "--expect-resource-count <n> is required"
sc_require_tools terraform jq git

sc_step "verify-release-record"
REC_ENV="$(sc_require_record_field "$RECORD" env)"
REC_PLAN="$(sc_require_record_field "$RECORD" plan_file)"
REC_SUM="$(sc_require_record_field "$RECORD" plan_sha256)"
ACTUAL_SUM="$(sc_sha256 "$PLAN")"
[ "$REC_ENV" = "$ENV_NAME" ] || sc_fail "record env '$REC_ENV' != '$ENV_NAME'"
[ "$REC_PLAN" = "$(basename "$PLAN")" ] || sc_fail "record plan_file '$REC_PLAN' != '$(basename "$PLAN")'"
[ "$REC_SUM" = "$ACTUAL_SUM" ] || sc_fail "plan checksum $ACTUAL_SUM != approved $REC_SUM"

sc_tf_init "$ENV_NAME"
[ "$(sc_tf_output cleanup_mode)" = "true" ] || sc_fail "environment is not in cleanup_mode; deletion protection would block (and must stay)"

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
echo "SCHOLARCHAIN_CLEANUP_SUMMARY destroy=$COUNT other=$OTHER expected=$EXPECT"
[ "$OTHER" -eq 0 ] || sc_fail "plan is not destroy-only"
[ "$COUNT" -eq "$EXPECT" ] || sc_fail "plan destroys $COUNT resources but approval lists $EXPECT"
[ "$COUNT" -gt 0 ] || sc_fail "plan destroys nothing"

echo "SCHOLARCHAIN_CLEANUP_INTENT env=$ENV_NAME applying destroy plan $(basename "$PLAN") ($COUNT resources, including bucket contents: buckets are force_destroy in cleanup mode)"
sc_step "terraform-apply-destroy"
sc_tf apply -input=false -no-color "$PLAN"

sc_step "verify-empty-state"
LEFT="$(sc_tf state list | wc -l | tr -d ' ')"
[ "$LEFT" = "0" ] || sc_fail "$LEFT resources remain in state after destroy"
echo "SCHOLARCHAIN_CLEANED env=$ENV_NAME destroyed=$COUNT"
