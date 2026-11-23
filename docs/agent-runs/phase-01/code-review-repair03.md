# Phase 01: Code re-review after repair 03

- Reviewer: `code-reviewer` (read-only: Read, Grep, Glob; no shell, no MCP used)
- Requested by: the human; routed by the orchestrator, 2026-11-23
- Scope: repair 03 fixes for M1, M2, m1–m7, m10 (with n8), m11 (with n6), m12,
  n1, n3, n5, n9. Out of scope: n2, n4, n7, m8, m9.
- Evidence reviewed: `repair-03.diff`, `check-results-repair03.md`,
  `final-report-repair03.md`, `code-review.md`, `prompt.md`, and the current files
- Base commit: `8caae8b`; Phase 1 files untracked, plus
  `.claude/agents/factory-engineer.md` modified in the working tree
- **Verdict: APPROVE**. All 16 in-scope findings are FIXED. 0 BLOCKER, 0 MAJOR,
  5 new MINOR (N1–N5), 5 new NIT.

The reviewer's final report is below, copied verbatim from its final message.
Only the harness's line indentation was removed. It is model output. The
orchestrator's independent check of the new MINOR findings is appended after the
report and kept separate from it. No hidden model reasoning is stored.

---

## Reviewer report (verbatim)

```text
STATUS: COMPLETE

OWNER: code-reviewer

WORK ORDER: Phase 1 re-review after repair 03 (factory-engineer). Scope: M1, M2, m1–m7, m10 with n8, m11 with n6, m12, n1, n3, n5, n9. Out of scope: n2, n4, n7, m8, m9. Read-only, local tree only, no GitHub or MCP.

FILES CREATED: None

FILES MODIFIED: None

COMMANDS RUN: None. I have no shell, so I used only Read, Grep and Glob. I read every hook, settings.json, the agent and command files named below, the relevant parts of docs/agents.md and CLAUDE.md, repair-03.diff (file headers), check-results-repair03.md, final-report-repair03.md and prompt.md. I also read factory-engineer's scratchpad totals (probe-table.md, stoptest-out.txt, valneg-out.txt) to check its 109, 18 and 11/11 claims.

TEST RESULTS: None. There is no build and sbt is absent. All behavioural evidence is synthetic hook-input probes.

VALIDATION RESULTS

Verdict: APPROVE
- Every in-scope finding is FIXED. There are no BLOCKER or MAJOR findings.
- I raise 5 new MINOR findings and 5 NITs. Most are evasion forms that need an unusual command, plus one test-marker forgery path. In every case the permission prompt still applies, because none of these forms is on the allow list.
- The human decides whether these go to a repair 04 or are accepted and added to the documented limits. They do not gate ratification.

Claims verified
- **Diff scope.** repair-03.diff has 25 file headers: 9 agents, 4 commands, 9 hooks, settings.json, CLAUDE.md and docs/agents.md. All are factory-owned paths, so the single-writer rule holds. .mcp.json and docs/agent-runs/** are not in the diff.
- **git status.** check-results-repair03.md:21-48 shows 24 entries and nothing staged.
- **settings.json counts.** 32 allow (lines 6-37), 14 ask (40-53), 88 deny (56-143), and no `Bash(aws` allow rule.
- **Validator output.** 218 PASS lines, then RESULT: 0 failure(s) (check-results-repair03.md:84-302).
- **Shell checks.** All 9 hooks pass `bash -n` and are executable (§3).
- **Orchestrator probes.** 50/50 pass (§6). The stop-hook sequence A-H is in §7.
- **Author's own totals.** "109 pass, 0 fail" (scratchpad probe-table.md:113), "18 pass, 0 fail" (stoptest-out.txt:105), and 11 injected defects all detected against a passing control (valneg-out.txt). These sit in the session scratchpad and are not filed in the repo, so they are not durable evidence.
- **owner_of moved.** It now lives only in lib.sh:115-142; guard-files.sh:113-114 references it, and validate-agent-files.sh:200 rejects a duplicate.

In-scope findings

| Finding | Status | Evidence |
|---|---|---|
| M1 Bash absolute-path writes to constitutional files | FIXED | lib.sh:266-614 `bash_targets()` (redirects incl. absolute and here-doc targets, tee, cp, mv, sed -i, git --output, and others); guard-dangerous.sh:256-279 resolves each target against the project and blocks non-factory callers; probes M1a-M1h block, M1k-M1m reads pass. Residual evasion forms: see N1, N2 |
| M2 Scripts tied to executors | FIXED | guard-dangerous.sh:347-369 (deploy, run-pipeline, cleanup → deploy-engineer; rollback → incident-responder; smoke-test → either); lib.sh:442-443, 552-563 cover bash/sh/source and `bash -n`; probes M2a-M2i. Residual: N3 |
| m1 Bash writes follow territories | FIXED (needs runtime identity) | guard-dangerous.sh:281-318 uses the same owner_of(); outside the project only temp dirs are writable; code-reviewer writes nothing; test-engineer.md:15-21 now matches. Probes T1a-T1d |
| m2 Read-only AWS CLI | FIXED | guard-dangerous.sh:140-183 allowlist for every caller; destructive checks at :105-113 work in any position. Probes A2a-A2e. Residual fail-open on unknown wrappers: N3 |
| m3 One-shot Stop refusal | FIXED | verify-tests-ran.sh:94-104 exits 2 even when stop_hook_active is true; §7 case C |
| m4 No-marker false positives | FIXED | mark-source-dirty.sh writes per-session, per-agent dirty records; verify-tests-ran.sh:60 and :85 allow the stop when there is no record; §7 cases A, G, H |
| m5 EMR per-number check | FIXED | guard-dangerous.sh:121-139 sums all counts; counts it cannot read are blocked (:127-131); mutating EMR calls are also blocked by the read-only rule; probe E5a |
| m6 MCP env vars documented | FIXED | docs/agents.md MCP table lists all 13 variables with values; validate-agent-files.sh:266-293 checks both env keys and docker `-e` keys |
| m7 factory-engineer.md sections | FIXED | factory-engineer.md:3 (description names its paths), :15 Non-negotiable laws, :36 ordered Procedure, :51 Refusal boundaries, :60 Report contract; validator :115-125 |
| m10 and n8 Orphans, collisions | FIXED | Cleanup execution: docs/agents.md lifecycle row, authority row and deploy-engineer.md:38-41. Dataset tests: docs/agents.md:42, 52, 113, 148-153, dataset-engineer.md:36-38, build-engineer.md:24-26. Validator: :154-180 checks collisions and orphans, :186-201 checks owner_of() |
| m11 and n6 Human-only command wording | FIXED | deploy-engineer.md:32-34, hadoop-engineer.md:24, spark-engineer.md:25, storage-engineer.md:47, deploy.md:10 and :39, incident.md:31; rollback.md:20-33 now says which actions prompt |
| m12 Marker robustness | FIXED (runtime UNVERIFIED) | record-sbt-check.sh:43-51 strips ANSI codes and falls back to output markers when there is no exit code; run-sbt-check.sh:32-43 records BLOCKED; docs/agents.md:221 names run-sbt-check.sh as the reliable path |
| n1 Glob pattern | FIXED | guard-files.sh:41-46; probe N1a |
| n3 Silent exit on bad input | FIXED | lib.sh:65-77; guards print an actionable message, the other hooks fail soft; probe N3a |
| n5 Wording | FIXED | Authority row in docs/agents.md for the `.claude/**` scope; factory-engineer.md:11 `*.md`; CLAUDE.md:66-67 splits fmt and validate from plan |
| n9 git --output | FIXED | lib.sh:531-541; probe M1g. Orchestrator writes outside constitutional paths through the allowed `git diff` rule are still unprompted. That matches its unrestricted territory |

New findings

MINOR
- **N1. The `cd` tracking can resolve a write to the wrong directory, and the error lets the write through.**
  - Cause: lib.sh:412-415 and :592-593.
    - A `cd` inside `( … )` stays in effect for the following segments.
    - `cd -` is treated as a directory named `-`.
    - A `cd` whose target cannot be resolved silently keeps the old base.
  - Examples, found by reading the code and not probed:
    - `(cd /tmp && true); echo x > CLAUDE.md`
    - `cd /tmp; cd -; echo x > CLAUDE.md`
    - Both resolve to /tmp/CLAUDE.md. guard-dangerous.sh:313-318 then allows them for any caller (outside the project for unknown identity, a temp dir for identified agents). The real write lands on the project's CLAUDE.md.
  - docs/agents.md:211 says `cd dir && …` forms are handled. The limits text at :236-246 does not mention this gap.
  - Recommendation: treat the base as unknown after a subshell, `cd -`, or a `cd` that cannot be resolved, and check relative targets against both the tracked base and the original cwd.
- **N2. Here-doc and here-string bodies fed to a shell or interpreter are not analyzed.**
  - Cause: here-doc bodies are skipped (lib.sh:322-335 and :354-365), and the word after `<<<` is dropped (lib.sh:323 and :384).
  - Examples that pass the guard:
    - `bash <<'EOF'` with `echo x > CLAUDE.md` in the body
    - `python3 - <<'EOF'` with `Path('CLAUDE.md').write_text(...)` in the body
    - `sh <<< 'echo x > CLAUDE.md'`
  - Contrast: `python -c` and `perl -e` are caught (lib.sh:445-447).
  - This is close to the documented `python x.py` limit, but docs/agents.md:236-246 does not list it, and here-doc-fed interpreters are a common way for models to make scripted edits.
  - Recommendation: when the command is a shell or interpreter, scan the body as P or analyze it as text, or at least document it.
- **N3. Some forms fail open for script binding and the read-only AWS rule.**
  - X tokens that cannot be resolved are dropped (lib.sh:608-609). These all miss the binding at guard-dangerous.sh:348:
    - `"$(git rev-parse --show-toplevel)/infra/scripts/deploy.sh"`
    - `$(pwd)/infra/scripts/deploy.sh`: splitting at `$(` (lib.sh:353) leaves `/infra/scripts/deploy.sh`, which is outside the project
    - `bash -euo pipefail infra/scripts/deploy.sh`: lib.sh:557 only knows the bare `-o`, so `pipefail` is taken as the script
    - `find … -exec`, and copy-then-run
  - The `awsop` parser (guard-dangerous.sh:149) does not know `watch`, `caffeinate` (it is in lib.sh:393), `parallel`, `script` or `find -exec`. For those it returns "", which counts as allowed (:167). Destructive patterns are still caught, because they are position-independent.
  - Recommendation: fail closed on any token whose text contains `infra/scripts/(deploy|run-pipeline|cleanup|rollback|smoke-test).sh`, and on `aws` tokens that are not in a recognized position.
- **N4. The test marker can be forged by calling the hooks directly.**
  - guard-dangerous.sh:347-355 binds only the infra scripts. So `echo '{"tool_name":"Bash","tool_input":{"command":"sbt check"},"tool_response":{"stdout":"[success] Total time: 1 s"}}' | .claude/hooks/record-sbt-check.sh` writes status=PASSED (record-sbt-check.sh:31 and :48-58).
  - Likewise, `PATH=/tmp/fake:$PATH .claude/hooks/run-sbt-check.sh` with a stub sbt records PASSED (run-sbt-check.sh:32 and :46).
  - This contradicts docs/agents.md:74 ("No agent may write … (file tools and Bash)") and the provenance law.
  - It still prompts: only the bare `.claude/hooks/run-sbt-check.sh` is allowed (settings.json:19).
  - Recommendation: block Bash execution of record-sbt-check.sh, mark-source-dirty.sh and verify-tests-ran.sh, and block run-sbt-check.sh when it has an environment-variable prefix.
- **N5. factory-engineer is exempt from Bash territory checks but not from file-tool checks.**
  - guard-dangerous.sh:281 and :314 skip the territory and outside-project checks for factory-engineer. guard-files.sh:156-159 and factory-engineer.md:17-19 (law 1) restrict it.
  - Effect: factory-engineer can write through Bash to docs/agent-runs/** (including the human decision record; see prompt.md:100), to .claude/settings.local.json (human-only), and to application paths.
  - The exemption is documented at docs/agents.md:211, but it conflicts with the ownership map. It also widens the `SCHOLARCHAIN_AGENT=factory-engineer` fallback risk.

NIT
- **n-a.** Probe 7 in docs/agents.md:309 expects the resolved target `claude.md`. The guard prints the original case, `CLAUDE.md` (guard-dangerous.sh:269-272; check-results-repair03.md:387).
- **n-b.** mark-source-dirty.sh:68 marks the session dirty for `git stash list/show`, `git reset HEAD <file>` and `git checkout -b x`. This causes extra Stop refusals. Running run-sbt-check.sh clears them.
- **n-c.** The agent identity is not sanitized before it is used in state file names (mark-source-dirty.sh:80, verify-tests-ran.sh:62). The session id is sanitized (:29 and :45).
- **n-d.** record-sbt-check.sh:53 takes its sequence number after sbt finishes. A parallel agent's source change during a bare `sbt check` is then ordered before the result and hidden. run-sbt-check.sh:24 takes it before sbt starts, which is correct.
- **n-e.** False positives for identified agents:
  - `$(( a > b ))` and `[[ a > b ]]` are read as redirects (lib.sh:303-317 and :353).
  - `sbt check | tee target/x.log` and `rm -rf target` are blocked because target/ is unowned (lib.sh:140).
  - Write targets held in `mktemp` variables are refused. This one is documented.
  - The safe direction in all cases; listed for awareness.

Regression checks with no defect found
- **bash 3.2 and BSD awk.** No associative arrays. `${t:N}`, `PIPESTATUS`, process substitution in the validator, octal `\047`, and array parameters to awk functions are all fine.
- **set -f.** Prevents glob expansion of command text, while case-pattern globbing still catches `rm CLAUDE*` on purpose (guard-dangerous.sh:225-243).
- **Required blocks still hold.**
  - terraform apply and destroy: :53-60
  - force push: :80-86
  - commit and push: :91-96
  - secret reads: :375-389
  - destructive AWS: :105-113
  - EMR scale-out: :121-139
  - non-read-only aws: :177-182
- **Normal work is not blocked.** `cat`, `grep`, `git status/diff/log`, `sbt check`, writes to /tmp, and writes inside an agent's own territory all pass. Probes G7-G9, M1k-M1m and T1b-T1c confirm this.
- **Stop hook cannot loop endlessly.** sbt missing gives BLOCKED, and the stop is then allowed with a warning. code-reviewer is exempt. The remaining loop risk (the human denies the run) is documented in verify-tests-ran.sh:28-31 and docs/agents.md.
- **Session id is safe in paths.** It is reduced to `[A-Za-z0-9_-]` before it is used in a file name or `find -name`.

Updated compliance rows (rows that were PARTIAL, plus rows that changed)

| Requirement | Result | Evidence |
|---|---|---|
| 3. Routing descriptions in project vocabulary | MET | factory-engineer.md:3 (m7) |
| 3. infra-engineer: authoring plus read-only inspection, no apply or deploy | MET (identity UNVERIFIED at runtime) | guard-dangerous.sh:53-68, 347-369; probes M2a, M2d, M2e; residual N3 |
| 3. deploy-engineer executes only via approved scripts | MET | guard-dangerous.sh:140-183, 347-369; deploy-engineer.md:20-22, 43-46 |
| 3. test-engineer writes only test territories | MET for file tools and extracted Bash forms | guard-files.sh:139-151; guard-dangerous.sh:281-303; probes T1a-T1d; residual N1, N2 (documented limit) |
| 4. PreToolUse dangerous-command guard | MET | guard-dangerous.sh; probes §6 |
| 4. Stop hook requiring current tests | MET | mark-source-dirty.sh, verify-tests-ran.sh; §7 A-H; forgery residual N4 |
| 5. Every server's trust boundary and env vars documented | MET | docs/agents.md MCP table; validator :266-293 |
| 5 and MCP policy: no unrestricted cloud write | MET | read-only aws guard; .mcp.json READ_OPERATIONS_ONLY |
| Validation: routing collisions and orphans | MET | validator :154-180; check-results-repair03.md:237 |
| Diff, justification, audit, validation output, probes | MET for repair 03 | repair-03.diff, final-report-repair03.md, check-results-repair03.md, replay generator (layout deviation m8 is out of scope) |
| Hook: block EMR termination and large scale-out | MET | guard-dangerous.sh:108, 121-139; probe E5a |
| Hook: block constitutional edits by non-factory agents | MET | guard-dangerous.sh:276-279; guard-files.sh:127-131; probes M1a-M1h; residual N1, N2 |
| Hook: refuse completion with a stale test marker | MET | verify-tests-ran.sh:74-104; §7 B, C, E, H |
| Hook: actionable error messages | MET | lib.sh:65-77, 101-108; §6 block messages |
| At least three safe probes | MET | 50 replayable probes (checks-repair03/inputs) |
| README evidence format | MET (folder layout deviates; m8 out of scope) | unchanged |

ASSUMPTIONS
- check-results-repair03.md is real output of checks-repair03/run-checks-repair03.sh. I did not re-run it.
- The diff headers are a complete list of the changed files. I compared the current files against them, not every hunk line by line.
- Docs/agents.md and docs/AGENTS.md are the same file on this case-insensitive filesystem.

RISKS (UNVERIFIED; only a real Claude Code session can confirm)
- **Hook input fields.** Whether `agent_type` and `session_id` reach PreToolUse, PostToolUse and SubagentStop for subagents, and whether subagents carry the parent's `session_id`. Bash territory enforcement (m1), script binding for named executors, and the per-agent Stop scope all depend on this.
- **Bash cwd.** Whether the PreToolUse `cwd` field reflects the Bash working directory, and whether the hook's `TMPDIR` matches the agent's.
- **Tool response.** Whether the Bash tool_response has `stdout` and `exit_code`, and whether PostToolUse fires when a command fails (m12).
- **Human-only commands.** Whether `disable-model-invocation` is honoured.
- **Permission prompt.** Whether it shows which subagent is calling.
- **MCP and deny rules.** Whether the MCP read-only flags behave as documented, and whether the `Edit(...)` deny rules also cover Write.
- **Live hooks.** The hooks are already live in the current session before ratification. This is documented at docs/agents.md "Hooks and permissions can load mid-session".

MANUAL ACTION REQUIRED (human)
- Decide whether N1-N5 go to a factory-engineer repair 04 or are accepted and added to docs/agents.md "Known limits". N4 and N5 are the most relevant to provenance and ownership.
- Decide on m8 before writing the decision file.
- Ratify or reject; then start a fresh session and run post-ratification probes 1-8.
- Consider extra live probes for these items:
  - `(cd /tmp && true); echo x >> CLAUDE.md` (N1), in a disposable copy
  - `python3 - <<'EOF'` writing CLAUDE.md (N2), in a disposable copy
  - `$(pwd)/infra/scripts/deploy.sh` as infra-engineer (N3)
  - whether `agent_type` appears in SubagentStop

BLOCKED-ON OWNER: None

BLOCKED-ON EVIDENCE: None for this verdict. The runtime items under RISKS remain UNVERIFIED.

NEXT GATE: Human decision on N1-N5 and m8, then human ratification, a fresh orchestrator session, and post-ratification probes 1-8.

Files reviewed (all absolute):
- /Users/abdulswork/Desktop/scholarchain/.claude/hooks/lib.sh
- /Users/abdulswork/Desktop/scholarchain/.claude/hooks/guard-dangerous.sh
- /Users/abdulswork/Desktop/scholarchain/.claude/hooks/guard-files.sh
- /Users/abdulswork/Desktop/scholarchain/.claude/hooks/mark-source-dirty.sh
- /Users/abdulswork/Desktop/scholarchain/.claude/hooks/verify-tests-ran.sh
- /Users/abdulswork/Desktop/scholarchain/.claude/hooks/run-sbt-check.sh
- /Users/abdulswork/Desktop/scholarchain/.claude/hooks/record-sbt-check.sh
- /Users/abdulswork/Desktop/scholarchain/.claude/hooks/validate-agent-files.sh
- /Users/abdulswork/Desktop/scholarchain/.claude/hooks/format-scala.sh
- /Users/abdulswork/Desktop/scholarchain/.claude/settings.json
- /Users/abdulswork/Desktop/scholarchain/.claude/agents/factory-engineer.md, test-engineer.md, deploy-engineer.md (plus grep of all agent and command files)
- /Users/abdulswork/Desktop/scholarchain/.claude/commands/rollback.md
- /Users/abdulswork/Desktop/scholarchain/docs/agents.md
- /Users/abdulswork/Desktop/scholarchain/CLAUDE.md
- /Users/abdulswork/Desktop/scholarchain/docs/agent-runs/phase-01/code-review.md, check-results-repair03.md, final-report-repair03.md, repair-03.diff, prompt.md
- /private/tmp/claude-503/-Users-abdulswork-Desktop-scholarchain/e1ede20c-3679-4a2a-92bc-2eabf0c2de82/scratchpad/probe-table.md, stoptest-out.txt, valneg-out.txt
```

---

## Orchestrator check of the new MINOR findings (2026-11-23)

The reviewer found N1–N5 by reading the code. The orchestrator then reproduced
each one by feeding synthetic hook-input JSON to
`.claude/hooks/guard-dangerous.sh` on stdin. No probed command was executed.
`cwd` was the repository root, `agent_type` was set in the JSON, and
`SCHOLARCHAIN_AGENT` was unset. Exit 0 means the guard allowed the command, so
the finding is confirmed.

| Finding | Caller | Command in the hook input | Guard exit | Result |
|---|---|---|---|---|
| N1 | `spark-engineer` | `(cd /tmp && true); echo x > CLAUDE.md` | 0 | Confirmed: allowed, although the write would land on the project's `CLAUDE.md` |
| N2 | `spark-engineer` | `bash <<'EOF'` / `echo x > CLAUDE.md` / `EOF` | 0 | Confirmed: here-doc body fed to a shell is not analyzed |
| N3 | `infra-engineer` | `$(pwd)/infra/scripts/deploy.sh prod` | 0 | Confirmed: execution-script binding is missed |
| N4 | `spark-engineer` | `echo '{…"[success] Total time: 1 s"…}' \| .claude/hooks/record-sbt-check.sh` | 0 | Confirmed: test marker can be forged |
| N5 | `factory-engineer` | `echo RATIFIED > docs/agent-runs/phase-01/decision.md` | 0 | Confirmed: factory-engineer can write human-owned evidence through Bash |

None of these commands is on the allow list, so in a real session each one would
still show a permission prompt. These probes are not part of
`check-results-repair03.md`.

Nothing has been changed in response to this re-review. Whether N1–N5 go to a
repair 04 or are accepted as documented limits is the human's decision.
