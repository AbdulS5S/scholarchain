# ScholarChain runbook

Written 2026-11-30 for commit `2c8e73b`. For each operation: who runs it, the human gate, and the
exact usage. Script usage lines are from [`infra/scripts/README.md`](../infra/scripts/README.md)
("Commands") and were checked against each script's `--help` output (replay below). Routing and
gates come from [`docs/agents.md`](agents.md) and [`.claude/commands/`](../.claude/commands/).

Agents never commit, push, run `terraform apply`, or run `terraform destroy` directly. The human
commits in their own terminal.

## Summary

| Operation | Who runs it | Human gate | Usage |
|---|---|---|---|
| Check | anyone, CI | none (definition of done) | `infra/scripts/check.sh [--strict] [--skip-sbt] [--out-dir <dir>]`; `.claude/hooks/run-sbt-check.sh` |
| Package | anyone (local) | none | `infra/scripts/package.sh [--allow-dirty] [--skip-images] [--out-dir <dir>] [--push-ecr <repo-url>]` |
| Plan | `infra-engineer` only | permission prompt on each run; the human reviews the plan and approves the release record | `infra/scripts/plan.sh <dev\|prod> [--destroy]` |
| Deploy | `deploy-engineer` only, after the human invokes `/deploy` | human approval naming env, release id, commit, plan checksum; permission prompt | `infra/scripts/deploy.sh <dev\|prod> --plan <file.tfplan> --release-record <record>` |
| Smoke | `deploy-engineer` or `incident-responder` | permission prompt | `infra/scripts/smoke-test.sh <dev\|prod> [--expect-sha <sha>] [--api-url <url>] [--api-key-file <path>] [--question "<text>"]` |
| Pipeline run | `deploy-engineer` only, after the human invokes `/run-pipeline` | human approves env and `--max-instances`; permission prompt | `infra/scripts/run-pipeline.sh <dev\|prod> --run-label <label> --input-prefix raw/<...> --max-instances <n> [--wait-seconds <s>]` |
| Load | no approved script; the human started the recorded loader task from their own terminal | human decision on who runs it ([`infra/scripts/README.md`](../infra/scripts/README.md) "After a pipeline run" step 3) | one ECS task with command `load --spark-out <spark_out> --run-id <runId>` |
| Experiment | `experiment-engineer` (`/experiment`) | human writes the manifest `approval` object; same checksum on the command line | `infra/scripts/run-experiment.sh experiments/manifests/<id>.json --approved-sha256 <sha> [--dry-run]` |
| Evidence archive | anyone (local); `deploy-engineer` for upload | `--confirm-upload` must repeat the prefix | `infra/scripts/archive-evidence.sh <local\|dev\|prod> [--label <l>] [--release-record <r>] [--cloudwatch --since <utc>] [--upload <s3> --confirm-upload <s3>]` |
| Rollback | `incident-responder` only, after the human invokes `/rollback` | human approval naming env, target release, incident id; permission prompt | `infra/scripts/rollback.sh <dev\|prod> --to-release <record> --confirm <release_id>` |
| Cleanup | `deploy-engineer` only | human approval naming `dev` and listing every resource from `--list-only`; permission prompt | `infra/scripts/cleanup.sh dev --plan <...-destroy.tfplan> --release-record <r> [--list-only \| --confirm-destroy dev --expect-resource-count <n> --evidence-archive <dir>]` |
| Incident | `incident-responder` (`/incident`) | human decides on recovery | read-only diagnosis; writes `docs/incidents/YYYY-MM-DD-<slug>/report.md` ([`incident.md`](../.claude/commands/incident.md)) |

The executor bindings for `deploy.sh`, `run-pipeline.sh`, `cleanup.sh`, `rollback.sh`, and
`smoke-test.sh` are enforced by `.claude/hooks/guard-dangerous.sh` ([`docs/agents.md`](agents.md),
"Authority boundaries and human gates"). `/deploy`, `/rollback`, and `/run-pipeline` are
human-only commands (`disable-model-invocation: true`).

## Procedures

### Check

```
infra/scripts/check.sh            # gates: agent-constitution, json-config, shell-syntax, shellcheck,
                                  # sbt-check, terraform-fmt, terraform-validate, terraform-scan
.claude/hooks/run-sbt-check.sh    # sbt check, recorded as PASSED, FAILED, or BLOCKED
```

