#!/usr/bin/env bash
# plan.sh: create a saved, reviewable Terraform plan for one environment. Never applies.
#
# Usage: infra/scripts/plan.sh <dev|prod> [--destroy]
#
#   --destroy   create a destroy plan for infra/scripts/cleanup.sh (dev only)
#
# Output (under infra/plans/<env>/, never committed):
#   <env>-<sha12>-<utc>.tfplan          saved plan (input to deploy.sh or cleanup.sh)
#   <env>-<sha12>-<utc>.tfplan.txt      full `terraform plan` console output
#   <env>-<sha12>-<utc>.tfplan.show.txt full `terraform show` of the saved plan
#   <env>-<sha12>-<utc>.tfplan.sha256   checksum to copy into the release record
# The full plan output is always printed to stdout as well; nothing is hidden.
# Exit codes: 0 plan saved; 4 plan saved but it destroys or replaces a stateful resource
# (allowed only when the release record lists it in approved_stateful_changes); 1 failure.
set -euo pipefail
SC_SCRIPT_NAME="plan.sh"
# shellcheck source=infra/scripts/lib.sh
. "$(dirname "$0")/lib.sh"

ENV_NAME="${1:-}"
sc_require_env "$ENV_NAME"
shift
DESTROY=false
while [ $# -gt 0 ]; do
  case "$1" in
    --destroy) DESTROY=true ;;
    *) sc_fail "unknown argument: $1" ;;
  esac
  shift
done
if [ "$DESTROY" = true ] && [ "$ENV_NAME" != "dev" ]; then
  sc_fail "destroy plans are only produced for dev (cleanup mode); prod cleanup is a human decision outside these scripts"
fi

sc_require_tools terraform git jq
VARS="$SC_ENVS_DIR/$ENV_NAME/terraform.tfvars"
[ -f "$VARS" ] || sc_fail "missing $VARS"
sc_backend_file "$ENV_NAME" > /dev/null
sc_require_clean_tree

SHA="$(sc_git_sha)"
STAMP="$(date -u +%Y%m%dT%H%M%SZ)"
OUT_DIR="$SC_PLAN_DIR/$ENV_NAME"
BASE="$ENV_NAME-${SHA:0:12}-$STAMP$([ "$DESTROY" = true ] && printf -- '-destroy')"
PLAN="$OUT_DIR/$BASE.tfplan"

echo "SCHOLARCHAIN_PLAN_INTENT env=$ENV_NAME git_sha=$SHA destroy=$DESTROY plan=$PLAN"
echo "SCHOLARCHAIN_PLAN_INTENT will run: fmt -check, init (backend $ENV_NAME), validate, plan -out, show. No apply."

mkdir -p "$OUT_DIR"

sc_step "terraform-fmt-check"
terraform fmt -check -recursive "$SC_REPO_ROOT/infra/terraform"

sc_tf_init "$ENV_NAME"

sc_step "terraform-validate"
sc_tf validate -no-color

sc_step "terraform-plan"
PLAN_ARGS=(plan -input=false -lock=true -no-color -out="$PLAN" -var-file="$VARS" -var "image_tag=$SHA")
if [ "$DESTROY" = true ]; then
  PLAN_ARGS+=(-destroy)
fi
sc_tf "${PLAN_ARGS[@]}" 2>&1 | tee "$PLAN.txt"

sc_step "terraform-show"
sc_tf show -no-color "$PLAN" | tee "$PLAN.show.txt"

sc_step "plan-summary"
sc_plan_summary "$PLAN"

sc_sha256 "$PLAN" > "$PLAN.sha256"
echo "SCHOLARCHAIN_PLAN_FILE $PLAN"
echo "SCHOLARCHAIN_PLAN_SHA256 $(cat "$PLAN.sha256")"
echo "SCHOLARCHAIN_PLAN_NEXT review the full output above; record plan_file=$(basename "$PLAN") and plan_sha256 in a release record. Do not apply from here."

if [ "$DESTROY" = false ] && [ -n "$SC_STATEFUL_DESTROYS" ]; then
  echo "SCHOLARCHAIN_PLAN_GATE stateful destroy or replace present:$SC_STATEFUL_DESTROYS (needs explicit approval in approved_stateful_changes)" >&2
  exit 4
fi
if [ "$DESTROY" = false ] && [ -n "$SC_SAFETY_REDUCTIONS" ]; then
  echo "SCHOLARCHAIN_PLAN_GATE safety-reducing update present:$SC_SAFETY_REDUCTIONS (needs explicit approval in approved_stateful_changes)" >&2
  exit 4
fi
