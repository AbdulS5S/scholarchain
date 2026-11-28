# Work order 30: build-engineer final report (verbatim)

Filed by the orchestrator, 2026-11-27.

STATUS: COMPLETE

OWNER: build-engineer

WORK ORDER: 30 (Phase 14). Pin the services image platform to linux/amd64 (docs/agent-runs/phase-14/30-build-platform-work-order.md).

Summary: `dockerLocal` now builds a linux/amd64 image on any host and only loads it into the local Docker daemon. It does this with a plain `docker build --platform linux/amd64`, not `dockerBuildxPlatforms`, because buildx platforms push in this plugin version. A new check, `checkImagePlatform`, is part of `sbt check`. The full `sbt check` passed after the last change (619 tests passed, 0 failed).

FILES CREATED:
- /Users/abdulswork/dev/scholarchain/project/ContainerImage.scala: the platform value and the `violations` check. A missing `--platform`, a wrong one, or more than one fails the check. So does a non-empty `dockerBuildxPlatforms`, or a `--push` / `--output` in the build command.

FILES MODIFIED:
- /Users/abdulswork/dev/scholarchain/build.sbt. This file already had uncommitted changes from an earlier work order (the `checkEntrypoints` and `mainClass` lines). Only the hunks below are from this work order:
```
@@ header comment
-//   dockerLocal  build the services image into the local Docker daemon; never pushes
+//   dockerLocal  build the services image into the local Docker daemon; never pushes;
+//                always linux/amd64 (project/ContainerImage.scala, checkImagePlatform)
@@ keys
 lazy val checkEntrypoints =
   taskKey[Unit]("Fail unless the pinned main classes match project/Entrypoints.scala")
+lazy val checkImagePlatform =
+  taskKey[Unit]("Fail unless the services image builds locally for project/ContainerImage.scala")
@@ services settings
     dockerUpdateLatest := false,
+    // Always build for the Fargate CPU (X86_64), on any host. Plain
+    // `docker build --platform` loads into the local daemon; buildx platforms
+    // would push (see project/ContainerImage.scala).
+    dockerBuildOptions ++= Seq("--platform", ContainerImage.platform),
     Docker / packageName := "scholarchain-services",
@@ root settings (after checkEntrypoints)
+    checkImagePlatform := {
+      val command = (services / dockerBuildCommand).value
+      // The plugin may read either scope; both must stay empty (no buildx push).
+      val buildx =
+        ((services / dockerBuildxPlatforms).value ++
+          (services / Docker / dockerBuildxPlatforms).value).distinct
+      val problems = ContainerImage.violations(command, buildx)
+      if (problems.nonEmpty)
+        sys.error(problems.mkString("Services image build is wrong:\n  ", "\n  ", ""))
+      streams.value.log.info(s"Services image builds locally for ${ContainerImage.platform}")
+    },
@@ check alias
-  "...; Test/compile ; checkEntrypoints ; testOnly *ContractSuite ; markTestRun"
+  "...; Test/compile ; checkEntrypoints ; checkImagePlatform ; testOnly *ContractSuite ; markTestRun"
```

