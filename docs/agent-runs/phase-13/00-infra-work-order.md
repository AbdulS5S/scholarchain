# Phase 13 work order 00: infra-engineer (reproducibility automation scripts)

Date: 2026-11-26. Routed by: orchestrator. Agent: `infra-engineer`. Base commit: `9a7a876` (clean tree).
Requirements: `docs/agent-runs/phase-13/prompt.md` (the human's Phase 13 prompt, verbatim). Read it in full.

## Ownership and boundaries (docs/agents.md)
- Write only under `infra/**` (`infra/scripts/**`, `infra/terraform/**`, `infra/policies/**`) and optionally `.github/workflows/**`.
- Location resolution: the prompt says `scripts/` "or equivalent commands". A root `scripts/` matches no row of the
  ownership map (unowned), so the authoritative interface is `infra/scripts/` (same resolution as Phase 12).
- Name resolution: the guard binds `deploy.sh`, `run-pipeline.sh`, `cleanup.sh` to `deploy-engineer`, `rollback.sh`
  to `incident-responder`, `smoke-test.sh` to both. Keep those names. The prompt's `run-bounded-pipeline.sh` is
  `infra/scripts/run-pipeline.sh`. Do not create a differently named wrapper that would bypass the guard binding.
- Never run `terraform apply`/`destroy`/`import`/state mutation, any guard-bound execution script, or mutating `aws`.
  `terraform plan` against a real backend needs credentials and a backend that do not exist; do not attempt it.
- No secret values anywhere, including command output.

## Work
Existing from Phase 12: `lib.sh`, `plan.sh`, `deploy.sh`, `smoke-test.sh`, `run-pipeline.sh`, `cleanup.sh`, `rollback.sh`,
`.github/workflows/infra-ci.yml`. Read them and the Phase 12 review findings (`docs/agent-runs/phase-12/04-review-findings.md`,
`07-rereview-findings.md`, `13-review-recheck-findings.md`) first.

Create:
1. `infra/scripts/check.sh` — all non-cloud gates, nonzero on any failure: `.claude/hooks/validate-agent-files.sh`;
   JSON validity of `.claude/settings.json` and `.mcp.json` (read only); `bash -n` on `.claude/hooks/*.sh` and
   `infra/scripts/*.sh`; `sbt scalafmtCheckAll`, `sbt Test/compile`, `sbt test` (or the `sbt check` alias if it covers
   these; contract/schema validation = the core contract tests and `datasets` validation tests that `sbt check` runs;
   say exactly which suites cover them); shellcheck if installed (report SKIPPED otherwise, but do not fail silently:
   make a `--strict` flag that fails when an optional tool is missing); `terraform fmt -check -recursive` and
   `terraform init -backend=false` + `validate` for `stack` and `bootstrap`. Must work from a clean checkout; write
   nothing in the repo except generated, gitignored output (put any terraform init artifacts / logs under an ignored
   path or a temp dir — check `.gitignore`, which build-engineer owns; report BLOCKED-ON build-engineer if a new ignore is needed).
2. `infra/scripts/package.sh` — build Hadoop and Spark assembly/jar artifacts and service images; tag = git commit SHA;
   refuse a dirty tree unless `--allow-dirty` (tag then marked `-dirty`); write a manifest with sha256 checksums. Docker
   is not installed on this Mac: the image step must fail clearly or be skippable with an explicit flag, never pretend.
   Push to ECR only with an explicit flag (and that is an AWS mutation: keep it out of local testing).
3. `infra/scripts/run-experiment.sh` — run only approved manifests under `experiments/manifests/**` (define and document
   the approval mechanism, e.g. an `approved: true` field plus checksum recorded by the human); record commit SHA,
   resource limits, start/end times, Region, metric locations; never edit raw results.
4. `infra/scripts/archive-evidence.sh` — gather test reports, plan checksum, image digests, run manifests, selected
   CloudWatch metric exports (read-only, optional when no credentials), experiment outputs, and release metadata into a
   versioned local directory (gitignored) or an approved S3 prefix (upload only with explicit flag).
Finalize existing scripts against the prompt: plan.sh records plan file, checksum, commit SHA, account, Region, and a
summary of add/change/destroy, IAM, and stateful actions, never applies; deploy.sh refuses dirty tree, requires the
approved plan checksum, records image digests and revisions; smoke-test.sh covers health, readiness, a bounded
collaboration query, evidence fetch for one returned claim, idempotency, and one expected error path; run-pipeline.sh
records dataset snapshot, run IDs, config, output locations; cleanup.sh lists targets, requires confirmation, preserves
state/logs/reports. Address Phase 12 reviewer minors m-a, m-e if cheap.
All scripts: `set -euo pipefail`, greppable step markers (e.g. `==> STEP name` / `<== STEP name status=...`), explicit
documented exit codes, timeouts on cloud calls (no GNU `timeout` on this Mac: provide a portable fallback in lib.sh),
retries only on idempotent reads. Optionally update `.github/workflows/` to call `infra/scripts/check.sh`.
Add `infra/scripts/README.md` documenting command lines, env vars by name, prerequisites, approval points, evidence
outputs, exit codes, and rollback behavior. (Root `README.md` reproduction steps belong to documentation-engineer; list
what it should say.)

## Local testing (on the human's Mac; terraform present, sbt present, docker and shellcheck absent, no AWS creds assumed)
Run and save full output (command, cwd, commit, exit code, stdout/stderr) under `/tmp` or `$TMPDIR` and give the paths in
your report; the orchestrator files them in `docs/agent-runs/phase-13/02-command-output/`. Run: `bash -n` on all scripts;
`check.sh` end to end; `package.sh --skip-images --allow-dirty` (or equivalent); `run-experiment.sh` against an
unapproved manifest (must refuse) and in a dry-run mode; `archive-evidence.sh` locally; `--help`/dry-run or
precondition-failure paths of `plan.sh` (only if it is not blocked for you; it runs terraform plan — stop before that).
Do NOT run deploy.sh, run-pipeline.sh, cleanup.sh, smoke-test.sh, rollback.sh (guard-bound); `bash -n` them only.
You must finish with `.claude/hooks/run-sbt-check.sh` recorded if any build source changed (it should not).

## Report
Report-contract fields, plus: files changed; per-script command lines and env vars by name; human approval points;
evidence generated; rollback behavior; exact local results (PASS/FAIL/SKIPPED with reasons); what still needs AWS.
