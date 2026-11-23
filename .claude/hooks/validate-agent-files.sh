#!/usr/bin/env bash
# Validate the ScholarChain agent control system.
# Usage: .claude/hooks/validate-agent-files.sh [project-dir]
# Exit 0 when every check passes, 1 otherwise. Prints one line per check.
# Portable to macOS bash 3.2 (no associative arrays, no GNU-only flags).
# Needs jq or python3 for JSON checks.
set -u

PROJ="${1:-${CLAUDE_PROJECT_DIR:-$(cd "$(dirname "$0")/../.." && pwd)}}"
AGENTS_DIR="$PROJ/.claude/agents"
HOOKS_DIR="$PROJ/.claude/hooks"
CMDS_DIR="$PROJ/.claude/commands"
DOC="$PROJ/docs/agents.md"
TMP="$(mktemp -d 2>/dev/null || mktemp -d -t validate)"
trap 'rm -rf "$TMP"' EXIT

fails=0
pass() { echo "PASS  $*"; }
fail() { echo "FAIL  $*"; fails=$((fails + 1)); }

REQUIRED_AGENTS="factory-engineer build-engineer domain-engineer dataset-engineer hadoop-engineer entity-resolution-engineer spark-engineer storage-engineer rag-engineer service-engineer test-engineer code-reviewer infra-engineer deploy-engineer experiment-engineer documentation-engineer incident-responder dependency-updater"
REPORT_FIELDS="STATUS|OWNER|WORK ORDER|FILES CREATED|FILES MODIFIED|COMMANDS RUN|TEST RESULTS|VALIDATION RESULTS|ASSUMPTIONS|RISKS|MANUAL ACTION REQUIRED|BLOCKED-ON OWNER|BLOCKED-ON EVIDENCE|NEXT GATE"
REQUIRED_HOOKS="lib.sh guard-dangerous.sh guard-files.sh format-scala.sh verify-tests-ran.sh record-sbt-check.sh mark-source-dirty.sh run-sbt-check.sh validate-agent-files.sh"
WIRED_HOOKS="guard-dangerous.sh guard-files.sh format-scala.sh verify-tests-ran.sh record-sbt-check.sh mark-source-dirty.sh"
REQUIRED_SECTIONS="Non-negotiable laws|Procedure|Refusal boundaries|Report contract"
REQUIRED_COMMANDS="deploy rollback incident run-pipeline experiment"

json_ok() {
  if command -v jq >/dev/null 2>&1; then
    jq empty "$1" >/dev/null 2>&1
  elif command -v python3 >/dev/null 2>&1; then
    python3 -I -m json.tool "$1" >/dev/null 2>&1
  else
    return 2
  fi
}
json_query() { # file, jq filter (string output, one per line)
  if command -v jq >/dev/null 2>&1; then
    jq -r "$2" "$1" 2>/dev/null
  else
    python3 -I - "$1" "$2" <<'PY'
import json, sys
d = json.load(open(sys.argv[1]))
f = sys.argv[2]
if f == "hooks":
    for ev in d.get("hooks", {}).values():
        for m in ev:
            for h in m.get("hooks", []):
                print(h.get("command", ""))
elif f == "deny":
    for r in d.get("permissions", {}).get("deny", []): print(r)
elif f == "servers":
    for k in d.get("mcpServers", {}): print(k)
PY
  fi
}

# Frontmatter field: first matching "key: value" between the first two --- lines.
fm_field() {
  awk -v k="$2" '
    NR == 1 && $0 != "---" { exit }
    NR > 1 && $0 == "---" { exit }
    NR > 1 { if (index($0, k ":") == 1) { sub("^" k ":[ ]*", ""); print; exit } }
  ' "$1"
}

