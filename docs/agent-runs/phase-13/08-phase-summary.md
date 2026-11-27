# Phase 13 summary (orchestrator)

Date: 2026-11-26. Base commit `9a7a876`; all changes uncommitted in the working tree. Nothing planned against AWS,
applied, deployed, or run in the cloud. No mutating AWS calls.

## Status: local scope COMPLETE; cloud gates PENDING; code review NOT YET RUN

Location/name mapping (constitution): prompt `scripts/` → `infra/scripts/` (root `scripts/` is unowned);
`run-bounded-pipeline.sh` → `infra/scripts/run-pipeline.sh` (guard-bound to deploy-engineer).

| Gate (prompt.md) | Result | Evidence |
|---|---|---|
| Clean checkout runs all non-cloud validation via the documented script | PASS: `check.sh` exit 0 in a fresh clone (60 suites, 564 tests passed, 0 failed); shellcheck and Terraform security scan SKIPPED (not installed) | `02-command-output/09-check-sh-clean-clone.excerpt.txt` (+ `.gz` full), `clean-clone-check-logs/` |
| Same in working tree | PASS, same counts | `03-check-sh-full.excerpt.txt`, `check-logs/summary.txt` |
| Terraform fmt + validate (stack, bootstrap) | PASS | `check-logs/terraform-fmt.log`, `terraform-validate.log` |
| Terraform planning reproducible, checksum archived | NOT RUN: no backend.hcl, no credentials. Plan-summary logic tested against a fixture only | `04-plan-summary-harness.txt`, `06a`–`06e` |
| Deployment cannot proceed without human approval | Refusal logic present (dirty tree, release record/checksum mismatch → exit 5; guard binds to deploy-engineer); not executed | `infra/scripts/deploy.sh`, `10-bash-n-final.txt` |
| Smoke tests exercise a real bounded collaboration query | NOT RUN: needs a running api in AWS | — |
| Experiments only from approved manifests | PASS (local refusal and dry-run cases) | `05a`–`05g` |
| Packaging with SHA-derived tags and checksums | PASS for jars (`--skip-images --allow-dirty`); images SKIPPED (no Docker) | `07a`–`07d` |
| Evidence archive | PASS local (65 files); CloudWatch/upload SKIPPED | `08a`–`08c` |
| README reproduction uses same scripts | PENDING: route to documentation-engineer (input: "What the root README should say" in `infra/scripts/README.md`) | — |

Large sbt logs were gzipped by the orchestrator (`*.gz`, full content) with `*.excerpt.txt` (first 40 / last 120
lines) beside them. `clean-clone/` (a full working copy) was not filed, as the agent advised.

## What still needs AWS
1. Bootstrap state bucket + `infra/terraform/envs/dev/backend.hcl`; then `plan.sh dev` (infra-engineer, read-only role) → real plan, summary, checksum.
2. Human writes the release record; Docker installed; `deploy.sh` via `/deploy` (deploy-engineer).
3. `smoke-test.sh` against a running api (desired count > 0, aws runtime mode, network path, API key file, a real researcher question).
4. `run-pipeline.sh` (also BLOCKED-ON hadoop-engineer: S3-capable EMR entrypoint, from Phase 12).
5. `archive-evidence.sh dev --cloudwatch` and optional upload.
6. `cleanup.sh dev --list-only`, then human-approved cleanup.

## Open items for the human
- Install shellcheck and a scanner (tfsec/checkov/trivy), run `infra/scripts/check.sh --strict`.
- Optional constitutional follow-up (factory-engineer): guard-bind `run-experiment.sh` and add it to `permissions.ask`.
- Decide whether to route the diff to code-reviewer before committing.
- Human decision record (human only, e.g. `09-human-decision.md`).
