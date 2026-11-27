#!/usr/bin/env bash
# check.sh: every non-cloud gate in one command. Needs no AWS credentials and makes no cloud
# call. Exits nonzero when any gate fails. This is the reproducibility interface for local
# validation and for CI (.github/workflows/infra-ci.yml calls it).
#
# Usage: infra/scripts/check.sh [--strict] [--skip-sbt] [--out-dir <dir>]
#
#   --strict     fail (instead of SKIPPED) when an optional tool is missing: shellcheck and a
#                Terraform security scanner (tfsec, checkov, or trivy)
#   --skip-sbt   skip the sbt gate (inner loop only); the run then ends PARTIAL (exit 3)
#   --out-dir    log directory (default infra/plans/check/<utc>-<sha12>/, git-ignored)
#
# Gates, in order (each prints one SCHOLARCHAIN_GATE line):
#   agent-constitution  .claude/hooks/validate-agent-files.sh
#   json-config         jq empty .claude/settings.json .mcp.json (read only)
#   shell-syntax        bash -n on every tracked *.sh (hooks, infra/scripts, datasets/scripts)
#   shellcheck          shellcheck -x on the same files (optional tool)
#   sbt-check           sbt -batch check: scalafmtCheckAll + scalafmtSbtCheck, module graph,
#                       Compile/compile and Test/compile with fatal warnings, testOnly
#                       *ContractSuite (core serialization/config/id contracts, storage and
#                       services contracts, datasets DatasetManifestContractSuite = schema and
#                       manifest validation), then every test (aws/emulator tags excluded)
#   terraform-fmt       terraform fmt -check -recursive infra/terraform
#   terraform-validate  init -backend=false -lockfile=readonly + validate, stack and bootstrap
#                       (TF_DATA_DIR in a temp dir: the tree, including the committed
#                       .terraform.lock.hcl files, is not modified)
#   terraform-scan      tfsec, else checkov, else trivy config (optional tool)
#
# Environment (all optional): SCHOLARCHAIN_CHECK_SBT_TIMEOUT (s, default 3600),
#   SCHOLARCHAIN_CHECK_TF_TIMEOUT (s, default 600), SCHOLARCHAIN_OUT_DIR.
# Exit: 0 all gates PASS (optional tools may be SKIPPED unless --strict); 1 a gate FAILED;
#   2 usage; 3 PARTIAL (--skip-sbt).
set -euo pipefail
SC_SCRIPT_NAME="check.sh"
# shellcheck source=infra/scripts/lib.sh
. "$(dirname "$0")/lib.sh"

STRICT=false SKIP_SBT=false OUT_DIR=""
while [ $# -gt 0 ]; do
  case "$1" in
    --strict) STRICT=true ;;
    --skip-sbt) SKIP_SBT=true ;;
    --out-dir) OUT_DIR="${2:-}"; [ -n "$OUT_DIR" ] || sc_usage "--out-dir needs a value"; shift ;;
    -h | --help) sc_help ;;
    *) sc_usage "unknown argument: $1" ;;
  esac
  shift
done

sc_require_tools git bash jq
SHA="$(git -C "$SC_REPO_ROOT" rev-parse HEAD 2> /dev/null || echo unknown)"
DIRTY="$(git -C "$SC_REPO_ROOT" status --porcelain 2> /dev/null | wc -l | tr -d ' ')"
STAMP="$(date -u +%Y%m%dT%H%M%SZ)"
[ -n "$OUT_DIR" ] || OUT_DIR="$SC_OUT_ROOT/check/$STAMP-${SHA:0:12}"
mkdir -p "$OUT_DIR"
SBT_TIMEOUT="${SCHOLARCHAIN_CHECK_SBT_TIMEOUT:-3600}"
TF_TIMEOUT="${SCHOLARCHAIN_CHECK_TF_TIMEOUT:-600}"
TF_TMP="$(mktemp -d "${TMPDIR:-/tmp}/scholarchain-check-tf.XXXXXX")"
sc_register_temp "$TF_TMP"

echo "SCHOLARCHAIN_CHECK_INTENT git_sha=$SHA dirty_paths=$DIRTY strict=$STRICT skip_sbt=$SKIP_SBT out_dir=$OUT_DIR"
echo "SCHOLARCHAIN_CHECK_INTENT gates: agent-constitution json-config shell-syntax shellcheck sbt-check terraform-fmt terraform-validate terraform-scan (no cloud calls)"

FAILED=0 SKIPPED=0 PARTIAL=0
SUMMARY="$OUT_DIR/summary.txt"
: > "$SUMMARY"

record() {
  local gate="$1" result="$2" detail="${3:-}"
  printf 'SCHOLARCHAIN_GATE gate=%s result=%s %s\n' "$gate" "$result" "$detail" | tee -a "$SUMMARY"
  case "$result" in
    FAIL) FAILED=$((FAILED + 1)) ;;
    SKIPPED) SKIPPED=$((SKIPPED + 1)) ;;
  esac
}

