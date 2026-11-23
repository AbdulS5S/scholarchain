#!/usr/bin/env bash
# Shared helpers for ScholarChain hooks. Sourced, not executed.
# Portable to macOS bash 3.2 and BSD awk. Depends on jq or python3 (detected).
#
# Contents:
#   json_get, read_hook_input, require_hook_input   hook input handling
#   project_dir, agent_identity, block               common hook plumbing
#   owner_of                                         the ownership map (single source)
#   is_source_rel                                    what counts as build source
#   state_next_seq, state_seq_of                     ordering of test-marker state
#   lower, normalize_path, resolve_target, rel_of    path resolution
#   bash_targets                                     write targets of a Bash command

# json_get <dotted.path> : read a string field from $HOOK_INPUT. Prints "" if absent.
json_get() {
  local path="$1"
  if command -v jq >/dev/null 2>&1; then
    printf '%s' "$HOOK_INPUT" | jq -r ".${path} // empty | if type == \"string\" then . else tojson end" 2>/dev/null
  elif command -v python3 >/dev/null 2>&1; then
    printf '%s' "$HOOK_INPUT" | python3 -I -c '
import json, sys
path = sys.argv[1].split(".")
try:
    v = json.load(sys.stdin)
    for p in path:
        v = v.get(p) if isinstance(v, dict) else None
    if v is None:
        sys.exit(0)
    print(v if isinstance(v, str) else json.dumps(v), end="")
except Exception:
    pass
' "$path"
  else
    echo "scholarchain hook: neither jq nor python3 is available; cannot parse hook input" >&2
    return 3
  fi
}

# read_hook_input : read stdin into HOOK_INPUT.
read_hook_input() {
  HOOK_INPUT="$(cat)"
  export HOOK_INPUT
}

# hook_input_valid : 0 when HOOK_INPUT is a JSON object.
hook_input_valid() {
  if command -v jq >/dev/null 2>&1; then
    printf '%s' "$HOOK_INPUT" | jq -e 'type == "object"' >/dev/null 2>&1
  elif command -v python3 >/dev/null 2>&1; then
    printf '%s' "$HOOK_INPUT" | python3 -I -c '
import json, sys
try:
    sys.exit(0 if isinstance(json.load(sys.stdin), dict) else 1)
except Exception:
    sys.exit(1)
'
  else
    return 3
  fi
}

# require_hook_input <guard|passive> : stop early when the hook input cannot be
# parsed. Guards fail closed (exit 2) with an actionable message; passive hooks
# (formatter, recorders, Stop hook) exit 0 with a note on stderr.
require_hook_input() {
  hook_input_valid && return 0
  if [ "$1" = "guard" ]; then
    {
      echo "BLOCKED by ScholarChain guard ($(basename "$0")):"
      echo "  The hook input is not a valid JSON object (or neither jq nor python3 is installed), so this tool call cannot be checked and is refused."
      echo "  Retry the tool call once. If it repeats, ask the human to confirm that jq or python3 is on PATH and to run '.claude/hooks/validate-agent-files.sh'."
    } >&2
    exit 2
  fi
  echo "scholarchain hook ($(basename "$0")): hook input is not valid JSON (or no jq/python3); nothing was recorded." >&2
  exit 0
}

# project_dir : absolute project root.
project_dir() {
  if [ -n "${CLAUDE_PROJECT_DIR:-}" ]; then
    printf '%s' "$CLAUDE_PROJECT_DIR"
  else
    local d
    d="$(json_get cwd)"
    [ -n "$d" ] || d="$(pwd)"
    (cd "$d" 2>/dev/null && git rev-parse --show-toplevel 2>/dev/null) || printf '%s' "$d"
  fi
}

# agent_identity : agent name from hook input (agent_type) or SCHOLARCHAIN_AGENT.
# Prints "" when unknown (treated as the orchestrator main session).
agent_identity() {
  local a
  a="$(json_get agent_type)"
  [ -n "$a" ] || a="${SCHOLARCHAIN_AGENT:-}"
  printf '%s' "$a"
}

# block <message...> : print an actionable message to stderr and exit 2.
block() {
  {
    echo "BLOCKED by ScholarChain guard ($(basename "$0")):"
    for line in "$@"; do echo "  $line"; done
    echo "  Route this through the orchestrator; see docs/agents.md (Escalation rules)."
  } >&2
  exit 2
}

