# Phase 14: services image build and local AWS-readiness check (orchestrator)

Date: 2026-11-27. Base commit `bccf3f1` (Phase 14 changes uncommitted). Host: Darwin arm64
(Apple silicon), Docker 29.9.3. Done on the human's Mac only, at the human's request:
**no AWS call, no push, no plan, apply, or deploy.** Every aws-mode container ran with
`--network none`, so it could not reach AWS. No source file changed.

## Result: NOT READY FOR AWS (one blocker); the app itself behaves correctly

| # | Check | Result | Evidence |
|---|---|---|---|
| 1 | `sbt -batch dockerLocal` builds `scholarchain-services:0.1.0-dev` | PASS (exit 0) | `02-command-output/24-docker-local-build.txt` |
| 2 | Image CPU architecture matches the Fargate task definitions | **FAIL**: image `linux/arm64`; api and loader tasks are `cpu_architecture = "X86_64"` (`infra/terraform/modules/compute/main.tf:305`, `:344`) | `02-command-output/25-image-platform-vs-fargate.txt` |
| 3 | Fargate-shaped run, local mode (read-only root fs, user 10001:10001, writable `/tmp` only, 2048 MiB, 1 CPU, 0.0.0.0:8080) | PASS: `/healthz` 200, `/readyz` 200, runs as uid 10001, JVM has `-XX:MaxRAMPercentage=75.0 -XX:+ExitOnOutOfMemoryError` | `26-fargate-sim-arm64.txt` (script: `26-fargate-sim.sh.txt`) |
| 4 | aws mode with the full Terraform `runtime_environment` + `api_environment` key set (dummy, non-secret values) | PASS: configuration accepted (no exit 2); with no network it serves `/healthz` 200 and `/readyz` 503 `not_ready` (`api key secret unavailable ... SdkClientException`), so the ALB health check (`/readyz`, matcher 200) would keep it out of service instead of it crashing | `26-fargate-sim-arm64.txt` |
| 5 | Loader `load` with no arguments | PASS: usage error, exit 2 | `26-fargate-sim-arm64.txt` |
| 6 | Same image rebuilt for `linux/amd64` from the sbt-staged Dockerfile, checks 3 to 5 under emulation | PASS, same results as checks 3 to 5 | `27-amd64-localcheck-build.txt`, `28-fargate-sim-amd64.txt` |

## Blocker

`infra/scripts/package.sh` (lines 90 to 102) builds with `sbt dockerLocal` and pushes that image
unchanged. `build.sbt` sets no build platform, so an image built on this Mac is arm64, and the
X86_64 Fargate tasks could not start it (no matching platform / exec format error). Check 6 shows
the same app works when built for amd64, so the fix is the build platform, not the application.

Options (human decision; each is a separate work order):

- **A (recommended): pin the image platform to `linux/amd64` in the build.** Owner: `build-engineer`
  (`build.sbt`, sbt-native-packager Docker build options). Terraform and the reviewed plan stay
  unchanged. Builds on Apple silicon use emulation (slower).
- **B: switch both Fargate tasks to `ARM64`** and pin the build to `linux/arm64`. Owners:
  `infra-engineer` (Terraform) and `build-engineer`. Fargate ARM64 has a lower list price
  (relevant to open decision 2 in `08-phase-summary.md`); the cost difference is not measured here.

## Not checked here (needs AWS; not run)

IAM task-role permissions; real reachability of Secrets Manager, Neptune, DynamoDB, S3, and S3 Vectors
from the VPC; ECR push and scan-on-push results; a real Fargate pull and start; `/readyz` 200 against
real backends. These stay with the existing gated deploy path.

## Notes

- The image ID changed between the first build in this session (`42dc16e4252b`, output truncated, not
  filed) and the recorded rebuild (`8df8c464ede2`) of the same source. The filed record is the rebuild.
- In aws mode the not-ready path logs a full AWS SDK stack trace. Harmless, but on CloudWatch each trace
  line may become its own log event. Minor; owner `service-engineer` if the human wants it changed.
- Local-only leftover: the image `scholarchain-services:0.1.0-dev-amd64-localcheck` (Docker on this Mac
  only). All test containers were removed.
