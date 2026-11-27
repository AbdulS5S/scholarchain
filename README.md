# ScholarChain

ScholarChain is a Scala 3 pipeline for scholarly knowledge. Hadoop MapReduce normalizes raw
bibliographic datasets. Entity resolution merges duplicate works and authors. Spark builds and
analyzes a citation and authorship graph. Storage adapters load S3, Neptune, DynamoDB,
S3 Vectors, and optional OpenSearch. A Graph-RAG service answers questions and cites the
evidence path behind each claim. All infrastructure runs on AWS and is managed by Terraform
under [`infra/terraform/`](infra/terraform/README.md).

Project rules, module boundaries, and the ownership map are in [`CLAUDE.md`](CLAUDE.md) and
[`docs/agents.md`](docs/agents.md).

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

| Script | Purpose | Who runs it | Human approval point |
|---|---|---|---|
| `plan.sh <dev\|prod> [--destroy]` | Saved Terraform plan, checksum, and `summary.json`. Never applies | `infra-engineer` | Each run prompts. The human reviews the plan and writes the release record |
| `deploy.sh <dev\|prod> --plan <file.tfplan> --release-record <record>` | Applies the exact approved plan and deploys | `deploy-engineer` only (guard-bound), via `/deploy` | Release record matches git SHA and plan checksum; permission prompt |
| `smoke-test.sh <dev\|prod> [--expect-sha <sha>] [--api-url <url>] [--api-key-file <path>] [--question "<text>"]` | Read-only infrastructure checks and a bounded API query | `deploy-engineer` or `incident-responder` (guard-bound) | Permission prompt |
| `run-pipeline.sh <dev\|prod> --run-label <label> --input-prefix raw/<...> --max-instances <n> [--wait-seconds <s>]` | One bounded EMR pipeline run | `deploy-engineer` only (guard-bound), via `/run-pipeline` | Human approves environment and `--max-instances` |
| `cleanup.sh dev --plan <...-destroy.tfplan> --release-record <r> [--list-only \| --confirm-destroy dev --expect-resource-count <n> --evidence-archive <dir>]` | Teardown of dev from a destroy plan | `deploy-engineer` only (guard-bound) | Human approval names `dev` and lists every resource from `--list-only` |
| `rollback.sh <dev\|prod> --to-release <record> --confirm <release_id>` | Points the api ECS service at a previous release. No Terraform, no data changes | `incident-responder` only (guard-bound), via `/rollback` | Human approves the target release |

### Pending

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
