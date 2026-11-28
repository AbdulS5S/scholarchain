# Work order 34: review of work order 30 (code-reviewer)

Date: 2026-11-27. Routed by the orchestrator. Human request (in conversation): "Check the Docker build
changes and save the review in the Phase 14 folder. The tests already passed. I'll commit after the review."

## Scope

The work order 30 diff only (pin the services image platform to linux/amd64):

- `build.sbt`: the hunks listed in `31-build-agent-report.md` (header comment, `checkImagePlatform` key,
  `dockerBuildOptions ++= Seq("--platform", ContainerImage.platform)` in the services settings, the
  `checkImagePlatform` task in the root settings, and `checkImagePlatform` in the `check` alias).
  Other uncommitted `build.sbt` changes belong to earlier Phase 14 work orders and were approved in
  re-review 23; they are out of scope unless this diff interacts with them.
- `project/ContainerImage.scala` (new).

## Inputs

`30-build-platform-work-order.md`, `31-build-agent-report.md`, `29-image-build-and-aws-readiness-local-check.md`,
`33-amd64-image-local-check.md`, `02-command-output/32-amd64-image-fargate-sim.txt`,
`infra/terraform/modules/compute/main.tf` (runtime_platform), `infra/scripts/package.sh` (how the image is
built and pushed), `project/plugins.sbt`, `project/Versions.scala`.

## Check

Correctness (does `dockerLocal` always build linux/amd64 and never push; does `checkImagePlatform` really
fail before and pass after, and cover both setting scopes); ownership (only `build-engineer` paths);
no literal versions outside the ledger; the `sbt check` alias and the definition of done; interaction with
`infra/scripts/package.sh`; evidence in the report matches the filed command output.

The tests are reported PASSED (seq 572, 619 passed, 0 failed). Return a verified verdict (APPROVE,
CHANGES-REQUESTED, or BLOCKED-ON) and findings with file and line.
