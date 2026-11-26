# Phase 11 repair 13: entity-resolution-engineer final report (verbatim)

Copied by the orchestrator on 2026-11-26. Recorded check: `exit=0 status=PASSED seq=497 time=2026-11-26T17:01:04Z head=54fc436` (suites=60, passed=564).
(Escape sequences in this copy are written as ASCII `\uXXXX`.)

---

STATUS: COMPLETE. G1 and G3 are both fixed. The final `.claude/hooks/run-sbt-check.sh` run PASSED (exit 0, 564 tests passed in 60 suites).

OWNER: entity-resolution-engineer

WORK ORDER: Phase 11 Repair 13 (docs/agent-runs/phase-11/24-repair-13-14-work-orders.md), G1 (major) and G3 (minor), reviewer findings F1 and F3. This was a code change only. No gold labels, thresholds or policies changed.

FILES CREATED: None

FILES MODIFIED:
- /Users/abdulswork/Desktop/scholarchain/modules/entity-resolution/src/main/scala/scholarchain/er/batch/SampleResolve.scala
  - G1: added one named constant, `HadoopStageVersion = "v2"`. Its scaladoc says it must match the Hadoop stage version (hadoop `Model.scala` stage versions, laid out by `Pipeline.scala` as `<stage>-v<version>/<subdir>`). It is a documented constant, not a code dependency on hadoop, so the module graph is unchanged.
  - Directory names are derived from it: `CandidatesStage` = "candidates-v2", `BlockingStage` = "blocking-v2", `CandidatesDir` = "candidates-v2/candidates", `BlocksDir` = "blocking-v2/blocks".
  - `resolve` now reads `CandidatesDir` and `BlocksDir`.
  - The manifest input labels now use `CandidatesStage` and `BlockingStage` ("hadoop:candidates-v2/...", "hadoop:blocking-v2/...").
  - `StageVersion` bumped from "er-sample-resolve-v1" to "er-sample-resolve-v2".
  - Scaladoc updated to name v2.
- /Users/abdulswork/Desktop/scholarchain/modules/entity-resolution/src/test/scala/scholarchain/er/SampleResolveSuite.scala
  - G1 test: the `snapshot()` fixture now builds the literal Hadoop layout "candidates-v2/candidates" and "blocking-v2/blocks", not the SampleResolve constants, so a v1/v2 drift fails.
  - New test "reads the Hadoop v2 stage layout and rejects the stale v1 layout". It checks the constants and StageVersion, checks the v2 labels in the manifest's `inputSnapshotIds`, and checks that a v1-layout snapshot throws an error naming "candidates-v2/candidates".
  - Reformatted with scalafmt.
- /Users/abdulswork/Desktop/scholarchain/modules/entity-resolution/src/test/scala/scholarchain/er/NormalizationSuite.scala
  - G3: lines 57-61 now spell every non-ASCII character as an ASCII Scala `\uXXXX` escape: soft hyphen `­`, zero-width space `​`, and also `ü` (u-umlaut). The code points are unchanged, so the test means the same thing.

COMMANDS RUN:
1. `LC_ALL=C grep -nP '[^\x00-\x7F]' modules/entity-resolution/src/test/scala/scholarchain/er/NormalizationSuite.scala`
   - Matches only lines 7, 8, 9, 11 and 15. Those are the existing intentional Unicode test inputs, outside this work order's scope.
   - Lines 57-61 have no matches, which proves G3.
2. `.claude/hooks/run-sbt-check.sh` (first run): FAILED, exit 1, `entityResolution / Test / scalafmtCheck` (SampleResolveSuite.scala was not formatted, because I edited it with a script).
3. `sbt -batch "entityResolution/scalafmtAll"`: reformatted 1 Scala source.
4. `.claude/hooks/run-sbt-check.sh` (final run): PASSED.

TEST RESULTS: from the final run's output.
- "[info] Passed: Total 21, Failed 0, Errors 0, Passed 21"
- "[info] Passed: Total 119, Failed 0, Errors 0, Passed 119"
- "[info] Passed: Total 58, Failed 0, Errors 0, Passed 58"
- "[info] markTestRun: wrote /Users/abdulswork/Desktop/scholarchain/.claude/.last-test-run (suites=60, passed=564)"
- "run-sbt-check: sbt check PASSED; result recorded at .claude/state/sbt-check-last"
- State file: "exit=0 status=PASSED seq=497 time=2026-11-26T17:01:04Z head=54fc436 source=run-sbt-check.sh"

VALIDATION RESULTS:
- Gold-set evaluation was not re-run. This change touches only SampleResolve's input paths and version labels, plus test source escaping. No features, blocking, scoring, thresholds, policies or gold files changed, and the gold evaluation does not go through SampleResolve.
- No `candidates-v1`, `blocking-v1` or `er-sample-resolve-v1` references remain in entity-resolution source. The only remaining hits are the deliberate stale-layout test and old generated output under `modules/entity-resolution/target/sample-resolutions/`.

ASSUMPTIONS:
- Hadoop writes `candidates-v2/candidates` and `blocking-v2/blocks`, per the work order (hadoop Pipeline.scala:111 and Model.scala:25-26). I did not re-check the hadoop source.
- Bumping StageVersion changes the SampleResolve run ID and pipelineVersion (now "er-sample-resolve-v2/er-resolve-v1"), as intended.

RISKS:
- The Hadoop version is matched by a documented constant, not a compile-time link. A future Hadoop stage bump needs a matching change here; the suite's literal layout is the guard.
- The old output in target/sample-resolutions still shows v1. It is regenerated on the next sample run.

MANUAL ACTION REQUIRED: None. The human commits.

BLOCKED-ON OWNER: None

BLOCKED-ON EVIDENCE: None

NEXT GATE: Match-policy review and code review of the Repair 13 diff. After that, Repair 14 (test-engineer, cross-module handoff).
