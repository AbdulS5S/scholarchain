# Phase 11 repair 01: build-engineer final report (verbatim)

Copied by the orchestrator on 2026-11-26. Recorded check status line: `exit=1 status=FAILED seq=454 time=2026-11-26T08:59:53Z head=54fc436 source=run-sbt-check.sh`.
(Full log not copied: the orchestrator's read of `.claude/state/sbt-check.log` was denied at the permission prompt.)

---

STATUS: FAILED. The repair itself is done. `sbt check` exits 1 only because of the 5 known Phase 11 defect tests in `tests`, which the work order said would still fail. There are no new failures.

- OWNER: build-engineer
- WORK ORDER: /Users/abdulswork/Desktop/scholarchain/docs/agent-runs/phase-11/05-repair-01-build-work-order.md (Phase 11 repair 01: Spark on the `tests` Test classpath)
- FILES CREATED: None
- FILES MODIFIED:
  - /Users/abdulswork/Desktop/scholarchain/project/Dependencies.scala: `testsDeps` now puts the Spark libraries on the `tests` Test classpath only. The version still comes from `Versions.spark` through `sparkProvided`, and I added a comment.
    ```scala
    val testsDeps: Seq[ModuleID] =
      sparkProvided.map(_.withConfigurations(Some(Test.name))) ++ Seq(munit)
    ```
    The suggested `_ % Test` does not work here: sbt rejects it because the module already has a configuration ("Configurations already specified for module ...:provided"). `withConfigurations` replaces `Provided` with `test`.
  - /Users/abdulswork/Desktop/scholarchain/build.sbt: comment only, above the `tests` project. No setting changed. The `tests` project already had `forkedJvmSettings` (`Test / fork := true` and all `jvmOpens` `--add-opens` flags), the same JVM setup the `spark` module uses, so nothing more was needed for Spark suites to run there.
- COMMANDS RUN: `.claude/hooks/run-sbt-check.sh` three times. The first two runs exposed my own mistakes:
  1. Project load failed (`ExceptionInInitializerError`) because of the `_ % Test` form.
  2. `scalafmtSbtCheck` failed: one file had a line over the length limit.
  3. Final run on the final tree: everything ran (details below).
- TEST RESULTS (final run, exact lines):
  - Status line: `run-sbt-check: sbt check FAILED with exit 1; report the output above as FAILED.`
  - Before `markTestRun`, the `testOnly *ContractSuite` step reported six `Passed: Total 0` lines and then Total 12, 13, 68 and 8 (all passing).
  - Per-project `markTestRun` lines, in output order. The log does not say which line belongs to which project.
    - `Passed: Total 12, Failed 0, Errors 0, Passed 12`
    - `Passed: Total 68, Failed 0, Errors 0, Passed 68`
    - `Passed: Total 24, Failed 0, Errors 0, Passed 24`
    - `Passed: Total 90, Failed 0, Errors 0, Passed 90`
    - `Passed: Total 70, Failed 0, Errors 0, Passed 70`
    - `Passed: Total 66, Failed 0, Errors 0, Passed 66`
    - `Passed: Total 19, Failed 0, Errors 0, Passed 19`
    - `Passed: Total 57, Failed 0, Errors 0, Passed 57`
    - `[error] Failed: Total 104, Failed 5, Errors 0, Passed 99`, then `(tests / Test / test) sbt.TestsFailedException`, after 331 s.
  - The 5 failing tests are all in the `tests` project:
    1. `StorageFaultsSuite` "S3 Vectors RequestTimeout (408) on an idempotent keyed put is retried as transient" (:232)
    2. `SemanticAdversarialSuite` "an abstract of only Unicode spaces ... is EMPTY_TEXT" (:75)
    3. `SemanticAdversarialSuite` "poisoned vector metadata (docType, key) cannot close the semantic context block" (:141)
    4. `ApiAdversarialSuite` "evidence fetched by another principal never reveals the owner's query id" (:98)
    5. `ConfigAndUnicodeSuite` "invisible format characters ... do not split name tokens" (:130)
- VALIDATION RESULTS:
  - Formatting checks passed.
  - `checkModuleGraph`: "Module graph matches CLAUDE.md (10 projects)". The DAG is unchanged.
  - Compile and Test/compile with fatal warnings passed for all projects, including `tests` with Spark on its Test classpath. The log has 0 `warn` lines.
  - Every project other than `tests` passed, and nothing failed other than the 5 known tests.
- ASSUMPTIONS:
  - Spark in Test scope is enough to fix the parked suite. Hadoop is still Provided-only in `hadoop` and was not added to `tests`, because the work order did not ask for it.
  - I could not run the parked Spark suite itself, since it is not in the tree yet (test-engineer restores it).
- RISKS: Spark's transitive dependencies now share the `tests` Test classpath with the AWS SDK and the services dependencies. Resolution and compilation passed, but runtime conflicts will only show once a Spark suite runs in `tests`.
- MANUAL ACTION REQUIRED: None. The human reviews the diff and commits.
- BLOCKED-ON OWNER: None
- BLOCKED-ON EVIDENCE: None
- NEXT GATE: Code review of the two-file diff. Then test-engineer restores the parked Spark suite (from `tests/fixtures/pending-spark/`), and the owning agents fix the 5 defect tests.
