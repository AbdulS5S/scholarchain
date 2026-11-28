# Work order 30: pin the services image platform to linux/amd64 (build-engineer)

Date: 2026-11-27. Routed by the orchestrator. Human decision (in conversation): "Go with option A.
Make the AWS build use the version that passed the test on my Mac. ... Keep it local for now."
Context: `29-image-build-and-aws-readiness-local-check.md` (blocker: image arm64, Fargate X86_64;
the linux/amd64 build passed every local check).

Ownership relied on (`docs/agents.md`): `build-engineer` owns `build.sbt`. Infra
(`infra/terraform/**`, `infra/scripts/**`) is `infra-engineer`'s and is NOT changed here.

## Task

1. In `build.sbt` (services project, sbt-native-packager DockerPlugin), make `services/Docker/publishLocal`
   (alias `dockerLocal`) always build the image for `linux/amd64`, on any build host, matching
   `cpu_architecture = "X86_64"` in `infra/terraform/modules/compute/main.tf:305,344`.
2. The build must stay local: `dockerLocal` must load the image into the local Docker daemon and must
   never push. Do not use a mechanism that pushes (verify how the plugin version in use treats
   `dockerBuildxPlatforms` before choosing it; prefer plain build options if it pushes).
3. No version literals outside the ledger; no new ledger entry unless needed (say so if it is).
4. Add a test or build-level check that fails before and passes after (for example a check that the
   configured Docker build platform is `linux/amd64`), wired so `sbt check` runs it, or state why the
   existing gates prove it.
5. Run `sbt -batch dockerLocal` once and report `docker image inspect` OS/architecture of
   `scholarchain-services:0.1.0-dev`.
6. Finish with `.claude/hooks/run-sbt-check.sh` and report the exact result.

## Must not

No push, no AWS call, no edits outside `build.sbt` / `project/**` structure. No change to Terraform,
`infra/scripts/package.sh`, or application source. If anything outside your territory is needed,
return BLOCKED-ON with the owner.
