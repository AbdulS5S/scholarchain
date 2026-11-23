#!/usr/bin/env bash
# PostToolUse hook for Write, Edit, MultiEdit, NotebookEdit, and Bash: when the
# tool call changed a build source path, record a dirty record for the Stop
# hook. Never blocks (always exits 0).
#
# Source paths (is_source_rel in lib.sh): modules/**, tests/**, project/**,
# build.sbt, .scalafmt.conf, and any *.scala, *.sbt, or *.sc file, excluding
# generated directories. Bash changes are found with bash_targets() (the same
# extractor the Bash guard uses); commands that may rewrite sources without
# naming them (scalafmt, git checkout/restore/stash/apply/merge/rebase/pull/
# reset/cherry-pick/am/revert) are recorded too.
#
# Record: .claude/state/dirty/<session_id>__<agent or main>, holding
# "seq=N time=... tool=... path=...". seq comes from state_next_seq, the same
# counter that run-sbt-check.sh and record-sbt-check.sh stamp on test results,
# so the Stop hook compares order exactly.
set -u
set -f

HOOK_DIR="$(cd "$(dirname "$0")" && pwd)"
# shellcheck source=lib.sh
. "$HOOK_DIR/lib.sh"

read_hook_input
require_hook_input passive
tool="$(json_get tool_name)"
PROJ="$(project_dir)"
AGENT="$(agent_identity)"
SID="$(json_get session_id | tr -cd 'A-Za-z0-9_-')"
[ -n "$SID" ] || SID="nosession"
STATE="$PROJ/.claude/state"

changed=""
note=""
consider() {   # $1 absolute path
  local r
  r="$(rel_of "$1" "$PROJ")" || return 0
  if is_source_rel "$r"; then
    case "$1" in
      "$PROJ"/*) r="${1#"$PROJ"/}" ;;   # keep the original case for the message
    esac
    [ -n "$changed" ] || changed="$r"
  fi
}

case "$tool" in
  Write|Edit|MultiEdit|NotebookEdit)
    p="$(json_get tool_input.file_path)"
    [ -n "$p" ] || p="$(json_get tool_input.notebook_path)"
    [ -n "$p" ] || exit 0
    case "$p" in /*) ;; *) p="$PROJ/$p" ;; esac
    consider "$(normalize_path "$p")" ;;
  Bash)
    cmd="$(json_get tool_input.command)"
    [ -n "$cmd" ] || exit 0
    cwd="$(json_get cwd)"
    [ -n "$cwd" ] || cwd="$PROJ"
    TABC="$(printf '\t')"
    OLDIFS="$IFS"
    IFS='
'
    for f in $(bash_targets "$cmd" "$cwd"); do
      case "${f%%"$TABC"*}" in
        W|R|G) consider "${f#*"$TABC"}" ;;
      esac
    done
    IFS="$OLDIFS"
    if [ -z "$changed" ] && printf '%s\n' "$cmd" | grep -Eiq '(^|[[:space:];&|(])(scalafmt|sbt[^;&|]*scalafmt(all|sbt|only)?|git([[:space:]]+-[^[:space:]]+)*[[:space:]]+(checkout|restore|stash|apply|merge|rebase|pull|reset|cherry-pick|am|revert))([[:space:]]|$)'; then
      changed="(command may rewrite sources)"
      note="$(printf '%s' "$cmd" | tr '\n' ' ' | cut -c1-120)"
    fi ;;
  *) exit 0 ;;
esac

[ -n "$changed" ] || exit 0
mkdir -p "$STATE/dirty" 2>/dev/null || exit 0
seq="$(state_next_seq "$STATE")"
now="$(date -u +%Y-%m-%dT%H:%M:%SZ)"
printf 'seq=%s time=%s tool=%s agent=%s path=%s%s\n' "$seq" "$now" "$tool" "${AGENT:-main}" "$changed" "${note:+ command=$note}" \
  > "$STATE/dirty/${SID}__${AGENT:-main}"
exit 0
