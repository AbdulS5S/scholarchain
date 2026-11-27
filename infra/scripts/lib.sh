#!/usr/bin/env bash
# Shared helpers for infra/scripts/*.sh. Sourced, never executed directly.
# Every marker line starts with "SCHOLARCHAIN_" so runs can be grepped.
set -euo pipefail

SC_SCRIPT_NAME="${SC_SCRIPT_NAME:-$(basename "${BASH_SOURCE[1]:-lib.sh}")}"
SC_REPO_ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/../.." && pwd)"
SC_TF_DIR="$SC_REPO_ROOT/infra/terraform/stack"
SC_ENVS_DIR="$SC_REPO_ROOT/infra/terraform/envs"
SC_PLAN_DIR="$SC_REPO_ROOT/infra/plans"

# Resource types whose delete or replace loses data or identity.
# aws_cloudwatch_log_group holds Neptune audit, flow-log and pipeline log evidence; aws_sqs_queue
# holds pipeline run events and the DLQ.
SC_STATEFUL_TYPES="aws_dynamodb_table aws_neptune_cluster aws_neptune_cluster_instance aws_s3_bucket aws_s3_bucket_versioning aws_s3vectors_vector_bucket aws_s3vectors_index aws_secretsmanager_secret aws_kms_key aws_ecr_repository aws_opensearch_domain aws_cloudwatch_log_group aws_sqs_queue"

sc_step() {
  printf 'SCHOLARCHAIN_STEP script=%s step=%s time=%s\n' "$SC_SCRIPT_NAME" "$1" "$(date -u +%Y-%m-%dT%H:%M:%SZ)"
}

sc_info() {
  printf 'SCHOLARCHAIN_INFO script=%s %s\n' "$SC_SCRIPT_NAME" "$*"
}

sc_fail() {
  printf 'SCHOLARCHAIN_FAIL script=%s reason=%s\n' "$SC_SCRIPT_NAME" "$*" >&2
  exit 1
}

sc_on_error() {
  local code=$?
  printf 'SCHOLARCHAIN_FAIL script=%s reason="command failed" exit=%s line=%s command=%q\n' \
    "$SC_SCRIPT_NAME" "$code" "${BASH_LINENO[0]}" "$BASH_COMMAND" >&2
  exit "$code"
}
trap sc_on_error ERR

# Temp files registered here are removed on every exit path, including sc_fail and the ERR
# trap (review m-e). Callers register files right after creating them.
SC_TEMP_FILES=()
sc_register_temp() {
  SC_TEMP_FILES+=("$@")
}
sc_cleanup_temps() {
  local f
  for f in "${SC_TEMP_FILES[@]+"${SC_TEMP_FILES[@]}"}"; do
    rm -f "$f"
  done
}
trap sc_cleanup_temps EXIT

sc_require_env() {
  case "${1:-}" in
    dev | prod) ;;
    "") sc_fail "missing environment argument (dev or prod)" ;;
    *) sc_fail "unknown environment '$1' (dev or prod)" ;;
  esac
}

sc_require_tools() {
  local t
  for t in "$@"; do
    command -v "$t" > /dev/null 2>&1 || sc_fail "required tool not found on PATH: $t"
  done
}

sc_sha256() {
  if command -v sha256sum > /dev/null 2>&1; then
    sha256sum "$1" | awk '{print $1}'
  else
    shasum -a 256 "$1" | awk '{print $1}'
  fi
}

sc_git_sha() {
  git -C "$SC_REPO_ROOT" rev-parse HEAD
}

# Refuses any modified, staged, or untracked path except saved plans under infra/plans/ and
# the uncommitted per-env backend.hcl (both must also be git-ignored; build-engineer owns
# .gitignore).
sc_require_clean_tree() {
  local dirty
  dirty="$(git -C "$SC_REPO_ROOT" status --porcelain --untracked-files=all | grep -v -E '^.. (infra/plans/|infra/terraform/envs/[a-z]+/backend\.hcl$)' || true)"
  if [ -n "$dirty" ]; then
    printf '%s\n' "$dirty" | sed 's/^/SCHOLARCHAIN_DIRTY /' >&2
    sc_fail "source tree is dirty; commit or stash before this step"
  fi
}