# owner_of <lowercased path relative to the project root> : the writer(s) of a
# path. This is the single machine-readable copy of the ownership map in
# docs/agents.md ("Artifact ownership map" and "Non-agent and human-owned
# paths"); keep the two in sync. validate-agent-files.sh checks that every agent
# named here exists and has an ownership-table row.
owner_of() {
  case "$1" in
    claude.md|docs/agents.md|.mcp.json) echo "factory-engineer" ;;
    .claude/state|.claude/state/*) echo "hooks" ;;
    .claude/settings.local.json|claude.local.md) echo "human" ;;
    .claude/agents/*.md|.claude/hooks/*|.claude/commands/*.md|.claude/settings.json) echo "factory-engineer" ;;
    .claude|.claude/*) echo "unowned" ;;
    docs/agent-runs/*) echo "orchestrator" ;;
    docs/incidents/*) echo "incident-responder" ;;
    readme.md|docs/*) echo "documentation-engineer" ;;
    project/versions.scala|project/build.properties|project/plugins.sbt|.scalafmt.conf) echo "build-engineer dependency-updater" ;;
    build.sbt|project/*|compose.yaml|compose/*|packaging/*|.gitignore) echo "build-engineer" ;;
    modules/core/*) echo "domain-engineer" ;;
    modules/hadoop/*) echo "hadoop-engineer" ;;
    modules/entity-resolution/*) echo "entity-resolution-engineer" ;;
    modules/spark/*) echo "spark-engineer" ;;
    modules/storage/*) echo "storage-engineer" ;;
    modules/rag/*) echo "rag-engineer" ;;
    modules/services/*) echo "service-engineer" ;;
    datasets/*) echo "dataset-engineer" ;;
    tests/*) echo "test-engineer" ;;
    infra/*|.github/workflows/*) echo "infra-engineer" ;;
    releases/*) echo "deploy-engineer" ;;
    experiments/*|load-tests/*) echo "experiment-engineer" ;;
    reports/dependency-updates/*) echo "dependency-updater" ;;
    *) echo "unowned" ;;
  esac
}

# is_source_rel <lowercased relative path> : 0 when a change to this path makes
# the last `sbt check` stale (build source, tests, build definition, format
# config). Generated directories are excluded.
is_source_rel() {
  case "/$1/" in
    */target/*|*/.bsp/*|*/.metals/*|*/.bloop/*|*/node_modules/*|*/.terraform/*) return 1 ;;
  esac
  case "$1" in
    .git/*|.claude/*|datasets/raw/*|datasets/work/*|experiments/results/*|load-tests/results/*) return 1 ;;
    modules/*|tests/*|project/*|build.sbt|.scalafmt.conf|*.scala|*.sbt|*.sc) return 0 ;;
  esac
  return 1
}

# state_next_seq <state-dir> : increment and print the state sequence number.
# Dirty records and test results carry this number so the Stop hook compares
# order without relying on file-time resolution.
state_next_seq() {
  local dir="$1" n
  mkdir -p "$dir" 2>/dev/null || { echo 0; return 1; }
  n="$(cat "$dir/seq" 2>/dev/null | tr -cd '0-9')"
  [ -n "$n" ] || n=0
  n=$((n + 1))
  printf '%s\n' "$n" > "$dir/seq.tmp.$$" && mv -f "$dir/seq.tmp.$$" "$dir/seq"
  echo "$n"
}

# state_seq_of <file> : the seq=N value recorded in a state file (0 if none).
state_seq_of() {
  local n
  n="$(grep -Eo '(^| )seq=[0-9]+' "$1" 2>/dev/null | head -1 | grep -Eo '[0-9]+')"
  echo "${n:-0}"
}

lower() { printf '%s' "$1" | tr '[:upper:]' '[:lower:]'; }

# normalize_path <absolute path> : lexically remove '.', '..', and repeated '/'.
normalize_path() {
  printf '%s\n' "$1" | awk -F/ '{
    n = 0
    for (i = 1; i <= NF; i++) {
      s = $i
      if (s == "" || s == ".") continue
      if (s == "..") { if (n > 0) n--; continue }
      a[++n] = s
    }
    out = ""
    for (i = 1; i <= n; i++) out = out "/" a[i]
    if (out == "") out = "/"
    print out
  }'
}

# resolve_target <token> <base-dir> : absolute normalized path of a command-line
# path token. Expands ~, $HOME, $PWD, $TMPDIR, $CLAUDE_PROJECT_DIR prefixes.
# Returns 1 (prints nothing) when the token still contains a variable or
# command substitution and cannot be resolved statically.
resolve_target() {
  local t="$1" base="$2" proj
  proj="${PROJ:-${CLAUDE_PROJECT_DIR:-$base}}"
  [ -n "$t" ] || return 1
  case "$t" in
    "~") t="$HOME" ;;
    "~/"*) t="$HOME/${t:2}" ;;
  esac
  case "$t" in
    '$HOME'|'${HOME}') t="$HOME" ;;
    '$HOME/'*) t="$HOME/${t:6}" ;;
    '${HOME}/'*) t="$HOME/${t:8}" ;;
    '$PWD/'*) t="$base/${t:5}" ;;
    '${PWD}/'*) t="$base/${t:7}" ;;
    '$TMPDIR'*) t="${TMPDIR:-/tmp}/${t:7}" ;;
    '${TMPDIR}'*) t="${TMPDIR:-/tmp}/${t:9}" ;;
    '$CLAUDE_PROJECT_DIR'*) t="$proj/${t:19}" ;;
    '${CLAUDE_PROJECT_DIR}'*) t="$proj/${t:21}" ;;
  esac
  case "$t" in
    *'$'*|*'`'*) return 1 ;;
  esac
  case "$t" in
    /*) ;;
    *) t="$base/$t" ;;
  esac
  normalize_path "$t"
}

# rel_of <absolute path> <project dir> : lowercased path relative to the
# project ("" for the root). Returns 1 when outside the project. Comparison is
# case-insensitive (macOS file systems usually are).
rel_of() {
  local a p
  a="$(lower "$1")"
  p="$(lower "$(normalize_path "$2")")"
  case "$a" in
    "$p") printf '%s' "" ;;
    "$p"/*) printf '%s' "${a#"$p"/}" ;;
    *) return 1 ;;
  esac
}

# ---------------------------------------------------------------------------
# Bash write-target extraction.
#
# The awk program parses a command string the way a shell would split it
# (single and double quotes, backslash escapes, comments, here-doc bodies,
# ; & && | || $( ) ( ) and backticks as separators) and prints one record per
# finding, tab separated:
#   W <token>          the command writes or creates this path
#   R <token>          the command removes or moves this path away
#   G <token>          git subcommand that rewrites this working-tree path
#   Y <dest> <source>  copy or move into <dest>; if <dest> is a directory the
#                      written path is <dest>/<basename source>
#   X <token>          the program or script this segment executes
#   C <token>          cd target for the following segments
#   P <text>           inline interpreter code (python -c, perl -e, node -e, ...)
# Spaces inside one shell word are carried as \002 and newlines as \003.
# Recognized writers: > >> >| &> &>> here-doc targets, tee, cp, mv, install,
# ln, rsync, ditto, rm, unlink, rmdir, shred, touch, mkdir, mkfifo, truncate,
# chmod, chown, chgrp, dd of=, sed -i, perl -i, git --output, format-patch -o,
# git checkout/restore/rm/mv/apply/stash, curl -o, wget -O, find -delete/-exec,
# and the same inside bash -c, sh -c, eval, and xargs.
# ---------------------------------------------------------------------------
SC_AWK='
BEGIN { SOH = sprintf("%c", 1); SP = sprintf("%c", 2); NL = sprintf("%c", 3); TAB = sprintf("%c", 9) }
{ all = (NR > 1) ? all "\n" $0 : $0 }
END { analyze_text(all, 0) }

function qc(c) { if (c == " " || c == TAB) return SP; if (c == "\n") return NL; return c }
function isopt(t) { return (substr(t, 1, 1) == "-" && length(t) > 1) }
function unq(x,   y) { y = x; gsub(SP, " ", y); gsub(NL, "\n", y); return y }
function emit(tag, x) { if (x != "") printf "%s\t%s\n", tag, x }
function emit2(tag, x, y) { if (x != "" && y != "") printf "%s\t%s\t%s\n", tag, x, y }

function prep(s,   out, cur, n, i, c, c2, c3, q, nd, dl, dd, k, e, line, w, dash, tag) {
  out = ""; cur = ""; q = 0; nd = 0; n = length(s)
  for (i = 1; i <= n; i++) {
    c = substr(s, i, 1)
    if (q == 1) { if (c == "\047") { q = 0; continue } out = out qc(c); continue }
    if (q == 2) {
      if (c == "\\" && i < n) {
        c2 = substr(s, i + 1, 1)
        if (c2 == "\"" || c2 == "\\" || c2 == "$" || c2 == "`") { out = out c2; i++; continue }
        if (c2 == "\n") { i++; continue }
        out = out c; continue
      }
      if (c == "\"") { q = 0; continue }
      out = out qc(c); continue
    }
    if (c == "\\") {
      if (i < n) { c2 = substr(s, i + 1, 1); i++; if (c2 == "\n") continue; out = out qc(c2); cur = cur "Q" }
      continue
    }
    if (c == "\047") { q = 1; cur = cur "Q"; continue }
    if (c == "\"") { q = 2; cur = cur "Q"; continue }
    if (c == "#" && cur == "") {
      e = index(substr(s, i + 1), "\n")
      if (e == 0) i = n; else i = i + e - 1
      continue
    }
    if (c == ">") {
      if (cur ~ /^[0-9]+$/) out = substr(out, 1, length(out) - length(cur))
      tag = "R"; c2 = substr(s, i + 1, 1)
      if (c2 == ">") { tag = "A"; i++; c2 = substr(s, i + 1, 1) }
      if (c2 == "|") { i++ }
      else if (c2 == "&") {
        c3 = substr(s, i + 2, 1)
        if (c3 ~ /[0-9-]/) {
          i += 2
          while (substr(s, i + 1, 1) ~ /[0-9]/) i++
          out = out " " SOH "D "; cur = ""; continue
        }
        i++
      }
      out = out " " SOH tag " "; cur = ""; continue
    }
    if (c == "<") {
      if (cur ~ /^[0-9]+$/) out = substr(out, 1, length(out) - length(cur))
      c2 = substr(s, i + 1, 1)
      if (c2 == "<") {
        if (substr(s, i + 2, 1) == "<") { i += 2; out = out " " SOH "I "; cur = ""; continue }
        i++; dash = 0
        if (substr(s, i + 1, 1) == "-") { dash = 1; i++ }
        while (substr(s, i + 1, 1) ~ /[ \t]/) i++
        w = ""
        while (i < n) {
          c3 = substr(s, i + 1, 1)
          if (c3 ~ /[ \t\n;&|<>()]/) break
          if (c3 != "\047" && c3 != "\"" && c3 != "\\") w = w c3
          i++
        }
        if (w != "") { nd++; dl[nd] = w; dd[nd] = dash }
        out = out " "; cur = ""; continue
      }
      if (c2 == "(") { i++; out = out "\n"; cur = ""; continue }
      if (c2 == ">") { i++; out = out " " SOH "R "; cur = ""; continue }
      out = out " " SOH "I "; cur = ""; continue
    }
    if (c == "&") {
      c2 = substr(s, i + 1, 1)
      if (c2 == ">") {
        i++; tag = "R"
        if (substr(s, i + 1, 1) == ">") { tag = "A"; i++ }
        out = out " " SOH tag " "; cur = ""; continue
      }
      if (c2 == "&") i++
      out = out "\n"; cur = ""; continue
    }
    if (c == "|") { c2 = substr(s, i + 1, 1); if (c2 == "|" || c2 == "&") i++; out = out "\n"; cur = ""; continue }
    if (c == ";" || c == "(" || c == ")" || c == "`") { out = out "\n"; cur = ""; continue }
    if (c == "$" && substr(s, i + 1, 1) == "(") { i++; out = out "\n"; cur = ""; continue }
    if (c == "\n") {
      out = out "\n"; cur = ""
      for (k = 1; k <= nd; k++) {
        while (i < n) {
          e = index(substr(s, i + 1), "\n")
          if (e == 0) { line = substr(s, i + 1); i = n } else { line = substr(s, i + 1, e - 1); i = i + e }
          if (dd[k]) sub(/^\t+/, "", line)
          if (line == dl[k]) break
        }
      }
      nd = 0
      continue
    }
    if (c == " " || c == "\t") { out = out " "; cur = ""; continue }
    out = out c; cur = cur c
  }
  return out
}

function analyze_text(s, depth,   segs, ns, k) {
  if (depth > 4) return
  ns = split(prep(s), segs, "\n")
  for (k = 1; k <= ns; k++) analyze_seg(segs[k], depth)
}

function analyze_seg(seg, depth,   t, nt, w, nw, a, na, i, j, cmd, b, rest) {
  nt = split(seg, t, " ")
  nw = 0
  for (i = 1; i <= nt; i++) {
    if (t[i] == SOH "R" || t[i] == SOH "A") { if (i < nt) { emit("W", t[i + 1]); i++ } continue }
    if (t[i] == SOH "I") { i++; continue }
    if (t[i] == SOH "D") continue
    w[++nw] = t[i]
  }
  i = 1
  while (i <= nw) {
    b = w[i]
    if (b ~ /^[A-Za-z_][A-Za-z0-9_]*=/) { i++; continue }
    if (b == "{" || b == "}" || b == "!" || b == "if" || b == "then" || b == "else" || b == "elif" || b == "do" || b == "while" || b == "until") { i++; continue }
    if (b == "command" || b == "builtin" || b == "exec" || b == "nohup" || b == "time" || b == "sudo" || b == "caffeinate" || b == "stdbuf") {
      i++; while (i <= nw && isopt(w[i])) i++; continue
    }
    if (b == "env") {
      i++
      while (i <= nw && (isopt(w[i]) || w[i] ~ /^[A-Za-z_][A-Za-z0-9_]*=/)) { if (w[i] == "-u" || w[i] == "-C" || w[i] == "-P") i++; i++ }
      continue
    }
    if (b == "nice") { i++; if (w[i] == "-n") i += 2; else if (isopt(w[i])) i++; continue }
    if (b == "timeout" || b == "gtimeout") { i++; while (i <= nw && isopt(w[i])) { if (w[i] == "-s" || w[i] == "-k") i++; i++ } i++; continue }
    if (b == "xargs") { i++; while (i <= nw && isopt(w[i])) { if (w[i] ~ /^-[IJLnPsdE]$/) i++; i++ } continue }
    break
  }
  if (i > nw) return
  cmd = w[i]; b = cmd; sub(/.*\//, "", b)
  na = 0
  for (j = i + 1; j <= nw; j++) a[++na] = w[j]
  emit("X", cmd)

  if (b == "cd") {
    for (j = 1; j <= na; j++) if (!isopt(a[j])) { emit("C", a[j]); return }
    emit("C", "~"); return
  }
  if (b == "tee") { nonopts("W", a, na, ""); return }
  if (b ~ /^g?(cp|install)$/ || b == "ln" || b == "gln" || b == "rsync" || b == "ditto") { copylike(b, a, na, 0); return }
  if (b == "mv" || b == "gmv") { copylike(b, a, na, 1); return }
  if (b ~ /^(rm|grm|unlink|rmdir|shred|srm)$/) { nonopts("R", a, na, ""); return }
  if (b == "touch" || b == "gtouch") { nonopts("W", a, na, " -t -d -r -A "); return }
  if (b == "mkdir" || b == "mkfifo" || b == "mknod") { nonopts("W", a, na, " -m "); return }
  if (b == "truncate" || b == "gtruncate") { nonopts("W", a, na, " -s -r "); return }
  if (b ~ /^(chmod|chown|chgrp|chflags|gchmod|gchown)$/) { skipfirst("W", a, na); return }
  if (b == "dd" || b == "gdd") { for (j = 1; j <= na; j++) if (a[j] ~ /^of=/) emit("W", substr(a[j], 4)); return }
  if (b == "sed" || b == "gsed") { inplace(a, na, 0); return }
  if (b == "perl") { inplace(a, na, 1); return }
  if (b == "git") { gitcmd(a, na); return }
  if (b == "curl") {
    for (j = 1; j <= na; j++) {
      if (a[j] == "-o" || a[j] == "--output") { emit("W", a[j + 1]); j++ }
      else if (a[j] ~ /^--output=/) emit("W", substr(a[j], 10))
    }
    return
  }
  if (b == "wget") {
    for (j = 1; j <= na; j++) {
      if (a[j] == "-O" || a[j] == "--output-document") { emit("W", a[j + 1]); j++ }
      else if (a[j] ~ /^--output-document=/) emit("W", substr(a[j], 19))
    }
    return
  }
  if (b ~ /^(ba|z|k|da|fi)?sh$/) { shellcmd(a, na, depth); return }
  if (b == "source" || b == ".") { if (na >= 1) emit("X", a[1]); return }
  if (b == "eval") { rest = ""; for (j = 1; j <= na; j++) rest = rest " " unq(a[j]); analyze_text(rest, depth + 1); return }
  if (b ~ /^(python[0-9.]*|ruby|node|nodejs|osascript|php|lua|Rscript|deno|bun)$/) {
    for (j = 1; j <= na; j++) if (a[j] == "-c" || a[j] == "-e" || a[j] == "-r" || a[j] == "--eval") { emit("P", a[j + 1]); j++ }
    return
  }
  if (b ~ /^(g|n|m)?awk$/) {
    for (j = 1; j <= na; j++) {
      if (a[j] == "-f") return
      if (a[j] == "-v" || a[j] == "-F") { j++; continue }
      if (isopt(a[j])) continue
      emit("P", a[j]); return
    }
    return
  }
  if (b == "find" || b == "gfind") { findcmd(a, na); return }
  if (b == "unzip") { for (j = 1; j <= na; j++) if (a[j] == "-d") { emit("W", a[j + 1]); j++ } return }
  if (b == "tar" || b == "bsdtar" || b == "gtar") { for (j = 1; j <= na; j++) if (a[j] == "-C" || a[j] == "--directory") { emit("W", a[j + 1]); j++ } return }
}

function nonopts(tag, a, na, valopts,   j, endopt) {
  endopt = 0
  for (j = 1; j <= na; j++) {
    if (!endopt && a[j] == "--") { endopt = 1; continue }
    if (!endopt && isopt(a[j])) { if (index(valopts, " " a[j] " ") > 0) j++; continue }
    emit(tag, a[j])
  }
}

function skipfirst(tag, a, na,   j, seen) {
  seen = 0
  for (j = 1; j <= na; j++) {
    if (isopt(a[j]) && !seen) continue
    if (!seen) { seen = 1; continue }
    emit(tag, a[j])
  }
}

function copylike(b, a, na, ismv,   j, x, p, nn, tdir, endopt, rmsrc, dest) {
  nn = 0; tdir = ""; endopt = 0; rmsrc = 0
  for (j = 1; j <= na; j++) {
    x = a[j]
    if (!endopt && x == "--") { endopt = 1; continue }
    if (!endopt && isopt(x)) {
      if (x == "-t" || x == "--target-directory") { tdir = a[j + 1]; j++; continue }
      if (x ~ /^--target-directory=/) { tdir = substr(x, 20); continue }
      if ((b ~ /install$/) && (x == "-m" || x == "-o" || x == "-g" || x == "-B")) { j++; continue }
      if (x == "-S" || x == "--suffix") { j++; continue }
      if (b == "rsync" && (x == "-e" || x == "--rsh" || x == "--exclude" || x == "--include" || x == "--filter" || x == "-f")) { j++; continue }
      if (x == "--remove-source-files") rmsrc = 1
      continue
    }
    p[++nn] = x
  }
  if (tdir != "") {
    emit("W", tdir)
    for (j = 1; j <= nn; j++) { emit2("Y", tdir "/", p[j]); if (ismv || rmsrc) emit("R", p[j]) }
    return
  }
  if (nn == 0) return
  dest = p[nn]; emit("W", dest)
  for (j = 1; j < nn; j++) { emit2("Y", dest, p[j]); if (ismv || rmsrc) emit("R", p[j]) }
}

function inplace(a, na, isperl,   j, x, p, nn, inpl, hasexpr, endopt, start) {
  nn = 0; inpl = 0; hasexpr = 0; endopt = 0
  for (j = 1; j <= na; j++) {
    x = a[j]
    if (!endopt && x == "--") { endopt = 1; continue }
    if (!endopt && isopt(x)) {
      if (isperl) {
        if (x ~ /^-[a-zA-Z0-9]*i/) inpl = 1
        if (x ~ /^-[a-zA-Z0-9]*[eE]$/ && x !~ /^-[a-zA-Z0-9]*i/) { emit("P", a[j + 1]); hasexpr = 1; j++ }
        else if (x ~ /^-[a-zA-Z0-9]*i[^ ]*[eE]$/) { emit("P", a[j + 1]); hasexpr = 1; j++ }
      } else {
        if (x ~ /^-[a-zA-Z]*i/ || x ~ /^--in-place/) inpl = 1
        if (x == "-e" || x == "--expression" || x == "-f" || x == "--file") { hasexpr = 1; j++; continue }
        if (x ~ /^--(expression|file)=/) hasexpr = 1
      }
      continue
    }
    p[++nn] = x
  }
  if (!inpl) return
  start = hasexpr ? 1 : 2
  for (j = start; j <= nn; j++) emit("W", p[j])
}

function gitcmd(a, na,   j, k, x, sub_) {
  j = 1
  while (j <= na && isopt(a[j])) { if (a[j] == "-C" || a[j] == "-c" || a[j] == "--git-dir" || a[j] == "--work-tree" || a[j] == "--namespace") j++; j++ }
  sub_ = a[j]
  for (k = j + 1; k <= na; k++) {
    x = a[k]
    if (x ~ /^--output=/) emit("W", substr(x, 10))
    else if (x == "--output") { emit("W", a[k + 1]); k++ }
    else if (x ~ /^--output-directory=/) emit("W", substr(x, 20))
    else if (x == "--output-directory" || (x == "-o" && sub_ == "format-patch")) { emit("W", a[k + 1]); k++ }
  }
  if (sub_ == "stash") {
    x = a[j + 1]
    if (x == "" || x == "push" || x == "save" || isopt(x)) emit("G", ".")
    return
  }
  if (sub_ ~ /^(checkout|restore|rm|mv|apply)$/) {
    for (k = j + 1; k <= na; k++) if (!isopt(a[k])) emit("G", a[k])
  }
}

function shellcmd(a, na, depth,   j, x, hasn) {
  hasn = 0
  for (j = 1; j <= na; j++) {
    x = a[j]
    if (x == "-c" || (x ~ /^-[a-zA-Z]*c[a-zA-Z]*$/)) { if (j < na) analyze_text(unq(a[j + 1]), depth + 1); return }
    if (x == "-o" || x == "+o" || x == "-O" || x == "+O") { j++; continue }
    if (x ~ /^-[a-zA-Z]*n/) hasn = 1
    if (isopt(x) || x ~ /^\+/) continue
    if (!hasn) emit("X", x)
    return
  }
}

function findcmd(a, na,   j, roots, nr, act) {
  nr = 0; act = 0
  for (j = 1; j <= na; j++) {
    if (a[j] == "-delete" || a[j] == "-exec" || a[j] == "-execdir" || a[j] == "-ok" || a[j] == "-okdir") act = 1
    if (a[j] == "-fprint" || a[j] == "-fprint0" || a[j] == "-fls" || a[j] == "-fprintf") emit("W", a[j + 1])
  }
  if (!act) return
  for (j = 1; j <= na; j++) {
    if (a[j] ~ /^[-(!]/) break
    emit("R", a[j]); nr++
  }
  if (nr == 0) emit("R", ".")
}
'

# bash_targets <command> <base-dir> : resolved findings for a Bash command.
# Prints "<kind><TAB><value>" lines:
#   W|R|G <absolute path>   write, removal, or git working-tree rewrite
#   X <absolute path>        executed program or script (resolved like a path)
#   P <text>                 inline interpreter code
#   U <token>                write target that cannot be resolved statically
bash_targets() {
  local cmd="$1" base="$2" TAB tag x y p pd dest src
  TAB="$(printf '\t')"
  printf '%s\n' "$cmd" | awk "$SC_AWK" | tr '\002\003' '  ' |
  while IFS="$TAB" read -r tag x y; do
    case "$tag" in
      C)
        p="$(resolve_target "$x" "$base")" && base="$p" ;;
      W|R|G)
        if p="$(resolve_target "$x" "$base")"; then
          printf '%s\t%s\n' "$tag" "$p"
        else
          printf 'U\t%s\n' "$x"
        fi ;;
      Y)
        dest="$x"; src="$y"
        if pd="$(resolve_target "$dest" "$base")"; then
          case "$dest" in
            */|.|..) printf 'W\t%s\n' "$(normalize_path "$pd/$(basename "$src")")" ;;
            *) [ -d "$pd" ] && printf 'W\t%s\n' "$(normalize_path "$pd/$(basename "$src")")" ;;
          esac
        fi ;;
      X)
        p="$(resolve_target "$x" "$base")" && printf 'X\t%s\n' "$p" ;;
      P)
        printf 'P\t%s\n' "$x" ;;
    esac
  done
}
