#!/usr/bin/env bash
# Run `sbt check` (the repository definition of done) and record the result for
# the Stop hook. This is the reliable way for agents to finish a source change.
#
# Writes (hook state, never edited by agents):
#   .claude/state/sbt-check-last     every completed attempt:
#                                    exit=N status=PASSED|FAILED|BLOCKED seq=N ...
#   .claude/state/sbt-check-passed   only when sbt check exits 0
#   .claude/state/sbt-check.log      full output of the last run
# seq is taken before sbt starts, so a source change made while sbt runs is
# still newer than this result.
# A missing sbt (exit 127) or missing build.sbt (exit 3) is recorded as
# status=BLOCKED, so an agent that cannot test can stop and report BLOCKED-ON.
# Exit status is sbt's exit status (127 or 3 when BLOCKED).
set -u

HOOK_DIR="$(cd "$(dirname "$0")" && pwd)"
# shellcheck source=lib.sh
. "$HOOK_DIR/lib.sh"

PROJ="${CLAUDE_PROJECT_DIR:-$(cd "$HOOK_DIR/../.." && pwd)}"
STATE="$PROJ/.claude/state"
mkdir -p "$STATE"
seq="$(state_next_seq "$STATE")"
head="$(cd "$PROJ" && git rev-parse --short HEAD 2>/dev/null || echo none)"

record() {   # record <exit> <status> [reason]
  printf 'exit=%s status=%s seq=%s time=%s head=%s source=run-sbt-check.sh%s\n' \
    "$1" "$2" "$seq" "$(date -u +%Y-%m-%dT%H:%M:%SZ)" "$head" "${3:+ reason=$3}" > "$STATE/sbt-check-last"
}

if ! command -v sbt >/dev/null 2>&1; then
  record 127 BLOCKED sbt-not-installed
  echo "run-sbt-check: sbt is not installed or not on PATH; cannot run 'sbt check'. Recorded status=BLOCKED." >&2
  echo "Report STATUS: BLOCKED-ON with MANUAL ACTION REQUIRED: install sbt." >&2
  exit 127
fi
if [ ! -f "$PROJ/build.sbt" ]; then
  record 3 BLOCKED no-build-sbt
  echo "run-sbt-check: no build.sbt at $PROJ; the build does not exist yet (build-engineer). Recorded status=BLOCKED." >&2
  echo "Report STATUS: BLOCKED-ON with BLOCKED-ON OWNER: build-engineer." >&2
  exit 3
fi

cd "$PROJ" || exit 3
sbt -batch check 2>&1 | tee "$STATE/sbt-check.log"
rc=${PIPESTATUS[0]}

if [ "$rc" -eq 0 ]; then
  record 0 PASSED
  printf 'time=%s head=%s seq=%s source=run-sbt-check.sh\n' "$(date -u +%Y-%m-%dT%H:%M:%SZ)" "$head" "$seq" > "$STATE/sbt-check-passed"
  echo "run-sbt-check: sbt check PASSED; result recorded at .claude/state/sbt-check-last"
else
  record "$rc" FAILED
  echo "run-sbt-check: sbt check FAILED with exit $rc; report the output above as FAILED." >&2
fi
exit "$rc"
