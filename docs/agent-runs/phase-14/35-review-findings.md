# Work order 34: code-reviewer report (verbatim)

Filed by the orchestrator, 2026-11-27. Verdict: **APPROVE** (no blockers, no major findings in the diff;
one major-level risk outside the diff in `infra/scripts/package.sh`).

STATUS: COMPLETE

OWNER: code-reviewer

WORK ORDER: 34 (Phase 14). Review of work order 30: pin the services image platform to linux/amd64. Scope: the work-order-30 hunks in /Users/abdulswork/dev/scholarchain/build.sbt and the new file /Users/abdulswork/dev/scholarchain/project/ContainerImage.scala.

FILES CREATED: None

FILES MODIFIED: None

COMMANDS RUN: None. I have no shell; I only used Read and Grep. I read:
- 34-review-work-order.md, 31-build-agent-report.md, 33-amd64-image-local-check.md
- 02-command-output/32-amd64-image-fargate-sim.txt and 02-command-output/27-amd64-localcheck-build.txt
- build.sbt (lines 30-395), project/ContainerImage.scala, project/Versions.scala, project/plugins.sbt
- infra/scripts/package.sh, infra/terraform/modules/compute/main.tf

TEST RESULTS: Not run by me. The `sbt check` PASSED result (seq 572, 69 suites, 619 passed, 0 failed, head bccf3f1, run_id 15a55cb6-...) comes only from the agent's report (31, lines 62-67) and the orchestrator's restatement (33, line 16). I did not read `.claude/state/**` or `.claude/.last-test-run`, so it is UNVERIFIED by me.

VALIDATION RESULTS:

Verdict: APPROVE. There are no blockers and no major findings in this diff. One major-level risk sits in infra/scripts/package.sh, outside this diff (finding 1). It must be fixed before any deploy, but it does not block this change.

Verified by reading:
- **Setting placement.** build.sbt:197 is `dockerBuildOptions ++= Seq("--platform", ContainerImage.platform)` at project scope in the `services` settings. It is appended to the plugin default (`--force-rm`, `-t <alias>`). Evidence 32 line 7 shows the result: the image `sha256:0153bdf8...` is `os=linux arch=amd64`, user 10001:10001. That matches the agent's post-build inspect (31 line 59). Before the build the tag was arm64 `8df8c464...` (31 line 57), and the change of ID and architecture shows `dockerLocal` really used the new option. The plugin's internal key scopes (DockerPlugin.scala:160/:174, the `javap` reading) are UNVERIFIED by me. The before/after image evidence supports the agent's claim that the project-scoped option is the one that takes effect.
- **Fargate target.** infra/terraform/modules/compute/main.tf:305 and :344 are `cpu_architecture = "X86_64"` with `operating_system_family = "LINUX"`. These match evidence 32 lines 8-9 and `ContainerImage.platform = "linux/amd64"` (ContainerImage.scala:15).
- **`ContainerImage.violations` (ContainerImage.scala:18-43) handles these cases correctly:**
  - The `--platform <p>` form, via `sliding(2)`.
  - The `--platform=<p>` form (line 20).
  - Duplicates: `Seq(a, a) != Seq(a)` fails.
  - A comma list such as `linux/amd64,linux/arm64` is one token that is not equal to the platform, so it fails.
  - A trailing `--platform` with no value is reported as "none" and fails.
  - A non-empty buildx list fails.
  - `--push` and `--output` / `--output=...` fail.
  - The buildx branch of the plugin would also put `--push` into the command, so that path is caught twice.