# ---------- agent files ----------
[ -d "$AGENTS_DIR" ] || { fail "missing $AGENTS_DIR"; echo "RESULT: $fails failure(s)"; exit 1; }
: > "$TMP/names"
: > "$TMP/descs"
for f in "$AGENTS_DIR"/*.md; do
  [ -f "$f" ] || continue
  stem="$(basename "$f" .md)"
  first="$(head -1 "$f")"
  if [ "$first" != "---" ]; then fail "$stem: frontmatter must start on line 1 with ---"; continue; fi
  closes="$(awk 'NR > 1 && $0 == "---" { print NR; exit }' "$f")"
  [ -n "$closes" ] || { fail "$stem: frontmatter not closed"; continue; }
  name="$(fm_field "$f" name)"
  desc="$(fm_field "$f" description)"
  tools="$(fm_field "$f" tools)"
  [ -n "$name" ] && pass "$stem: name present" || fail "$stem: missing name"
  [ -n "$desc" ] && pass "$stem: description present" || fail "$stem: missing description"
  [ -n "$tools" ] && pass "$stem: explicit tools field ($tools)" || fail "$stem: missing explicit tools field"
  [ "$name" = "$stem" ] && pass "$stem: name matches filename" || fail "$stem: name '$name' does not match filename"
  echo "$name" >> "$TMP/names"
  echo "$desc" >> "$TMP/descs"

  # Tool fences.
  tl=" $(printf '%s' "$tools" | tr ',' ' ' | tr -s ' ') "
  has() { case "$tl" in *" $1 "*) return 0 ;; *) return 1 ;; esac; }
  if has Agent || has Task; then fail "$stem: has Agent/Task tool (subagents must not invoke agents)"; else pass "$stem: no Agent/Task tool"; fi
  case "$tl" in *"*"*) fail "$stem: wildcard in tools field" ;; esac
  case "$stem" in
    code-reviewer)
      bad=""
      for t in Write Edit MultiEdit NotebookEdit Bash; do has "$t" && bad="$bad $t"; done
      [ -z "$bad" ] && pass "code-reviewer: read-only fence (no Write/Edit/MultiEdit/NotebookEdit/Bash)" || fail "code-reviewer: forbidden tools:$bad" ;;
    deploy-engineer)
      bad=""
      for t in Edit MultiEdit NotebookEdit; do has "$t" && bad="$bad $t"; done
      [ -z "$bad" ] && pass "deploy-engineer: no Edit/MultiEdit/NotebookEdit" || fail "deploy-engineer: forbidden tools:$bad"
      grep -q 'releases/\*\*' "$f" && pass "deploy-engineer: Write scoped to releases/** in body" || fail "deploy-engineer: body does not scope Write to releases/**" ;;
    test-engineer)
      has NotebookEdit && fail "test-engineer: NotebookEdit not permitted"
      grep -q 'Write only under `tests/\*\*`' "$f" && pass "test-engineer: territory tests/** stated" || fail "test-engineer: territory tests/** not stated" ;;
  esac
  # Report contract.
  missing=""
  OLDIFS="$IFS"; IFS='|'
  for field in $REPORT_FIELDS; do
    grep -Eq "^- ${field}( |$)" "$f" || missing="$missing [$field]"
  done
  IFS="$OLDIFS"
  [ -z "$missing" ] && pass "$stem: report contract complete" || fail "$stem: report contract missing$missing"
  # Section layout: an H1 title followed by a role paragraph, then the
  # required H2 sections.
  role="$(awk -v c="$closes" 'NR <= c { next } /^# / { on = 1; next } /^## / { exit } on && NF { n++ } END { print n + 0 }' "$f")"
  grep -q '^# ' "$f" && [ "$role" -gt 0 ] && pass "$stem: H1 title and role paragraph" || fail "$stem: missing H1 title or role paragraph before the first ## section"
  missing=""
  OLDIFS="$IFS"; IFS='|'
  for sec in $REQUIRED_SECTIONS; do
    grep -qx "## $sec" "$f" || missing="$missing [## $sec]"
  done
  IFS="$OLDIFS"
  [ -z "$missing" ] && pass "$stem: required sections present" || fail "$stem: missing sections$missing"
done

dups="$(sort "$TMP/names" | uniq -d)"
[ -z "$dups" ] && pass "agent names unique" || fail "duplicate agent names: $dups"
ddups="$(sort "$TMP/descs" | uniq -d)"
[ -z "$ddups" ] && pass "agent descriptions unique" || fail "duplicate descriptions"

for a in $REQUIRED_AGENTS; do
  [ -f "$AGENTS_DIR/$a.md" ] || fail "required agent file missing: $a"
done
for n in $(cat "$TMP/names"); do
  case " $REQUIRED_AGENTS " in *" $n "*) ;; *) fail "agent '$n' is not in the authority matrix" ;; esac
done
pass "authority-matrix agent set checked ($(wc -l < "$TMP/names" | tr -d ' ') files)"

# ---------- ownership table completeness ----------
if [ -f "$DOC" ]; then
  awk '/<!-- ownership-table:start -->/{on=1;next} /<!-- ownership-table:end -->/{on=0} on' "$DOC" |
    grep -E '^\| `[a-z-]+` \|' | sed -E 's/^\| `([a-z-]+)`.*/\1/' > "$TMP/table"
  sort "$TMP/table" | uniq -d > "$TMP/tdups"
  [ -s "$TMP/tdups" ] && fail "agents listed twice in ownership table: $(tr '\n' ' ' < "$TMP/tdups")" || pass "ownership table has one row per agent"
  for n in $(cat "$TMP/names"); do
    grep -qx "$n" "$TMP/table" || fail "agent file '$n' has no row in docs/agents.md ownership table"
  done
  for n in $(cat "$TMP/table"); do
    [ -f "$AGENTS_DIR/$n.md" ] || fail "ownership table row '$n' has no agent file"
  done
  pass "ownership table and agent files cross-checked ($(wc -l < "$TMP/table" | tr -d ' ') rows)"
  # Lifecycle routing: rows are the table lines of the section, minus the
  # header and separator. Each row names at most one agent (no collision),
  # every named agent exists, and every agent file is routed by some row
  # (no orphan).
  awk '/^## Lifecycle routing/{on=1;next} /^## /{on=0} on' "$DOC" | grep -E '^\|' | sed '1,2d' > "$TMP/lrows"
  : > "$TMP/routed"
  rown=0
  while IFS= read -r row; do
    rown=$((rown + 1))
    names="$(printf '%s\n' "$row" | grep -Eo '`[a-z-]+`' | tr -d '`' | sort -u)"
    agents_in_row=""
    for n in $names; do
      [ -f "$AGENTS_DIR/$n.md" ] && agents_in_row="$agents_in_row $n"
    done
    cnt="$(printf '%s\n' $agents_in_row | grep -c .)"
    [ "$cnt" -le 1 ] || fail "lifecycle row $rown names $cnt agents (routing collision):$agents_in_row"
    for n in $agents_in_row; do echo "$n" >> "$TMP/routed"; done
  done < "$TMP/lrows"
  sort -u -o "$TMP/routed" "$TMP/routed"
  awk '/^## Lifecycle routing/{on=1;next} /^## /{on=0} on' "$DOC" | grep -E '^\|' | sed '1,2d' | grep -Eo '`[a-z]+(-[a-z]+)*-(engineer|reviewer|responder|updater)`' | tr -d '`' | sort -u > "$TMP/routed_any"
  for n in $(cat "$TMP/routed_any"); do
    [ -f "$AGENTS_DIR/$n.md" ] || fail "lifecycle routing references unknown agent '$n'"
  done
  for n in $(cat "$TMP/names"); do
    grep -qx "$n" "$TMP/routed" || fail "agent '$n' appears in no lifecycle routing row (routing orphan)"
  done
  pass "lifecycle routing checked: $rown rows, at most one agent per row, $(wc -l < "$TMP/routed" | tr -d ' ') agents routed"
  grep -q 'Subagents do not invoke one another' "$DOC" && pass "docs/agents.md states no agent-to-agent invocation" || fail "docs/agents.md missing no-invocation rule"
