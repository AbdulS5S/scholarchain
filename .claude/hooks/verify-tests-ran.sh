#!/usr/bin/env bash
# Stop and SubagentStop hook: a session or agent that changed build source may
# not stop until a completed `sbt check` result is recorded after its last
# source change.
#
# Inputs (all under .claude/state/, written only by hooks):
#   dirty/<session>__<agent|main>  written by mark-source-dirty.sh (PostToolUse)
#                                  after a source change; carries seq=N
#   sbt-check-last                 written by run-sbt-check.sh and
#                                  record-sbt-check.sh after every completed
#                                  run; carries status=PASSED|FAILED|BLOCKED
#                                  and seq=N
#
# Decision:
#   - code-reviewer is exempt (no shell, changes nothing).
#   - Known agent identity: only that agent's dirty record in this session
#     counts. Unknown identity (orchestrator main session): every dirty record
#     in this session counts.
#   - No dirty record => allow. Nothing was changed by this session or agent,
#     so documentation-only work, deployments, and fresh clones are not blocked.
#   - A dirty record whose seq is higher than the last result's seq, or no
#     result at all => block (exit 2) with instructions. This holds even when
#     stop_hook_active is true: a stale stop is never let through silently.
#   - A current result that is FAILED or BLOCKED => allow, with a warning that
#     the report must say FAILED or BLOCKED-ON. run-sbt-check.sh records
#     BLOCKED when sbt is missing or no build.sbt exists, so an agent that
#     genuinely cannot test can still stop.
# Remaining loop risk: an agent that changed source and cannot run
# .claude/hooks/run-sbt-check.sh (no Bash tool, or the human denies the run)
# is refused on every stop attempt until the human interrupts. Every agent that
# can write source has Bash; code-reviewer, which has none, is exempt.
set -u
set -f

HOOK_DIR="$(cd "$(dirname "$0")" && pwd)"
# shellcheck source=lib.sh
. "$HOOK_DIR/lib.sh"

read_hook_input
require_hook_input passive
PROJ="$(project_dir)"
AGENT="$(agent_identity)"
STATE="$PROJ/.claude/state"
LAST="$STATE/sbt-check-last"
SID="$(json_get session_id | tr -cd 'A-Za-z0-9_-')"
[ -n "$SID" ] || SID="nosession"

# code-reviewer has no shell and changes nothing; it cannot run sbt check.
[ "$AGENT" = "code-reviewer" ] && exit 0

warn() {   # systemMessage to the user, and a copy on stderr
  echo "verify-tests-ran: $1" >&2
  if command -v jq >/dev/null 2>&1; then
    jq -n --arg m "$1" '{systemMessage: $m}'
  else
    python3 -I -c 'import json,sys; print(json.dumps({"systemMessage": sys.argv[1]}))' "$1"
  fi
}

[ -d "$STATE/dirty" ] || exit 0
if [ -n "$AGENT" ]; then
  records="$STATE/dirty/${SID}__${AGENT}"
else
  records="$(find "$STATE/dirty" -type f -name "${SID}__*" -print 2>/dev/null)"
fi

last_seq=0
[ -f "$LAST" ] && last_seq="$(state_seq_of "$LAST")"
stale=""
seen=0
OLDIFS="$IFS"
IFS='
'
for r in $records; do
  [ -f "$r" ] || continue
  seen=1
  s="$(state_seq_of "$r")"
  if [ ! -f "$LAST" ] || [ "$s" -gt "$last_seq" ]; then
    stale="$stale
  - $(sed -n 's/.*agent=\([^ ]*\) path=\(.*\)$/\2 (by \1)/p' "$r" | head -1)"
  fi
done
IFS="$OLDIFS"

[ "$seen" -eq 1 ] || exit 0

if [ -z "$stale" ]; then
  if ! grep -q 'status=PASSED' "$LAST" 2>/dev/null; then
    warn "stopping with a current but non-passing sbt check result ($(cat "$LAST" 2>/dev/null)). The report must say STATUS: FAILED (with the failing output) or BLOCKED-ON (with MANUAL ACTION REQUIRED, for example: install sbt or create the build)."
  fi
  exit 0
fi

{
  echo "Build source changed after the last completed 'sbt check' (this session/agent):$stale"
  echo "Run '.claude/hooks/run-sbt-check.sh' now and put its exact result in TEST RESULTS."
  echo "If it fails, report STATUS: FAILED with the failing output; failing is allowed, skipping the check is not."
  echo "If sbt is missing or no build.sbt exists, run-sbt-check.sh records a BLOCKED result; then stop with STATUS: BLOCKED-ON and MANUAL ACTION REQUIRED."
  if [ "$(json_get stop_hook_active)" = "true" ]; then
    echo "This stop was already refused once. It stays refused until run-sbt-check.sh records a result; there is no second-attempt bypass."
  fi
  [ -f "$LAST" ] && echo "Last recorded result: $(cat "$LAST")"
} >&2
exit 2
