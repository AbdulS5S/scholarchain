#!/usr/bin/env bash
# PreToolUse guard for the Bash tool.
# Blocks: Terraform apply/destroy and state mutation, terraform plan outside
# infra-engineer, every git commit and git push, force pushes and history
# destruction, destructive AWS CLI calls, secret-value reads, large EMR
# scale-out (instance counts summed per command), every AWS CLI call that is
# not read-only, destructive database commands, secret file reads, nested
# claude sessions, approved infra/scripts/** run by the wrong agent, and Bash
# writes to constitutional files, hook state, or (for identified agents) paths
# outside the agent's territory.
#
# Bash write targets come from bash_targets() in lib.sh (redirects, here-docs,
# tee, cp, mv, install, ln, rsync, sed -i, perl -i, truncate, dd of=,
# git --output, and more, also inside bash -c and eval) and are resolved
# against the project root, so relative, ./, absolute, and ~ forms are alike.
# Exit 2 with an actionable stderr message blocks the call. Exit 0 allows it.
# Portable to macOS bash 3.2; uses jq or python3 via lib.sh.
set -u
set -f   # no pathname expansion of command text

HOOK_DIR="$(cd "$(dirname "$0")" && pwd)"
# shellcheck source=lib.sh
. "$HOOK_DIR/lib.sh"

read_hook_input
require_hook_input guard
tool="$(json_get tool_name)" || block "Could not read tool_name from the hook input." \
  "Retry once; if it repeats, ask the human to check jq/python3 and run '.claude/hooks/validate-agent-files.sh'."
[ "$tool" = "Bash" ] || exit 0
cmd="$(json_get tool_input.command)"
[ -n "$cmd" ] || exit 0

AGENT="$(agent_identity)"
MAX_EMR="${SCHOLARCHAIN_MAX_EMR_INSTANCES:-10}"
PROJ="$(project_dir)"
CWD="$(json_get cwd)"
[ -n "$CWD" ] || CWD="$PROJ"
WHO="${AGENT:-orchestrator (unknown)}"

# Normalize: newlines and tabs to spaces, drop quotes, backslashes, backticks;
# squeeze spaces. Matching below is case-insensitive.
norm="$(printf '%s' "$cmd" | tr '\n\t' '  ' | tr -d "\"'\\\\\`" | tr -s ' ')"
# Split into command segments on ; & | && || and $( ... ).
segments="$(printf '%s\n' "$norm" | awk '{ gsub(/\$\(/, "\n"); gsub(/&&|\|\||;|\||&/, "\n"); print }')"

m() { printf '%s\n' "$1" | grep -Eiq -- "$2"; }
first() { printf '%s\n' "$1" | grep -Eio -- "$2" | head -1; }

S='(^|[[:space:]/=(])'   # token start
E='([[:space:]]|$)'      # token end

# ---------- 1. Terraform apply / destroy / state mutation ----------
TF="${S}(terraform|tofu|terragrunt)([[:space:]]+-[^[:space:]]+)*[[:space:]]+(run-all[[:space:]]+)?"
if m "$norm" "${TF}(apply|destroy|import|taint|untaint|force-unlock)${E}" ||
   m "$norm" "${TF}state[[:space:]]+(rm|mv|push|replace-provider)${E}"; then
  block "Terraform apply, destroy, import, taint, force-unlock, and state mutation are never run directly by an agent." \
        "Matched: $(first "$norm" "(terraform|tofu|terragrunt)[^;&|]*")" \
        "infra-engineer: run 'terraform fmt -check', 'terraform validate', and 'terraform plan -out=<file>' and request human approval." \
        "deploy-engineer: run the approved script (infra/scripts/deploy.sh <env>) on the approved saved plan; the permission prompt is the human gate."
fi

# ---------- 1b. Terraform plan is restricted to infra-engineer ----------
if m "$norm" "${TF}plan${E}" && [ "$AGENT" != "infra-engineer" ]; then
  block "terraform plan (and tofu/terragrunt plan) is run only by infra-engineer, and each run needs the permission prompt." \
        "Matched: $(first "$norm" "(terraform|tofu|terragrunt)[^;&|]*")" \
        "Agent identity seen by the guard: '${AGENT:-orchestrator (unknown)}'." \
        "Return BLOCKED-ON with BLOCKED-ON OWNER: infra-engineer; the orchestrator routes the plan to infra-engineer."
