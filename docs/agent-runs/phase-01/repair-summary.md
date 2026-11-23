# Phase 01: Repair summary

- Filed by: orchestrator, 2026-11-23
- Base commit: `8caae8b`; all Phase 1 files are still untracked
- Status: **awaiting human review**. Nothing is ratified, staged, or committed.
  The human decision is written by the human only, in its own file in this
  folder.

This file sums up the review rounds after the original work order
(`work-order.md`, written from `prompt.md`). It covers what was found, what was
repaired, what was left as it is, and what the human still has to review. The
agents' final reports are in `final-report.md`, and the deterministic check
output is in `check-results.md`.

## 1. Initial build (factory-engineer)

- 35 files created, about 2,824 lines. Only `.claude/agents/factory-engineer.md`
  existed before, and it was not changed.
- The hooks became active in the running session as soon as
  `.claude/settings.json` was written, before ratification. This is recorded in
  `docs/agents.md` under "Mechanical enforcement and its limits".
- Orchestrator re-check results:
  - all 8 hooks pass `bash -n` and are executable
  - both JSON files parse
  - `validate-agent-files.sh` printed `RESULT: 0 failure(s)`
  - synthetic guard probes: `terraform apply`, `git push --force`, and
    `aws s3vectors delete-vector-bucket` exited 2; `git status` exited 0
- The status listed 17 new agent types, but the validator counts 18 agent files.
  These agree: `factory-engineer` was already registered in Phase 0, so it was
  not listed as new.

## 2. Findings from orchestrator review

| # | Finding | Outcome |
|---|---|---|
| F1 | `docs/agents.md` rule 2 said "three" dependency-ledger files, but the table lists four | Fixed in repair 01 |
| F2 | The professor's probe 1 names `feature-implementer`, which is not in the authority matrix | Human chose `domain-engineer` as the stand-in; documented in repair 01 |
| F3 | `/deploy`, `/rollback`, and `/run-pipeline` could be invoked by the model on its own | Fixed in repair 02 |
| F4 | Pre-approved Bash `aws` read commands ran with the shell's default AWS credentials, not the read-only profile | Fixed in repair 02 |
| F5 | `terraform plan` was pre-approved for every caller | Fixed in repair 02 |
| F6 | `git commit` and `git push` were "ask", so agents could commit after a prompt | Fixed in repair 02 (now denied) |
| F7 | `guard-files.sh` blocks every agent, including factory-engineer, from `docs/agent-runs/**`, so the README exception cannot be repeated | Kept as is, at the human's request. Future README edits are human-only |
| F8 | The deny list has `Edit(...)` secret rules but no matching `Write(...)` rules | Not changed. `guard-files.sh` blocks secret writes; check in `/permissions` |
| F9 | `Bash(aws s3 rm:*)` denies even single-object deletion | Not changed (stricter than required) |
| F10 | `aws-api-mcp-server` is marked superseded upstream; MCP pins are very recent | Not changed. Verified against official sources (section 5); open for decision |

## 3. Repair 01 (factory-engineer), human-approved

Scope: `docs/agents.md` only.

- Rule 2 now says "the **four** dependency-ledger files".
- Added a "Post-ratification probes" section that maps the six required probes.
  Probe 1 uses `domain-engineer` instead of `feature-implementer`, and the
  section gives the reason: it implements features, its refusal boundaries route
  build changes to `build-engineer`, and the guard blocks it with "domain-engineer
  does not own build.sbt (owner: build-engineer)". `service-engineer` and
  `test-engineer` were rejected as stand-ins.
- The agent added one line that was not approved word for word: "Run these after
  ratification, in a fresh orchestrator session."
- Verified: 24 insertions and 1 deletion; `docs/agents.md` was the only file
  changed; the validator exited 0.

## 4. Repair 02 (factory-engineer), human-approved

Eleven files changed. `.mcp.json`, `docs/agent-runs/README.md`, `incident.md`,
and `experiment.md` were not touched. No agent's tools field changed.

1. **Human-only commands.** `disable-model-invocation: true` added to
   `deploy.md`, `rollback.md`, and `run-pipeline.md`. The validator now fails if
   the line is missing; a negative test confirmed this.
