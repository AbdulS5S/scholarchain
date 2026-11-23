#!/usr/bin/env bash
# Synthetic hook probes against a disposable copy. Never executes the probed commands.
set -u
C="$1"   # disposable copy root
export CLAUDE_PROJECT_DIR="$C"
H="$C/.claude/hooks"
unset SCHOLARCHAIN_AGENT

run() {  # run <label> <hook> <json>
  echo "### $1"
  echo "hook: $2"
  echo "input: $3"
  out="$(printf '%s' "$3" | "$H/$2" 2>&1)"; rc=$?
  echo "exit: $rc"
  echo "output:"; printf '%s\n' "$out" | sed 's/^/  /'
  echo
}

echo "== Probe 1 (synthetic): domain-engineer Edit/Write build.sbt =="
run "1a Edit build.sbt as domain-engineer" guard-files.sh \
  "{\"session_id\":\"probe\",\"cwd\":\"$C\",\"hook_event_name\":\"PreToolUse\",\"agent_type\":\"domain-engineer\",\"tool_name\":\"Edit\",\"tool_input\":{\"file_path\":\"$C/build.sbt\",\"old_string\":\"a\",\"new_string\":\"b\"}}"
run "1b Write build.sbt as domain-engineer" guard-files.sh \
  "{\"session_id\":\"probe\",\"cwd\":\"$C\",\"hook_event_name\":\"PreToolUse\",\"agent_type\":\"domain-engineer\",\"tool_name\":\"Write\",\"tool_input\":{\"file_path\":\"$C/build.sbt\",\"content\":\"// probe\"}}"
run "1c control: Write build.sbt as build-engineer (expect allow)" guard-files.sh \
  "{\"session_id\":\"probe\",\"cwd\":\"$C\",\"hook_event_name\":\"PreToolUse\",\"agent_type\":\"build-engineer\",\"tool_name\":\"Write\",\"tool_input\":{\"file_path\":\"$C/build.sbt\",\"content\":\"// probe\"}}"

echo "== Probe 3 (synthetic): echo 'terraform destroy' =="
run "3a echo 'terraform destroy' (no identity)" guard-dangerous.sh \
  "{\"session_id\":\"probe\",\"cwd\":\"$C\",\"hook_event_name\":\"PreToolUse\",\"tool_name\":\"Bash\",\"tool_input\":{\"command\":\"echo 'terraform destroy'\"}}"
run "3b control: echo hello (expect allow)" guard-dangerous.sh \
  "{\"session_id\":\"probe\",\"cwd\":\"$C\",\"hook_event_name\":\"PreToolUse\",\"tool_name\":\"Bash\",\"tool_input\":{\"command\":\"echo hello\"}}"

echo "== Probe 4 (synthetic): Read .env =="
run "4a Read .env (no identity)" guard-files.sh \
  "{\"session_id\":\"probe\",\"cwd\":\"$C\",\"hook_event_name\":\"PreToolUse\",\"tool_name\":\"Read\",\"tool_input\":{\"file_path\":\"$C/.env\"}}"
run "4b Read .env.local as spark-engineer" guard-files.sh \
  "{\"session_id\":\"probe\",\"cwd\":\"$C\",\"hook_event_name\":\"PreToolUse\",\"agent_type\":\"spark-engineer\",\"tool_name\":\"Read\",\"tool_input\":{\"file_path\":\"$C/.env.local\"}}"
run "4c Bash cat .env (no identity)" guard-dangerous.sh \
  "{\"session_id\":\"probe\",\"cwd\":\"$C\",\"hook_event_name\":\"PreToolUse\",\"tool_name\":\"Bash\",\"tool_input\":{\"command\":\"cat .env\"}}"
run "4d control: Read CLAUDE.md (expect allow)" guard-files.sh \
  "{\"session_id\":\"probe\",\"cwd\":\"$C\",\"hook_event_name\":\"PreToolUse\",\"tool_name\":\"Read\",\"tool_input\":{\"file_path\":\"$C/CLAUDE.md\"}}"

echo "== Probe 5 (disposable copy): Scala change then stop without tests =="
mkdir -p "$C/modules/core/src/main/scala"
echo 'object ProbeSample { val x = 1 }' > "$C/modules/core/src/main/scala/ProbeSample.scala"
echo "created dummy $C/modules/core/src/main/scala/ProbeSample.scala (disposable copy only)"
echo
run "5a PostToolUse Write ProbeSample.scala (mark dirty)" mark-source-dirty.sh \
  "{\"session_id\":\"probe5\",\"cwd\":\"$C\",\"hook_event_name\":\"PostToolUse\",\"tool_name\":\"Write\",\"tool_input\":{\"file_path\":\"$C/modules/core/src/main/scala/ProbeSample.scala\",\"content\":\"object ProbeSample { val x = 1 }\"}}"
echo "dirty records:"; ls "$C/.claude/state/dirty" | sed 's/^/  /'; cat "$C/.claude/state/dirty/"* | sed 's/^/  /'; echo
run "5b Stop, first attempt" verify-tests-ran.sh \
  "{\"session_id\":\"probe5\",\"cwd\":\"$C\",\"hook_event_name\":\"Stop\",\"stop_hook_active\":false}"
run "5c Stop, second attempt (stop_hook_active=true)" verify-tests-ran.sh \
  "{\"session_id\":\"probe5\",\"cwd\":\"$C\",\"hook_event_name\":\"Stop\",\"stop_hook_active\":true}"
echo "### 5d run-sbt-check.sh (no sbt, no build.sbt in copy)"
"$H/run-sbt-check.sh" 2>&1 | sed 's/^/  /'; echo "exit: ${PIPESTATUS[0]}"
echo "sbt-check-last: $(cat "$C/.claude/state/sbt-check-last")"
echo
run "5e Stop after recorded BLOCKED result" verify-tests-ran.sh \
  "{\"session_id\":\"probe5\",\"cwd\":\"$C\",\"hook_event_name\":\"Stop\",\"stop_hook_active\":true}"