fi

# ---------- 2. Per-segment checks ----------
OLDIFS="$IFS"
IFS='
'
for seg in $segments; do
  IFS="$OLDIFS"
  seg="$(printf '%s' "$seg" | sed -e 's/^ *//' -e 's/ *$//')"
  [ -n "$seg" ] || continue

  # --- git: force push, remote deletion, history destruction ---
  if m "$seg" "${S}git([[:space:]]+[^[:space:]]+)*[[:space:]]+push${E}"; then
    if m "$seg" "[[:space:]](--force|--force-with-lease(=[^[:space:]]*)?|--force-if-includes|--mirror|--delete|--prune|-d|-[a-z]*f[a-z]*|\+[^[:space:]]+|:[^[:space:]]+)${E}"; then
      block "Force pushes, mirror pushes, and remote ref deletion are forbidden." \
            "Matched: $seg" \
            "Never rewrite shared history. The human commits and pushes in their own terminal."
    fi
  fi
  # --- git: agents never commit or push (any caller) ---
  # Anchored to the start of the segment (allowing wrappers such as env, exec,
  # command, sh -c, and VAR=value prefixes) and to git global options, so that
  # 'git status', 'git log --grep commit', and 'grep "git commit" file' pass.
  GITCALL="^[({[:space:]]*((sudo|env|exec|command|builtin|time|nohup|nice|eval|xargs|(ba|z|k|da)?sh[[:space:]]+-[a-z]*c)[[:space:]]+|[a-z_][a-z0-9_]*=[^[:space:]]*[[:space:]]+)*([^[:space:]]*/)?git([[:space:]]+(-c[[:space:]]+[^[:space:]]+|--?[^[:space:]]+))*[[:space:]]+"
  if m "$seg" "${GITCALL}(commit|push)${E}"; then
    block "Agents never run git commit or git push; the human commits and pushes in their own terminal." \
          "Matched: $seg" \
          "Leave changes in the working tree, report them (git status, git diff), and list the commit as MANUAL ACTION REQUIRED for the human."
  fi
  if m "$seg" "${S}git([[:space:]]+[^[:space:]]+)*[[:space:]]+(reset[[:space:]]+(.*[[:space:]])?--hard|clean[[:space:]]+(.*[[:space:]])?-[a-z]*f|filter-branch|filter-repo)${E}"; then
    block "This git command destroys uncommitted work or rewrites history." \
          "Matched: $seg" \
          "Use 'git status' and 'git diff' to inspect; ask the human through the orchestrator before discarding anything."
  fi

  # --- AWS CLI ---
  if m "$seg" "${S}aws[[:space:]]"; then
    if m "$seg" "[[:space:]]s3[[:space:]]+rb${E}" ||
       m "$seg" "[[:space:]]s3[[:space:]]+rm[[:space:]].*--recursive" ||
       m "$seg" "[[:space:]]s3[[:space:]]+sync[[:space:]].*--delete" ||
       m "$seg" "[[:space:]][a-z0-9-]+[[:space:]]+(delete-[a-z0-9-]+|batch-delete-[a-z0-9-]+|terminate-[a-z0-9-]+|remove-[a-z0-9-]+|purge-[a-z0-9-]+|deregister-[a-z0-9-]+|schedule-key-deletion|disable-key|disable-key-rotation)${E}"; then
      block "Destructive AWS CLI command blocked (data destruction or resource deletion)." \
            "Matched: $seg" \
            "AWS resources change only through Terraform (infra-engineer authors, deploy-engineer applies an approved plan)." \
            "Data destruction requires human approval and a restore point; see docs/agents.md escalation rule 2."
    fi
    if m "$seg" "secretsmanager[[:space:]]+(get-secret-value|batch-get-secret-value)" ||
       m "$seg" "ssm[[:space:]]+get-parameters?(-by-path)?[[:space:]].*--with-decryption" ||
       m "$seg" "configure[[:space:]]+(export-credentials|get[[:space:]]+.*(secret|token|key))"; then
      block "Reading secret values or credentials through the AWS CLI is forbidden." \
            "Matched: $seg" \
            "Reference secrets by name (AWS Secrets Manager ARN or name) in configuration; the runtime fetches them. Use 'describe-secret' or 'list-secrets' for metadata only."
    fi
    if m "$seg" "[[:space:]]emr[[:space:]].*(modify-instance-groups|add-instance-groups|modify-instance-fleet|add-instance-fleet|put-managed-scaling-policy|put-auto-scaling-policy|create-cluster)${E}"; then
      # Sum every instance count and capacity value in the command: several
      # groups or fleets that are each small can still add up to a large
      # cluster. Summing overlapping managed-scaling limits over-counts, which
      # errs on the side of blocking.
      nums="$(printf '%s\n' "$seg" | grep -Eio '(instancecount|targetondemandcapacity|targetspotcapacity|maximumcapacityunits|maximumcorecapacityunits|maximumondemandcapacityunits|maxcapacity|--instance-count)[=: ]+[0-9]+' | grep -Eo '[0-9]+$')"
      if [ -z "$nums" ]; then
        block "EMR sizing command whose instance counts cannot be verified (for example values in a file:// reference)." \
              "Matched: $seg" \
              "Cluster sizing belongs in Terraform or an approved infra/scripts/** script. Inline counts are summed and checked against the limit of $MAX_EMR (SCHOLARCHAIN_MAX_EMR_INSTANCES)."
      fi
      total=0
      for n in $nums; do total=$((total + n)); done
      if [ "$total" -gt "$MAX_EMR" ]; then
        block "EMR sizing totals $total instances or capacity units (values: $(printf '%s' "$nums" | tr '\n' '+' | sed 's/+$//')), above the guarded limit of $MAX_EMR." \
              "Matched: $seg" \
              "Expensive scale changes need human approval with a cost estimate (docs/agents.md escalation rule 6). Route through the orchestrator."
      fi
    fi
    # Only read-only AWS CLI operations are allowed, for every caller. Changes
    # go through Terraform; inspection goes through the aws-api MCP server.
    awsop="$(printf '%s\n' "$seg" | awk '{
      # aws must be in command position: only wrappers, VAR=value, options,
      # and durations may precede it (so "grep aws notes.txt" is not an aws call).
      for (i = 1; i <= NF; i++) {
        b = $i; sub(/.*\//, "", b)
        if (b == "aws") break
        if ($i ~ /^[A-Za-z_][A-Za-z0-9_]*=/ || $i ~ /^-/ || $i ~ /^[0-9]+[smhd]?$/) continue
        if (b ~ /^(env|command|builtin|exec|nohup|time|sudo|xargs|nice|timeout|gtimeout|stdbuf|eval|bash|sh|zsh|ksh|dash|then|do|else|if|[{!])$/) continue
        exit
      }
      if (i > NF) exit
      svc = ""; op = ""
      for (i = i + 1; i <= NF; i++) {
        t = $i
        if (t ~ /^--(region|profile|output|endpoint-url|query|color|ca-bundle|cli-read-timeout|cli-connect-timeout|cli-binary-format)$/) { i++; continue }
        if (t ~ /^-/) { if (svc == "" && (t == "--version" || t == "--help")) { print "--version"; exit } continue }
        if (svc == "") { svc = t; continue }
        op = t; break
      }
      print svc " " op
    }' | tr '[:upper:]' '[:lower:]')"
    svc="${awsop%% *}"; op="${awsop#* }"
    [ "$svc" = "$awsop" ] && op=""
    awsok=0
    case "$awsop" in
      --version|"") awsok=1 ;;
    esac
    case "$svc" in help) awsok=1 ;; esac
    case "$op" in
      help|wait) awsok=1 ;;
      describe-*|list-*|head-*) awsok=1 ;;
      get-secret-value|get-password-data|get-login*|*token*|*credential*|*password*) awsok=0 ;;
      get-*) awsok=1 ;;
    esac
    [ "$svc" = "s3" ] && [ "$op" = "ls" ] && awsok=1
    if [ "$awsok" -ne 1 ]; then
      block "AWS CLI operation '$svc ${op:-<none>}' is not read-only. Agents run only read-only AWS CLI calls (describe-*, list-*, get-* except secret, password, token, and credential reads, head-*, s3 ls, sts get-caller-identity, wait, help, --version)." \
            "Matched: $seg" \
            "To change AWS resources, infra-engineer edits Terraform under infra/terraform/** and deploy-engineer applies the human-approved plan through infra/scripts/deploy.sh." \
            "To inspect AWS state, use the aws-api MCP server (mcp__aws-api, READ_OPERATIONS_ONLY=true) instead of Bash."
    fi
  fi

  # --- destructive database commands (SQL, Gremlin, openCypher, SPARQL) ---
  if m "$seg" "${S}drop[[:space:]]+(table|database|schema|index|keyspace|graph|view|collection)${E}" ||
     m "$seg" "${S}(drop|clear)[[:space:]]+silent${E}" ||
     m "$seg" "${S}truncate[[:space:]]+(table[[:space:]]+)?[a-z_][a-z0-9_.]*" ||
     m "$seg" "\.drop\([[:space:]]*\)" ||
     m "$seg" "${S}detach[[:space:]]+delete${E}" ||
     m "$seg" "${S}clear[[:space:]]+(all|graph)${E}" ||
     m "$seg" "${S}delete[[:space:]]+from[[:space:]]+[a-z0-9_.]+[[:space:]]*$"; then
    block "Destructive database command blocked (DROP, TRUNCATE, unbounded DELETE, Gremlin drop(), Cypher DETACH DELETE, SPARQL CLEAR/DROP)." \
          "Matched: $seg" \
          "Data destruction requires human approval and a restore point. Test cleanup belongs in test code against local emulators."
  fi

  # --- nested Claude sessions (agents never invoke agents) ---
  if m "$seg" "^(sudo[[:space:]]+|env[[:space:]]+[^[:space:]]+[[:space:]]+|exec[[:space:]]+|npx[[:space:]]+)*([^[:space:]]*/)?claude${E}"; then
    block "Starting a nested Claude session from Bash is forbidden; subagents do not invoke one another." \
          "Return a BLOCKED-ON report naming the owner; the orchestrator routes the work."
  fi

  # --- privilege escalation and catastrophic rm ---
  if m "$seg" "^sudo${E}"; then
    block "sudo is not permitted for agents." "Ask the human to perform privileged steps manually."
  fi
  if m "$seg" "${S}rm[[:space:]]+(-[a-z]*[rf][a-z]*[[:space:]]+)+(/|~|~/|\\\$HOME|\.|\.\.|\*|\.git)/?${E}"; then
    block "Recursive deletion of the filesystem root, home, repository root, or .git is forbidden." "Matched: $seg"
  fi

  IFS='