# Runs one gate command; output is streamed and kept in <out>/<gate>.log.
gate() {
  local name="$1" log="$OUT_DIR/$1.log" rc=0
  shift
  sc_step "$name"
  "$@" > "$log" 2>&1 || rc=$?
  sed "s/^/[$name] /" "$log"
  if [ "$rc" -eq 0 ]; then record "$name" PASS "log=$log"; else record "$name" FAIL "exit=$rc log=$log"; fi
}

optional_missing() {
  local name="$1" why="$2"
  sc_step "$name"
  if [ "$STRICT" = true ]; then
    record "$name" FAIL "reason=\"$why (--strict)\""
  else
    record "$name" SKIPPED "reason=\"$why\""
  fi
}

shell_files() {
  git -C "$SC_REPO_ROOT" ls-files -- '*.sh' | sed "s|^|$SC_REPO_ROOT/|"
  # Untracked new scripts in infra/scripts are checked too.
  git -C "$SC_REPO_ROOT" ls-files --others --exclude-standard -- 'infra/scripts/*.sh' | sed "s|^|$SC_REPO_ROOT/|"
}

json_config() {
  local f rc=0
  for f in "$SC_REPO_ROOT/.claude/settings.json" "$SC_REPO_ROOT/.mcp.json"; do
    if jq empty "$f"; then echo "valid JSON: $f"; else echo "INVALID JSON: $f"; rc=1; fi
  done
  return "$rc"
}

shell_syntax() {
  local f rc=0 n=0
  while read -r f; do
    [ -n "$f" ] || continue
    n=$((n + 1))
    if bash -n "$f"; then echo "bash -n ok: ${f#"$SC_REPO_ROOT"/}"; else echo "bash -n FAILED: ${f#"$SC_REPO_ROOT"/}"; rc=1; fi
  done < <(shell_files | sort -u)
  echo "files=$n"
  [ "$n" -gt 0 ] || return 1
  return "$rc"
}

run_shellcheck() {
  local files=()
  while read -r f; do [ -n "$f" ] && files+=("$f"); done < <(shell_files | sort -u)
  (cd "$SC_REPO_ROOT" && shellcheck -x "${files[@]}")
}

tf_validate() {
  local root
  for root in stack bootstrap; do
    echo "== $root"
    TF_DATA_DIR="$TF_TMP/$root" sc_with_timeout "$TF_TIMEOUT" terraform -chdir="$SC_REPO_ROOT/infra/terraform/$root" \
      init -backend=false -input=false -lockfile=readonly -no-color || return 1
    TF_DATA_DIR="$TF_TMP/$root" sc_with_timeout "$TF_TIMEOUT" terraform -chdir="$SC_REPO_ROOT/infra/terraform/$root" \
      validate -no-color || return 1
  done
}

gate agent-constitution bash "$SC_REPO_ROOT/.claude/hooks/validate-agent-files.sh" "$SC_REPO_ROOT"
gate json-config json_config
gate shell-syntax shell_syntax
if command -v shellcheck > /dev/null 2>&1; then
  gate shellcheck run_shellcheck
else
  optional_missing shellcheck "shellcheck not installed"
fi

if [ "$SKIP_SBT" = true ]; then
  sc_step sbt-check
  record sbt-check SKIPPED "reason=\"--skip-sbt\""
  PARTIAL=1
elif command -v sbt > /dev/null 2>&1; then
  gate sbt-check sc_with_timeout "$SBT_TIMEOUT" bash -c 'cd "$1" && sbt -batch -no-colors check' _ "$SC_REPO_ROOT"
else
  sc_step sbt-check
  record sbt-check FAIL "reason=\"sbt not installed (required prerequisite)\""
fi

if command -v terraform > /dev/null 2>&1; then
  gate terraform-fmt terraform fmt -check -recursive -diff "$SC_REPO_ROOT/infra/terraform"
  gate terraform-validate tf_validate
else
  sc_step terraform-fmt
  record terraform-fmt FAIL "reason=\"terraform not installed (required prerequisite)\""
  record terraform-validate FAIL "reason=\"terraform not installed (required prerequisite)\""
fi

if command -v tfsec > /dev/null 2>&1; then
  gate terraform-scan tfsec --no-color "$SC_REPO_ROOT/infra/terraform"
elif command -v checkov > /dev/null 2>&1; then
  gate terraform-scan checkov --quiet --compact -d "$SC_REPO_ROOT/infra/terraform"
elif command -v trivy > /dev/null 2>&1; then
  gate terraform-scan trivy config --exit-code 1 "$SC_REPO_ROOT/infra/terraform"
else
  optional_missing terraform-scan "no tfsec, checkov, or trivy installed"
fi
sc_step_end ok 0

RESULT=PASS CODE=0
if [ "$FAILED" -gt 0 ]; then
  RESULT=FAIL CODE=1
elif [ "$PARTIAL" -eq 1 ]; then
  RESULT=PARTIAL CODE=3
fi
printf 'SCHOLARCHAIN_CHECK_RESULT=%s failed=%s skipped=%s git_sha=%s dirty_paths=%s summary=%s\n' \
  "$RESULT" "$FAILED" "$SKIPPED" "$SHA" "$DIRTY" "$SUMMARY" | tee -a "$SUMMARY"
exit "$CODE"
