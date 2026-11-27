# Phase 13 infra-engineer final report (copied verbatim by the orchestrator)

STATUS: COMPLETE. All local, non-cloud work is done and tested. Everything that needs AWS is listed under "What still needs AWS" at the end.

OWNER: infra-engineer

WORK ORDER: docs/agent-runs/phase-13/00-infra-work-order.md (reproducibility automation scripts). I wrote nothing under docs/agent-runs/**.

FILES CREATED
- /Users/abdulswork/Desktop/scholarchain/infra/scripts/check.sh
- /Users/abdulswork/Desktop/scholarchain/infra/scripts/package.sh
- /Users/abdulswork/Desktop/scholarchain/infra/scripts/run-experiment.sh
- /Users/abdulswork/Desktop/scholarchain/infra/scripts/archive-evidence.sh
- /Users/abdulswork/Desktop/scholarchain/infra/scripts/README.md (command lines, env vars by name, prerequisites, approval points, evidence outputs, exit codes, rollback behavior, and what the root README should say)

FILES MODIFIED
- infra/scripts/lib.sh
  - Step begin/end markers and a `SCHOLARCHAIN_EXIT` line.
  - Shared exit codes: 0 ok, 1 fail, 2 usage, 3 partial, 4 plan gate, 5 refused, 124 timeout.
  - `sc_with_timeout`: uses timeout or gtimeout when present, otherwise a perl fork/TERM/KILL watchdog. A plain perl alarm is not used because terraform (Go) ignores SIGALRM.
  - `sc_aws_read` is bounded and retried 3 times. `sc_aws_mutate` is bounded and sent once, with AWS_MAX_ATTEMPTS=1. `sc_aws_wait` is bounded.
  - Terraform steps are bounded, except apply: it is never killed and uses -lock-timeout=5m.
  - The plan summary now also lists IAM/security addresses and stateful addresses.
  - Reviewer items: n1 (`rm || true` in the EXIT trap) and r1 (wording softened). m-a and m-e were already fixed in Phase 12; their behavior is unchanged.
- infra/scripts/plan.sh: `--help`. Preconditions are checked before any Terraform call: clean tree, backend.hcl, and account via a read-only `sts get-caller-identity`. Writes `<plan>.tfplan.summary.json` (plan-summary.v1: plan file, sha256, git SHA, account, Region, add/change/destroy/replace counts, IAM, stateful, safety reductions). Plan uses -lock-timeout. It never applies.
- infra/scripts/deploy.sh: builds through package.sh and verifies the jar sums. Refuses with exit 5 on a dirty tree or on any record/checksum mismatch. Reviewer item m-c fixed: desired count now comes from describe-services. All AWS calls are bounded. Writes `infra/plans/<env>/deployments/<release_id>.json` (image digest, task-definition revision, jar sums, plan checksum).
- infra/scripts/smoke-test.sh: new API checks (healthz, readyz, a bounded collaboration query that must return at least one evidenced claim, an evidence fetch for that claim, an idempotency replay, and expected 401 and 400 error paths). They need `--api-url`, `--api-key-file` and `--question`. The key is sent with `curl -H @file` and never printed. If the API checks cannot run, the result is PARTIAL (exit 3), which never passes a gate.
- infra/scripts/run-pipeline.sh: records a dataset snapshot (object count, bytes, listing sha256, datasets/manifest.yaml sha256), execution ARN, EMR cluster id, configuration and output locations in `infra/plans/<env>/pipeline-runs/<name>.json`. AWS calls are bounded. StartExecution is never retried.
- infra/scripts/cleanup.sh:
  - New `--list-only` mode.
  - A real run requires `--evidence-archive <dir>`, an archive-evidence.sh dev archive whose SHA256SUMS verifies.
  - Prints the preserved paths: the bootstrap state, infra/plans, releases, docs, and raw results.
  - Refusals now exit 5.
- infra/scripts/rollback.sh: bounded AWS calls; the single update-service call is never retried; `--help`; refusals exit 5.
- infra/terraform/README.md: r1 wording fix only.
- .github/workflows/infra-ci.yml: now one job that runs `infra/scripts/check.sh` (JDK 17, sbt, terraform 1.10.5), uploads the gate logs, and uses no credentials or OIDC. Action tags are still not pinned to SHAs (existing review item).

Location and names: the prompt's `scripts/` maps to `infra/scripts/`, and its `run-bounded-pipeline.sh` maps to `run-pipeline.sh`, as the work order specified. No wrapper bypasses the guard binding. Local outputs go under the git-ignored `infra/plans/` (`check/`, `package/`, `experiments/`, `evidence/`, `<env>/deployments/`, `<env>/pipeline-runs/`); `SCHOLARCHAIN_OUT_DIR` overrides it. No .gitignore change was needed.

PER-SCRIPT COMMAND LINES (full detail in infra/scripts/README.md)
- `check.sh [--strict] [--skip-sbt] [--out-dir d]`
- `package.sh [--allow-dirty] [--skip-images] [--out-dir d] [--push-ecr <repo-url>]`
- `plan.sh <dev|prod> [--destroy]`
- `deploy.sh <env> --plan f --release-record r`
- `smoke-test.sh <env> [--expect-sha s] [--api-url u] [--api-key-file f] [--question q]`
- `run-pipeline.sh <env> --run-label l --input-prefix raw/... --max-instances n [--wait-seconds s]`
- `run-experiment.sh experiments/manifests/<id>.json --approved-sha256 <sha> [--dry-run]`
- `archive-evidence.sh <local|dev|prod> [--label] [--out-dir] [--release-record] [--cloudwatch --since t] [--upload p --confirm-upload p]`
- `rollback.sh <env> --to-release r --confirm <release_id>`
- `cleanup.sh dev --plan f --release-record r [--list-only | --confirm-destroy dev --expect-resource-count n --evidence-archive d]`

ENV VARS (by name; none is a secret): AWS_PROFILE, AWS_REGION and the standard credential chain; SCHOLARCHAIN_OUT_DIR, SCHOLARCHAIN_AWS_TIMEOUT, SCHOLARCHAIN_AWS_WAIT_TIMEOUT, SCHOLARCHAIN_TF_TIMEOUT, SCHOLARCHAIN_CHECK_SBT_TIMEOUT, SCHOLARCHAIN_CHECK_TF_TIMEOUT, SCHOLARCHAIN_PACKAGE_SBT_TIMEOUT, SCHOLARCHAIN_SMOKE_HTTP_TIMEOUT, SCHOLARCHAIN_MAX_EMR_INSTANCES, and SC_EXPERIMENT_MANIFEST_ROOT (honored only with --dry-run, for testing).

HUMAN APPROVAL POINTS
1. Plan review, then the human writes the release record (env, git_sha, plan_file, plan_sha256, release_id, approved_stateful_changes).
2. Deploy: the record must match HEAD and the plan checksum; deploy-engineer only; permission prompt.
3. Pipeline: the human approves the environment and the --max-instances bound.
4. Experiment: the human writes the manifest's `approval` object, including `manifest_sha256 = jq -S -c 'del(.approval)' | shasum -a 256`, and passes the same sum as `--approved-sha256`.
5. Evidence upload: `--confirm-upload` must repeat the prefix, and the prefix must contain `/evidence/`.
6. Rollback: `--confirm <release_id>`; incident-responder only.
7. Cleanup: approval built from the `--list-only` output, plus the confirmation flags and a verified evidence archive.

ROLLBACK BEHAVIOR: rollback.sh repoints only the api ECS service to an existing ACTIVE task-definition revision for the target SHA. It runs no Terraform and deletes no data. Terraform shows drift until a forward release. deploy.sh never rolls back by itself: it stops and reports. A failed pipeline leaves no cluster, because the state machine terminates it.

COMMANDS RUN
- bash -n on all scripts and hooks.
- check.sh end to end, twice: once in the working tree and once in a fresh git clone of HEAD with my infra changes copied in.
- A harness for sc_plan_summary with terraform show stubbed by a fixture (no Terraform run).
- A test of the timeout helper and the step markers.
- run-experiment.sh: refusal and dry-run cases.
- plan.sh: usage and precondition paths. It stopped before any Terraform call because the tree is dirty.
- package.sh: refusal paths, then `package.sh --skip-images --allow-dirty`.
- archive-evidence.sh: refusal paths and a local run.

I did not run deploy.sh, smoke-test.sh, run-pipeline.sh, rollback.sh or cleanup.sh (bash -n only). I ran no terraform plan or apply and no mutating aws call.

TEST RESULTS (exact)
- check.sh, working tree: SCHOLARCHAIN_CHECK_RESULT=PASS, exit 0, failed=0, skipped=2. agent-constitution, json-config, shell-syntax, sbt-check, terraform-fmt and terraform-validate PASS. shellcheck SKIPPED (not installed). terraform-scan SKIPPED (no tfsec, checkov or trivy).
  - sbt check: markTestRun suites=60, passed=564, failed=0, git_head 9a7a876, total 376 s.
  - Contract and schema validation are the `testOnly *ContractSuite` step of `sbt check`: core LabelId, EvidenceIdV2, Serialization, TextNormalization, Validation, Config, StableId and StageRecords contract suites; storage StorageContractSuite; services ContractSuite; datasets DatasetManifestContractSuite. All tests then run again.
- check.sh, clean clone: PASS, exit 0, same gates, suites=60, passed=564, 04:36:38Z to 04:45:23Z.
- check.sh modified no tracked file. Terraform init used a temporary TF_DATA_DIR and -lockfile=readonly, so the lock files are unchanged.
- run-experiment.sh: manifest outside experiments/manifests → 5; unapproved manifest (even in dry run) → 5; approved fixture in dry run → 0 (VALID, nothing executed); wrong `--approved-sha256` → 5; test root without --dry-run → 5; no arguments → 2.
- plan.sh: no arguments → 2; bad environment → 2; `prod --destroy` → 2; `plan.sh dev` → 5 (dirty tree refused before any Terraform call); --help → 0.
- package.sh: Docker missing without --skip-images → 5; dirty tree without --allow-dirty → 5; --push-ecr with --allow-dirty → 2. `--skip-images --allow-dirty` → 0. It built both jars (hadoop sha256 a81d0e79..., spark 1dd9ddfd...), recorded image_step=SKIPPED, and wrote the manifest to infra/plans/package/9a7a876...-dirty/.
- archive-evidence.sh: no arguments → 2; upload without confirmation → 5; local run → 0, 65 files (63 test reports, 2 package files); other sections SKIPPED with reasons.
- sc_plan_summary harness: PASS (add=1 change=3 destroy=1 replace=1 iam_security=3 stateful_actions=2), temp_files_left=0.
- Timeout helper: a 30 s sleep under a 2 s bound returned 124; exit codes pass through.

VALIDATION RESULTS: terraform fmt -check and validate PASS for stack and bootstrap. bash -n PASS on all 11 scripts and all hooks. Security scan and shellcheck were NOT run (tools absent; reported SKIPPED). No build source changed, so no run-sbt-check.sh record is needed.

EVIDENCE FILES TO FILE in 02-command-output/ (under /var/folders/9v/bnx1kqvx3flgmdqyvt80p0n00000gq/T/phase13-out/). Each records command, cwd, commit, tree state, output and exit code:
- 01-bash-n-all.txt
- 02-lib-timeout-and-markers.txt
- 03-check-sh-full.txt and check-logs/ (per-gate logs and summary.txt)
- 04-plan-summary-harness.txt
- 05a through 05g (run-experiment)
- 06a through 06e (plan.sh)
- 07a through 07d (package.sh)
- 08a through 08c (archive-evidence)
- 09-check-sh-clean-clone.txt and clean-clone-check-logs/
- 10-bash-n-final.txt (final bash -n plus sha256 of every delivered script)
- manifests/ (test fixtures; the "approved" fixture is a test fixture, not a human approval)

Do not file clean-clone/: it is a full working copy with target/ directories. Local ignored outputs are also in /Users/abdulswork/Desktop/scholarchain/infra/plans/package/ and /Users/abdulswork/Desktop/scholarchain/infra/plans/evidence/.

ASSUMPTIONS
- The run-pipeline cluster id is parsed from Step Functions task output. If it is absent the record says "unknown".
- The smoke-test response field names (claims[].evidenceIds, queryId, schema, the Idempotent-Replayed header) were read from modules/services source.
- Runner images for the CI workflow have shellcheck preinstalled.

RISKS
- The cloud paths of deploy, smoke, pipeline, rollback, cleanup and plan are syntax-checked only; none has been executed.
- No security scan or shellcheck has ever run on these scripts.
- `chmod -R a-w` on raw experiment results can surprise later tooling.
- The evidence default location (infra/plans/) is shared with plans. A dedicated ignored path would need a build-engineer .gitignore change; this is optional.
- run-experiment.sh is not guard-bound to experiment-engineer and is not in permissions.ask; factory-engineer may want to add both.
- I could not send the 5-minute progress update: subagents have no mid-run channel.

MANUAL ACTION REQUIRED
1. Install shellcheck and a scanner (tfsec, checkov or trivy), then run `infra/scripts/check.sh --strict`.
2. Review and commit.
3. documentation-engineer updates the root README from the "What the root README should say" section of infra/scripts/README.md.

What still needs AWS (cannot be done on the Mac):
- backend.hcl, then `plan.sh dev` with a read-only role, so a real plan and its archived checksum exist.
- The release record, then deploy.sh with Docker installed.
- smoke-test.sh against a running api. This needs api_desired_count > 0, the runtime aws mode, a tunnel or public ALB, an API key file, and a real researcher in `--question`.
- run-pipeline.sh, which also needs a Hadoop S3 entrypoint (BLOCKED-ON hadoop-engineer, from Phase 12).
- `archive-evidence.sh --cloudwatch` and its upload.
- `cleanup.sh --list-only`, then the approved cleanup.

BLOCKED-ON OWNER: None for this work order. The cloud execution steps belong to deploy-engineer and the human.

BLOCKED-ON EVIDENCE: None for local scope. Still missing for the cloud gates: a real dev plan with its summary and checksum, scan and shellcheck output, and smoke-test PASS output.

NEXT GATE: The orchestrator files the outputs and routes the diff to code-reviewer. The human then reviews and commits, and installs shellcheck and a scanner for `check.sh --strict`. After that, infra-engineer runs `plan.sh dev` once a backend and read-only credentials exist, followed by human plan approval.
