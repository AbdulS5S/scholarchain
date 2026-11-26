# Phase 11 repair 14: test-engineer final report (verbatim)

Copied by the orchestrator on 2026-11-26. Recorded check (unchanged tree): `exit=0 status=PASSED seq=498 time=2026-11-26T17:08:56Z head=54fc436` (suites=60, passed=564).

Orchestrator decision: repair 14 was optional (reviewer: "Optionally, test-engineer could add a cross-module test").
The build edge it needs (Hadoop 3.4.1 Provided libraries on the `tests` Test classpath, alongside Spark's transitive
Hadoop 3.3.4 shaded client) carries a version-conflict risk. It is **deferred** and recorded as residual risk; not
routed to build-engineer in this phase. G1 remains guarded by the literal v2 layout in
`modules/entity-resolution/src/test/scala/scholarchain/er/SampleResolveSuite.scala`.

---

STATUS: BLOCKED-ON. I did not write the Repair 14 cross-module test. The `tests` project's Test classpath does not have the Hadoop libraries that `modules/hadoop` is compiled against, which is the stop condition the work order names. I wrote no files. The final `.claude/hooks/run-sbt-check.sh` run PASSED on the unchanged tree: `exit=0 status=PASSED seq=498 time=2026-11-26T17:08:56Z head=54fc436 source=run-sbt-check.sh`.

OWNER: test-engineer

WORK ORDER: Phase 11 Repair 14 (/Users/abdulswork/Desktop/scholarchain/docs/agent-runs/phase-11/24-repair-13-14-work-orders.md). The test would run the Hadoop local pipeline on the committed sample into a temp dir, then run ER `SampleResolve` on that output (`candidates-v2/candidates`, `blocking-v2/blocks`), and check that it completes and that every candidate ends up as either a resolution or an unresolvable input.

FILES CREATED: None

FILES MODIFIED: None

COMMANDS RUN:
1. `sbt -batch "export tests/Test/dependencyClasspath"`, filtered for hadoop. The only Hadoop-related entries are:
   - `modules/hadoop/target/scala-3.3.9/classes` and `test-classes`
   - `org/apache/parquet/parquet-hadoop/1.13.1/parquet-hadoop-1.13.1.jar`
   - `org/apache/hadoop/hadoop-client-api/3.3.4/hadoop-client-api-3.3.4.jar`
   - `org/apache/hadoop/hadoop-client-runtime/3.3.4/hadoop-client-runtime-3.3.4.jar`

   The two 3.3.4 jars come from Spark, not from the hadoop module. Neither `org.apache.hadoop:hadoop-client:3.4.1` nor `org.apache.hadoop:hadoop-mapreduce-client-core:3.4.1` is present.
2. `.claude/hooks/run-sbt-check.sh`, run once: PASSED, exit 0.

TEST RESULTS (from the final run, in output order):
- "Passed: Total 0, Failed 0, Errors 0, Passed 0" appeared 6 times.
- Then 12, 13, 82 and 8 passed. `markTestRun` then reset the marker.
- Then 12, 82, 28, 103, 73, 68, 119, 21 and 58 passed. These sum to 564.
- Failed 0, Errors 0 in every block.
- "markTestRun: wrote /Users/abdulswork/Desktop/scholarchain/.claude/.last-test-run (suites=60, passed=564)"
- `.claude/.last-test-run` reads: result=PASSED, projects=9, suites=60, passed=564, failed=0, skipped=0, git_head=54fc4368e83a9650114307bb497abe9810fd15e6, run_id=de0cef10-1448-40a4-913f-ac9a22114400.
- The marker records totals only. The output also has no suite names next to the counts, so I cannot attribute counts to individual suites. Nothing failed, errored or was ignored. I added no new tests.

VALIDATION RESULTS: `sbt check` PASSED (state: `exit=0 status=PASSED seq=498 time=2026-11-26T17:08:56Z head=54fc436 source=run-sbt-check.sh`). This checks the current tree only. It does not cover Repair 14, which is not yet written.

ASSUMPTIONS:
- Running `Pipeline` / `LocalPipeline` from the `tests` project against Spark's 3.3.4 `hadoop-client-api` / `hadoop-client-runtime` would be the kind of workaround the work order forbids. The module compiles against 3.4.1 `hadoop-client` plus `hadoop-mapreduce-client-core`, so a pass on 3.3.4 would not test the Hadoop the module ships with.
- No existing suite under `tests/**` uses Hadoop runtime classes. They only call `Logic` with a `MemSink`, so the gap has not shown up before.

RISKS:
- G1, the Hadoop-to-ER layout drift, still has no end-to-end guard across the two modules. It is only guarded by the literal layout in the ER module's `SampleResolveSuite`.
- Putting Hadoop 3.4.1 next to Spark's 3.3.4 shaded client in one Test classpath may cause version conflicts. Build-engineer should make sure only one Hadoop version actually gets used (for example by forcing the version or excluding Spark's copy).
- The module's own `PipelineIntegrationSuite` skips itself through `HadoopRuntime.check()` on JDK 23+. The new test would use the same guard, so on such a JDK it would be reported as skipped, never passed.

MANUAL ACTION REQUIRED: None from the human beyond routing.

BLOCKED-ON OWNER: build-engineer

BLOCKED-ON EVIDENCE:
- Missing edge: `tests` (Test scope) -> `org.apache.hadoop:hadoop-client:3.4.1` and `org.apache.hadoop:hadoop-mapreduce-client-core:3.4.1`. In `modules/hadoop` these are `Provided` (`Dependencies.hadoopProvided`), and Provided dependencies do not pass through `dependsOn`.
- `/Users/abdulswork/Desktop/scholarchain/project/Dependencies.scala` line 50-51 currently has `val testsDeps = sparkProvided.map(_.withConfigurations(Some(Test.name))) ++ Seq(munit)`. It adds Spark to Test scope but not Hadoop.
- Suggested fix, following the same pattern: add `hadoopProvided.map(_.withConfigurations(Some(Test.name)))` to `testsDeps`, and resolve the conflict with Spark's transitive `hadoop-client-api` / `hadoop-client-runtime` 3.3.4.

NEXT GATE: The orchestrator routes the edge above to build-engineer, which then needs `sbt check` and code review. After that, re-route Repair 14 to test-engineer to write the test (planned path `tests/src/test/scala/scholarchain/tests/handoff/HadoopToErHandoffSuite.scala`), followed by `.claude/hooks/run-sbt-check.sh`.
