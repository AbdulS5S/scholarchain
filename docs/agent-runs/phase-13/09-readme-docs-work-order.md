# Phase 13 work order 09: documentation-engineer (root README: Phase 13 commands)

Date: 2026-11-26. Routed by: orchestrator. Agent: `documentation-engineer`. Base commit: `9a7a876` (Phase 13 changes uncommitted).

## Human request (verbatim)
"Update the main README with the Phase 13 commands and how to run them. Use the test results we already have and list
what's still pending. Leave deployment for Phase 14. I'll check it and commit."

## Ownership
Write only `README.md`. Do not edit `infra/**`, `docs/agent-runs/**`, or anything else; if a fix is needed elsewhere,
report BLOCKED-ON with the owner.

## Inputs (read these)
- `infra/scripts/README.md`, especially "What the root README should say" (authoritative command lines, env vars by name,
  exit codes, approval points).
- `docs/agent-runs/phase-13/01-infra-agent-report.md` and `08-phase-summary.md` (recorded results).
- `docs/agent-runs/phase-13/02-command-output/` (raw output; cite paths). Every number in the README must come from
  these files: e.g. check.sh PASS exit 0, 60 suites / 564 passed / 0 failed, shellcheck and terraform-scan SKIPPED,
  package.sh jars built with images SKIPPED (no Docker), archive-evidence local 65 files. Verify against the files; do not invent.
- The current `README.md` (keep its structure; add or update a reproduction / automation section).

## Content
1. Prerequisites (JDK 17, sbt, Terraform 1.10.x, jq, perl; optional shellcheck, tfsec/checkov/trivy, Docker, AWS CLI).
2. Local reproduction from a clean checkout using the same scripts: `infra/scripts/check.sh` (and `--strict`),
   `package.sh --skip-images [--allow-dirty]`, `run-experiment.sh ... --dry-run`, `archive-evidence.sh local`.
   Where outputs land (`infra/plans/**`, git-ignored), exit codes, step markers.
3. Recorded Phase 13 results with evidence paths, stating clearly what was SKIPPED and why.
4. Cloud scripts (`plan.sh`, `deploy.sh`, `smoke-test.sh`, `run-pipeline.sh`, `cleanup.sh`, `rollback.sh`): one short
   reference table (purpose, who runs it, human approval point). State that deployment and all cloud execution are
   deferred to Phase 14 and none has been run. Do not write step-by-step deploy instructions.
5. Pending list: AWS items (backend + `plan.sh dev` and archived plan checksum, release record, deploy, smoke test
   against a live API, bounded pipeline + hadoop S3 entrypoint, CloudWatch export/upload, cleanup) → Phase 14; local
   items (install shellcheck + a scanner and run `check.sh --strict`; Docker for images; code review of the Phase 13 diff).
Concise. No secrets, no account IDs. Note that `scripts/` in the original prompt maps to `infra/scripts/`.

## Gate
Every link resolves to an existing file (check them). Every command shown matches the script's actual `--help`/usage
(replay `--help` where it is safe and offline). Report what you verified.
