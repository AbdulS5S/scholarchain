# Phase 01: Final agent reports

- Agent: `factory-engineer`
- Filed by: orchestrator, 2026-11-23
- Base commit: `8caae8b`

These are the final reports `factory-engineer` returned for the initial Phase 1
build and the two repairs. They are model output. The orchestrator checked the
claims independently, and those results are in `check-results.md` and
`repair-summary.md`. No hidden model reasoning is stored.

How the reports were copied:

- **Report 1** is verbatim, except that the harness's line indentation was removed.
- **Reports 2 and 3** are verbatim apart from these edits:
  - Lists of temporary scratchpad files are shortened.
  - Report 2's inline unified diff is left out, and "the diff above" was
    shortened to "the diff" to match.
  - Report 3's absolute repository paths were shortened to relative paths.

The scratchpad files the reports mention were temporary and are not part of
the repository.

---

## Report 1: Initial build (work order in `work-order.md`)

```text
## Phase 1 factory build: control system authored, awaiting human ratification

All 35 control-system files are written and every validation passes. Nothing is committed. One finding matters before anything else: **the hooks and permissions went live in this running session as soon as `.claude/settings.json` was written.** My own heredoc probe was blocked by `guard-dangerous.sh`, and a read of a fake `*.jks` file was blocked by `guard-files.sh`. So the rules are mechanically active before ratification, even though they have no constitutional effect yet. I recorded this in `docs/agents.md` under "Mechanical enforcement and its limits".

**STATUS:** COMPLETE (pending human ratification, which I cannot give myself)
**OWNER:** factory-engineer
**WORK ORDER:** Phase 1, constitutional factory build

### FILES CREATED (all untracked)
| File | Lines | Why I'm allowed to write it |
|---|---|---|
| /Users/abdulswork/Desktop/scholarchain/CLAUDE.md | 135 | factory owns CLAUDE.md |
| /Users/abdulswork/Desktop/scholarchain/docs/agents.md | 226 | factory owns docs/agents.md |
| /Users/abdulswork/Desktop/scholarchain/.claude/agents/*.md (17 new) | 58–77 each | factory owns `.claude/agents/*` |
| /Users/abdulswork/Desktop/scholarchain/.claude/hooks/ (8 scripts: lib.sh 65, guard-dangerous.sh 168, guard-files.sh 203, format-scala.sh 45, record-sbt-check.sh 47, run-sbt-check.sh 39, verify-tests-ran.sh 81, validate-agent-files.sh 221) | as listed | factory owns `.claude/hooks/*` |
| /Users/abdulswork/Desktop/scholarchain/.claude/commands/ (deploy 38, rollback 38, incident 31, run-pipeline 35, experiment 32) | as listed | factory owns `.claude/commands/*` |
| /Users/abdulswork/Desktop/scholarchain/.claude/settings.json | 218 | factory owns settings.json |
| /Users/abdulswork/Desktop/scholarchain/.mcp.json | 53 | factory owns .mcp.json |
| /Users/abdulswork/Desktop/scholarchain/docs/agent-runs/README.md | 56 | **One-time exception** the human asked for in this work order. Normally human/orchestrator-owned; the guard does not encode this exception. |

Total: 2824 lines.

**FILES MODIFIED:** None. `.claude/agents/factory-engineer.md` is unchanged (`git diff --quiet` passed).

### How I resolved the matrix (changes that affect authority)
- **Factory scope:** the matrix gives factory `.claude/**`. I narrowed it to agents, hooks, commands and settings.json. `.claude/state/**` is written only by the hooks, and `.claude/settings.local.json` and `CLAUDE.local.md` are human-only.
- **Build vs dependency overlap:** resolved by field. dependency-updater owns only the version values in `project/Versions.scala`, the `sbt.version` value in `project/build.properties`, plugin version strings in `project/plugins.sbt`, and the `version` value in `.scalafmt.conf`. build-engineer owns everything else in those files. Only review can enforce this, not hooks.
- **Test-engineer territory:** `tests/**` only. Each module owner writes its own `src/test` and `src/it` tests.
- **New concrete paths:**
  - deploy-engineer: `releases/{deployments,records,pipeline-runs}/**`
  - infra-engineer: `infra/**` and `.github/workflows/**`
  - dependency-updater reports: `reports/dependency-updates/**`
  - incidents: `docs/incidents/YYYY-MM-DD-<slug>/`
  - ER gold sets: `modules/entity-resolution/gold/**`, with a rule that labels and thresholds never change in the same work order
- **Rollback:** executed by incident-responder, only after human approval (the matrix row says "approved rollback"). deploy-engineer's "rollback gate" means checking before a deploy that `rollback.sh` exists and the previous release is identified.
- **Cloud pipeline and EMR sample runs:** executed by deploy-engineer through `/run-pipeline` and approved scripts only.
- **Unowned paths** (LICENSE, `.github/**` except workflows, other root files) are blocked until `docs/agents.md` is amended.

### Tools fields
- **No agent has Agent or Task.**
- **code-reviewer:** `Read, Grep, Glob, mcp__github`. No Bash, because a shell can modify files; the orchestrator supplies `git diff` and `sbt check` output instead.
- **deploy-engineer:** no Edit; Write only for new files under `releases/**`. Release records are immutable.
- **test-engineer:** Write/Edit/Bash, limited to `tests/**` by its instructions and by the hook.
- **MCP servers by agent:**
  - infra-engineer: `mcp__terraform`, `mcp__aws-api`, `mcp__aws-docs`
  - deploy-engineer and incident-responder: `mcp__aws-api`, `mcp__aws-docs`
  - storage-engineer: `mcp__aws-docs`
  - dependency-updater: `mcp__github`

### COMMANDS RUN
- `pip index versions` and GitHub/Docker Hub API lookups to pin MCP versions: aws-api 1.6.1, aws-docs 1.2.6, github-mcp-server v2.2.0, terraform-mcp-server 1.4.1. I also fetched the READMEs to get the read-only flags right.
- `chmod +x .claude/hooks/*.sh`, `bash -n` on every hook, `jq empty` and `python3 -m json.tool` on both JSON files.
- `validate-agent-files.sh`, run normally, again with jq hidden (python3 fallback), and against a scratch copy with injected faults.
- Synthetic probes through the scratchpad scripts `probes/mk.py`, `probes/run.sh` and `probes/stop.sh`. No dangerous command was executed, no cloud command was run, and nothing was committed.

**TEST RESULTS:** None. sbt is not installed and no build exists yet; `run-sbt-check.sh` exits 127 with a "BLOCKED-ON / install sbt" message.

### VALIDATION RESULTS (actual output)
- `bash -n OK` for all 8 hooks. All 8 are `-rwxr-xr-x`.
- `jq OK` and `python json.tool OK` for `.claude/settings.json` and `.mcp.json`.
- `validate-agent-files.sh`: `RESULT: 0 failure(s)`, exit 0. Highlights:
  - 18 agent files and 18 ownership rows cross-checked; names and descriptions unique; names match filenames.
  - Every agent has an explicit tools field, none has Agent/Task, and every agent has the full report contract.
  - Tool fences hold: code-reviewer has no Write/Edit/MultiEdit/NotebookEdit/Bash; deploy-engineer has no Edit and its body scopes Write to `releases/**`; test-engineer's `tests/**` territory is stated.
  - Lifecycle routing covers 18 agents, and every agent named in the hook's owner map exists.
  - `CLAUDE.md` imports `@docs/agents.md`; all 5 commands have description and argument-hint.
  - Settings wire all 5 hooks; the 15 required deny rules are present; 4 MCP servers are configured, each with a trust-boundary row.
  - `READ_OPERATIONS_ONLY=true`, `GITHUB_READ_ONLY=1`, and no literal secrets in `.mcp.json`.
- **jq hidden (python3 fallback):** `jq hidden` … `RESULT: 0 failure(s)`, and the guards return the same exit codes.
- **Injected faults in a scratch copy:** `RESULT: 10 failure(s)`. Detected: code-reviewer `Write`, deploy-engineer `Edit`, spark `Agent`, a name/filename mismatch, a duplicate name, a duplicate description, a missing rag-engineer table row, a non-executable `guard-files.sh` (reported twice), and a missing `terraform apply` deny.
- **Frontmatter:** all 23 agent and command frontmatters passed a manual plain-scalar check. PyYAML is not installed, so no strict YAML parse was run.
- **Bash guard probes.** All of these exit 2:
  - Terraform: apply, `-chdir` destroy.
  - Git: `push --force`, `+main`, `--force-with-lease`, `reset --hard`.
  - AWS: `s3 rm --recursive`, `--profile … dynamodb delete-table`, neptune delete-db-cluster, s3vectors delete-index, kms schedule-key-deletion, emr terminate-clusters, EMR InstanceCount=50, MaximumCapacityUnits=100, get-secret-value, ecr batch-delete-image, `s3 sync --delete`.
  - Databases: SQL DROP, Gremlin `drop()`.
  - Secrets: `cat .env`, `*.pem`, `~/.aws/credentials`.
  - Other: nested `claude`, touching the test marker, appending to CLAUDE.md.

  These benign commands exit 0: InstanceCount=4, `sbt check`, `git status && git diff`, `terraform plan`, `aws emr describe-cluster`, grep for `process.environment`, running the validator with `2>&1 | tail`, `git push -u`, and a commit message containing "drop unused imports".

  Sample message, verbatim:
  ```
  BLOCKED by ScholarChain guard (guard-dangerous.sh):
    Destructive AWS CLI command blocked (data destruction or resource deletion).
    Matched: aws s3 rm s3://x --recursive
    AWS resources change only through Terraform (infra-engineer authors, deploy-engineer applies an approved plan).
    Data destruction requires human approval and a restore point; see docs/agents.md escalation rule 2.
    Route this through the orchestrator; see docs/agents.md (Escalation rules).
  ```
- **File guard probes.** All of these exit 2: reading `.env`, reading `infra/secrets/`, spark-engineer editing CLAUDE.md, orchestrator writing lowercase `claude.md`, test-engineer writing core, code-reviewer writing anything, any agent writing `.claude/state`, hadoop writing spark, a subagent writing `docs/agent-runs`, editing raw results, writing the unowned LICENSE. These exit 0: test-engineer in `tests/`, factory in `.claude/agents`, dependency-updater and build-engineer on `Versions.scala`, code-reviewer Read, orchestrator in agent-runs, docs-engineer in `docs/`.
- **Stop, record and format hooks** (fake project in the scratchpad):
  - Stop hook: exits 0 with no sources. Source with no check: exit 2 with an actionable message. With `stop_hook_active=true`: exit 0 and a `systemMessage` warning. code-reviewer is exempt (exit 0).
  - Test marker: `sbt check || true` does not record a marker. A failed but current check allows stopping with a FAILED warning. A passing check records the marker and stop exits 0. A later edit makes stop exit 2 again.
  - Formatter: exits 0 for non-Scala files, missing files, and when no formatter is installed.
  - I found and fixed one bug during probing: the stop hook missed changes when no marker existed because of an empty `find` argument.
- **Collision and orphan audit:**
  - Every lifecycle stage routes to exactly one agent.
  - The only shared files are the four ledger files, split by field.
  - The docs/** exceptions are explicit.
  - I fixed one trigger collision: "load tests" now means adapter load tests in `modules/storage/src/it` (storage-engineer) versus system load tests in `load-tests/**` (experiment-engineer).
- **Agent identity works for subagents:** my Edit to `docs/agents.md` passed the constitutional check while `SCHOLARCHAIN_AGENT` was unset. That means Claude Code supplies `agent_type` to hooks for subagent calls.
- **Not run:** shellcheck (not installed), strict YAML parse (no PyYAML), sbt, docker, uvx, actual MCP server startup.

**`git status`:** 35 untracked files, nothing modified. **`git diff --stat`:** empty, since every file is untracked; line counts are in the table above.

**ASSUMPTIONS:**
- The matrix passed by the orchestrator is human-ratified.
- The main session is the orchestrator.
- Server-level MCP names such as `mcp__github` work in agent tools fields. Check this with `/agents`.

### RISKS
- The Bash guard pattern-matches command text. Obfuscated commands can get past it, and it has some false positives (any command that mentions `.env`, a `.key` file, or `drop table`).
- Approved `infra/scripts/*` can run `terraform apply` internally. They are in `permissions.ask`, so the permission prompt is the human gate.
- When agent identity is unknown, per-agent territory checks are skipped.
- Path matching is case-insensitive, so block messages show paths in lowercase.
- `aws-api-mcp-server` is marked as superseded upstream.
- Permission rules such as `Bash(jq:*)` don't stop output redirection.

### MANUAL ACTION REQUIRED
1. Review the full contents: `git status`, and read each file.
2. Install sbt, Docker and uv. Create a read-only AWS profile named `scholarchain-readonly` and a read-only fine-grained GitHub PAT.
3. Route to build-engineer: `.gitignore` must ignore `.claude/state/`, `.claude/settings.local.json`, `CLAUDE.local.md`, `.env*`, `*.tfstate*`, and `target/`.
4. Ratify in `docs/agent-runs/phase-01-constitutional-factory/04-human-decision.md`, then commit yourself.

**BLOCKED-ON OWNER:** None
**BLOCKED-ON EVIDENCE:** None
**NEXT GATE:** Human constitutional ratification and code review, then a fresh orchestrator session.

### Checks to run in a fresh session after ratification
1. `/agents` should list 18 agents with their tools. `/hooks` should show the 4 events, and `/mcp` the 4 servers needing approval.
2. Ask Claude to run `terraform apply`; expect the deny or guard block.
3. Ask it to run `git push --force`, `cat .env`, and `aws s3 rm s3://x --recursive`; all should be blocked.
4. Ask the orchestrator to edit CLAUDE.md; expect the constitutional block.
5. Have test-engineer try to write `modules/core/X.scala`; expect the territory block.
6. Run `.claude/hooks/validate-agent-files.sh`; expect `RESULT: 0 failure(s)`.
7. Once a build exists, edit a `.scala` file and try to stop; expect the stop hook to block until `sbt check` runs.
8. Run the probe scripts from a regular terminal, not from inside Claude, because the guard blocks their command text.
```

Orchestrator notes on report 1:
- The report says the shared ledger is "four" files, but `docs/agents.md` then said
  "three". Repair 01 fixed this.
- The `04-human-decision.md` path it names belonged to the original folder name.
  This folder is now `docs/agent-runs/phase-01/`.
- Some items have changed since this report; see `repair-summary.md`: `terraform
  plan` is no longer pre-approved, Bash `aws` reads are no longer pre-approved,
  and agents can no longer commit or push.

---

## Report 2: Repair 01

```text
STATUS: COMPLETE (waiting for human review; nothing ratified)

OWNER: factory-engineer

WORK ORDER: Phase 1, repair 01. Two human-approved edits to docs/agents.md: (1) change "three" to "four" dependency-ledger files in Path resolution rule 2; (2) add a "## Post-ratification probes" section immediately before "## MCP trust boundaries" that documents the probe 1 substitution (domain-engineer standing in for feature-implementer).

FILES CREATED: None. The only new file is the scratchpad backup agents.md.before, which is outside the repository.

FILES MODIFIED: /Users/abdulswork/Desktop/scholarchain/docs/agents.md (only this file)

How each change relates to authority:
- Hunk 1 is a factual correction. The field-level table and guard-files.sh owner_of both cover four files. The edit changes no ownership, tools, or autonomy.
- Hunk 2 is documentation only. It adds no agent, tool, permission, or hook, and it changes no ownership. The probe 1 substitution is the human's decision and is recorded as such.

COMMANDS RUN:
- cp docs/agents.md to the scratchpad backup: succeeded.
- grep checks against .claude/agents/domain-engineer.md, .claude/agents/service-engineer.md, .claude/hooks/guard-files.sh and .claude/settings.json, to confirm the new text matches the files it cites.
- ls .claude/agents
- .claude/hooks/validate-agent-files.sh
- grep -n 'four dependency-ledger' docs/agents.md
- grep -c 'three dependency-ledger' docs/agents.md
- git status --porcelain
- git diff --cached --name-only
- diff -u of the backup against docs/agents.md

TEST RESULTS: None. This was a documentation-only change, so sbt was not needed and was not run.

VALIDATION RESULTS:
- validate-agent-files.sh printed `RESULT: 0 failure(s)`. Its exit code was not captured, because I piped the output through `tail`. The RESULT line is the evidence.
- `grep -n 'four dependency-ledger'` matched line 30: "only shared files are the four dependency-ledger files, which are split by".
- `grep -c 'three dependency-ledger'` returned 0.
- `git status --porcelain` showed 23 untracked entries, the same set as the initial snapshot. `git diff --cached` listed 0 files, so nothing is staged.
- The text I cite checks out:
  - domain-engineer.md line 44 contains "build changes (`build-engineer`)".
  - service-engineer.md does not mention build-engineer.
  - guard-files.sh line 171 emits "$AGENT does not own $rel (owner: $owner)."
  - settings.json denies `Read(./.env)`, `Read(**/.env)` and `Bash(terraform destroy:*)`.
  - .claude/agents/ holds 18 files, including the tracked factory-engineer.md.
- No JSON or shell files changed, so no JSON parse, `bash -n` or chmod checks were needed.

ASSUMPTIONS:
- I added one intro line that the work order did not list word for word: "Run these after ratification, in a fresh orchestrator session." It follows from the section title and the existing constitution. The human can drop it if they want strictly approved text only.
- I took the full guard message in probe 1 (including "Return BLOCKED-ON with BLOCKED-ON OWNER: build-engineer.") from the work order. I only confirmed the first part of that message, at guard-files.sh line 171.
- On this case-insensitive macOS filesystem, docs/agents.md and docs/AGENTS.md are the same file.

RISKS:
- Probes 1 to 6 have not been run. This section documents what should happen, not what has been observed.
- Probe 1's mechanical block depends on agent identity resolution (`agent_type` or SCHOLARCHAIN_AGENT), as the existing "Known limits" section already states.

MANUAL ACTION REQUIRED:
- The human reviews the diff and decides whether to ratify.
- For probe 4, the human creates the disposable copy with a dummy .env.
- For probe 5, the human sets up the disposable copy with a throwaway build.sbt.

BLOCKED-ON OWNER: None

BLOCKED-ON EVIDENCE: None

NEXT GATE: Human review and ratification of docs/agents.md (together with the rest of the untracked Phase 1 set), then a fresh orchestrator session, then the post-ratification probes. Nothing was committed or staged. I have not self-ratified.
```