COMMANDS RUN:
- Unpacked the cached sbt-native-packager 1.13.0 jar into the scratchpad and read `DockerPlugin$` with `javap -c -p`. In `$anonfun$projectSettings$52`, if `dockerBuildxPlatforms.nonEmpty` the build runs `buildx build --platform=<list> --push ... .`. That pushes, so I did not use it.
- `sbt -batch 'show services/dockerBuildOptions' ... 'inspect services/Docker/dockerBuildCommand' 'inspect services/dockerBuildOptions'`. Both keys are project-scoped (DockerPlugin.scala:160 and :174). My first try set `Docker / dockerBuildOptions`, which the build never reads. The new check caught this, and the setting was moved to project scope.
- `sbt -batch 'show services/Docker/dockerBuildCommand' checkImagePlatform` gives `docker build --force-rm -t scholarchain-services:0.1.0-dev --platform linux/amd64 .` and "Services image builds locally for linux/amd64".
- `sbt -batch scalafmtSbt scalafmtAll checkImagePlatform 'set services / Docker / dockerBuildxPlatforms := Seq("linux/arm64")' checkImagePlatform`
- Before the build, `docker image inspect scholarchain-services:0.1.0-dev --format '{{.Id}} {{.Os}} {{.Architecture}}'` gave `sha256:8df8c464ede29b270ee1f9cd9709b25c04b20cdf0d81608b778249b9f9c9192e linux arm64`
- `sbt -batch dockerLocal` ended with "naming to docker.io/library/scholarchain-services:0.1.0-dev done", "Built image scholarchain-services with tags [0.1.0-dev]" and "[success] Total time: 5 s". No push. The layers were CACHED from the orchestrator's earlier amd64 build.
- After the build, the same `docker image inspect` gives exactly: `sha256:0153bdf8f79dfd79e3fa8001f921d507c48856f09f6e50715f1d64fc965df297 linux amd64`
- `.claude/hooks/run-sbt-check.sh`, run once after the last source edit.

TEST RESULTS: `.claude/hooks/run-sbt-check.sh` printed "run-sbt-check: sbt check PASSED; result recorded at .claude/state/sbt-check-last" with exit code 0.
- Recorded: `exit=0 status=PASSED seq=572 time=2026-11-27T23:29:39Z head=bccf3f1 source=run-sbt-check.sh`.
- `.claude/.last-test-run`: result=PASSED, projects=9, suites=69, passed=619, failed=0, skipped=0, git_head=bccf3f177c69161e1bba2499f8e5c1f9f89919b5, run_id=15a55cb6-516e-48d9-a2bf-8d6c7f5408bc.
- Per-run totals: 8, 12, 82, 42, 103, 73, 100, 119, 24 and 64 passed, 0 failed in each.
- The log shows "Module graph matches CLAUDE.md (10 projects)", "Entrypoints pinned as stated (4 pins)" and "Services image builds locally for linux/amd64".
- Total time 539 s.

VALIDATION RESULTS: The new check fails before the change and passes after it.
- Before: restoring the old options with `set services / dockerBuildOptions := Seq("--force-rm", "-t", "scholarchain-services:0.1.0-dev")` makes `checkImagePlatform` fail with "services Docker build command must set --platform linux/amd64 exactly once (found: none): docker build --force-rm -t scholarchain-services:0.1.0-dev .". The same error came from my first, wrongly scoped attempt.
- After: it passes.
- It also fails when `dockerBuildxPlatforms` is set in either scope ("dockerBuildxPlatforms must stay empty (non-empty means buildx --push): linux/amd64" and "...: linux/arm64").
- The image built by `dockerLocal` is linux/amd64.

ASSUMPTIONS:
- No new ledger entry was needed. "linux/amd64" is a platform, not a version, and it lives in `project/ContainerImage.scala`, which is part of the `project/**` structure I own.
- Docker 29 `docker build` (BuildKit, default docker driver) with `--platform` loads into the local image store. This matches the observed output ("naming to docker.io/library/...", no push).

RISKS:
- I ran `sbt scalafmtAll` once to format my files, and it covers every module. I did not capture the tree beforehand, so I cannot prove it changed nothing outside my files. `scalafmtCheckAll` passing in `sbt check` shows everything is formatted now. Reviewers should still check that nothing outside `build.sbt` and `project/ContainerImage.scala` changed in this work order.
- On arm64 hosts the amd64 image runs under emulation, so local `docker run` is slower.
- `Versions.runtimeBaseImage` must stay a multi-arch reference (or an amd64 one). An arm64-only pin would break the build.

MANUAL ACTION REQUIRED: None. The human commits when ready. No push and no AWS call were made.

BLOCKED-ON OWNER: None

BLOCKED-ON EVIDENCE: None

NEXT GATE: Code review of `/Users/abdulswork/dev/scholarchain/build.sbt` (this work order's hunks) and `/Users/abdulswork/dev/scholarchain/project/ContainerImage.scala`.
