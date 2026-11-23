#!/usr/bin/env bash
# PostToolUse hook for Bash: when the command was exactly an `sbt check`
# invocation (no pipes, redirects, or chained commands), record the result for
# the Stop hook. Never blocks (always exits 0).
#
# Success requires sbt's final "[success] Total time" line, no "[error]" lines,
# and a zero exit code when the tool response reports one. ANSI colour codes
# are stripped before matching.
#
# Reliability: whether the Bash tool response carries an exit code
# (exit_code / exitCode), and whether PostToolUse fires for a failing command,
# is not verified. When no exit code is present, this hook relies on sbt's
# output markers only. If PostToolUse does not fire on failure, a failed plain
# `sbt check` is never recorded; .claude/hooks/run-sbt-check.sh does not
# depend on either and is the reliable path (docs/agents.md).
set -u
set -f

HOOK_DIR="$(cd "$(dirname "$0")" && pwd)"
# shellcheck source=lib.sh
. "$HOOK_DIR/lib.sh"

read_hook_input
require_hook_input passive
[ "$(json_get tool_name)" = "Bash" ] || exit 0
cmd="$(json_get tool_input.command)"

# Accept only a bare invocation: `sbt check`, `sbt -batch check`,
# `sbt --client check`, `sbtn check`, `./sbt check`. Anything chained, piped,
# or redirected (for example `sbt check || true`) is not recorded.
if ! printf '%s\n' "$cmd" | grep -Eq '^[[:space:]]*(\./)?(sbt|sbtn)([[:space:]]+-{1,2}[A-Za-z][A-Za-z-]*)*[[:space:]]+check[[:space:]]*$'; then
  exit 0
fi

PROJ="$(project_dir)"
STATE="$PROJ/.claude/state"
mkdir -p "$STATE" 2>/dev/null || exit 0

out="$(json_get tool_response.stdout)"
[ -n "$out" ] || out="$(json_get tool_response.output)"
code="$(json_get tool_response.exit_code)"
[ -n "$code" ] || code="$(json_get tool_response.exitCode)"
# Strip ANSI escape sequences (colour and cursor control) and carriage returns.
ESC="$(printf '\033')"
out="$(printf '%s\n' "$out" | sed -e "s/${ESC}\[[0-9;?]*[A-Za-z]//g" | tr -d '\r')"

ok=1
printf '%s\n' "$out" | grep -Eq '^\[success\] Total time' || ok=0
printf '%s\n' "$out" | grep -Eq '^\[error\]' && ok=0
# No exit code in the response: the output markers above decide alone.
if [ -n "$code" ] && [ "$code" != "0" ]; then ok=0; fi

seq="$(state_next_seq "$STATE")"
head="$(cd "$PROJ" && git rev-parse --short HEAD 2>/dev/null || echo none)"
now="$(date -u +%Y-%m-%dT%H:%M:%SZ)"
if [ "$ok" -eq 1 ]; then
  printf 'exit=0 status=PASSED seq=%s time=%s head=%s source=record-sbt-check.sh\n' "$seq" "$now" "$head" > "$STATE/sbt-check-last"
  printf 'time=%s head=%s seq=%s source=record-sbt-check.sh\n' "$now" "$head" "$seq" > "$STATE/sbt-check-passed"
else
  printf 'exit=%s status=FAILED seq=%s time=%s head=%s source=record-sbt-check.sh\n' "${code:-unknown}" "$seq" "$now" "$head" > "$STATE/sbt-check-last"
fi
exit 0