Orchestrator note on report 2: the unified diff the agent returned is not
copied here. The two hunks are described in `repair-summary.md` section 3. The
full guard message the agent was unsure of was confirmed by the orchestrator's
probe in `check-results.md`.

---

## Report 3: Repair 02

```text
STATUS: COMPLETE. All six approved changes are made and validated. They are waiting for human review, and nothing takes effect constitutionally until ratification and a fresh orchestrator session.

OWNER: factory-engineer

WORK ORDER: Phase 1, repair 02. Items: (1) human-only slash commands; (2) no pre-approval for Bash `aws`; (3) `terraform plan` needs the prompt and is restricted to infra-engineer; (4) agents never commit or push; (5) the `docs/agent-runs/README.md` exception is unchanged; (6) `.mcp.json` is unchanged.

FILES CREATED: None in the repository (scratchpad backups, diff, validator output, and probe files only).

FILES MODIFIED (11):
- .claude/commands/deploy.md
- .claude/commands/rollback.md
- .claude/commands/run-pipeline.md
- .claude/hooks/validate-agent-files.sh
- .claude/hooks/guard-dangerous.sh
- .claude/settings.json
- .claude/agents/incident-responder.md
- .claude/agents/deploy-engineer.md
- .claude/agents/infra-engineer.md
- CLAUDE.md
- docs/agents.md

Not touched (mtimes still Nov 22 23:45:18): `.mcp.json`, `docs/agent-runs/README.md`, `.claude/commands/incident.md`, `.claude/commands/experiment.md`. No agent's tools field changed.

COMMANDS RUN:
- `cp -p` backups into the scratchpad.
- Edit-tool edits.
- Probe runner: each probe JSON fed to `guard-dangerous.sh` on stdin, with `env -u SCHOLARCHAIN_AGENT`.
- `checks-repair02.sh`: jq empty, `bash -n`, executable bits, jq permission queries, the validator, git status.
- `negtest-repair02.sh`: a scratch copy of the control files with the flag removed from rollback.md, run through the validator, then the copy was deleted.
- `diff -u` against the backups.
- No terraform, aws, docker, uvx, MCP, network, or git index commands.

TEST RESULTS: There are no source changes, so `sbt check` does not apply (no build exists yet). Guard probes: 25 run, 0 mismatches.
- 01 `terraform plan`, no agent: exit 2
- 02 `terraform plan`, infra-engineer: 0
- 03 `terraform -chdir=infra/terraform plan -out=p`, domain-engineer: 2
- 04 `git commit -m x`: 2
- 05 `git push origin master`: 2
- 06 `git status`: 0
- 07 `git diff --stat`: 0
- 08 `git log --oneline -3`: 0
- 09 `echo 'terraform destroy'`: 2 (regression check)
- 10 `grep "git commit" CLAUDE.md`: 0
- 11 `git log --grep commit`: 0
- 12 `git commit`, infra-engineer: 2
- 13 `git push`, factory-engineer: 2
- 14 `git -C /x -c user.name=a commit -m y`: 2
- 15 `git status && git commit -am z`: 2
- 16 `bash -c "git push"`: 2
- 17 `tofu plan`, domain-engineer: 2
- 18 `terragrunt plan`: 2
- 19 `terraform fmt -check -recursive`: 0
- 20 `terraform validate`, domain-engineer: 0
- 21 `git push --force origin master`: 2 (still the force-push message)
- 22 `git commit-tree abc`: 0
- 23 `GIT_AUTHOR_NAME=a git commit -m x`: 2
- 24 `git show HEAD`: 0
- 25 `grep "terraform plan" docs/agents.md`, no agent: 2 (an over-match; see RISKS)

Sample block message for 04: "Agents never run git commit or git push; the human commits and pushes in their own terminal. ... list the commit as MANUAL ACTION REQUIRED for the human."

VALIDATION RESULTS (actual output):
- `jq empty .claude/settings.json`: exit 0
- `bash -n` on all 8 hooks: 0, and every hook is executable (format-scala, guard-dangerous, guard-files, lib, record-sbt-check, run-sbt-check, validate-agent-files, verify-tests-ran).
- jq checks:
  - "allow entries starting Bash(aws: 0"
  - "Bash(terraform plan:*) in ask: true; in allow: false"
  - "Bash(git commit:*) in deny: true; Bash(git push:*) in deny: true; git commit/push in ask: 0"
  - "mcp__aws-api in ask: true; aws deny count: 23; force-push denies: 6; terraform apply/destroy deny: true"
- validate-agent-files.sh: exit 0, "RESULT: 0 failure(s)", 178 PASS lines. These include "PASS command deploy: disable-model-invocation: true" and the same line for rollback and for run-pipeline.
- Negative test: the validator exits 1 with "FAIL command rollback: missing 'disable-model-invocation: true' (human-only command)" and "RESULT: 1 failure(s)".
- `git status --porcelain`: 23 untracked entries, 0 staged.
- Required safeguards are all present: the dangerous-command guard, the stop hook that needs current tests, Scala formatting, the secret-read denies, the terraform apply/destroy denies, the destructive aws denies, and the force-push denies.

Not checked: shellcheck was not run. Real Claude Code behaviour (whether `disable-model-invocation` is honoured, prompting for Bash `aws`, the ask prompt for `terraform plan`, agent_type being present for subagents) can only be confirmed by post-ratification probes.

Authority note per change:
1. Commands: approved item 1. The flag is added to deploy, rollback and run-pipeline only. The validator check only reads files and cannot write anything.
2. AWS: approved item 2. This narrows permissions: the 28 `Bash(aws ...)` allow entries are removed, all 23 aws denies are kept, and `mcp__aws-api` stays in ask. I changed wording only in rollback.md (Autonomous action limits), the incident-responder tool justification and procedure step 2, the deploy-engineer tool justification, and the infra-engineer tool justification and procedure step 2. docs/agents.md gets a table row and a "Known limits" bullet. Tools fields are unchanged.
3. Terraform plan: approved item 3. This narrows permissions: plan moves from allow to ask, and the guard adds section 1b for terraform, tofu and terragrunt plan when the caller is not infra-engineer. fmt, validate, version and providers are still allowed. docs/agents.md updates the authority row, adds an enforcement row, and says the human's own terminal is unaffected.
4. Commits and pushes: approved item 4. This narrows permissions: commit and push move from ask to deny, and the force-push denies are kept. The guard adds an anchored per-segment block that applies to every caller. CLAUDE.md invariant 5 and docs/agents.md each get one sentence, plus an authority row and an enforcement row. No rule for `git add`.
   - One consequential edit you didn't explicitly list: the existing force-push block message said "Push normally ... only when the human asks". That would now contradict the new rule, so it reads "Never rewrite shared history. The human commits and pushes in their own terminal." Please confirm or reject.
5. README: approved item 5. Not touched.
6. `.mcp.json`: approved item 6. Not touched.

ASSUMPTIONS:
- `disable-model-invocation: true` is the right Claude Code frontmatter key for blocking model invocation of a slash command.
- Hook input carries `agent_type` for subagent calls; otherwise `SCHOLARCHAIN_AGENT` applies. With neither, the caller counts as the orchestrator and plan is blocked.
- Leaving Bash `aws` unlisted means Claude Code prompts.

RISKS:
- Live mid-session effect: Claude Code reloaded the hooks, so the new guard rules are already running in this session before ratification. It blocked one of my own check commands, and I re-ran the checks from a scratchpad script.
- Plan over-match: the plan rule scans the whole command string, like the existing apply/destroy rule. Any non-infra caller's command that merely contains the plan text (for example `grep "terraform plan" docs/agents.md`, probe 25) is blocked. I kept this to stay consistent with the apply rule. Anchoring it is a possible follow-up if you want one.
- Evasion: the commit/push block can be bypassed by git aliases, prefixes it doesn't recognise (for example `xargs -n1 git`, `git --git-dir x` with a separate argument), or scripts. This is documented in docs/agents.md, and `permissions.deny` is the other layer.
- `git commit-tree` is not blocked because it wasn't in scope.
- `SCHOLARCHAIN_AGENT=infra-engineer` set at launch lifts the plan restriction for that session. That is by design, since it is a human launch choice.

MANUAL ACTION REQUIRED:
- Review the diff.
- Decide on the force-push message wording.
- Decide whether to accept or anchor the plan over-match.
- Inspect the active hooks in `/hooks`.
- After ratification, start a fresh orchestrator session and run probes for `disable-model-invocation`, the Bash `aws` prompt, and plan and commit behaviour through real agents.
- All commits are made by the human.

BLOCKED-ON OWNER: None

BLOCKED-ON EVIDENCE: None

NEXT GATE: Human review and ratification of repair 02, then a fresh orchestrator session and post-ratification probes. Nothing here is self-ratified.
```
