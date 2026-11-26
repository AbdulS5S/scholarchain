# Phase 11 repair 07: spark-engineer final report (verbatim)

Copied by the orchestrator on 2026-11-26. Check status: `02-command-output/sbt-check-repair07-spark-status.txt`
(`exit=0 status=PASSED seq=482`; `.last-test-run` result=PASSED suites=60 passed=556 failed=0).

---

STATUS: COMPLETE

`sbt check` PASSED (`.claude/hooks/run-sbt-check.sh` exit 0). `.claude/.last-test-run` reads result=PASSED, projects=9, suites=60, passed=556, failed=0, skipped=0, git_head=54fc4368e83a9650114307bb497abe9810fd15e6, run_id=9cda0565-c6e8-43e4-9854-d13e158e53f4. Both GraphKnownCasesSuite tests (`:323` and `:338`) now pass.

OWNER: spark-engineer

WORK ORDER: /Users/abdulswork/Desktop/scholarchain/docs/agent-runs/phase-11/11-repair-07-spark-work-order.md (S1, S2)

FILES CREATED: None

FILES MODIFIED:
- /Users/abdulswork/Desktop/scholarchain/modules/spark/src/main/scala/scholarchain/spark/Authorship.scala
  - S1: accepted `match` links are now grouped by `mentionId`. A mention matched to more than one distinct researcher is held back from AUTHORED and from the join. It is recorded once in `violations` with reasonCode `conflicting_resolution` (new constant `Authorship.ConflictingResolution`).
  - Each conflict row has `researcherId` = null and sorted `candidateResearcherIds` and `decisionIds` arrays, so both decisions stay visible.
  - Every `violations` row (malformed, dangling_researcher, dangling_work) now has the same two array columns. Each bad mention still appears once, so authored mentions + unresolved + violations = mentions still holds.
- /Users/abdulswork/Desktop/scholarchain/modules/spark/src/main/scala/scholarchain/spark/Coauthorship.scala
  - S2: uses the same conflict rule. The mention map is reduced to one row per mention before the two joins (min and max researcherId; conflict if they differ), so the joins cannot fan out.
  - A pair row with a conflicting endpoint is rejected once with reasonCode `conflicting_resolution`. This check runs before the existing reasons.
- /Users/abdulswork/Desktop/scholarchain/modules/spark/src/main/scala/scholarchain/spark/CollaborationJob.scala
  - For authorship violations, the rejected-record `detail` JSON now holds `researcherId`, `candidateResearcherIds` and `decisionIds`. Before, it held only `researcherId`.
- /Users/abdulswork/Desktop/scholarchain/modules/spark/src/test/scala/scholarchain/spark/CollaborationPipelineSuite.scala
  - New test "conflicting resolution: a mention matched to two researchers is withheld and recorded". It checks the single violation row, the reason code, both candidates and both decision ids (d1, d2), and the count reconciliation.
  - New test "conflicting mention map: one pair row is rejected once, never fanned out". It checks 0 edges and exactly one `conflicting_resolution` reject.

COMMANDS RUN:
- `sbt -batch "spark/test" ...`: invalid project id; the project is called `sparkAnalytics`.
- `sbt -batch "sparkAnalytics/test" "tests/testOnly scholarchain.tests.spark.GraphKnownCasesSuite"`: exit 0.
- `.claude/hooks/run-sbt-check.sh` (first run): FAILED, exit 1. The only cause was scalafmtCheck on 1 spark file, because I edited through Bash and the format hook did not run.
- `sbt -batch "sparkAnalytics/scalafmtAll"`: reformatted 1 file.
- `.claude/hooks/run-sbt-check.sh` (final run): PASSED, exit 0.
- The brief asked for one check run; it took two because the first failed on formatting.

TEST RESULTS:
- sparkAnalytics/test: Passed: Total 21, Failed 0, Errors 0, Passed 21 (includes the 2 new tests).
- tests/testOnly GraphKnownCasesSuite: Passed: Total 15, Failed 0, Errors 0, Passed 15.
- Final `sbt check`: per-project totals 12, 13, 82, 8, 12, 82, 27, 100, 70, 68, 119, 21, 57, all Failed 0, plus six empty projects at 0. Marker counts are as in the status line.

VALIDATION RESULTS:
- Output invariants still hold:
  - AUTHORED endpoints are checked against researcher and work nodes (semi/anti joins).
  - Mention counts reconcile (existing pipeline test plus the new conflict test).
  - Coauthorship edges are unique per canonical pair (existing tests).
  - CollaborationJobSuite, the local sample job run on the committed fixture, passes unchanged.
- Output is deterministic: candidate and decision arrays are sorted, and no randomness was added.
- No core contract changed. `violations` and the rejected `detail` JSON are spark-internal shapes, and the existing rejected-record shape (rejectStage, reasonCode, recordRef, workId, detail) is unchanged.

ASSUMPTIONS:
- A conflict means more than one distinct researcherId among accepted `match` links for one mention. Several match decisions that point to the same researcher are not a conflict.
- Conflicts are checked before the well-formed researcher-id check, so a conflict that involves a malformed id is reported once as `conflicting_resolution`.

RISKS:
- I did not run the new module tests against the old code. They should fail there: the old code produced 2 AUTHORED edges and its violations had no `candidateResearcherIds` column, and the old Coauthorship produced 2 supports with 0 rejects. That reasoning matches the failures reported for GraphKnownCasesSuite `:323` and `:338`.
- Downstream readers of rejected `detail` JSON for authorship violations now see two extra fields. No test in the repo asserts on that JSON.

MANUAL ACTION REQUIRED: None

BLOCKED-ON OWNER: None

BLOCKED-ON EVIDENCE: None

NEXT GATE: code-reviewer review of the modules/spark diff, then test-engineer re-run of tests/src/test/scala/scholarchain/tests/spark/GraphKnownCasesSuite.scala to confirm S1 and S2 are closed.