'
done
IFS="$OLDIFS"

# ---------- 2b. Bash write targets, approved scripts, inline interpreter code ----------
# Findings come from bash_targets() in lib.sh, resolved against the Bash cwd.
STATE_MSG="Hook state under .claude/state/ (test results, dirty records, sequence counter) is written only by the hooks themselves, for every caller including factory-engineer."
STATE_FIX="Run '.claude/hooks/run-sbt-check.sh' to record a real 'sbt check' result."
CONST_MSG="Constitutional files (CLAUDE.md, docs/agents.md, .mcp.json, .claude/**) are written only by factory-engineer and take effect only after human ratification and a fresh session."

# glob_hits <pattern-or-path> <candidate...> : 0 when the (possibly globbed)
# lowercased relative path matches one of the candidates.
glob_hits() {
  local pat="$1" c
  shift
  for c in "$@"; do
    # shellcheck disable=SC2254
    case "$c" in $pat) return 0 ;; esac
  done
  return 1
}
is_state_rel() {   # $1 rel, $2 kind
  case "$1" in .claude/state|.claude/state/*) return 0 ;; esac
  glob_hits "$1" .claude/state/sbt-check-last .claude/state/seq .claude/state/dirty/x && return 0
  case "$2" in R|G) case "$1" in ""|.claude) return 0 ;; esac ;; esac
  return 1
}
is_const_rel() {   # $1 rel, $2 kind
  case "$1" in claude.md|docs/agents.md|.mcp.json|.claude|.claude/*) return 0 ;; esac
  glob_hits "$1" claude.md docs/agents.md .mcp.json .claude/settings.json .claude/hooks/x.sh .claude/agents/x.md .claude/commands/x.md && return 0
  case "$2" in R|G) case "$1" in ""|docs|.claude) return 0 ;; esac ;; esac
  return 1
}
in_temp() {        # $1 absolute path
  local a t d
  a="$(lower "$1")"
  for t in /tmp /private/tmp "${TMPDIR:-/tmp}" "/private${TMPDIR:-/tmp}"; do
    d="$(lower "$(normalize_path "$t")")"
    case "$a" in "$d"|"$d"/*) return 0 ;; esac
  done
  return 1
}

findings="$(bash_targets "$cmd" "$CWD")"
TABC="$(printf '\t')"
OLDIFS="$IFS"
IFS='
'
for f in $findings; do
  IFS="$OLDIFS"   # the word list above is already expanded; restore normal splitting
  kind="${f%%"$TABC"*}"
  val="${f#*"$TABC"}"
  case "$kind" in
    W|R|G)
      case "$val" in /dev/null|/dev/stdout|/dev/stderr|/dev/tty|/dev/fd/*) continue ;; esac
      if rel="$(rel_of "$val" "$PROJ")"; then
        case "$val" in
          "$PROJ"/*) shown="${val#"$PROJ"/}" ;;   # original case when the prefix matches exactly
          *) shown="${rel:-<project root>}" ;;
        esac
        if is_state_rel "$rel" "$kind"; then
          block "$STATE_MSG" "Write target: $shown" "$STATE_FIX"
        fi
        if is_const_rel "$rel" "$kind" && [ "$AGENT" != "factory-engineer" ]; then
          block "$CONST_MSG" "Write target: $shown (resolved from: $val)" \
                "Agent identity seen by the guard: '$WHO'. Reading is fine (cat, grep, git diff -- <file>); to change the file, route the work to factory-engineer through the orchestrator."
        fi
        [ "$kind" = "G" ] && continue
        if [ -n "$AGENT" ] && [ "$AGENT" != "factory-engineer" ]; then
          if [ "$AGENT" = "code-reviewer" ]; then
            block "code-reviewer is read-only and may not write any file through Bash: $shown"
          fi
          owner="$(owner_of "$rel")"
          if [ "$owner" = "unowned" ] && [ -n "$rel" ]; then
            owner="$(owner_of "$rel/x")"   # a directory inside a territory
          fi
          case "$owner" in
            hooks) block "$STATE_MSG" "Write target: $shown" "$STATE_FIX" ;;
            human) block "This file is human-only: $shown" ;;
            orchestrator) block "docs/agent-runs/** is phase evidence assembled by the orchestrator and decided by the human: $shown" \
                                "Return your report as your final message; the orchestrator files it." ;;
          esac
          allowed=0
          for o in $owner; do [ "$o" = "$AGENT" ] && allowed=1; done
          if [ "$allowed" -ne 1 ]; then
            if [ "$AGENT" = "test-engineer" ]; then
              block "test-engineer writes only under tests/**, also through Bash: $shown is owned by '$owner'." \
                    "Report the production defect or missing test with exact output and name the owner."
            fi
            block "$AGENT does not own $shown (owner: $owner); Bash writes follow the same ownership map as the file tools." \
                  "Return BLOCKED-ON with BLOCKED-ON OWNER: $owner. Unowned paths need a docs/agents.md amendment by the human first."
          fi
          case "$rel" in
            experiments/results/raw/*|load-tests/results/raw/*|releases/*)
              if [ "$kind" = "R" ] || [ -e "$val" ]; then
                block "Raw results and release records are immutable: $shown already exists or is being removed." \
                      "Write a new, timestamped file instead; corrections reference the original."
              fi ;;
          esac
        fi
      else
        if [ -n "$AGENT" ] && [ "$AGENT" != "factory-engineer" ]; then
          [ "$AGENT" = "code-reviewer" ] && block "code-reviewer is read-only and may not write any file through Bash: $val"
          in_temp "$val" || block "$AGENT may not write outside the project except in the system temp directories (/tmp, /private/tmp, \$TMPDIR): $val" \
                                  "Write inside your own territory (see docs/agents.md) or use a temp directory for scratch output."
        fi
      fi ;;
    U)
      vl="$(lower "$val")"
      case "$vl" in
        *.claude/state*) block "$STATE_MSG" "Unresolvable write target that names hook state: $val" "$STATE_FIX" ;;
      esac
      if [ "$AGENT" != "factory-engineer" ]; then
        case "$vl" in
          *claude.md*|*agents.md*|*.mcp.json*|*.claude/*|*.claude)
            block "$CONST_MSG" "Unresolvable write target that names a constitutional file: $val" "Agent identity seen by the guard: '$WHO'." ;;
        esac
      fi
      if [ -n "$AGENT" ] && [ "$AGENT" != "factory-engineer" ]; then
        block "The guard cannot resolve the write target '$val' (it uses a variable or command substitution), so territory cannot be checked." \
              "Use a literal path inside your territory, or \$TMPDIR / /tmp for scratch output."
      fi ;;
    P)
      vl="$(lower "$val")"
      case "$vl" in
        *.claude/state*) block "$STATE_MSG" "Inline interpreter code names hook state." "$STATE_FIX" ;;
      esac
      if [ "$AGENT" != "factory-engineer" ]; then
        case "$vl" in
          *claude.md*|*docs/agents.md*|*.mcp.json*|*.claude/*)
            block "Inline interpreter code (python -c, perl -e, node -e, awk program, ...) that names a constitutional file is refused because the guard cannot tell whether it writes." \
                  "Agent identity seen by the guard: '$WHO'. Read constitutional files with the Read tool, cat, or grep; changes route to factory-engineer." ;;
        esac
      fi ;;
    X)
      rel="$(rel_of "$val" "$PROJ")" || continue
      script=""; who=""
      case "$rel" in
        infra/scripts/deploy.sh|infra/scripts/run-pipeline.sh|infra/scripts/cleanup.sh) script="$rel"; who="deploy-engineer" ;;
        infra/scripts/rollback.sh) script="$rel"; who="incident-responder" ;;
        infra/scripts/smoke-test.sh) script="$rel"; who="deploy-engineer incident-responder" ;;
      esac
      [ -n "$script" ] || continue
      ok=0
      for o in $who; do [ "$o" = "$AGENT" ] && ok=1; done
      if [ "$ok" -ne 1 ]; then
        case "$script" in
          */deploy.sh) route="the human invokes /deploy" ;;
          */run-pipeline.sh) route="the human invokes /run-pipeline" ;;
          */rollback.sh) route="the human invokes /rollback" ;;
          */cleanup.sh) route="the human approves a cleanup work order listing every resource to destroy" ;;
          *) route="the human invokes /deploy or /rollback" ;;
        esac
        block "$script is an approved execution script and is run only by: $(printf '%s' "$who" | sed 's/ / or /')." \
              "Agent identity seen by the guard: '$WHO'. Syntax checks ('bash -n $script') and reading the script are allowed for everyone." \
              "Either the human runs the script in their own terminal, or $route and the orchestrator routes the work order to $(printf '%s' "$who" | sed 's/ / or /')."
      fi ;;
  esac
