#!/usr/bin/env bash
# plan.sh: create a saved, reviewable Terraform plan for one environment. Never applies.
#
# Usage: infra/scripts/plan.sh <dev|prod> [--destroy]
#
#   --destroy   create a destroy plan for infra/scripts/cleanup.sh (dev only)
#
# Preconditions (refused with exit 5 before any Terraform call): clean tree;
# infra/terraform/envs/<env>/backend.hcl present; AWS credentials usable (sts
# get-caller-identity, read-only), so the plan records the target account.
# Environment: AWS_PROFILE / AWS credentials (read-only plan role), SCHOLARCHAIN_TF_TIMEOUT
#   (s, default 1800, bounds init/validate/plan/show), SCHOLARCHAIN_AWS_TIMEOUT, SCHOLARCHAIN_OUT_DIR.
#
# Output (under infra/plans/<env>/, never committed):
#   <env>-<sha12>-<utc>.tfplan          saved plan (input to deploy.sh or cleanup.sh)
#   <env>-<sha12>-<utc>.tfplan.txt      full `terraform plan` console output
#   <env>-<sha12>-<utc>.tfplan.show.txt full `terraform show` of the saved plan
#   <env>-<sha12>-<utc>.tfplan.sha256   checksum to copy into the release record
#   <env>-<sha12>-<utc>.tfplan.summary.json  plan-summary.v1: plan file, sha256, git SHA,
#        account, Region, env, add/change/destroy/replace counts, IAM/security addresses,
#        stateful-resource addresses, stateful destroys, safety reductions
# The full plan output is always printed to stdout as well; nothing is hidden.
# Exit codes: 0 plan saved; 4 plan saved but it destroys or replaces a stateful resource
# (allowed only when the release record lists it in approved_stateful_changes); 1 failure;
# 2 usage; 5 refused precondition; 124 a bounded Terraform step timed out.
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
    -h | --help) sc_help ;;
    *) sc_usage "unknown argument: $1" ;;
  esac
  shift
done
if [ "$DESTROY" = true ] && [ "$ENV_NAME" != "dev" ]; then
  sc_usage "destroy plans are only produced for dev (cleanup mode); prod cleanup is a human decision outside these scripts"
fi

sc_require_tools terraform git jq aws
VARS="$SC_ENVS_DIR/$ENV_NAME/terraform.tfvars"
[ -f "$VARS" ] || sc_fail "missing $VARS"
sc_step "preconditions"
sc_require_clean_tree
sc_backend_file "$ENV_NAME" > /dev/null
REGION="$(sc_tfvars_region "$ENV_NAME")"
export AWS_REGION="$REGION"
ACCOUNT="$(sc_aws_account)"

SHA="$(sc_git_sha)"
STAMP="$(date -u +%Y%m%dT%H%M%SZ)"
OUT_DIR="$SC_PLAN_DIR/$ENV_NAME"
SUFFIX=""
if [ "$DESTROY" = true ]; then SUFFIX="-destroy"; fi
BASE="$ENV_NAME-${SHA:0:12}-$STAMP$SUFFIX"
PLAN="$OUT_DIR/$BASE.tfplan"

echo "SCHOLARCHAIN_PLAN_INTENT env=$ENV_NAME account=$ACCOUNT region=$REGION git_sha=$SHA destroy=$DESTROY plan=$PLAN"
echo "SCHOLARCHAIN_PLAN_INTENT will run: fmt -check, init (backend $ENV_NAME), validate, plan -out, show. No apply."

mkdir -p "$OUT_DIR"

sc_step "terraform-fmt-check"
terraform fmt -check -recursive "$SC_REPO_ROOT/infra/terraform"

sc_tf_init "$ENV_NAME"

sc_step "terraform-validate"
sc_tf validate -no-color

sc_step "terraform-plan"
PLAN_ARGS=(plan -input=false -lock=true -lock-timeout=5m -no-color -out="$PLAN" -var-file="$VARS" -var "image_tag=$SHA")
if [ "$DESTROY" = true ]; then
  PLAN_ARGS+=(-destroy)
fi
sc_tf "${PLAN_ARGS[@]}" 2>&1 | tee "$PLAN.txt"

sc_step "terraform-show"
sc_tf show -no-color "$PLAN" | tee "$PLAN.show.txt"

sc_step "plan-summary"
sc_plan_summary "$PLAN"

sc_sha256 "$PLAN" > "$PLAN.sha256"
words_json() { printf '%s' "$1" | tr ' ' '\n' | grep -v '^$' | jq -R . | jq -s -c .; }
jq -n --arg plan "$(basename "$PLAN")" --arg sum "$(cat "$PLAN.sha256")" --arg sha "$SHA" \
  --arg account "$ACCOUNT" --arg region "$REGION" --arg env "$ENV_NAME" --argjson destroy_plan "$DESTROY" \
  --arg created "$(sc_now)" \
  --argjson add "$SC_ADD" --argjson change "$SC_CHANGE" --argjson destroy "$SC_DESTROY" --argjson replace "$SC_REPLACE" \
  --argjson iam "$(words_json "$SC_IAM_CHANGES")" --argjson stateful "$(words_json "$SC_STATEFUL_CHANGES")" \
  --argjson stateful_destroys "$(words_json "$SC_STATEFUL_DESTROYS")" --argjson reductions "$(words_json "$SC_SAFETY_REDUCTIONS")" \
  '{schema: "plan-summary.v1", plan_file: $plan, plan_sha256: $sum, git_sha: $sha, account: $account, region: $region,
    env: $env, destroy_plan: $destroy_plan, created_at: $created,
    counts: {add: $add, change: $change, destroy: $destroy, replace: $replace},
    iam_security_changes: $iam, stateful_changes: $stateful, stateful_destroy_or_replace: $stateful_destroys,
    safety_reductions: $reductions}' > "$PLAN.summary.json"
echo "SCHOLARCHAIN_PLAN_FILE $PLAN"
echo "SCHOLARCHAIN_PLAN_SHA256 $(cat "$PLAN.sha256")"
echo "SCHOLARCHAIN_PLAN_RECORD $PLAN.summary.json account=$ACCOUNT region=$REGION git_sha=$SHA"
echo "SCHOLARCHAIN_PLAN_NEXT review the full output above; record plan_file=$(basename "$PLAN") and plan_sha256 in a release record. Do not apply from here."

if [ "$DESTROY" = false ] && [ -n "$SC_STATEFUL_DESTROYS" ]; then
  echo "SCHOLARCHAIN_PLAN_GATE stateful destroy or replace present:$SC_STATEFUL_DESTROYS (needs explicit approval in approved_stateful_changes)" >&2
  exit 4
fi
if [ "$DESTROY" = false ] && [ -n "$SC_SAFETY_REDUCTIONS" ]; then
  echo "SCHOLARCHAIN_PLAN_GATE safety-reducing update present:$SC_SAFETY_REDUCTIONS (needs explicit approval in approved_stateful_changes)" >&2
  exit 4
fi
