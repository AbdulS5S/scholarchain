#!/usr/bin/env bash
# Shared helpers for infra/scripts/*.sh. Sourced, never executed directly.
# Every marker line starts with "SCHOLARCHAIN_" so runs can be grepped:
#   SCHOLARCHAIN_STEP script=<s> step=<name> phase=begin time=<utc>
#   SCHOLARCHAIN_STEP script=<s> step=<name> phase=end status=ok|failed exit=<n> time=<utc>
#   SCHOLARCHAIN_EXIT script=<s> code=<n> time=<utc>
#   SCHOLARCHAIN_INFO / SCHOLARCHAIN_FAIL / SCHOLARCHAIN_REFUSED / SCHOLARCHAIN_USAGE
#
# Exit codes shared by every script (documented in infra/scripts/README.md):
#   0  success
#   1  a gate or command failed (sc_fail, ERR trap)
#   2  usage error: missing or invalid arguments (sc_usage)
#   3  partial: required checks could not all run (smoke-test.sh)
#   4  plan saved but needs explicit stateful/safety approval (plan.sh)
#   5  refused by a precondition: dirty tree, missing approval, checksum mismatch,
#      unapproved manifest, missing backend config (sc_refuse)
#   124 a bounded operation timed out (sc_with_timeout)
set -euo pipefail

SC_SCRIPT_NAME="${SC_SCRIPT_NAME:-$(basename "${BASH_SOURCE[1]:-lib.sh}")}"
SC_REPO_ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/../.." && pwd)"
SC_TF_DIR="$SC_REPO_ROOT/infra/terraform/stack"
SC_ENVS_DIR="$SC_REPO_ROOT/infra/terraform/envs"
# Local, git-ignored output root (.gitignore: infra/plans/). Plans keep their Phase 12 layout
# infra/plans/<env>/; other scripts write infra/plans/{check,package,experiments,evidence}/ and
# infra/plans/<env>/{deployments,pipeline-runs}/. SCHOLARCHAIN_OUT_DIR overrides the root.
SC_PLAN_DIR="${SCHOLARCHAIN_OUT_DIR:-$SC_REPO_ROOT/infra/plans}"
SC_OUT_ROOT="$SC_PLAN_DIR"

# Default bounds for cloud calls (seconds). Overridable by name; see README.
SC_AWS_TIMEOUT="${SCHOLARCHAIN_AWS_TIMEOUT:-120}"
SC_AWS_WAIT_TIMEOUT="${SCHOLARCHAIN_AWS_WAIT_TIMEOUT:-1800}"
SC_TF_TIMEOUT="${SCHOLARCHAIN_TF_TIMEOUT:-1800}"

# Resource types whose delete or replace loses data or identity.
# aws_cloudwatch_log_group holds Neptune audit, flow-log and pipeline log evidence; aws_sqs_queue
# holds pipeline run events and the DLQ.
SC_STATEFUL_TYPES="aws_dynamodb_table aws_neptune_cluster aws_neptune_cluster_instance aws_s3_bucket aws_s3_bucket_versioning aws_s3vectors_vector_bucket aws_s3vectors_index aws_secretsmanager_secret aws_kms_key aws_ecr_repository aws_opensearch_domain aws_cloudwatch_log_group aws_sqs_queue"

SC_CURRENT_STEP=""

sc_now() {
  date -u +%Y-%m-%dT%H:%M:%SZ
}

# Ends the open step (if any) with status ok, then begins a new one.
sc_step() {
  sc_step_end ok 0
  SC_CURRENT_STEP="$1"
  printf 'SCHOLARCHAIN_STEP script=%s step=%s phase=begin time=%s\n' "$SC_SCRIPT_NAME" "$1" "$(sc_now)"
}

sc_step_end() {
  if [ -n "$SC_CURRENT_STEP" ]; then
    printf 'SCHOLARCHAIN_STEP script=%s step=%s phase=end status=%s exit=%s time=%s\n' \
      "$SC_SCRIPT_NAME" "$SC_CURRENT_STEP" "$1" "$2" "$(sc_now)"
    SC_CURRENT_STEP=""
  fi
}

sc_info() {
  printf 'SCHOLARCHAIN_INFO script=%s %s\n' "$SC_SCRIPT_NAME" "$*"
}

sc_fail() {
  printf 'SCHOLARCHAIN_FAIL script=%s reason=%s\n' "$SC_SCRIPT_NAME" "$*" >&2
  exit 1
}

sc_usage() {
  printf 'SCHOLARCHAIN_USAGE script=%s reason=%s (see --help)\n' "$SC_SCRIPT_NAME" "$*" >&2
  exit 2
}

sc_refuse() {
  printf 'SCHOLARCHAIN_REFUSED script=%s reason=%s\n' "$SC_SCRIPT_NAME" "$*" >&2
  exit 5
}

# Prints the leading comment block of the calling script (after the shebang) as help.
sc_help() {
  sed -n '2,/^set -euo pipefail/p' "$0" | sed '$d' | sed -E 's/^# ?//'
  exit 0
}

