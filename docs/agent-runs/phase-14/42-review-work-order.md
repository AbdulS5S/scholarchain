# Work order 42: review of work order 38 (code-reviewer)

Date: 2026-11-27. Routed by the orchestrator. Human request (in conversation): "Review just the fix that picks
the right Docker image. Use the test result we already have and save the review in the Phase 14 folder. I'll
commit if it's approved."

## Scope

Only the work order 38 diff:

- `infra/scripts/package.sh`: the build-image step (alias read from sbt `services/Docker/dockerAlias`,
  platform check, tag by image ID, ID re-check), the header comment, and the manifest fields
  `source_alias` and `platform`.
- `infra/scripts/README.md`: only the two hunks listed in `39-infra-agent-report.md` (the image-selection
  paragraph and the manifest row). Other uncommitted README changes are earlier Phase 14 work, out of scope.

Out of scope: the `deploy.sh` package-reuse risk (noted by the agent), the rest of Phase 14.

## Evidence to use (no new runs)

`39-infra-agent-report.md` (fail-before with decoy, 5 of 5), `02-command-output/39-package-sh-run.log.txt`,
`02-command-output/39-package-manifest.json`, `02-command-output/40-packaged-image-fargate-sim.txt`,
`41-image-selection-fix-and-aws-steps.md`, and review finding 1 in `35-review-findings.md`.

## Check

Correctness of the selection (exact image, independent of listing order and other tags; fail-closed paths),
robustness of reading the alias from sbt output, interaction with `deploy.sh` callers of package.sh and with
`--push-ecr`, the manifest contract (`package-manifest.v1` additive fields), shell safety (quoting, `set -e`
behavior), ownership (`infra/**` only), and that the evidence supports the claims. Verdict: APPROVE,
CHANGES-REQUESTED, or BLOCKED-ON, with findings at file:line.