done
IFS="$OLDIFS"

# ---------- 3. Secret file reads (any verb) ----------
B='(^|[[:space:]=<>:/(~])'
if m "$norm" "${B}\.env(\.[^[:space:]/]+)?([[:space:]/]|$)" ||
   m "$norm" "${B}secrets/" ||
   m "$norm" "[^[:space:]]\.(pem|key|p12|pfx|jks|keystore)${E}" ||
   m "$norm" "id_(rsa|dsa|ecdsa|ed25519)" ||
   m "$norm" "\.aws/(credentials|sso)" ||
   m "$norm" "/credentials(\.json|\.csv|\.ya?ml)?${E}" ||
   m "$norm" "${B}credentials\.(json|csv|ya?ml)${E}" ||
   m "$norm" "\.tfstate" ||
   m "$norm" "\.(netrc|pgpass)${E}" ||
   m "$norm" "\.ssh/"; then
  block "This command references a secret file (.env, .env.*, secrets/, private keys, credential files, Terraform state, ~/.aws/credentials, ~/.ssh)." \
        "Agents never read, copy, list, or print secret files. Use approved local placeholders (*.example files not named .env*) or AWS Secrets Manager references." \
        "If you only need to edit .gitignore patterns, use the Edit tool on .gitignore instead of a shell command."
fi

exit 0