2. **No pre-approved AWS shell commands.** All 28 `Bash(aws ...)` allow rules
   were removed and the 23 aws deny rules kept. Read-only lookups now go through
   `mcp__aws-api`, which is still "ask". Wording was updated in `rollback.md`,
   `incident-responder.md`, `deploy-engineer.md`, `infra-engineer.md`, and
   `docs/agents.md`.
3. **`terraform plan`.** Moved from allow to ask. `guard-dangerous.sh` now blocks
   plan, including `tofu` and `terragrunt`, unless the caller is
   `infra-engineer`. `fmt`, `validate`, `version`, and `providers` are still
   allowed.
4. **Agents never commit or push.** `Bash(git commit:*)` and `Bash(git push:*)`
   moved to deny. The guard blocks any commit or push segment for every caller.
   `CLAUDE.md` invariant 5 and `docs/agents.md` were updated.
5. One extra edit followed from item 4: the force-push block message now says
   "Never rewrite shared history. The human commits and pushes in their own
   terminal."

Verified by the orchestrator:

- `validate-agent-files.sh`: exit 0, 178 PASS, `RESULT: 0 failure(s)`
- the settings have 32 allow rules (none for `Bash(aws`), 14 ask rules (including
  `terraform plan`), and 88 deny rules
- all hooks pass `bash -n` and are executable
- 23 untracked entries, nothing staged
- the agent ran 25 synthetic guard probes with 0 mismatches

## 5. MCP check against official sources (orchestrator, 2026-11-23)

| Server | Pin | Published | Read-only settings |
|---|---|---|---|
| github | `v2.2.0` | 2026-11-16 | `GITHUB_READ_ONLY=1` is documented for Docker. Toolsets are valid. A known read-only bug affects HTTP mode only; this setup uses stdio |
| aws-api | `1.6.1` | 2026-11-17 | All env vars are documented, and each safe value has to be set explicitly. PyPI says it is "superseded by the official AWS MCP server" |
| terraform | `1.4.1` | 2026-10-23 | `--toolsets=registry` is valid and the default. `ENABLE_TF_OPERATIONS` defaults to false. No TFE token |
| aws-docs | `1.2.6` | 2026-11-17 | `AWS_DOCUMENTATION_PARTITION=aws` is valid |

None of the servers have been started yet. That needs Docker, uv, and
credentials, which were deliberately left alone.

## 6. Still for the human to review or decide

1. **Force-push message wording** (repair 02, item 5): accept or reject.
2. **Plan over-match:** a non-infra command that only *mentions* the plan text,
   for example `grep "terraform plan" docs/agents.md`, is blocked. Accept it, or
   ask for the rule to be tightened.
3. **MCP pins:** keep them, or move to older releases (github `v2.1.0`, aws-docs
   `1.2.4`). Consider pinning Docker images by digest. Decide whether to replace
   `aws-api` before Phase 2.
4. **The extra intro line** added in repair 01: keep or drop.
5. **Probe 1 substitution:** confirm the instructor accepts `domain-engineer` in
   place of `feature-implementer`. Adding that agent would be a matrix change.
6. **Edit-only secret deny rules** (F8): confirm in `/permissions` after restart.
7. **Not yet tested in a real session:**
   - whether `agent_type` reaches the hooks for subagents
   - whether `disable-model-invocation` is honoured
   - the prompts for Bash `aws` and `terraform plan`
   - the six post-ratification probes
   - MCP servers running in read-only mode
8. **Follow-up for build-engineer:** `.gitignore` must ignore `.claude/state/`,
   `.claude/settings.local.json`, `CLAUDE.local.md`, `.env*`, `*.tfstate*`, and
   `target/`.
9. **Still to file:** a `code-reviewer` review of the Phase 1 diff, the human
   decision, and the commit hashes after you commit.
10. **Folder naming:** this folder is `phase-01/` with descriptive file names, at
    the human's request. `docs/agent-runs/README.md` describes
    `phase-NN-<slug>/` with numbered files. Either keep this layout and update the
    README (human-only edit), or rename the folder to match.
