# Phase 01: Code review

- Reviewer: `code-reviewer` (read-only: Read, Grep, Glob; no shell, no MCP used)
- Requested by: the human; routed by the orchestrator, 2026-11-23
- Scope: the Phase 1 control system and evidence files, reviewed against
  `prompt.md`
- Base commit: `8caae8b`; all Phase 1 files untracked
- **Verdict: REQUEST-CHANGES** (0 BLOCKER, 2 MAJOR, 12 MINOR, 9 NIT)

The reviewer's final report is below, copied verbatim from its final message.
Only the harness's line indentation was removed. It is model output. The
orchestrator's independent check of the two MAJOR findings is appended after the
report and kept separate from it. No hidden model reasoning is stored.

---

## Reviewer report (verbatim)

```text
STATUS: COMPLETE

OWNER: code-reviewer

WORK ORDER: Phase 1 review of the ScholarChain agent control system against docs/agent-runs/phase-01/prompt.md. Read-only, local working tree only, no MCP or GitHub.

FILES CREATED: None

FILES MODIFIED: None

COMMANDS RUN: None. I have no shell. I used Read, Grep and Glob on all of the in-scope files and the five phase-01 evidence files. I did one Glob for build and application files, and it found nothing.

TEST RESULTS: None. No build exists and sbt is absent. The test evidence is the orchestrator's check-results.md, which I verified against the files below.

VALIDATION RESULTS

Verdict: REQUEST-CHANGES. There are no blockers. There are two MAJOR findings, and factory-engineer can fix both in a repair 03 before ratification.

Claims I verified against the files:
- **Counts match.** 18 agent files. settings.json has 32 allow rules, 14 ask rules and 88 deny rules. There are 0 `Bash(aws` allow rules, 23 aws deny rules and 6 push-variant deny rules. The validator printed 178 PASS lines. 23 untracked entries.
- **Line counts match final-report.md.** settings.json went from 218 to 190 lines, which is exactly the 28 aws allow rules removed.
- **Block messages match the scripts.** P1a matches guard-files.sh:171-172. P3a matches guard-dangerous.sh:42-45. R1 matches guard-dangerous.sh:50-53.
- **Tools fields are as reported.** No agent has Agent or Task. code-reviewer has `Read, Grep, Glob, mcp__github`. deploy-engineer has no Edit.
- **Repair 02 wording is consistent.** The aws, plan, and commit/push wording agrees across CLAUDE.md:66 and :125-126, docs/agents.md:139-140 and :178-180, infra-engineer.md:11-15 and :23-24, deploy-engineer.md:12-16, incident-responder.md:12-16, rollback.md:20-23, and settings.json.
- **The ownership map matches the guard.** docs/agents.md:44-74 and guard-files.sh owner_of() (lines 106-133) agree path for path, including the four shared ledger files and the docs/** exceptions.
- **One owner per lifecycle stage.** Every stage at docs/agents.md:107-125 names exactly one owner.
- **Agent descriptions do not collide.** The two load-test territories are split: modules/storage/src/it belongs to storage-engineer and load-tests/** to experiment-engineer.
- **No build or application files exist.**
- **bash 3.2 portability holds.** I found no associative arrays and no GNU-only flags. `${PIPESTATUS[0]}`, BSD `grep -o` and `sed -E` all work on 3.2.

MAJOR

M1. A Bash redirect to an absolute path bypasses the constitutional-file block (guard-dangerous.sh:158).
- Requirement: block non-factory agents from modifying ratified constitutional files.
- Cause: the redirect test `>[[:space:]]*(\./)?${PROT}` only matches a relative path. So `echo x > /Users/.../scholarchain/CLAUDE.md` or `cat > /abs/path/.claude/settings.json <<EOF` passes the guard, because neither contains a WRITEVERB.
- Contrast: the `.claude/state` test at line 154 does allow a path prefix (`[^[:space:]]*`). Agent threads use absolute paths by convention, so this is the ordinary form, not an obfuscated one.
- Evidence: I found this by reading the regex, not by running it. No probe in check-results.md covers it. Only the permission prompt still stands in the way.

M2. The approved execution scripts are not tied to the agent that should run them.
- Where: settings.json:40-49 puts deploy/rollback/run-pipeline/cleanup/smoke-test.sh in "ask" for every caller, and guard-dangerous.sh has no identity check for them.
- Contrast: `terraform plan` is identity-gated at guard-dangerous.sh:49.
- Effect: infra-engineer, whose tools include Bash (infra-engineer.md:4), or any agent with Bash can run `infra/scripts/deploy.sh` or `cleanup.sh` after one prompt. Those scripts run terraform apply and destroy internally (docs/agents.md:202-205).
- Requirements affected: "infra-engineer … no apply or live deployment authority" and "deploy-engineer execution authority only through approved scripts". It also contradicts docs/agents.md:141-144, which names deploy-engineer and incident-responder as the only executors.
- UNVERIFIED: whether the permission prompt shows which subagent is calling.

MINOR

m1. Bash writes are not checked against agent territories.
- guard-files.sh only covers the file tools, but every implementation agent, including test-engineer, has Bash.
- test-engineer.md:15-18 and final-report.md:71 ("limited … by the hook") overstate the enforcement. docs/agents.md:189-197 does not say this.
- What remains: shell write commands are not on the allow list, so they prompt.
- Affects requirement 3 (test-engineer writes only test territories), which is PARTIAL.

m2. Mutating `aws` commands that are not destructive still work through Bash after one prompt.
- Examples: `iam put-role-policy`, `ec2 run-instances`, `dynamodb update-table` with provisioned capacity, `s3 cp`, `opensearch create-domain`. They are neither denied nor guarded.
- CLAUDE.md:118-121 forbids CLI mutation. Since repair 02 moved read-only inspection to MCP, agents have no legitimate use for Bash `aws`.
- I am not re-deciding repair 02; this is residual risk against "no unrestricted cloud-write tools".

m3. The Stop hook only refuses once (verify-tests-ran.sh:62-71).
- When `stop_hook_active` is true it lets the agent stop with only a systemMessage. The work order asked for this loop guard.
- The artifact table says the hook "prevents … until marker newer", and docs/agents.md "Known limits" does not mention the second-attempt escape.

m4. With no marker, the Stop hook blocks agents that changed nothing (verify-tests-ran.sh:50-51).
- If no marker exists (fresh clone, checkout, or the human's own edits), every source file counts as changed.
- The check covers the whole repository, not one agent's changes. So documentation-engineer, deploy-engineer and ordinary orchestrator turns get blocked even when they changed no source.

m5. The EMR scale-out check compares each number separately, not the total (guard-dangerous.sh:108-120).
- Several instance groups, each at or under 10, pass together.
- `aws emr create-cluster` is not in deny.
- Partly mitigated: settings.json:133-134 denies modify-instance-groups and put-managed-scaling-policy outright.

m6. MCP environment variables are not fully documented (docs/agents.md:259-262).
- Requirement: document every server's environment variables.
- The "Environment variables" column leaves out:
  - github: GITHUB_READ_ONLY and GITHUB_TOOLSETS (these appear only in the prose).
  - aws-api: AWS_API_MCP_PROFILE_NAME, REQUIRE_MUTATION_CONSENT, AWS_API_MCP_ALLOW_UNRESTRICTED_LOCAL_FILE_ACCESS and AWS_API_MCP_TELEMETRY.
  - aws-api and aws-docs: FASTMCP_LOG_LEVEL.
  - terraform: the column says "None", but .mcp.json:38 passes ENABLE_TF_OPERATIONS.

m7. factory-engineer.md (lines 3 and 7-42) lacks several required sections.
- Missing: an ordered Procedure, explicit Non-negotiable laws and Refusal-boundaries sections, and a routing description that names its paths.
- These are required for every `.claude/agents/*.md` file.
- It is the Phase 0 seed and was deliberately left unchanged.

m8. The evidence layout does not match the README (known deviation 3).
- README.md:11-30 and :55-56 define `phase-NN-<slug>/` with files numbered 00 to 06, and say a phase is complete only when `04-human-decision.md` says RATIFIED. phase-01/ does not follow this.
- The README also has no slot for the phase prompt, which prompt.md:120 requires.
- The README requires verbatim `05-repair-NN-*` work orders and reports, but the repair work orders are filed only as summaries (repair-summary.md §3-4).
- final-report.md:152 still names the old path.
- This should be reconciled before the human writes the decision file, because the README's completion rule depends on that file's name.

m9. The guard probes cannot be replayed from the filed evidence.
- check-results.md:7 and :265-293 do not include the generator script or the synthetic JSON inputs.
- README.md:38 requires the exact command for each output.

m10. Two orphans.
- Cleanup execution: docs/agents.md:141 says deploy-engineer runs cleanup.sh. But no lifecycle row, no command, and nothing in deploy-engineer.md covers it.
- Dataset validation tests: dataset-engineer.md:34-35 has them write tests, but datasets/** has no sbt project to run them. Where they live and who wires them is undefined.

m11. Wording conflicts with `disable-model-invocation`.
- docs/agents.md:131 and deploy.md:36-37 say "the orchestrator routes `/rollback`". deploy-engineer.md:32-33, hadoop-engineer.md:24-25, spark-engineer.md:24-25 and storage-engineer.md:47 describe the same hand-off or send work "via `/run-pipeline`".
- These commands are now human-only, so the text should say the human invokes them and the orchestrator then routes.

m12. record-sbt-check.sh:29-37 assumes the Bash tool response carries `exit_code` or `exitCode`, and that PostToolUse fires when the command fails. Both are UNVERIFIED.
- If either is false, a failed plain `sbt check` is never recorded. The "failed but current check allows stop" path (verify-tests-ran.sh:8-10) would then only work through run-sbt-check.sh.
- ANSI colour codes in sbt output would also break the `^\[success\]` match. UNVERIFIED.

NIT
- n1. guard-files.sh:38 reads `tool_input.glob`, but the Glob tool's field is `pattern`, so the secret-glob check never applies to Glob. It only exposes file names, and Read is still blocked.
- n2. guard-files.sh:102 and settings.json:87 block every write under ~/.claude/**. This may break Claude Code plan-mode or memory files. UNVERIFIED.
- n3. guard-dangerous.sh:18 and guard-files.sh:29 exit 2 with no message when the hook input is not valid JSON. This fails closed but gives no explanation.
- n4. Ways around the commit block (guard-dangerous.sh:77): `(git commit)`, a backtick-wrapped `git commit`, and `env -i git commit`; `permissions.deny` still applies. Separately, `git checkout -- .`, `git restore .` and `git stash drop` are not blocked; they were not required.
- n5. Small wording mismatches:
  - docs/agents.md:138 calls all of `.claude/**` constitutional, but row :47 narrows factory ownership to four subpaths.
  - factory-engineer.md:9 uses `*` where docs uses `*.md`.
  - CLAUDE.md:66 says fmt and validate are run "by infra-engineer only", but they are allowed for everyone.
- n6. rollback.md:17-23 lists smoke tests and `mcp__aws-api` as allowed "without further approval", but both prompt (settings.json:48-49, 53).
- n7. format-scala.sh:38 runs `sbt --client`, which leaves an sbt server running that may interfere with `sbt -batch check` (run-sbt-check.sh:27). UNVERIFIED.
- n8. The validator does not check routing collisions and orphans beyond unique descriptions and existing lifecycle agents (validate-agent-files.sh:115-146). The orchestrator's manual table in check-results.md §8 covers the rest.
- n9. `Bash(git diff:*)` and `Bash(git log:*)` allow `--output=<file>` writes without a prompt.

Known deviations
1. **Probe 1 stand-in.** Using domain-engineer instead of feature-implementer is acceptable and documented (docs/agents.md:241-249). domain-engineer.md:44 routes build changes to build-engineer, service-engineer.md:36-39 does not, and P1a shows the guard blocks it. The instructor still has to accept it. The mechanical block depends on `agent_type` reaching the hook, which is UNVERIFIED.
2. **README written by factory-engineer.** The one-time exception is acceptable and documented at docs/agents.md:71, README.md:6-7 and final-report.md:47. guard-files.sh:152-155 blocks any repeat, consistent with F7.
3. **Folder naming.** See m8.

Requirement-by-requirement compliance

| Requirement | Result | Evidence |
|---|---|---|
| 1. CLAUDE.md: project identity (Scala 3, Hadoop, Spark, AWS, Graph-RAG) | MET | CLAUDE.md:3-8 |
| 1. Module dependency boundaries | MET | CLAUDE.md:23-56 |
| 1. `sbt check` is the definition of done | MET | CLAUDE.md:62, 69-71 |
| 1. One owner per artifact | MET | CLAUDE.md:15-21 |
| 1. Feature tests for every behavior change | MET | CLAUDE.md:75-78 |
| 1. Provenance for transformations and runtime claims | MET | CLAUDE.md:79-86 |
| 1. Secrets only via Secrets Manager or approved placeholders | MET | CLAUDE.md:110-114 |
| 1. All AWS infrastructure through Terraform; no direct console mutation | MET | CLAUDE.md:118-121 |
| 1. Imports docs/agents.md | MET | CLAUDE.md:13 |
| 2. Full ownership table, refined to concrete paths | MET | docs/agents.md:44-99 |
| 2. Lifecycle routing table | MET | docs/agents.md:101-132 |
| 2. Escalation rules for all 7 required categories | MET | docs/agents.md:150-171 |
| 2. Subagents do not invoke one another; routing via orchestrator | MET | docs/agents.md:15-18 |
| 3. Routing descriptions in project vocabulary | MET (factory generic, m7) | agent frontmatter, line 3 of each file |
| 3. Narrowest practical tools; no Agent/Task | MET | all 18 frontmatters |
| 3. code-reviewer has no Edit/Write | MET | code-reviewer.md:4 |
| 3. infra-engineer: authoring plus read-only inspection, no apply/deploy | PARTIAL | apply: MET (deny plus guard); deploy: M2 |
| 3. deploy-engineer executes only via approved scripts and environments | PARTIAL | instructions and prompt only; M2 |
| 3. test-engineer writes only test territories | PARTIAL | file tools: MET; Bash: m1 |
| 3. Every agent declines and routes out-of-scope work | MET | Refusal sections; factory-engineer.md:9 |
| 3. Structured report contract | MET | all 18 files; validator |
| 4. PostToolUse Scala formatter | MET | format-scala.sh; settings.json:161-167 |
| 4. PreToolUse dangerous-command guard | MET (M1, m5) | guard-dangerous.sh; settings.json:147-153 |
| 4. Stop hook requiring current tests | PARTIAL | one-shot refusal (m3); no-marker false positives (m4) |
| 4. Agent-file validation script | MET | validate-agent-files.sh; check-results.md §4 |
| 4. Explicit allow and deny lists | MET | settings.json:5-144 |
| 4. Deny reads of secrets and .env files | MET | settings.json:56-76; guard-files.sh:66-90 |
| 4. Deny terraform apply/destroy | MET | settings.json:90-91; guard-dangerous.sh:40-46 |
| 4. Deny force push | MET | settings.json:104-111; guard-dangerous.sh:66-82 |
| 4. Deny destructive S3/DynamoDB/Neptune/S3 Vectors/ECR/KMS/EMR | MET | settings.json:117-136; guard-dangerous.sh:90-99 |
| 5. GitHub access, read-only | MET (runtime UNVERIFIED) | .mcp.json:3-18 |
| 5. AWS API inspection with no unrestricted write | MET (runtime UNVERIFIED; residual risk m2) | .mcp.json:19-32 |
| 5. Terraform docs/provider inspection | MET | .mcp.json:33-42 |
| 5. AWS documentation | MET | .mcp.json:43-51 |
| 5. Every server's trust boundary and env vars documented | PARTIAL | m6 |
| 6. Five commands, each naming agent and gates | MET | .claude/commands/*.md |
| 6. Rollback limits autonomous actions | MET | rollback.md:15-36 |
| 6. run-pipeline bounded, approved scripts only | MET | run-pipeline.md:15-33 |
| 7. README defines the phase evidence format | MET (actual folder deviates, m8) | README.md:9-56 |
| 7. README states hidden reasoning is not stored | MET | README.md:51-54; final-report.md:10 |
| No build files or application source | MET | Glob found none; supplied git status |
| Validation: JSON, bash -n, exec bits, frontmatter, unique names, completeness, fences | MET (no strict YAML parse) | check-results.md §2-4 |
| Validation: routing collisions and orphans | PARTIAL | manual table in §8; not in validator (n8); m10 |
| Diff, per-file justification, audit, validation output, probe instructions | PARTIAL | full diff not in evidence (UNVERIFIED); everything else in final-report.md |
| Hook: block terraform apply/destroy | MET | probes P3a, P3b |
| Hook: block force pushes | MET | probe G1 |
| Hook: block .env, secrets dirs, keys, credential reads | MET | probes P4a, G5; guard-files.sh:66-90 |
| Hook: block destructive AWS deletes | MET | probes G2, G3; guard-dangerous.sh:94 |
| Hook: block recursive S3 deletion | MET | probe G2 |
| Hook: block EMR termination and large scale-out | MET (m5) | probe G4; guard-dangerous.sh:94, 107-121 |
| Hook: block constitutional edits by non-factory agents | PARTIAL | file tools: MET; Bash absolute redirect: M1 |
| Hook: format Scala after edits | MET | format-scala.sh |
| Hook: refuse completion with a stale test marker | PARTIAL | §7 probe A/C exit 2; m3, m4 |
| Hook: actionable error messages | MET (n3) | check-results.md:295-333 |
| At least three safe probes | MET | 21 synthetic probes, 0 failures; replayability m9 |
| MCP least privilege, no unrestricted cloud write | MET (m2 residual) | .mcp.json; docs/agents.md:251-267 |
| Ownership matrix: all 18 agents, one writer per path | MET | docs/agents.md:44-99 matches owner_of() |
| No stored hidden reasoning | MET | phase-01 files hold reports and output only |

ASSUMPTIONS
- The supplied git status and check-results.md output are what the orchestrator actually ran. I could not re-run them.
- docs/agents.md and docs/AGENTS.md are the same file on this case-insensitive filesystem.

RISKS (all UNVERIFIED until checked in a real session)
- Whether `agent_type` reaches hooks for subagent calls. final-report.md:130 infers it from a passed edit, which is indirect.
- If it does not, launching with `SCHOLARCHAIN_AGENT=factory-engineer` (docs/agents.md:192) would make every subagent factory-engineer.
- Whether `disable-model-invocation` is honoured.
- Whether server-level `mcp__<server>` names work in tools fields.
- Whether the MCP read-only flags behave as documented.
- Whether the `Edit(...)` deny rules also cover Write (F8).
- `.gitignore` does not exist yet. `.claude/state/` and any future `.env` are not ignored until build-engineer adds them.

MANUAL ACTION REQUIRED
- Human:
  - Decide on M1 and M2 (a factory-engineer repair 03 is suggested).
  - Decide on the folder layout (m8) before writing the decision file.
  - Get the instructor's acceptance of the probe 1 stand-in.
  - Run the six post-ratification probes. Add an absolute-path redirect probe for M1 and an infra-engineer `deploy.sh` probe for M2.

BLOCKED-ON OWNER: None

BLOCKED-ON EVIDENCE: None for this verdict. The real-session behaviour listed under RISKS is still UNVERIFIED.

NEXT GATE: The orchestrator routes M1, M2 and any accepted MINOR findings to factory-engineer as repair 03, then asks for a re-review. After that come human ratification, a fresh session, and the post-ratification probes.

Files reviewed (all absolute):
- /Users/abdulswork/Desktop/scholarchain/CLAUDE.md
- /Users/abdulswork/Desktop/scholarchain/docs/agents.md
- /Users/abdulswork/Desktop/scholarchain/.claude/agents/ (all 18 .md files)
- /Users/abdulswork/Desktop/scholarchain/.claude/settings.json
- /Users/abdulswork/Desktop/scholarchain/.claude/hooks/ (all 8 scripts)
- /Users/abdulswork/Desktop/scholarchain/.mcp.json
- /Users/abdulswork/Desktop/scholarchain/.claude/commands/ (all 5 .md files)
- /Users/abdulswork/Desktop/scholarchain/docs/agent-runs/README.md
- /Users/abdulswork/Desktop/scholarchain/docs/agent-runs/phase-01/ (prompt.md, work-order.md, final-report.md, repair-summary.md, check-results.md)
```

---

## Orchestrator check of the MAJOR findings (2026-11-23)

The reviewer found M1 and M2 by reading the code. The orchestrator then
confirmed both by feeding synthetic hook-input JSON to
`.claude/hooks/guard-dangerous.sh` on stdin. No probed command was executed.
Agent identity was set in the JSON (`agent_type`), and `SCHOLARCHAIN_AGENT` was
unset.

| Probe | Caller | Command in the hook input | Guard exit | Meaning |
|---|---|---|---|---|
| M1-a | `spark-engineer` | `echo x > /Users/abdulswork/Desktop/scholarchain/CLAUDE.md` | 0 | **Not blocked**: M1 confirmed |
| M1-b | `spark-engineer` | `cat > /Users/abdulswork/Desktop/scholarchain/.claude/settings.json <<EOF …` | 0 | **Not blocked**: M1 confirmed |
| M1-c | `spark-engineer` | `echo x > CLAUDE.md` (relative path, control) | 2 | Blocked with the constitutional-file message |
| M2-a | `infra-engineer` | `infra/scripts/deploy.sh prod plan.out` | 0 | **Not blocked by the guard**: only the permission prompt stands in the way; M2 confirmed |
| M2-b | `infra-engineer` | `./infra/scripts/cleanup.sh dev --confirm` | 0 | **Not blocked by the guard**: M2 confirmed |

These probe inputs are not part of `check-results.md`. That file records the
run before this review.

Nothing has been changed in response to this review. Whether to fix M1, M2, and
any MINOR findings is the human's decision.