else
  fail "missing docs/agents.md"
fi

# owner_of() in lib.sh (the single machine-readable ownership map) names only
# real agents, and every agent it names has an ownership-table row.
if [ -f "$HOOKS_DIR/lib.sh" ]; then
  awk '/^owner_of\(\) \{/{on=1;next} on && /^\}/{exit} on' "$HOOKS_DIR/lib.sh" > "$TMP/ownerfn"
  if [ -s "$TMP/ownerfn" ]; then
    for n in $(grep -Eo 'echo "[a-z -]+" ;;' "$TMP/ownerfn" | sed -E 's/echo "([a-z -]+)" ;;/\1/' | tr ' ' '\n' | sort -u); do
      case "$n" in hooks|human|orchestrator|unowned) continue ;; esac
      [ -f "$AGENTS_DIR/$n.md" ] || fail "lib.sh owner_of() names unknown agent '$n'"
      [ -f "$TMP/table" ] && { grep -qx "$n" "$TMP/table" || fail "lib.sh owner_of() names '$n', which has no docs/agents.md ownership-table row"; }
    done
    pass "lib.sh owner_of() agents exist and have ownership-table rows"
  else
    fail "lib.sh has no owner_of() function"
  fi
  grep -q '^owner_of()' "$HOOKS_DIR/guard-files.sh" 2>/dev/null && fail "guard-files.sh defines its own owner_of(); the map must live only in lib.sh"
