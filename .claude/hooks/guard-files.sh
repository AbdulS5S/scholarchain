#!/usr/bin/env bash
# PreToolUse guard for file tools: Read, Write, Edit, MultiEdit, NotebookEdit,
# Grep, Glob.
#
# 1. Blocks reads and writes of secret files for every caller.
# 2. Blocks writes to hook state (.claude/state/**) and human-only files.
# 3. Blocks writes to constitutional files unless the caller is factory-engineer.
# 4. Blocks subagent writes to docs/agent-runs/** (human and orchestrator only).
# 5. When the caller's agent identity is known, enforces the ownership map in
#    docs/agents.md: an agent may write only paths it owns. Raw experiment
#    results are append-only.
#
# Agent identity: "agent_type" from the hook input JSON (present for subagent
# tool calls in Claude Code versions that provide it), else the
# SCHOLARCHAIN_AGENT environment variable set by the human at launch, else
# unknown. Unknown means the orchestrator main session: rules 1-4 apply, rule 5
# does not. See docs/agents.md "Mechanical enforcement and its limits".
#
# owner_of() (in lib.sh) must stay in sync with the ownership table in
# docs/agents.md; validate-agent-files.sh cross-checks the agent names.
# Portable to macOS bash 3.2; uses jq or python3 via lib.sh.
set -u
set -f

HOOK_DIR="$(cd "$(dirname "$0")" && pwd)"
# shellcheck source=lib.sh
. "$HOOK_DIR/lib.sh"

read_hook_input
require_hook_input guard
tool="$(json_get tool_name)" || block "Could not read tool_name from the hook input." \
  "Retry once; if it repeats, ask the human to check jq/python3 and run '.claude/hooks/validate-agent-files.sh'."
case "$tool" in
  Read|Write|Edit|MultiEdit|NotebookEdit|Grep|Glob) ;;
  *) exit 0 ;;
esac

path="$(json_get tool_input.file_path)"
[ -n "$path" ] || path="$(json_get tool_input.notebook_path)"
[ -n "$path" ] || path="$(json_get tool_input.path)"
# Search filters: Grep uses "glob" (and "path"); Glob uses "pattern" (and "path").
glob="$(json_get tool_input.glob)"
if [ "$tool" = "Glob" ]; then
  gp="$(json_get tool_input.pattern)"
  [ -n "$gp" ] && glob="${glob:+$glob }$gp"
fi
[ -n "$path" ] || [ -n "$glob" ] || exit 0

PROJ="$(project_dir)"
AGENT="$(agent_identity)"

