# Phase 11 repair 11: service-engineer final report (verbatim)

Copied by the orchestrator on 2026-11-26. Work order: `14-repair-08-round2-work-orders.md`, section "Repair 11".

---

STATUS: COMPLETE

OWNER: service-engineer

WORK ORDER: Phase 11, Repair 11 (R6). Add a test for the InMemoryQueryStore eviction path for owner-scoped evidence, and fix production code only if the test finds a defect.

FILES CREATED: None

FILES MODIFIED:
- /Users/abdulswork/Desktop/scholarchain/modules/services/src/test/scala/scholarchain/services/ApiSuite.scala. Added the API test "T5d eviction (maxRetained=1) drops only the evicted query's owner-scoped evidence", placed after T5c. The test:
  - builds the Env with `services.query.maxRetained=1`. This config key feeds `InMemoryQueryStore(cfg.maxRetained)` in Runtime.scala:122.
  - has principal A ask and checks that every evidence id A gets back returns 200.
  - has principal B (otherToken) ask the same question and checks that B gets a different queryId and the same set of evidence ids.
  - then checks that every id returns 404 `not_found` for A (with the full error-envelope check) and 200 for B. B's `provenance.queryId` must equal B's queryId, and B's response must not contain A's queryId.

COMMANDS RUN:
- `.claude/hooks/run-sbt-check.sh`, run once on the final tree. Output went to /private/tmp/claude-503/-Users-abdulswork-Desktop-scholarchain/a91bf82c-a0de-4ac7-996d-f96096759695/scratchpad/check.log.

TEST RESULTS:
- Final status line: "run-sbt-check: sbt check PASSED; result recorded at .claude/state/sbt-check-last". Exit code 0.
- markTestRun: suites=60, passed=563.
- Final aggregate lines: "Passed: Total 119, Failed 0, Errors 0, Passed 119", "Passed: Total 21, Failed 0, Errors 0, Passed 21", "Passed: Total 58, Failed 0, Errors 0, Passed 58".
- scholarchain.services.ApiSuite: "0 failed, 0 ignored, 20 total" (T5d is the new test). Total time 359 s.

VALIDATION RESULTS:
- The new test passed the first time it ran. The eviction path in Ports.scala:152-156 behaves correctly: only the evicted query's evidence entries are removed and the other principal's entries stay. No production defect was found, so production code is unchanged.
- API contract change: None.

ASSUMPTIONS:
- `services.query.maxRetained=1` also caps InMemoryJobStore. That does not affect synchronous queries, and the test passes with it.
- I did not run the new test before the change because no production change was needed. It is a regression test for behaviour that already works, not a red-then-green test.

RISKS:
- The reviewer's secondary note is not addressed because it is a performance issue, not a correctness defect and not part of this work order: each eviction scans the whole evidence index (O(evidence ids)). It could matter at very high maxRetained with many evidence ids.

MANUAL ACTION REQUIRED: None

BLOCKED-ON OWNER: None

BLOCKED-ON EVIDENCE: None

NEXT GATE: Re-review of R6 by code-reviewer. sbt check is PASSED on this tree.
