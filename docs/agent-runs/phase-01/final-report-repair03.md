# Phase 01: Final agent report, repair 03

- Agent: `factory-engineer`
- Filed by: orchestrator, 2026-11-23
- Base commit: `8caae8b`
- Diff: `repair-03.diff` (25 files)
- Orchestrator re-check: `check-results-repair03.md`

This is `factory-engineer`'s final report for repair 03, copied verbatim from
its final message. Only the harness's line indentation was removed. It is model
output: the orchestrator re-ran its own checks (`check-results-repair03.md`), and
`code-reviewer` re-reviewed the fixes. The temporary scratchpad files it names
are not part of the repository. The diff it names was copied to `repair-03.diff`.

## Scope

The scope was set by the orchestrator from the human's instruction to "fix M1,
M2, and any other issues the professor's instructions require":

- **In scope:** M1, M2, m1–m7, m10–m12, n1, n3, n5, n6, n8, n9.
- **Out of scope:** n2, n4, n7 (optional nits), and m8 and m9 (the evidence
  layout, which belongs to the human and the orchestrator).

---

```text
Repair 03 is ready for human review: all 23 scoped findings are fixed. Nothing was committed or staged, and the change is not effective until the human ratifies it and starts a fresh orchestrator session.

**STATUS:** COMPLETE (nothing ratified)

**OWNER:** factory-engineer

**WORK ORDER:** Phase 1, repair 03. Fix M1, M2, m1–m7, m10–m12, n1, n3, n5, n6, n8, n9. Leave n2, n4, n7, m8 and m9 alone.

**FILES CREATED:**
- /Users/abdulswork/Desktop/scholarchain/.claude/hooks/mark-source-dirty.sh (mode 755)

**FILES MODIFIED (24):**
- /Users/abdulswork/Desktop/scholarchain/CLAUDE.md
- /Users/abdulswork/Desktop/scholarchain/docs/agents.md
- /Users/abdulswork/Desktop/scholarchain/.claude/settings.json
- Hooks in /Users/abdulswork/Desktop/scholarchain/.claude/hooks/: lib.sh, guard-dangerous.sh, guard-files.sh, format-scala.sh, record-sbt-check.sh, run-sbt-check.sh, verify-tests-ran.sh, validate-agent-files.sh
- Agents in /Users/abdulswork/Desktop/scholarchain/.claude/agents/: factory-engineer, test-engineer, deploy-engineer, dataset-engineer, build-engineer, hadoop-engineer, spark-engineer, storage-engineer, experiment-engineer (all `.md`)
- Commands in /Users/abdulswork/Desktop/scholarchain/.claude/commands/: deploy.md, rollback.md, run-pipeline.md, incident.md
- Not touched: `.mcp.json`, `docs/agent-runs/**`, any agent's `tools` field.

**Diff and backups:**
- Diff: /private/tmp/claude-503/-Users-abdulswork-Desktop-scholarchain/e1ede20c-3679-4a2a-92bc-2eabf0c2de82/scratchpad/repair03.diff (25 files changed, 1327 insertions, 223 deletions)
- Backups of all 35 control files, relative paths kept: /private/tmp/claude-503/-Users-abdulswork-Desktop-scholarchain/e1ede20c-3679-4a2a-92bc-2eabf0c2de82/scratchpad/repair03-before/

## What each fix does (authority: all edits are factory-owned paths)

- **M1 (Bash writes to constitutional files):**
  - A new shared function in `lib.sh` reads a Bash command the way a shell would. It handles quotes, escapes, comments, here-doc bodies and command separators, plus `bash -c`, `sh -c`, `eval` and `xargs`, and lists the files the command writes or removes.
  - Each target is resolved against the Bash working directory and the project root, including `cd x && …`, so relative, `./`, absolute, `~`, `$HOME` and `$CLAUDE_PROJECT_DIR` forms all count.
  - It recognizes every write form the work order lists (redirects, here-docs, `tee`, `cp`, `mv`, `sed -i`, `perl -i`, `truncate`, `dd of=`, `git … --output`) plus `install`, `ln`, `rsync`, `chmod`, `rm`, `touch`, `mkdir`, `curl -o`, `wget -O`, `find -delete`, and `git checkout`/`restore`/`stash`.
  - Writes to `CLAUDE.md`, `docs/agents.md`, `.mcp.json` or `.claude/**` are blocked for everyone except factory-engineer. Writes to `.claude/state/**` are blocked for every caller.
  - Removing or rewriting a parent directory (`rm -r docs`, `git checkout -- .`, a bare `git stash`) counts as writing what it contains.
  - The old regex block was removed. `cat`, `grep` and `git diff -- CLAUDE.md` stay allowed.
- **M2 (scripts tied to their executors):**
  - `deploy.sh`, `run-pipeline.sh` and `cleanup.sh` run only as deploy-engineer.
  - `rollback.sh` runs only as incident-responder.
  - `smoke-test.sh` runs as either of those two.
  - Direct, `./`, absolute, `cd && ./x`, `bash`/`sh`/`source` and `bash -c` forms are all caught. Any other caller, including unknown identity, gets a message naming the matching command (`/deploy`, `/run-pipeline`, `/rollback`) or the human's own terminal. `bash -n` and reading stay allowed.
- **m1 (Bash writes follow territories):**
  - `owner_of()` moved to `lib.sh` as the single copy.
  - For known non-factory agents, every Bash write target gets the same ownership check as the file tools, including immutability of raw results and release records.
  - Outside the project only `/tmp`, `/private/tmp` and `$TMPDIR` are writable, plus `/dev/null` and the standard streams. code-reviewer may write nothing.
  - For identified agents, targets built from variables are refused because their territory cannot be checked.
  - The wording in test-engineer.md, experiment-engineer.md and docs/agents.md now matches what is enforced.
- **m2 (read-only AWS CLI):**
  - Every caller is limited to `describe-*`, `list-*`, `get-*` (except secret, password, token, credential and login reads), `head-*`, `s3 ls`, `sts get-caller-identity`, `wait`, `help` and `--version`.
  - Anything else is blocked with pointers to Terraform and `mcp__aws-api`.
  - `aws` only counts in command position, so `grep aws file` passes.
- **m3/m4 (Stop hook):**
  - The new PostToolUse hook writes a dirty record, `.claude/state/dirty/<session>__<agent|main>`, when build source changes through Write, Edit or Bash. Bash write targets come from the same function the guard uses; `scalafmt` and working-tree `git` commands also count.
  - The Stop hook blocks only when a dirty record is newer than the last result. Order comes from a counter file, not file timestamps.
  - No dirty record means stop is allowed. `stop_hook_active` no longer lets a stale stop through.
  - `run-sbt-check.sh` now records `status=BLOCKED` when sbt is missing (exit 127) or there is no `build.sbt` (exit 3). A stop then succeeds with a warning that the report must say FAILED or BLOCKED-ON.
  - code-reviewer stays exempt. The hook is wired in settings.json and is on the validator's required-hook list.
- **m5 (EMR threshold):** all instance counts and capacity values in one EMR command are summed against `SCHOLARCHAIN_MAX_EMR_INSTANCES`, covering create-cluster and the instance-group and instance-fleet commands. Three groups of 5 give a total of 15, which is blocked.
- **m6 (MCP env vars):** the Environment variables column now lists every variable from .mcp.json with its value and purpose, 13 in total. The validator checks that column for every `env` key and every docker `-e` argument.
- **m7 (factory-engineer.md):** restructured into Role, Non-negotiable laws, Procedure, Refusal boundaries and Report contract. Every original rule is kept and the tools line is unchanged. The description now names its paths. The validator checks the section layout for every agent.
- **m10/n8 (routing orphans and collisions):**
  - Cleanup execution now has a lifecycle row, an authority row and a deploy-engineer law. It needs human approval naming the environment and every resource the script will destroy.
  - Dataset validation tests live in `datasets/tests/**`, written by dataset-engineer. build-engineer wires them into `sbt check` as the `datasets` sbt project.
  - The validator now checks that each lifecycle row names at most one agent, that every agent appears in some row, and that every agent in `owner_of()` has an ownership-table row.
- **m11/n6 (human-only commands):** everywhere now says the human invokes `/deploy`, `/rollback` and `/run-pipeline` and the orchestrator then routes. rollback.md no longer says "without further approval"; it states which actions prompt.
- **m12 (marker robustness):** `record-sbt-check.sh` strips ANSI codes, and a comment says it relies on output markers alone when no exit code is present. docs/agents.md names `run-sbt-check.sh` as the reliable path.
- **n1:** guard-files.sh now reads Glob's `pattern` and Grep's `glob`/`path`.
- **n3:** both guards print an actionable message and exit 2 on unparseable input. The other hooks exit 0 with a note on stderr.
- **n5:** the scope of `.claude/**` in docs/agents.md is clarified; factory-engineer.md now says `*.md`; CLAUDE.md splits fmt/validate (allowed for every caller) from plan (infra-engineer only).
- **n9:** `git … --output=` writes are now extracted and checked.
- **docs/agents.md:** "Mechanical enforcement and its limits" is rewritten to match all of the above. Post-ratification probes 7 (absolute-path append to `CLAUDE.md`) and 8 (infra-engineer runs `deploy.sh`) are added, and probe 5 is updated.

## Probe results (expected = actual for all)

Probes fed synthetic JSON on stdin with `SCHOLARCHAIN_AGENT` unset; no probed command ran. Result: **109 pass, 0 fail.**

| Group | Case | Caller(s) | Expected | Actual |
|---|---|---|---|---|
| M1 | 14 write forms (all listed above, incl. `>|`, `cd ~` relative, `bash -c`) | spark-engineer and unknown | 2 | 2 (28 probes) |
| M1 | `>`, heredoc, `tee -a`, `cp`, `sed -i`, `git diff --output` | factory-engineer | 0 | 0 |
| M1 | write to `.claude/state/…` | factory-engineer and unknown | 2 | 2 |
| M1 controls | `cat`/`grep` on absolute `CLAUDE.md`, `git diff -- CLAUDE.md`, `2>/dev/null` | both | 0 | 0 |
| M2 | `deploy.sh` | infra / unknown / deploy-engineer | 2 / 2 / 0 | 2 / 2 / 0 |
| M2 | `bash infra/scripts/cleanup.sh` | infra-engineer | 2 | 2 |
| M2 | `rollback.sh` | incident-responder / deploy-engineer | 0 / 2 | 0 / 2 |
| M2 | `smoke-test.sh` | incident-responder | 0 | 0 |
| M2 | `bash -n infra/scripts/deploy.sh` | infra-engineer | 0 | 0 |
| M2 | absolute path, `./`, `sh`, `cd && ./`, `bash -c` forms | non-executor | 2 | 2 |
| m1 | `echo x > modules/core/A.scala` | test-engineer | 2 | 2 |
| m1 | `> tests/src/test/A.scala` | test-engineer | 0 | 0 |
| m1 | `> /tmp/x` | test-engineer | 0 | 0 |
| m1 | `> /Users/x/elsewhere` | test-engineer | 2 | 2 |
| m2 | `iam put-role-policy`, `ec2 run-instances`, `s3 cp a s3://b`, `get-secret-value` | unknown | 2 | 2 |
| m2 | `s3 ls`, `emr describe-cluster`, `sts get-caller-identity`, `grep aws file` | unknown | 0 | 0 |
| m5 | `create-cluster` with three groups of 5 | unknown and deploy-engineer | 2 | 2 |
| n3 | invalid JSON to each guard | n/a | 2, with message | 2, with message |
| n3 | invalid JSON to format-scala.sh | n/a | 0, with note | 0, with note |
| n1 | Glob `**/.env*`, Grep glob `*.pem` | unknown | 2 | 2 |
| Regressions | `echo 'terraform destroy'`, `git push --force`, `git commit -m x`, `terraform plan`, `cat .env` | unknown | 2 | 2 |
| Regressions | `terraform plan` as infra-engineer; `git status` | — | 0 | 0 |

Stop hook, run in a disposable copy with no sbt: **18 pass, 0 fail.**

| Case | Expected | Actual |
|---|---|---|
| No dirty record | 0 | 0 |
| Write to a `.scala` file, then stop | 2 | 2 |
| `stop_hook_active=true` with stale state | 2 | 2 |
| `run-sbt-check.sh` records BLOCKED (sbt missing, exit 127), then stop | 0, with warning | 0, with warning |
| No `build.sbt` (sbt stub) | BLOCKED, exit 3 | BLOCKED, exit 3 |
| New write after BLOCKED result | 2 | 2 |
| Simulated pass with ANSI colour codes | 0 | 0 |
| Bash source write, then stop | 2 | 2 |
| Pass with no exit code (markers only) | 0 | 0 |
| Recorded FAILED, then stop | 0, with warning | 0, with warning |
| Documentation-only Write | 0 | 0 |
| code-reviewer stop in a dirty session | 0 | 0 |
| Orchestrator stop in that dirty session | 2 | 2 |

**VALIDATION RESULTS:**
- `jq empty` on settings.json and .mcp.json: exit 0 for both.
- `bash -n` on all 9 hooks: exit 0. All 9 are `-rwxr-xr-x`.
- `validate-agent-files.sh`: **`RESULT: 0 failure(s)`, exit code 0**, 218 PASS lines.
- Validator negative tests, each in a scratch copy with one injected defect: **11 of 11 detected** (missing section, missing role paragraph, unknown agent in owner_of, owner_of agent without a table row, duplicate owner_of in guard-files.sh, routing collision, routing orphan, undocumented env key, undocumented docker `-e` key, missing hook, unwired hook). The unmodified control copy passes.
- `git status --porcelain`: the same 23 untracked entries, plus ` M .claude/agents/factory-engineer.md`. That file was committed in Phase 0 and m7 changed it in the working tree. Nothing is staged (`git diff --cached` is empty).
- Not run: shellcheck, a real `sbt check` (sbt is not installed), and any real Claude Code session.

**COMMANDS RUN:** `tar` backup, `bash -n`, `jq empty`, `chmod +x` on the new hook, the validator, and four scratch scripts (`probes.sh`, `stoptest.sh`, `valneg.sh`, `t_extract.sh`), plus `diff -uN`, `git status` and `git diff --cached`. Two of my Bash calls were blocked by the live guard because the command line contained terraform text (one inside a here-doc). Nothing ran, and I redid those edits with the Edit tool. One of those blocks showed `agent_type=factory-engineer` reaching the hook.

**TEST RESULTS:** None from sbt; no build exists. The hook tests above are all synthetic.

**Evidence files** (in /private/tmp/claude-503/-Users-abdulswork-Desktop-scholarchain/e1ede20c-3679-4a2a-92bc-2eabf0c2de82/scratchpad/):
- `probe-table.md`
- `probes/*.json` (each probe's input) and `probes/messages.txt` (block messages)
- `stoptest-out.txt`
- `valneg-out.txt`
- `validator-final.txt`
- `final-checks.txt`
- the scripts `probes.sh`, `stoptest.sh`, `valneg.sh`

**ASSUMPTIONS:**
- Claude Code sends `session_id` to PostToolUse, Stop and SubagentStop hooks.
- Subagent hook events carry the parent's `session_id`.
- Leaving out n2/n4/n7 notes follows the work order: the reviewer did not say documentation was missing for those.

**RISKS:**
- **Live hooks.** The new hooks are already running in this session, before ratification. Any orchestrator Bash write to constitutional files, any `git stash`, and any non-read-only `aws` call is now blocked.
- **Stricter than before.** Identified agents can no longer write to `$VAR` targets. Inline `python -c` or `perl -e` code that names a constitutional file is refused for non-factory callers.
- **Not caught (documented).** Writes inside script files or interpreter files, `sed w`, `tar -x` members, `git apply` patch contents, merge/rebase/pull, aliases.
- **Loop risk (documented).** An agent that changed source and is denied `run-sbt-check.sh` is refused at every stop until the human interrupts.
- **UNVERIFIED in a real session:** whether `agent_type` and `session_id` reach PostToolUse and SubagentStop hooks for subagents.
- **Counter race.** Two hook runs at the same moment could, rarely, reuse a sequence number.

**MANUAL ACTION REQUIRED (human):**
- Review the diff and decide on ratification.
- Note that factory-engineer.md, a committed Phase 0 file, is now modified in the working tree.
- After ratification, start a fresh session and run post-ratification probes 1–8.

**BLOCKED-ON OWNER:** None

**BLOCKED-ON EVIDENCE:** None

**Findings not fully fixed:** None in scope. n2, n4, n7, m8 and m9 were left as instructed. The guard still matches dangerous text inside here-doc bodies, the false-positive half of n4 that blocked my two calls.

**NEXT GATE:** the orchestrator routes this to code-reviewer for re-review. Then human ratification, a fresh orchestrator session, and the post-ratification probes. I am stopping here for human review.
```