- **Both buildx scopes are read.** build.sbt:311-313 reads `services / dockerBuildxPlatforms` and `services / Docker / dockerBuildxPlatforms`.
- **Base image.** Versions.scala:35 is `eclipse-temurin:17.0.21_9-jre-noble`, and the build resolved it for amd64. Evidence 32 line 20 shows `/opt/java/openjdk/bin/java` starting inside the amd64 image, and lines 12-17 show /healthz and /readyz returning 200.
- **`check` alias (build.sbt:391).** The order is clearTestMarker, scalafmtCheckAll, scalafmtSbtCheck, checkModuleGraph, Compile/compile, Test/compile, checkEntrypoints, checkImagePlatform, testOnly *ContractSuite, markTestRun. clearTestMarker is still first and markTestRun is still last. A failing checkImagePlatform stops the alias before markTestRun, so the marker stays RUNNING. markTestRun (lines 329-384) is not touched by this diff.
- **Ownership and ledger.**
  - build.sbt and project/** belong to build-engineer.
  - The start-of-session git status snapshot shows no modification to project/Versions.scala, project/plugins.sbt, project/build.properties or .scalafmt.conf, so no ledger value changed.
  - "linux/amd64" is a platform string, not a library version, so no literal version appears outside the ledger.
  - The claim that only build.sbt and project/ContainerImage.scala changed rests on the orchestrator's `find -newer` (33 line 17). project/ContainerImage.scala is cut off in my status snapshot, so that claim is UNVERIFIED by me.
- **No push in dockerLocal.** build.sbt:394 still maps `dockerLocal` to `services/Docker/publishLocal`, and the build command contains no buildx, `--push` or `--output`. "No push happened" rests on the agent's log excerpt (31 line 58).

Resting on the report only (UNVERIFIED by me):
- The fail-before runs: the "found: none" error after restoring the old options, the buildx error in each scope, and the wrongly scoped first attempt.
- The `show services/Docker/dockerBuildCommand` output.
- The `sbt check` totals.

The report and the filed evidence agree wherever they overlap: image ID, architecture, the cpu_architecture lines, and the timestamps (check at 23:29:39Z, simulation at 23:30:56Z).

Findings:

1. **MAJOR-level risk, out of scope (infra-engineer's file, existed before this change): infra/scripts/package.sh:91 can tag the wrong image.**
   - **What happens:** `BUILT` is the first non-SHA tag from `docker images ... scholarchain-services`, which `docker images` normally lists newest first. This host still has the leftover `scholarchain-services:0.1.0-dev-amd64-localcheck` (ID `f5a0d640...`, 27 line 114). That is a different image from the `0.1.0-dev` that `dockerLocal` produced (`0153bdf8...`).
   - **Failure scenario:** `dockerLocal` is fully cached, so the `0.1.0-dev` image may keep an older creation time. If the localcheck image sorts first, `docker tag "$BUILT" scholarchain-services:<sha>` and `--push-ecr` would package and push the wrong image under the commit SHA, and the manifest's `local_image_id` would record that wrong image.
   - **Effect of this diff:** it does not cause the problem. It only means both candidates are now amd64, so the platform no longer tells them apart.
   - **Fix:** route to infra-engineer to tag the exact `scholarchain-services:<sbt version>` (or read the ID that `dockerLocal` built) instead of `head -n 1`. As a stopgap, the human can remove the leftover tag (33 line 26) before any package or deploy run.
   - **Other package.sh steps:** amd64 changes nothing else there. `docker tag`, `docker image inspect` and `docker push` work the same for a single-arch amd64 image.
2. **MINOR: ContainerImage.scala:36 misses the short output flag.** The push/output test looks only for `--push` and `--output*`. Docker's short form `-o` is not caught. Failure scenario: a future `dockerBuildOptions ++= Seq("-o", "type=registry")` makes plain `docker build` push to a registry, and `checkImagePlatform` still passes. Fix: also reject `-o`, `-o=...` and `-o<value>`, and possibly any `buildx` token.
3. **MINOR: no automated test for `ContainerImage.violations`.** The `=` form, duplicate and `--push` / `--output` branches were never run. I checked them only by reading; the agent exercised only the "none" and buildx branches. Failure scenario: a later edit breaks, say, `=` form detection, and nothing notices until the platform drifts. ModuleGraph and Entrypoints follow the same pattern (no project/ test tree), so this is consistent with the existing build. Possible fix: a tiny self-check of the edge cases in the task, or a build-level test.
4. **NIT: build.sbt:309 reads only one scope of the build command.** The check reads `services / dockerBuildCommand` (Zero config) but not `services / Docker / dockerBuildCommand`. If `publishLocal` ever resolves the Docker-scoped key and someone overrides that key, the check would validate a command that is never run. Which scope `publishLocal` reads is UNVERIFIED by me; the agent's evidence points to project scope. Fix: validate both scopes, as is already done for buildx.
5. **NIT: build.sbt:36-38 header comment.** The `check` alias description does not list the new image platform check, although line 43 mentions it under `dockerLocal`.

ASSUMPTIONS:
- `dockerBuildCommand` / `dockerBuildOptions` are sbt settings, so evaluating them in `sbt check` does not need a Docker daemon. UNVERIFIED. If it is wrong, `sbt check` would fail on a machine without Docker.
- `docker images` lists newest first, which is the basis for finding 1.

RISKS:
- Finding 1 can put the wrong image under a commit SHA in ECR on the gated deploy path.
- With Docker 29's containerd store, the build exports a manifest list with an attestation manifest (27 lines 108-111). The image ID is the index digest. ECR and Fargate handle OCI indexes, but this has not been checked against AWS. UNVERIFIED, and out of scope.
- On arm64 hosts, local runs of the amd64 image go through emulation (the agent noted this).

MANUAL ACTION REQUIRED:
- Before any `package.sh` or deploy run, either remove the leftover `scholarchain-services:0.1.0-dev-amd64-localcheck` image or have the package.sh image selection fixed (finding 1). That is the human's or infra-engineer's call, through the orchestrator.
- The human commits.

BLOCKED-ON OWNER: None

BLOCKED-ON EVIDENCE: None for the verdict. The `sbt check` result and the fail-before runs rest on the agent's report, as listed above.

NEXT GATE:
- The human commits work order 30.
- The orchestrator decides whether to route finding 1 (package.sh image selection) to infra-engineer, and findings 2-5 to build-engineer, before the Phase 14 deploy path.
