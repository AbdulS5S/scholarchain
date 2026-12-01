# ScholarChain

ScholarChain is a Scala 3 pipeline for scholarly knowledge. Hadoop MapReduce normalizes raw
bibliographic datasets. Entity resolution merges duplicate works and authors. Spark builds and
analyzes a citation and authorship graph. Storage adapters load S3, Neptune, DynamoDB,
S3 Vectors, and optional OpenSearch. A Graph-RAG service answers questions and cites the
evidence path behind each claim. All infrastructure runs on AWS and is managed by Terraform
under [`infra/terraform/`](infra/terraform/README.md).

Project rules, module boundaries, and the ownership map are in [`CLAUDE.md`](CLAUDE.md) and
[`docs/agents.md`](docs/agents.md).

## Demo video

[Watch the ScholarChain demo](https://youtu.be/JB7a4PKJo8s)

## Documentation

Phase 17 documents. Each one cites its evidence and ends with a "Pending / not yet verified"
section.

| Document | Contents |
|---|---|
| [`docs/architecture.md`](docs/architecture.md) | Module graph, invariants, pipeline stages, AWS components |
| [`docs/data-lineage.md`](docs/data-lineage.md) | Datasets to Hadoop, entity resolution, Spark, storage, and RAG; provenance fields, run IDs, reject codes |
| [`docs/threat-model.md`](docs/threat-model.md) | Assets, trust boundaries, agent guards and their limits, prompt-injection handling, the session-token logging incident |
| [`docs/service-limits.md`](docs/service-limits.md) | Configured bounds with file and line references |
| [`docs/runbook.md`](docs/runbook.md) | Check, package, plan, deploy, smoke, pipeline, rollback, cleanup, incident |
| [`docs/demo-script.md`](docs/demo-script.md) | Local fixture demo (evidence exists) and the pending AWS API demo |
| [`docs/evaluation.md`](docs/evaluation.md) | Results, evidence from every phase, and the consolidated pending list |
| [`reports/final-report.md`](reports/final-report.md) | Final project report (human-owned) |
| [`docs/diagrams/`](docs/diagrams/) | Mermaid sources for the diagrams |

## Results: Experiment A on real DBLP data (FAILED / stopped run)

Experiment A ran once on AWS (dev, commit `2c8e73b`) over a 100,000-record slice of the
2026-11-01 DBLP release. **The run failed.** Hadoop completed; Spark was cancelled when the human
terminated the cluster after the run script's wait limit. Every number below is from the
generated results note
[`RESULTS.md`](experiments/results/derived/exp-a-hadoop-spark-baseline/20261130T222147Z-exp-a-dblp-1-2c8e73b56ea8/RESULTS.md),
which is derived from the immutable raw results under
[`experiments/results/raw/exp-a-hadoop-spark-baseline/`](experiments/results/raw/exp-a-hadoop-spark-baseline/).
Discussion and caveats are in
[`docs/evaluation.md`](docs/evaluation.md#experiment-a-on-real-dblp-data).

| Measurement | Result |
|---|---|
| Hadoop step | COMPLETED in 522.17 s |
| Hadoop input and rejects (`hadoop.dblp-extract`) | 100,000 read, 69,369 accepted, 30,631 rejected (`unsupported_record_type`); counter accounting held for all six jobs |
| Spark step | CANCELLED (cluster terminated). Partial output only; 0 task-failure lines in executor logs; driver log not in S3 and event log disabled, so job IDs are unknown |
| Run script | Exited 1: wait limit exceeded (`elapsed=2710s`, limit 2700 s) while the execution was RUNNING |
| Step Functions execution | FAILED, `PipelineFailed`, 4957.516 s |
| Capacity | At most 5 instances (script `approved=5`). Managed scaling added a task fleet; no scale-in observed |
| Estimated EMR compute cost | 1.4812 USD (6.1715 instance-hours). Rates UNVERIFIED; excludes EBS, S3, NAT, Step Functions, CloudWatch; not a billed amount |
| Hypothesis | Not evaluable end to end; refuted for the wait bound |

Single run, no variance estimate. The slice is the first records of the release, not a random
sample. Run record:
[`releases/pipeline-runs/dev-exp-a-dblp-1-20261130T204916Z-failed.md`](releases/pipeline-runs/dev-exp-a-dblp-1-20261130T204916Z-failed.md).

## Reproducing the agentic workflow

ScholarChain was built by one orchestrator (the main Claude Code session) and 18 subagents.
This section lists the files that define that workflow and the commands that check it.

### Agents and ownership

- [`CLAUDE.md`](CLAUDE.md) holds the project rules: module boundaries, commands, engineering
  rules, and architecture and security invariants. It imports the agent constitution.
- [`docs/agents.md`](docs/agents.md) is the agent constitution. Its artifact ownership map gives
  every path exactly one writer. It also sets lifecycle routing, human gates, escalation rules,
  and the known limits of mechanical enforcement.
- [`.claude/agents/`](.claude/agents/) holds the 18 agent definitions, one file per agent:
  `factory-engineer`, `build-engineer`, `dependency-updater`, `domain-engineer`,
  `dataset-engineer`, `hadoop-engineer`, `entity-resolution-engineer`, `spark-engineer`,
  `storage-engineer`, `rag-engineer`, `service-engineer`, `test-engineer`, `code-reviewer`,
  `infra-engineer`, `deploy-engineer`, `experiment-engineer`, `documentation-engineer`, and
  `incident-responder`.
- Subagents never invoke one another. All routing goes through the orchestrator. An agent that
  needs work outside its own paths stops and reports `BLOCKED-ON` with the owner's name.

### Hooks

The hooks are wired in [`.claude/settings.json`](.claude/settings.json), and the scripts are in
[`.claude/hooks/`](.claude/hooks/).

| Event | Hook | What it enforces |
|---|---|---|
| PreToolUse (Bash) | `guard-dangerous.sh` | Blocks Terraform apply and destroy, `git commit` and `git push`, destructive or mutating `aws` calls, secret reads, and EMR scale-out above the threshold. It also blocks Bash writes to constitutional files and to paths owned by another agent. It ties the approved `infra/scripts/` execution scripts to their executors, and only `infra-engineer` may run `terraform plan` |
| PreToolUse (Read, Write, Edit, MultiEdit, NotebookEdit, Grep, Glob) | `guard-files.sh` | Blocks secret-file reads, constitutional writes by any agent except `factory-engineer`, writes outside the agent's own paths, and edits to immutable raw results |
| PostToolUse (Write, Edit, MultiEdit) | `format-scala.sh` | Formats Scala after each write |
| PostToolUse (Bash) | `record-sbt-check.sh` | Records the result of a bare `sbt check` (best effort) |
| PostToolUse (Write, Edit, MultiEdit, NotebookEdit, Bash) | `mark-source-dirty.sh` | Marks the session or agent dirty after a build-source change |
| Stop, SubagentStop | `verify-tests-ran.sh` | Prevents a dirty session or agent from stopping until it records a completed `sbt check` |

`lib.sh` holds the shared helpers, including the `owner_of()` ownership map. `run-sbt-check.sh`
and `validate-agent-files.sh` are run by hand (see below). The limits of these hooks are listed
under "Mechanical enforcement and its limits" in [`docs/agents.md`](docs/agents.md).

### Human-only commands

[`.claude/commands/`](.claude/commands/) defines five slash commands. Three of them, `/deploy`,
`/rollback`, and `/run-pipeline`, set `disable-model-invocation: true`, so only the human can
start them. The orchestrator then sends the work order to `deploy-engineer` (deploy, pipeline
run) or `incident-responder` (rollback). `/experiment` and `/incident` send work to
`experiment-engineer` and `incident-responder`.

### How a phase runs

1. The orchestrator writes a work order that names the ownership rows it relies on. It sends
   the work order to the one agent that owns those paths.
2. That agent does the work and returns a report in the fixed contract (STATUS, OWNER, FILES,
   COMMANDS RUN, TEST RESULTS, and so on). A source change is not done until `sbt check`
   passes.
3. `code-reviewer`, which has no write tools, reviews the diff and returns a verdict.
4. The orchestrator sends each finding back to the owning agent as a repair work order. A
   re-review follows each repair.
5. The human records a decision. Agents never commit or push. The human commits in their own
   terminal.

### Where the evidence lives

The evidence format is defined in [`docs/agent-runs/README.md`](docs/agent-runs/README.md). The
recorded phases differ from that format in three ways:

- The folders are named `phase-NN` (for example
  [`docs/agent-runs/phase-11/`](docs/agent-runs/phase-11/)), not `phase-NN-<slug>`.
- The human decision is in `human-decision.md` in each phase folder (phases 01 to 14), not in
  `04-human-decision.md`.
- File names vary from phase to phase. Phase 01 uses `final-report.md` and `code-review.md`.
  Later phases use numbered files such as `00-…-work-order.md`, `…-agent-report.md`,
  `…-review-findings.md`, and `…-repair-NN-…`, plus a `02-command-output/` folder.

### Commands to reproduce the checks

```
.claude/hooks/validate-agent-files.sh   # constitution self-check (agents, hooks, commands, ownership, MCP)
.claude/hooks/run-sbt-check.sh          # runs `sbt check` and records PASSED, FAILED, or BLOCKED
sbt check                               # definition of done: format check, fatal-warning compile, all tests
infra/scripts/check.sh                  # every non-cloud gate, including the two commands above
```

- `validate-agent-files.sh` was replayed for this README on HEAD `2c8e73b`. It exited 0 with
  `RESULT: 0 failure(s)` (218 PASS lines). `infra/scripts/check.sh --help` was also replayed and
  exited 0.
- `run-sbt-check.sh`, `sbt check`, and the full `infra/scripts/check.sh` were not replayed for
  this README: a full sbt run did not fit the documentation time box. The most recent recorded
  `sbt check` result is in [`docs/evaluation.md`](docs/evaluation.md).
- The eight post-ratification probes are listed under "Post-ratification probes" in
  [`docs/agents.md`](docs/agents.md#post-ratification-probes). Run them in a fresh orchestrator
  session, and run the probes that write files in a disposable copy. Recorded probe output from
  Phase 1 is in [`docs/agent-runs/phase-01/probes/`](docs/agent-runs/phase-01/probes/).

## Reproduction and automation (Phase 13)

The scripts in [`infra/scripts/`](infra/scripts/README.md) are the supported way to validate,
package, and run the project. CI ([`.github/workflows/infra-ci.yml`](.github/workflows/infra-ci.yml))
calls `check.sh` and nothing else. The original Phase 13 prompt says `scripts/`; this repository
uses `infra/scripts/` instead, and the prompt's `run-bounded-pipeline.sh` is named
`infra/scripts/run-pipeline.sh`. The full contract for every script (environment variables,
outputs, timeouts, approval points) is in [`infra/scripts/README.md`](infra/scripts/README.md).

### Prerequisites

| Tool | Needed for |
|---|---|
| bash 3.2+, git, jq, perl, shasum or sha256sum | every script |
| JDK 17 and sbt (version pinned in [`project/build.properties`](project/build.properties)) | `check.sh`, `package.sh` |
| Terraform >= 1.10 (providers locked by the committed `.terraform.lock.hcl`) | `check.sh` (fmt and validate), every cloud script |
| shellcheck (optional) | `check.sh` gate `shellcheck`. Reported SKIPPED if missing; `--strict` makes that a failure |
| tfsec, checkov, or trivy (optional) | `check.sh` gate `terraform-scan`. Same rule as shellcheck |
| Docker (optional locally) | the services image in `package.sh`. Use `--skip-images` without it |
| AWS CLI v2 with short-lived credentials | cloud scripts only (Phase 14) |

### Local reproduction from a clean checkout

None of these commands needs AWS credentials or makes a cloud call.

```
infra/scripts/check.sh                       # every non-cloud gate; the definition of a clean checkout
infra/scripts/check.sh --strict              # fail instead of SKIPPED when shellcheck or a scanner is missing
infra/scripts/package.sh --skip-images       # Hadoop and Spark job jars + manifest, no Docker
infra/scripts/package.sh --skip-images --allow-dirty   # same from an uncommitted tree; tag <sha>-dirty
infra/scripts/run-experiment.sh experiments/manifests/<id>.json --approved-sha256 <sha256> --dry-run
infra/scripts/archive-evidence.sh local      # gather local evidence into one checksummed directory
```

- `check.sh` runs these gates in order: `agent-constitution`, `json-config`, `shell-syntax`,
  `shellcheck`, `sbt-check`, `terraform-fmt`, `terraform-validate`, `terraform-scan`.
  `--skip-sbt` is for the inner loop only. That run ends PARTIAL (exit 3) and never passes a gate.
- `package.sh` refuses a dirty tree unless you pass `--allow-dirty` (exit 5). It also refuses a
  missing Docker unless you pass `--skip-images` (exit 5). `deploy.sh` never accepts a dirty package.
- `run-experiment.sh` runs only manifests under `experiments/manifests/**` that carry a
  human-written `approval` object, with the same checksum passed as `--approved-sha256`.
  `--dry-run` validates the manifest and approval, then executes and writes nothing.
- Every output goes under `infra/plans/**` (git-ignored, see [`.gitignore`](.gitignore)).
  That covers `check/<utc>-<sha12>/`, `package/<tag>/`, and `evidence/<env>-<label>-<utc>-<sha12>/`.
  `SCHOLARCHAIN_OUT_DIR` or `--out-dir` overrides the location.
- Every script prints `SCHOLARCHAIN_STEP ... phase=begin|end` and a final
  `SCHOLARCHAIN_EXIT script=<s> code=<n>` line. `check.sh` also prints one
  `SCHOLARCHAIN_GATE gate=<g> result=PASS|FAIL|SKIPPED` line per gate.
- Exit codes: 0 success, 1 failure, 2 usage, 3 partial, 4 plan saved but needs approval for a
  stateful change, 5 refused precondition, 124 timeout. For the full table, see
  [Step markers and exit codes](infra/scripts/README.md#step-markers-and-exit-codes).

Every script prints its usage with `--help`. For scripts that take an environment argument,
`--help` goes first.

### Recorded Phase 13 results

Except for the committed-tree clone run, these runs used base commit `9a7a876` plus the uncommitted Phase 13 changes. The evidence is
under [`docs/agent-runs/phase-13/02-command-output/`](docs/agent-runs/phase-13/02-command-output/)
(`<out>` below), and the summary is in
[`docs/agent-runs/phase-13/08-phase-summary.md`](docs/agent-runs/phase-13/08-phase-summary.md).

| Command | Result | Evidence |
|---|---|---|
| `check.sh` in a fresh clone of commit `2b58c79` | PASS, exit 0, 0 changed paths (`dirty_paths=0`). sbt: 60 suites, 564 tests passed, 0 failed. Gates `shellcheck` and `terraform-scan` were SKIPPED because neither tool is installed | [`<out>/12-committed-clean-clone/check-sh-run.excerpt.txt`](docs/agent-runs/phase-13/02-command-output/12-committed-clean-clone/check-sh-run.excerpt.txt), [`<out>/12-committed-clean-clone/check-logs/summary.txt`](docs/agent-runs/phase-13/02-command-output/12-committed-clean-clone/check-logs/summary.txt), [`12-committed-clean-checkout-check.md`](docs/agent-runs/phase-13/12-committed-clean-checkout-check.md) |
| `check.sh` in an earlier clone with copied-in files (history) | PASS, exit 0. sbt: 60 suites, 564 tests passed, 0 failed. Gates `shellcheck` and `terraform-scan` were SKIPPED because neither tool is installed | [`<out>/09-check-sh-clean-clone.excerpt.txt`](docs/agent-runs/phase-13/02-command-output/09-check-sh-clean-clone.excerpt.txt), [`<out>/clean-clone-check-logs/summary.txt`](docs/agent-runs/phase-13/02-command-output/clean-clone-check-logs/summary.txt) |
| `check.sh` in the working tree | PASS, exit 0, same counts and the same two SKIPPED gates | [`<out>/03-check-sh-full.excerpt.txt`](docs/agent-runs/phase-13/02-command-output/03-check-sh-full.excerpt.txt), [`<out>/check-logs/summary.txt`](docs/agent-runs/phase-13/02-command-output/check-logs/summary.txt) |
| `package.sh --skip-images --allow-dirty` | exit 0. Both jars built with sha256 sums, tag `<sha>-dirty`, `image_step=SKIPPED` (no Docker) | [`<out>/07d-package-skip-images-allow-dirty.txt`](docs/agent-runs/phase-13/02-command-output/07d-package-skip-images-allow-dirty.txt) |
| `package.sh` refusals | exit 5 for Docker missing, exit 5 for a dirty tree, exit 2 for `--push-ecr` with `--allow-dirty` | [`07a`](docs/agent-runs/phase-13/02-command-output/07a-package-docker-missing.txt), [`07b`](docs/agent-runs/phase-13/02-command-output/07b-package-dirty-refused.txt), [`07c`](docs/agent-runs/phase-13/02-command-output/07c-package-push-with-dirty.txt) |
| `run-experiment.sh` | approved test fixture `--dry-run`: exit 0 (fixture approval, not a human approval). Refused with exit 5: outside `experiments/manifests/`, unapproved, wrong `--approved-sha256`, test root without `--dry-run`. No arguments: exit 2 | [`05c`](docs/agent-runs/phase-13/02-command-output/05c-run-experiment-approved-fixture-dryrun.txt), [`05a`](docs/agent-runs/phase-13/02-command-output/05a-run-experiment-outside-root.txt), [`05b`](docs/agent-runs/phase-13/02-command-output/05b-run-experiment-unapproved-dryrun.txt), [`05d`](docs/agent-runs/phase-13/02-command-output/05d-run-experiment-wrong-cli-sum.txt), [`05e`](docs/agent-runs/phase-13/02-command-output/05e-run-experiment-testroot-without-dryrun.txt), [`05f`](docs/agent-runs/phase-13/02-command-output/05f-run-experiment-no-args.txt) |
| `archive-evidence.sh local --label phase13-local` | exit 0, 65 files archived. CloudWatch export and upload were not requested (SKIPPED) | [`<out>/08c-archive-evidence-local.txt`](docs/agent-runs/phase-13/02-command-output/08c-archive-evidence-local.txt) |
| `plan.sh dev` | refused, exit 5 at the dirty-tree precondition (also, no `infra/terraform/envs/dev/backend.hcl` exists yet). No plan exists. The plan-summary logic was tested only against a fixture | [`06e`](docs/agent-runs/phase-13/02-command-output/06e-plan-dev-preconditions.txt), [`04`](docs/agent-runs/phase-13/02-command-output/04-plan-summary-harness.txt) |
| `bash -n` on every script and hook | all ok | [`<out>/10-bash-n-final.txt`](docs/agent-runs/phase-13/02-command-output/10-bash-n-final.txt) |

`check.sh` passed on a fresh clone of the committed Phase 13 tree, commit `2b58c79`, with 0
changed paths. The earlier clone run is kept as history: it was a git clone of `9a7a876` with
uncommitted files copied in, which is why its summary reports `dirty_paths=14`.

### Cloud scripts (deferred to Phase 14)

**None of these has been run.** Phase 13 made no plans against AWS, no applies, no deployments,
and no cloud runs. Deployment and all cloud execution are deferred to Phase 14.

> **Note added 2026-11-30 (Phase 17).** The text above is the Phase 13 record and is kept as
> written. Phase 14 and later phases ran these scripts against dev. Deployments: release records
> [`releases/records/`](releases/records/) (from `dev-5d661b8-001` to `dev-2c8e73b-001`) and
> deployment reports [`releases/deployments/`](releases/deployments/). Pipeline runs `sample-1`
> to `sample-1g`, of which only `sample-1g` succeeded, one failed loader run, and the failed
> Experiment A run `exp-a-dblp-1`:
> [`releases/pipeline-runs/`](releases/pipeline-runs/). One cleanup, `dev-cleanup-001`
> (178 resources, 2026-11-29), after which dev was redeployed:
> [record](releases/records/dev-cleanup-001.yaml). `rollback.sh` has not been run. The latest
> archived smoke run, for `dev-2c8e73b-001`, passed 23 checks and failed `api-readyz`
> (healthy_targets=0), with the API HTTP query skipped
> ([`dev-2c8e73b-001-smoke.json`](releases/deployments/dev-2c8e73b-001-smoke.json)). See
> [`docs/runbook.md`](docs/runbook.md) and [`docs/evaluation.md`](docs/evaluation.md).

| Script | Purpose | Who runs it | Human approval point |
|---|---|---|---|
| `plan.sh <dev\|prod> [--destroy]` | Saved Terraform plan, checksum, and `summary.json`. Never applies | `infra-engineer` | Each run prompts. The human reviews the plan and writes the release record |
| `deploy.sh <dev\|prod> --plan <file.tfplan> --release-record <record>` | Applies the exact approved plan and deploys | `deploy-engineer` only (guard-bound), via `/deploy` | Release record matches git SHA and plan checksum; permission prompt |
| `smoke-test.sh <dev\|prod> [--expect-sha <sha>] [--api-url <url>] [--api-key-file <path>] [--question "<text>"]` | Read-only infrastructure checks and a bounded API query | `deploy-engineer` or `incident-responder` (guard-bound) | Permission prompt |
| `run-pipeline.sh <dev\|prod> --run-label <label> --input-prefix raw/<...> --max-instances <n> [--wait-seconds <s>]` | One bounded EMR pipeline run | `deploy-engineer` only (guard-bound), via `/run-pipeline` | Human approves environment and `--max-instances` |
| `cleanup.sh dev --plan <...-destroy.tfplan> --release-record <r> [--list-only \| --confirm-destroy dev --expect-resource-count <n> --evidence-archive <dir>]` | Teardown of dev from a destroy plan | `deploy-engineer` only (guard-bound) | Human approval names `dev` and lists every resource from `--list-only` |
| `rollback.sh <dev\|prod> --to-release <record> --confirm <release_id>` | Points the api ECS service at a previous release. No Terraform, no data changes | `incident-responder` only (guard-bound), via `/rollback` | Human approves the target release |

### Pending

> **Note added 2026-11-30 (Phase 17).** This list is the Phase 13 record and is kept as written.
> Since then, Phase 14 bootstrapped the backend, planned, wrote release records, built and
> deployed images, ran smoke tests and bounded pipeline runs, and ran one approved cleanup (see
> the note under "Cloud scripts" above and [`releases/`](releases/)). Items still open, such as a
> passing API smoke query and cleanup of the current dev stack, are tracked in the pending list in
> [`docs/evaluation.md`](docs/evaluation.md#pending).

Phase 14 (needs AWS):

1. Bootstrap the state bucket and `infra/terraform/envs/dev/backend.hcl`. Then run `plan.sh dev`
   and archive the plan checksum.
2. The human writes the release record.
3. Install Docker and build the image. Then run `deploy.sh` through `/deploy`.
4. Run `smoke-test.sh` against a live API with a real collaboration question.
5. Run `run-pipeline.sh` for a bounded pipeline. This is also blocked on `hadoop-engineer` for an
   S3-capable EMR entrypoint.
6. Run `archive-evidence.sh dev --cloudwatch`, with optional upload.
7. Run `cleanup.sh dev --list-only`, then the human-approved cleanup.

Local (no AWS):

- Install shellcheck and one of tfsec, checkov, or trivy. Then run `infra/scripts/check.sh --strict`.
- Install Docker and run `infra/scripts/package.sh` without `--skip-images`.
- Code review of the Phase 13 diff.
