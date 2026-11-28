# Phase 14: package.sh image-selection fix, local test, and AWS steps (orchestrator)

Date: 2026-11-27. Base commit `bccf3f1` (uncommitted). Local only: no AWS call, push, ECR login, plan,
apply, or deploy. Human instruction: "Wait for me before deploying."

## Result: fix COMPLETE and tested locally; code review of work order 38 NOT YET RUN

| Step | Result | Evidence |
|---|---|---|
| Work order 38 to `infra-engineer` | COMPLETE: `package.sh` reads the exact alias from sbt (`services/Docker/dockerAlias` = `scholarchain-services:0.1.0-dev`), requires linux/amd64, tags that image ID, and checks that the new tag resolves to the same ID | `38-...-work-order.md`, `39-infra-agent-report.md` |
| Fail-before (agent) | Old selection logic picked a newer decoy image 5 of 5 times | `39-infra-agent-report.md` (decoy since removed) |
| Pass-after: `package.sh --allow-dirty` (no push), with the leftover `0.1.0-dev-amd64-localcheck` and the decoy present | exit 0; tagged `bccf3f17...-dirty` = `sha256:c1dda03d835b...` = `0.1.0-dev`; manifest records `source_alias`, `platform linux/amd64`, `digest null` | `02-command-output/39-package-sh-run.log.txt`, `39-package-manifest.json` |
| Orchestrator re-check of the live Docker store and manifest | Agrees with the report; `bash -n infra/scripts/package.sh` passes | listed in session; matches the files above |
| Fargate-shaped run of the packaged image `c1dda03d835b` (amd64, emulated) | PASS: local `/healthz` 200 and `/readyz` 200; aws mode config accepted, `/readyz` 503 with no network (expected); loader no-args exit 2 | `02-command-output/40-packaged-image-fargate-sim.txt` |

Note: package.sh rebuilt the image, so `0.1.0-dev` is now `c1dda03d835b`. `0153bdf8f79d` (records 32 and 33)
is historical. Not exercised: the failure branches (bad alias, missing alias, wrong platform, ID mismatch).
shellcheck is not installed. Open risk (agent): the `deploy.sh` package-reuse path (`deploy.sh:97-104`) does
not compare `local_image_id`; no reusable clean package exists today.

## What the human needs to do for AWS (in order; nothing below has been done)

Local machine state checked: terraform, aws, jq, curl present; shellcheck, timeout/gtimeout absent (scripts
fall back to a perl watchdog); `infra/terraform/envs/dev/backend.hcl` does NOT exist yet; no release records.

1. **Review and commit.** Have work order 38 (`package.sh`, `infra/scripts/README.md`) reviewed, then commit
   Phase 14. `deploy.sh` refuses a dirty tree and needs HEAD = the release record's `git_sha`.
2. **Decide the open items** (`08-phase-summary.md`, `16-orchestrator-cost-estimate.md`):
   - EMR Spark runtime: the Spark job needs Scala 2.13; EMR 7.x is Scala 2.12. This blocks the pipeline
     run, not the first API deploy.
   - Cost: idle dev is about 179 USD/month against the 50 USD budget (estimate). Run only during sessions
     and tear down with `cleanup.sh` (about 0.25 USD per hour of uptime).
   - Who runs the loader ECS task (no approved script exists).
   - The Terraform-apply credential (Phase 12 finding M3): until decided, apply runs with your credentials
     inside the `deploy-engineer` process.
3. **AWS account setup (you, once):** short-lived credentials (SSO); a read-only profile for
   `SCHOLARCHAIN_AWS_READONLY_PROFILE`; confirm `AWSServiceRoleForEMRCleanup` exists; run the bootstrap root
   (`infra/terraform/README.md` lines 37-42) and create `envs/dev/backend.hcl` from the example.
4. **Plan:** ask for `infra/scripts/plan.sh dev` (infra-engineer; prompts each run). Review the plan and
   `summary.json`, then the release record (`release_id`, `env`, `git_sha`, `plan_file`, `plan_sha256`).
5. **Deploy:** you invoke `/deploy`; `deploy-engineer` runs `deploy.sh dev` (packages and pushes the image
   to ECR and applies the approved plan), then `smoke-test.sh`. First deploy keeps `api_desired_count = 0`.
6. **After apply:** set the secret values in Secrets Manager yourself (`scholarchain/dev/llm-api-key`,
   `scholarchain/dev/api-keys.v1`). Terraform creates only empty containers. Never paste them into chat.
7. **To serve answers:** a pipeline run (`/run-pipeline`, needs step 2's EMR decision), a loader run, then set
   `workflow_run_id` and `api_desired_count = 1` and repeat plan, review, deploy.