sc_on_error() {
  local code=$?
  printf 'SCHOLARCHAIN_FAIL script=%s reason="command failed" exit=%s line=%s command=%q\n' \
    "$SC_SCRIPT_NAME" "$code" "${BASH_LINENO[0]}" "$BASH_COMMAND" >&2
  exit "$code"
}
trap sc_on_error ERR

# Temp files registered here are removed on normal and failure exits (sc_fail, sc_refuse, the
# ERR trap). A file still being written inside a command substitution when the script is
# interrupted (SIGINT/SIGTERM) may be left behind (review r1); mktemp creates it mode 600.
SC_TEMP_FILES=()
sc_register_temp() {
  SC_TEMP_FILES+=("$@")
}
sc_cleanup_temps() {
  local f
  for f in "${SC_TEMP_FILES[@]+"${SC_TEMP_FILES[@]}"}"; do
    rm -rf "$f" 2> /dev/null || true
  done
}
# The EXIT handler never calls exit, so the original exit status is kept.
sc_on_exit() {
  local code=$?
  if [ "$code" -eq 0 ]; then sc_step_end ok 0; else sc_step_end failed "$code"; fi
  sc_cleanup_temps
  printf 'SCHOLARCHAIN_EXIT script=%s code=%s time=%s\n' "$SC_SCRIPT_NAME" "$code" "$(sc_now)" >&2
}
trap sc_on_exit EXIT

# Runs a command with a wall-clock bound. Uses timeout or gtimeout when present; otherwise a
# perl watchdog (perl ships with macOS) that forks the command, sends SIGTERM at the bound,
# SIGKILL 10 s later, and exits 124 like GNU timeout. (A bare alarm+exec is not used: Go
# binaries such as terraform ignore SIGALRM.) Works only for executables, not shell functions.
sc_with_timeout() {
  local secs="$1" rc=0
  shift
  if command -v timeout > /dev/null 2>&1; then
    timeout "$secs" "$@" || rc=$?
  elif command -v gtimeout > /dev/null 2>&1; then
    gtimeout "$secs" "$@" || rc=$?
  else
    perl -e '
      my $s = shift @ARGV;
      my $pid = fork;
      die "fork failed: $!\n" unless defined $pid;
      if ($pid == 0) { exec @ARGV or die "exec failed: $!\n" }
      local $SIG{ALRM} = sub {
        kill "TERM", $pid;
        local $SIG{ALRM} = sub { kill "KILL", $pid };
        alarm 10;
        waitpid($pid, 0);
        exit 124;
      };
      alarm $s;
      waitpid($pid, 0);
      my $st = $?;
      alarm 0;
      exit(($st & 127) ? 128 + ($st & 127) : ($st >> 8));
    ' "$secs" "$@" || rc=$?
  fi
  if [ "$rc" -eq 124 ]; then
    printf 'SCHOLARCHAIN_TIMEOUT script=%s after=%ss command=%q\n' "$SC_SCRIPT_NAME" "$secs" "$1" >&2
  fi
  return "$rc"
}

# Retries a command that is a safe, idempotent read. Never use it for a mutation.
sc_retry_read() {
  local attempts="$1" n=1 rc=0
  shift
  while :; do
    rc=0
    "$@" || rc=$?
    [ "$rc" -ne 0 ] || return 0
    [ "$n" -lt "$attempts" ] || return "$rc"
    printf 'SCHOLARCHAIN_RETRY script=%s attempt=%s exit=%s command=%q\n' "$SC_SCRIPT_NAME" "$n" "$rc" "$1" >&2
    sleep $((n * 3))
    n=$((n + 1))
  done
}

# Read-only AWS call: bounded, retried (3 attempts), CLI connect/read timeouts set.
sc_aws_read() {
  sc_retry_read 3 sc_with_timeout "$SC_AWS_TIMEOUT" aws --cli-connect-timeout 10 --cli-read-timeout 60 "$@"
}

# Mutating AWS call: bounded, never retried by this script, and SDK retries disabled
# (AWS_MAX_ATTEMPTS=1) so a non-idempotent request is sent at most once.
sc_aws_mutate() {
  sc_with_timeout "$SC_AWS_TIMEOUT" env AWS_MAX_ATTEMPTS=1 aws --cli-connect-timeout 10 --cli-read-timeout 60 "$@"
}

# Bounded `aws ... wait ...` (itself a sequence of reads).
sc_aws_wait() {
  sc_with_timeout "$SC_AWS_WAIT_TIMEOUT" aws --cli-connect-timeout 10 --cli-read-timeout 60 "$@"
}

sc_require_env() {
  case "${1:-}" in
    dev | prod) ;;
    "") sc_usage "missing environment argument (dev or prod)" ;;
    -h | --help) sc_help ;;
    *) sc_usage "unknown environment '$1' (dev or prod)" ;;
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

sc_sha512() {
  if command -v sha512sum > /dev/null 2>&1; then
    sha512sum "$1" | awk '{print $1}'
  else
    shasum -a 512 "$1" | awk '{print $1}'
  fi
}