fi

# CLAUDE.md imports the constitution.
grep -q '^@docs/agents.md' "$PROJ/CLAUDE.md" 2>/dev/null && pass "CLAUDE.md imports @docs/agents.md" || fail "CLAUDE.md does not import @docs/agents.md"

# ---------- hooks ----------
for h in $REQUIRED_HOOKS; do
  [ -f "$HOOKS_DIR/$h" ] || { fail "missing hook $h"; continue; }
done
for h in "$HOOKS_DIR"/*.sh; do
  [ -f "$h" ] || continue
  b="$(basename "$h")"
  [ -x "$h" ] && pass "$b executable" || fail "$b not executable (chmod +x)"
  if bash -n "$h" 2>"$TMP/err"; then pass "$b bash -n"; else fail "$b bash -n: $(cat "$TMP/err")"; fi
done

# ---------- commands ----------
for c in $REQUIRED_COMMANDS; do
  f="$CMDS_DIR/$c.md"
  if [ ! -f "$f" ]; then fail "missing command $c.md"; continue; fi
  d="$(fm_field "$f" description)"; a="$(fm_field "$f" argument-hint)"
  [ -n "$d" ] && [ -n "$a" ] && pass "command $c: description and argument-hint" || fail "command $c: missing description or argument-hint"
done
# Human-only commands: the model must not invoke these itself.
for c in deploy rollback run-pipeline; do
  f="$CMDS_DIR/$c.md"
  [ -f "$f" ] || continue
  [ "$(fm_field "$f" disable-model-invocation)" = "true" ] && pass "command $c: disable-model-invocation: true" || fail "command $c: missing 'disable-model-invocation: true' (human-only command)"
done

# ---------- JSON ----------
for j in "$PROJ/.claude/settings.json" "$PROJ/.mcp.json"; do
  if [ ! -f "$j" ]; then fail "missing $(basename "$j")"; continue; fi
  if json_ok "$j"; then pass "$(basename "$j") parses"; else fail "$(basename "$j") is not valid JSON (or no jq/python3)"; fi
done

S="$PROJ/.claude/settings.json"
if [ -f "$S" ] && json_ok "$S"; then
  json_query "$S" '.hooks[][].hooks[].command' > "$TMP/hookcmds" 2>/dev/null
  [ -s "$TMP/hookcmds" ] || json_query "$S" hooks > "$TMP/hookcmds"
  for h in $WIRED_HOOKS; do
    grep -q "$h" "$TMP/hookcmds" && pass "settings.json wires $h" || fail "settings.json does not wire $h"
  done
  while IFS= read -r c; do
    p="$(printf '%s' "$c" | sed -e 's/"//g' -e "s|\$CLAUDE_PROJECT_DIR|$PROJ|")"
    [ -x "$p" ] || fail "settings.json hook command not executable: $c"
  done < "$TMP/hookcmds"
  json_query "$S" '.permissions.deny[]' > "$TMP/deny" 2>/dev/null
  [ -s "$TMP/deny" ] || json_query "$S" deny > "$TMP/deny"
  for r in 'Bash(terraform apply:*)' 'Bash(terraform destroy:*)' 'Bash(git push --force:*)' 'Bash(git push -f:*)' 'Read(./.env)' 'Read(./.env.*)' 'Read(**/secrets/**)' 'Read(**/*.pem)' 'Read(**/*.key)' 'Read(~/.aws/credentials)' 'Bash(aws s3 rb:*)' 'Bash(aws dynamodb delete-table:*)' 'Bash(aws neptune delete-db-cluster:*)' 'Bash(aws kms schedule-key-deletion:*)' 'Bash(aws emr terminate-clusters:*)'; do
    grep -qxF "$r" "$TMP/deny" && pass "deny: $r" || fail "settings.json deny missing: $r"
  done
fi

M="$PROJ/.mcp.json"
if [ -f "$M" ] && json_ok "$M"; then
  json_query "$M" '.mcpServers | keys[]' > "$TMP/servers" 2>/dev/null
  [ -s "$TMP/servers" ] || json_query "$M" servers > "$TMP/servers"
  for s in github aws-api terraform aws-docs; do
    grep -qx "$s" "$TMP/servers" && pass "mcp server $s configured" || fail "mcp server $s missing"
    grep -q "\`$s\`" "$DOC" && pass "mcp server $s has a trust-boundary row" || fail "mcp server $s undocumented in docs/agents.md"
  done
  grep -q '"READ_OPERATIONS_ONLY": "true"' "$M" && pass "aws-api READ_OPERATIONS_ONLY=true" || fail "aws-api not read-only"
  grep -q '"GITHUB_READ_ONLY": "1"' "$M" && pass "github GITHUB_READ_ONLY=1" || fail "github not read-only"
  if grep -Eq '(ghp_|github_pat_|AKIA[0-9A-Z]{16}|aws_secret_access_key)' "$M"; then fail ".mcp.json appears to contain a secret"; else pass ".mcp.json contains no literal secrets"; fi
  # Every environment variable a server receives (its "env" keys and any
  # docker "-e NAME[=value]" argument) is documented in the MCP trust
  # boundaries section of docs/agents.md.
  if command -v jq >/dev/null 2>&1; then
    jq -r '.mcpServers | to_entries[] | .key as $s | (((.value.env // {}) | keys[]), ((.value.args // []) as $a | range(0; ($a | length) - 1) | select($a[.] == "-e") | $a[. + 1] | split("=")[0])) | "\($s) \(.)"' "$M" > "$TMP/envkeys" 2>/dev/null
  else
    python3 -I - "$M" > "$TMP/envkeys" <<'PY'
import json, sys
d = json.load(open(sys.argv[1]))
for s, v in d.get("mcpServers", {}).items():
    for k in (v.get("env") or {}):
        print(s, k)
    a = v.get("args") or []
    for i in range(len(a) - 1):
        if a[i] == "-e":
            print(s, a[i + 1].split("=")[0])
PY
  fi
  awk '/^## MCP trust boundaries/{on=1;next} /^## /{on=0} on' "$DOC" > "$TMP/mcpdoc"
  envn=0
  while read -r s k; do
    [ -n "$k" ] || continue
    envn=$((envn + 1))
    # Column 5 of the server's row is "Environment variables".
    awk -F'|' -v s="\`$s\`" 'index($2, s) == 2 { print $5 }' "$TMP/mcpdoc" | grep -q "\`$k" ||
      fail "mcp server $s env var $k is not in the Environment variables column of its docs/agents.md MCP trust-boundaries row"
  done < <(sort -u "$TMP/envkeys")
  pass "mcp env vars documented per server ($envn checked)"
fi

echo "RESULT: $fails failure(s)"
[ "$fails" -eq 0 ]