# Absolute path, then path relative to the project (lowercased: macOS file
# systems are usually case-insensitive, so CLAUDE.md and claude.md collide).
abs="$path"
case "$abs" in
  "~"/*) abs="$HOME/${abs#"~/"}" ;;
  /*) ;;
  "") ;;
  *) abs="$PROJ/$abs" ;;
esac
abs_l="$(lower "$abs")"
proj_l="$(lower "$PROJ")"
inproj=0
rel_l=""
case "$abs_l" in
  "$proj_l") inproj=1 ;;
  "$proj_l"/*) inproj=1; rel_l="${abs_l#"$proj_l"/}" ;;
esac
rel="$rel_l"
base_l="$(lower "$(basename "${abs:-x}")")"

# ---------- 1. secrets (all tools, all callers) ----------
is_secret() {
  local a="$1" b="$2"
  case "$b" in
    .env|.env.*|*.pem|*.key|*.p12|*.pfx|*.jks|*.keystore|id_rsa*|id_dsa*|id_ecdsa*|id_ed25519*) return 0 ;;
    credentials|credentials.json|credentials.csv|credentials.yml|credentials.yaml) return 0 ;;
    *.tfstate|*.tfstate.*|.netrc|.pgpass) return 0 ;;
  esac
  case "$a" in
    */secrets|*/secrets/*|secrets/*) return 0 ;;
    */.aws/credentials|*/.aws/sso/*|*/.ssh/*) return 0 ;;
  esac
  return 1
}
if [ -n "$abs" ] && is_secret "$abs_l" "$base_l"; then
  block "Access to secret files is forbidden: $path" \
        "Agents never read or write .env, .env.*, secrets/, private keys, credential files, Terraform state, ~/.aws/credentials, or ~/.ssh." \
        "Use approved local placeholders (*.example files not named .env*) or AWS Secrets Manager references."
fi
if [ -n "$glob" ]; then
  gl="$(lower "$glob")"
  case "$gl" in
    *.env*|*secrets*|*.pem*|*.key|*id_rsa*|*id_ed25519*|*credentials*|*.tfstate*)
      block "Search glob targets secret files: $glob" "Narrow the search to non-secret source paths." ;;
  esac
fi

# Reads and searches stop here.
case "$tool" in
  Read|Grep|Glob) exit 0 ;;
esac

# ---------- 2. write hygiene ----------
case "/$abs/" in
  */../*|*/./*) block "Use a normalized path without '.' or '..' segments: $path" ;;
esac
case "$abs_l" in
  "$(lower "$HOME")"/.claude/*|"$(lower "$HOME")"/.aws/*|"$(lower "$HOME")"/.ssh/*)
    block "Writing user-level Claude, AWS, or SSH configuration is forbidden: $path" "Only the human changes user-level configuration." ;;
esac

# owner_of() lives in lib.sh (single source shared with guard-dangerous.sh and
# validate-agent-files.sh).

if [ "$inproj" -eq 1 ]; then
  owner="$(owner_of "$rel_l")"

  case "$owner" in
    hooks)
      block "Hook state is written only by hooks: $rel" \
            "Run '.claude/hooks/run-sbt-check.sh' (or 'sbt check') to record a real test result." ;;
    human)
      block "This file is human-only: $rel" ;;
  esac

  if [ "$owner" = "factory-engineer" ] && [ "$AGENT" != "factory-engineer" ]; then
    block "Constitutional file: $rel" \
          "Only factory-engineer prepares changes to CLAUDE.md, docs/agents.md, .claude/**, and .mcp.json; they take effect after human ratification and a fresh session." \
          "Identity seen by the guard: '${AGENT:-orchestrator (unknown)}'. A human-run factory session can be started with SCHOLARCHAIN_AGENT=factory-engineer."
  fi

  if [ "$owner" = "orchestrator" ] && [ -n "$AGENT" ]; then
    block "docs/agent-runs/** is phase evidence assembled by the orchestrator and decided by the human: $rel" \
          "Return your report as your final message; the orchestrator files it."
  fi

  # Territory enforcement for identified agents.
  if [ -n "$AGENT" ] && [ "$AGENT" != "factory-engineer" ]; then
    allowed=0
    for o in $owner; do
      [ "$o" = "$AGENT" ] && allowed=1
    done
    if [ "$allowed" -ne 1 ]; then
      if [ "$AGENT" = "code-reviewer" ]; then
        block "code-reviewer is read-only and may not write any file: $rel"
      fi
      if [ "$AGENT" = "test-engineer" ]; then
        block "test-engineer writes only under tests/**: $rel is owned by '$owner'." \
              "Report the production defect or missing test with exact output and name the owner."
      fi
      block "$AGENT does not own $rel (owner: $owner)." \
            "Return BLOCKED-ON with BLOCKED-ON OWNER: $owner. Unowned paths need a docs/agents.md amendment by the human first."
    fi
  fi
  if [ "$AGENT" = "factory-engineer" ] && [ "$owner" != "factory-engineer" ]; then
    block "factory-engineer writes only the agent control system; $rel is owned by '$owner'." \
          "Route the work to its owner through the orchestrator."
  fi

  # Append-only raw results.
  case "$rel_l" in
    experiments/results/raw/*|load-tests/results/raw/*)
      if [ "$tool" != "Write" ] || [ -e "$abs" ]; then
        block "Raw results are immutable: $rel already exists or the tool edits in place ($tool)." \
              "Write a new, timestamped result file instead; corrections reference the original."
      fi ;;
  esac
  # Release records are immutable once written.
  case "$rel_l" in
    releases/*)
      if [ "$tool" != "Write" ] || [ -e "$abs" ]; then
        block "Release records are immutable: $rel." "Write a new record that references the original."
      fi ;;
  esac
else
  # Outside the project: identified write-restricted agents stay inside the repo,
  # except the session scratchpad and temporary directories.
  case "$AGENT" in
    code-reviewer) block "code-reviewer is read-only and may not write any file: $path" ;;
  esac
fi

exit 0