# Spark Scala 2.13 distribution for the EMR SparkGraph step. The lock file is the single source
# of versions, URLs, S3 prefix and SHA-512 pins (also read by Terraform in modules/emr).
SC_SPARK213_LOCK="$SC_REPO_ROOT/infra/terraform/modules/emr/spark213/artifacts.json"

# Prints one field of the lock file (jq path, e.g. .s3_prefix).
sc_spark213_field() {
  jq -er "$1" "$SC_SPARK213_LOCK" || sc_fail "cannot read $1 from $SC_SPARK213_LOCK"
}

# Local, git-ignored staging directory for the pinned files (infra/plans/spark213/<version>/).
sc_spark213_stage_dir() {
  printf '%s/spark213/%s\n' "$SC_OUT_ROOT" "$(sc_spark213_field .spark_version)"
}

# Prints "<file> <sha512>" for every pinned artifact. Callers capture it in a variable first
# (PINS="$(sc_spark213_pins)"), so a failure stops the script instead of yielding an empty loop.
sc_spark213_pins() {
  jq -er '.artifacts | if length > 0 then .[] | "\(.file) \(.sha512)" else error("no artifacts") end' "$SC_SPARK213_LOCK" ||
    sc_fail "cannot read artifacts from $SC_SPARK213_LOCK"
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
    sc_refuse "source tree is dirty; commit or stash before this step"
  fi
}

sc_backend_file() {
  local f="$SC_ENVS_DIR/$1/backend.hcl"
  [ -f "$f" ] || sc_refuse "missing $f (copy backend.hcl.example and fill it in; see infra/terraform/README.md)"
  printf '%s\n' "$f"
}

# Terraform in the stack root. Bounded by SCHOLARCHAIN_TF_TIMEOUT, except `apply`, which is
# never killed by this script (an interrupted apply can leave a held state lock and partial
# changes); apply is bounded by -lock-timeout and the provider timeouts instead.
sc_tf() {
  if [ "${1:-}" = "apply" ]; then
    terraform -chdir="$SC_TF_DIR" "$@"
  else
    sc_with_timeout "$SC_TF_TIMEOUT" terraform -chdir="$SC_TF_DIR" "$@"
  fi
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

# Region from the environment's terraform.tfvars (no AWS call).
sc_tfvars_region() {
  local r
  r="$(awk -F'"' '/^region[[:space:]]*=/ {print $2}' "$SC_ENVS_DIR/$1/terraform.tfvars")"
  [ -n "$r" ] || sc_fail "region not found in $SC_ENVS_DIR/$1/terraform.tfvars"
  printf '%s\n' "$r"
}

# Account of the current AWS credentials (read-only STS call), or "unknown" when there are
# no credentials and the caller allows it ($2 = optional).
sc_aws_account() {
  local a
  if a="$(sc_aws_read sts get-caller-identity --query Account --output text 2> /dev/null)"; then
    printf '%s\n' "$a"
  elif [ "${1:-}" = "optional" ]; then
    printf 'unknown\n'
  else
    sc_refuse "no usable AWS credentials (sts get-caller-identity failed)"
  fi
}

# Minimal JSON string escaping for values written by these scripts (no secrets ever).
sc_json_str() {
  jq -Rn --arg v "$1" '$v'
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

# IAM, KMS, network-exposure, and resource-policy types: every action on them is listed for
# security review (docs/agents.md "Security change").
sc_is_security_type() {
  case "$1" in
    aws_iam_* | aws_kms_* | aws_security_group* | aws_vpc_security_group_* | *_policy | aws_lb_listener* | aws_secretsmanager_secret*) return 0 ;;
    *) return 1 ;;
  esac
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
  SC_IAM_CHANGES="" SC_STATEFUL_CHANGES=""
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
    if sc_is_security_type "$type"; then
      SC_IAM_CHANGES="$SC_IAM_CHANGES $address"
      printf 'SCHOLARCHAIN_PLAN_IAM address=%s type=%s actions=%s\n' "$address" "$type" "$actions"
    fi
    if sc_is_stateful "$type"; then
      SC_STATEFUL_CHANGES="$SC_STATEFUL_CHANGES $address"
      printf 'SCHOLARCHAIN_PLAN_STATEFUL address=%s type=%s actions=%s\n' "$address" "$type" "$actions"
    fi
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
  printf 'SCHOLARCHAIN_PLAN_SUMMARY add=%s change=%s destroy=%s replace=%s iam_security=%s stateful_actions=%s stateful_destroy_or_replace=%s safety_reductions=%s\n' \
    "$SC_ADD" "$SC_CHANGE" "$SC_DESTROY" "$SC_REPLACE" \
    "$(printf '%s' "$SC_IAM_CHANGES" | wc -w | tr -d ' ')" \
    "$(printf '%s' "$SC_STATEFUL_CHANGES" | wc -w | tr -d ' ')" \
    "$(printf '%s' "$SC_STATEFUL_DESTROYS" | wc -w | tr -d ' ')" \
    "$(printf '%s' "$SC_SAFETY_REDUCTIONS" | wc -w | tr -d ' ')"
}