sc_backend_file() {
  local f="$SC_ENVS_DIR/$1/backend.hcl"
  [ -f "$f" ] || sc_fail "missing $f (copy backend.hcl.example and fill it in; see infra/terraform/README.md)"
  printf '%s\n' "$f"
}

sc_tf() {
  terraform -chdir="$SC_TF_DIR" "$@"
}

sc_tf_init() {
  local backend
  backend="$(sc_backend_file "$1")"
  sc_step "terraform-init"
  sc_tf init -input=false -reconfigure -backend-config="$backend"
}

sc_tf_output() {
  sc_tf output -raw "$1"
}

# Reads "key: value" from a release record.
sc_record_field() {
  local file="$1" key="$2" v
  [ -f "$file" ] || sc_fail "release record not found: $file"
  v="$(grep -E "^${key}:[[:space:]]*" "$file" | head -n 1 | sed -E "s/^${key}:[[:space:]]*//; s/[[:space:]]+$//" || true)"
  printf '%s\n' "$v"
}

sc_require_record_field() {
  local v
  v="$(sc_record_field "$1" "$2")"
  [ -n "$v" ] || sc_fail "release record $1 has no '$2:' field"
  printf '%s\n' "$v"
}

# Writes the JSON form of a saved plan to a private temp file and prints its path. Fails
# closed: a non-zero `terraform show -json`, invalid JSON, or a document that is not a plan
# (not an object, no string .format_version, or .resource_changes present but not an array)
# stops the script (no process substitution, so no hidden failure). Only after those checks
# is an absent .resource_changes treated as empty (review m-a).
# The caller registers the file with sc_register_temp and removes it (sc_plan_json_cleanup).
sc_plan_json() {
  local plan="$1" tmp
  [ -f "$plan" ] || sc_fail "plan file not found: $plan"
  tmp="$(mktemp "${TMPDIR:-/tmp}/scholarchain-plan.XXXXXX")" || sc_fail "mktemp failed"
  chmod 600 "$tmp"
  if ! sc_tf show -json "$plan" > "$tmp"; then
    rm -f "$tmp"
    sc_fail "terraform show -json failed for $plan"
  fi
  if ! jq -e '(type == "object") and ((.format_version | type) == "string") and (((.resource_changes // []) | type) == "array")' "$tmp" > /dev/null; then
    rm -f "$tmp"
    sc_fail "plan JSON for $plan is invalid or is not a plan document"
  fi
  printf '%s\n' "$tmp"
}

sc_plan_json_cleanup() {
  [ -z "${1:-}" ] || rm -f "$1"
}

# Prints "<actions> <address> <type>" per resource change of a plan JSON file (no values).
# Output goes to a file the caller names, so jq failure is checked here and not lost.
sc_plan_changes_to() {
  local json="$1" out="$2"
  jq -r '(.resource_changes // [])[] | select(.change.actions != ["no-op"] and .change.actions != ["read"]) | "\(.change.actions | join("+")) \(.address) \(.type)"' "$json" > "$out" ||
    sc_fail "jq could not read resource changes from $json"
}

