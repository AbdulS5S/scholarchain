#!/usr/bin/env bash
# PostToolUse hook for Write, Edit, MultiEdit: format a changed Scala or sbt file.
# Uses the scalafmt CLI when installed, else `sbt --client scalafmtOnly <file>`
# when sbt and build.sbt exist. Never blocks: exits 0 when the file is not
# Scala, the file is gone, no formatter is available, or formatting fails
# (formatting is re-checked by `sbt check`).
set -u
set -f

HOOK_DIR="$(cd "$(dirname "$0")" && pwd)"
# shellcheck source=lib.sh
. "$HOOK_DIR/lib.sh"

read_hook_input
require_hook_input passive
file="$(json_get tool_input.file_path)" || exit 0
[ -n "$file" ] || exit 0

case "$file" in
  *.scala|*.sbt|*.sc) ;;
  *) exit 0 ;;
esac

PROJ="$(project_dir)"
case "$file" in
  /*) ;;
  *) file="$PROJ/$file" ;;
esac
[ -f "$file" ] || exit 0

if command -v scalafmt >/dev/null 2>&1 && [ -f "$PROJ/.scalafmt.conf" ]; then
  if ! (cd "$PROJ" && scalafmt --non-interactive --quiet "$file") >/dev/null 2>&1; then
    echo "format-scala: scalafmt could not format $file (syntax error?). 'sbt check' will report it." >&2
  fi
  exit 0
fi

if command -v sbt >/dev/null 2>&1 && [ -f "$PROJ/build.sbt" ]; then
  if ! (cd "$PROJ" && sbt --client "scalafmtOnly $file") >/dev/null 2>&1; then
    echo "format-scala: 'sbt scalafmtOnly' failed for $file (plugin missing or syntax error). 'sbt check' will report it." >&2
  fi
  exit 0
fi

echo "format-scala: no scalafmt CLI or sbt build found; skipped formatting $file." >&2
exit 0
