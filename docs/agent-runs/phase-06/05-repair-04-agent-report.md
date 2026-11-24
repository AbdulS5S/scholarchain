# Phase 6 repair 04 — spark-engineer final report (verbatim)

STATUS: COMPLETE. I added the requested test. It fails with the researcher_profile window filter removed and passes with it in place. The test exposed no defect, so there is no production change.

OWNER: spark-engineer
WORK ORDER: /Users/abdulswork/Desktop/scholarchain/docs/agent-runs/phase-06/05-repair-04-work-order.md

FILES CREATED: None
FILES MODIFIED:
- /Users/abdulswork/Desktop/scholarchain/modules/spark/src/test/scala/scholarchain/spark/AnalyticsSuite.scala. New test "researcher_profile sourceIds cite only works inside the window":
  - It calls `Analytics.semanticSummaries` directly with window 2021-2021, without the job suite.
  - Researcher r1 authored `w-in` (2021, inside the window) and `w-out` (2019, outside).
  - It asserts there is exactly one researcher_profile row, that `w-in` is in its sourceIds, that `w-out` is not, and that sourceIds == List("w-in").
- Production code: none. Analytics.scala was edited only for the temporary revert. Before restoring it I saved a byte copy at /private/tmp/claude-503/-Users-abdulswork-Desktop-scholarchain/b060bcbb-ee93-4ef7-bb16-b3186e2e5012/scratchpad/Analytics.scala.bak. After restoring, `cmp` against that copy printed "identical".

COMMANDS RUN (exact):
1. With the filter in place: `sbt -batch sparkAnalytics/scalafmtAll "sparkAnalytics/testOnly scholarchain.spark.AnalyticsSuite -- *researcher_profile*"`
   Output: `[info] Passed: Total 1, Failed 0, Errors 0, Passed 1`
2. Temporary revert: removed the `.join(works.filter(col("year").between(windowStart, windowEnd)).select("workId"), Seq("workId"), "left_semi")` block in Analytics.scala. Then ran `sbt -batch "sparkAnalytics/testOnly scholarchain.spark.AnalyticsSuite -- *researcher_profile*"`
   Output:
   `==> X scholarchain.spark.AnalyticsSuite.researcher_profile sourceIds cite only works inside the window 2.595s munit.FailException: modules/spark/src/test/scala/scholarchain/spark/AnalyticsSuite.scala:211`
   `211:    assert(!sources.contains("w-out"), sources)`
   `[error] Failed: Total 1, Failed 1, Errors 0, Passed 0`
3. Restored Analytics.scala from the backup and confirmed it with `cmp`: "identical".
4. Re-ran `sbt -batch "sparkAnalytics/testOnly scholarchain.spark.AnalyticsSuite -- *researcher_profile*"`
   Output: `[info] Passed: Total 1, Failed 0, Errors 0, Passed 1`
5. `.claude/hooks/run-sbt-check.sh`, because the Stop hook required it after the source change.

TEST RESULTS:
- Targeted test: fails without the filter, passes with it (outputs above).
- `.claude/hooks/run-sbt-check.sh`: "run-sbt-check: sbt check PASSED; result recorded at .claude/state/sbt-check-last", exit=0.
- State file: `exit=0 status=PASSED seq=274 time=2026-11-24T14:22:21Z head=a3f281c`.
- markTestRun: result=PASSED, suites=31, passed=259, failed=0, skipped=0.

VALIDATION RESULTS: I did not re-run the sample job, as instructed. The saved results in /Users/abdulswork/Desktop/scholarchain/modules/spark/target/sample-run-final stand.

ASSUMPTIONS: None
RISKS: None
MANUAL ACTION REQUIRED: The human reviews and commits; nothing was committed or pushed.
BLOCKED-ON OWNER: None
BLOCKED-ON EVIDENCE: None
NEXT GATE: code-reviewer re-review of review finding 1 (original finding 10).