Exit codes: 0 success, 1 failure, 2 usage, 3 partial, 4 plan needs stateful approval, 5 refused,
124 timeout ([`infra/scripts/README.md`](../infra/scripts/README.md#step-markers-and-exit-codes)).

### Plan, release record, deploy

1. `infra-engineer` runs `infra/scripts/plan.sh dev`. Output: saved plan, `.sha256`,
   `.summary.json` under `infra/plans/dev/` (git-ignored).
2. `code-reviewer` reviews the plan. The human approves the exact plan name and SHA-256.
3. `deploy-engineer` writes the release record under `releases/records/` from that approval.
4. The human invokes `/deploy`. Gates ([`deploy.md`](../.claude/commands/deploy.md)): clean tree,
   `HEAD` equals the approved commit, `sbt check` passed on it, `deploy.sh`, `smoke-test.sh`, and
   `rollback.sh` pass `bash -n`, previous release identified as the rollback target.
5. `deploy-engineer` runs `deploy.sh`, then `smoke-test.sh`, and writes
   `releases/deployments/<release_id>.json`. If smoke fails it stops; it does not roll back.

Example: [`releases/records/dev-2c8e73b-001.yaml`](../releases/records/dev-2c8e73b-001.yaml),
its [deployment report](../releases/deployments/dev-2c8e73b-001.json), and its
[smoke record](../releases/deployments/dev-2c8e73b-001-smoke.json) (smoke FAILED on `api-readyz`;
the agent stopped and did not roll back).

### Pipeline run and load

1. The human approves environment, input, `--max-instances`, and wait bound, then invokes
   `/run-pipeline`.
2. `deploy-engineer` runs, for example (recorded invocation for `sample-1g`):
   `infra/scripts/run-pipeline.sh dev --run-label sample-1g --input-prefix raw/sample-1/ --max-instances 5 --wait-seconds 3600`
   ([record](../releases/pipeline-runs/dev-sample-1g-20261130T030108Z-succeeded.md)).
   Experiment A used `--run-label exp-a-dblp-1 --input-prefix raw/exp-a-dblp-2026-11-01/ --max-instances 5 --wait-seconds 2700`.
   When the wait limit is exceeded, the script exits 1 and writes no pipeline-run record, and the
   execution may still be running; `deploy-engineer` wrote a wait record from the log
   ([wait record](../releases/pipeline-runs/exp-a-dblp-1-2c8e73b56ea8-wait-exceeded.json),
   [run record](../releases/pipeline-runs/dev-exp-a-dblp-1-20261130T204916Z-failed.md)).
   In that run the human then terminated the EMR cluster from their own terminal.
3. Load with one ECS loader task as described in
   [`infra/scripts/README.md`](../infra/scripts/README.md) ("After a pipeline run"). Then set
   `workflow_run_id` and `api_desired_count` through plan, review, and deploy.

### Rollback

`rollback.sh` changes only the api ECS service's task definition, to an existing revision of a
prior release. It runs no Terraform and deletes no data
([`infra/scripts/README.md`](../infra/scripts/README.md), "Rollback behavior"). Limits on
autonomous action are in [`rollback.md`](../.claude/commands/rollback.md). No rollback has been
run; no record exists under `releases/` or `docs/incidents/`.

### Cleanup

1. `infra-engineer` runs `infra/scripts/plan.sh dev --destroy`.
2. `deploy-engineer` runs `cleanup.sh ... --list-only`; the human approves the printed list.
3. `deploy-engineer` runs `cleanup.sh` with `--confirm-destroy dev`, the exact
   `--expect-resource-count`, and `--evidence-archive`.

Recorded example: `dev-cleanup-001` destroyed 178 resources of the `7ef88b7` stack on 2026-11-29
([record](../releases/records/dev-cleanup-001.yaml),
[report](../releases/deployments/dev-cleanup-001.json)). Dev was redeployed afterwards
(`dev-142e955-001` onward).

## Command replay

Run on 2026-11-30 in this worktree (HEAD `2c8e73b`), with `bash`:

| Command | Exit |
|---|---|
| `infra/scripts/check.sh --help` | 0 |
| `infra/scripts/package.sh --help` | 0 |
| `infra/scripts/plan.sh --help` | 0 |
| `infra/scripts/deploy.sh --help` | 0 |
| `infra/scripts/smoke-test.sh --help` | 0 |
| `infra/scripts/run-pipeline.sh --help` | 0 |
| `infra/scripts/rollback.sh --help` | 0 |
| `infra/scripts/cleanup.sh --help` | 0 |
| `infra/scripts/run-experiment.sh --help` | 0 |
| `infra/scripts/archive-evidence.sh --help` | 0 |

Each `--help` usage line matched the usage in the table above, and the `Usage:` comment at the
top of each script (`deploy.sh` line 6, `smoke-test.sh` line 5, `run-pipeline.sh` line 6,
`rollback.sh` line 5, `cleanup.sh` line 7) says the same. Note: during Phase 17 a gap was found
in the guard's executor binding for the guard-bound infra scripts (`deploy.sh`, `smoke-test.sh`,
`run-pipeline.sh`, `rollback.sh`, `cleanup.sh`). Only usage text was printed and nothing changed.
The gap was reported to the human for a `factory-engineer` fix. Until it is fixed, read each
script's `Usage:` comment instead of running guard-bound scripts.

Not replayed: every command that runs sbt (sbt is not on the PATH of the documentation agent's
shell; `sbt` exited 127) and every cloud command (cloud actions are not a documentation task and
need human approval).

## Pending / not yet verified

- **Command-file argument forms differ from the scripts.** [`run-pipeline.md`](../.claude/commands/run-pipeline.md)
  shows `run-pipeline.sh <environment> <dataset-sample-id> --max-records <n> --max-instances <n> --timeout <minutes> [--stages ...]`,
  and gate 4 names `datasets/manifest.yaml`; the script accepts `--run-label`, `--input-prefix`,
  `--max-instances`, `--wait-seconds`, and the manifest file is `datasets/dataset-manifest.yaml`.
  [`deploy.md`](../.claude/commands/deploy.md) shows `deploy.sh <environment> <approved-plan-path>`;
  the script requires `--plan` and `--release-record`. The scripts' own usage is shown above.
  Owner of the command files: `factory-engineer`.
- **Loader.** No approved script runs the loader; the recorded run was started by the human.
- **Rollback and incident** procedures have never been exercised.
- **Current dev stack.** The latest archived deployment is `dev-2c8e73b-001`. The earlier
  `dev-43d14bf-001` record says "dev stays up for Phase 15; no cleanup without separate
  approval". No cleanup record exists after `dev-2c8e73b-001`; cleanup of the current stack is
  pending a human decision.
- **Smoke failure decision.** `dev-2c8e73b-001` failed `api-readyz` and was not rolled back;
  `/incident` or `/rollback` (target `dev-846afd8-001`) is pending a human decision
  ([pipeline run record](../releases/pipeline-runs/dev-exp-a-dblp-1-20261130T204916Z-failed.md),
  "Release context").
