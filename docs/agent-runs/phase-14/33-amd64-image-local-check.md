# Phase 14: linux/amd64 services image, local check (orchestrator)

Date: 2026-11-27. Base commit `bccf3f1` (uncommitted). Host: Darwin arm64, Docker 29.9.3. Local only, at
the human's request: no AWS call, no push, no plan, apply, or deploy. Aws-mode containers ran with
`--network none`.

Human decision (in conversation): "Go with option A. Make the AWS build use the version that passed the
test on my Mac. Check it once and save the result in the Phase 14 folder. Keep it local for now."
Option A is defined in `29-image-build-and-aws-readiness-local-check.md`.

## Result: blocker from record 29 RESOLVED locally; code review NOT YET RUN

| Step | Result | Evidence |
|---|---|---|
| Work order 30 to `build-engineer` | COMPLETE: `dockerLocal` runs `docker build --force-rm -t scholarchain-services:0.1.0-dev --platform linux/amd64 .` (local load, no buildx push). New `checkImagePlatform` is part of `sbt check` | `30-build-platform-work-order.md`, `31-build-agent-report.md` |
| `sbt check` after the change | PASSED, seq 572, 619 passed, 0 failed (as reported by the agent from `.claude/state/sbt-check-last` and `.claude/.last-test-run`) | `31-build-agent-report.md` |
| Files changed since work order 30 was filed (orchestrator `find -newer`) | Only `build.sbt`, `project/ContainerImage.scala` (plus the sbt-written `.claude/.last-test-run`). The `scalafmtAll` run touched nothing else | command run in session; listed here |
| Image `scholarchain-services:0.1.0-dev` | `sha256:0153bdf8f79d...` linux **amd64**, user 10001:10001; matches Fargate `cpu_architecture = "X86_64"` | `02-command-output/32-amd64-image-fargate-sim.txt` |
| Fargate-shaped run (checks A to C of `26-fargate-sim.sh.txt`, under amd64 emulation) | PASS: local mode `/healthz` 200, `/readyz` 200, uid 10001, `MaxRAMPercentage=75.0`; aws mode config accepted, `/healthz` 200, `/readyz` 503 not_ready (no network, expected); loader with no args exit 2 | `02-command-output/32-amd64-image-fargate-sim.txt` |

## Still open

- Code review of work order 30 (`build.sbt` hunks, `project/ContainerImage.scala`) by `code-reviewer`: not run.
- Checks that need AWS (IAM, backend reachability, ECR push and scan, real Fargate start) remain on the
  gated deploy path; see record 29.
- Local-only leftover: `scholarchain-services:0.1.0-dev-amd64-localcheck` (record 27). It can be removed.