# Prints "<address> <type> <reason>" for every in-place update that reduces data safety:
# deletion_protection true->false, force_destroy false->true, S3 versioning leaving Enabled,
# DynamoDB point-in-time recovery turned off, KMS key deletion window set, or skip_final_snapshot
# true on Neptune. Values stay in the temp file; only addresses and reason codes are printed.
sc_plan_safety_reductions_to() {
  local json="$1" out="$2"
  jq -r '
    (.resource_changes // [])[]
    | select(.change.actions | index("update"))
    | . as $rc
    | ($rc.change.before // {}) as $b
    | ($rc.change.after // {}) as $a
    | [
        (if ($b.deletion_protection == true) and ($a.deletion_protection == false) then "deletion_protection_disabled" else empty end),
        (if ($b.force_destroy != true) and ($a.force_destroy == true) then "force_destroy_enabled" else empty end),
        (if ($b.skip_final_snapshot != true) and ($a.skip_final_snapshot == true) then "skip_final_snapshot_enabled" else empty end),
        (if (($b.versioning_configuration // [])[0].status // "") == "Enabled" and (($a.versioning_configuration // [])[0].status // "") != "Enabled" then "versioning_not_enabled" else empty end),
        (if (($b.point_in_time_recovery // [])[0].enabled // false) == true and (($a.point_in_time_recovery // [])[0].enabled // false) != true then "pitr_disabled" else empty end)
      ][]
    | "\($rc.address) \($rc.type) \(.)"' "$json" > "$out" ||
    sc_fail "jq could not evaluate safety-reducing updates in $json"
}

sc_is_stateful() {
  case " $SC_STATEFUL_TYPES " in
    *" $1 "*) return 0 ;;
    *) return 1 ;;
  esac
}

# Prints the plan summary markers, every delete/replace, and every safety-reducing update.
# Sets SC_ADD SC_CHANGE SC_DESTROY SC_REPLACE, SC_STATEFUL_DESTROYS (space-separated addresses)
# and SC_SAFETY_REDUCTIONS (space-separated addresses). Fails closed if the plan cannot be read.
sc_plan_summary() {
  local plan="$1" json changes reductions actions address type reason
  SC_ADD=0 SC_CHANGE=0 SC_DESTROY=0 SC_REPLACE=0 SC_STATEFUL_DESTROYS="" SC_SAFETY_REDUCTIONS=""
  json="$(sc_plan_json "$plan")"
  changes="$json.changes"
  reductions="$json.reductions"
  sc_register_temp "$json" "$changes" "$reductions"
  sc_plan_changes_to "$json" "$changes"
  sc_plan_safety_reductions_to "$json" "$reductions"
  while read -r actions address type; do
    [ -n "$actions" ] || continue
    case "$actions" in
      create) SC_ADD=$((SC_ADD + 1)) ;;
      update) SC_CHANGE=$((SC_CHANGE + 1)) ;;
      delete)
        SC_DESTROY=$((SC_DESTROY + 1))
        printf 'SCHOLARCHAIN_PLAN_DESTROY address=%s type=%s\n' "$address" "$type"
        ;;
      delete+create | create+delete)
        SC_REPLACE=$((SC_REPLACE + 1))
        printf 'SCHOLARCHAIN_PLAN_REPLACE address=%s type=%s\n' "$address" "$type"
        ;;
      *) sc_fail "unrecognized plan action '$actions' for $address" ;;
    esac
    case "$actions" in
      *delete*)
        if sc_is_stateful "$type"; then
          SC_STATEFUL_DESTROYS="$SC_STATEFUL_DESTROYS $address"
          printf 'SCHOLARCHAIN_PLAN_STATEFUL_DESTROY address=%s type=%s actions=%s\n' "$address" "$type" "$actions"
        fi
        ;;
    esac
  done < "$changes"
  while read -r address type reason; do
    [ -n "$address" ] || continue
    SC_SAFETY_REDUCTIONS="$SC_SAFETY_REDUCTIONS $address"
    printf 'SCHOLARCHAIN_PLAN_SAFETY_REDUCTION address=%s type=%s reason=%s\n' "$address" "$type" "$reason"
  done < "$reductions"
  rm -f "$changes" "$reductions"
  sc_plan_json_cleanup "$json"
  printf 'SCHOLARCHAIN_PLAN_SUMMARY add=%s change=%s destroy=%s replace=%s stateful_destroy_or_replace=%s safety_reductions=%s\n' \
    "$SC_ADD" "$SC_CHANGE" "$SC_DESTROY" "$SC_REPLACE" "$(printf '%s' "$SC_STATEFUL_DESTROYS" | wc -w | tr -d ' ')" \
    "$(printf '%s' "$SC_SAFETY_REDUCTIONS" | wc -w | tr -d ' ')"
}
