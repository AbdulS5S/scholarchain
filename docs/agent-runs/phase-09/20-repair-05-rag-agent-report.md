# Phase 9 repair 05: rag-engineer final report (verbatim)

Orchestrator note: the check output is in `02-command-output/sbt-check-repair05-rag.txt` (`exit=0 status=PASSED seq=413`, `suites=48, passed=415`, Repair5Suite 2/2). The benchmark lines come from that same log.

---

STATUS: COMPLETE

OWNER: rag-engineer

WORK ORDER: docs/agent-runs/phase-09/19-repair-05-rag-work-order.md, the small fix for review 17 (1 MAJOR, 1 MINOR).

Both items are fixed and the full `sbt check` passed on Java 17. The two new tests failed before the fix and pass after it, and the existing positive title test (R3-P1) still passes.

FILES CREATED:
- /Users/abdulswork/Desktop/scholarchain/modules/rag/src/test/scala/scholarchain/rag/workflow/Repair5Suite.scala (2 tests)

FILES MODIFIED:
- /Users/abdulswork/Desktop/scholarchain/modules/rag/src/main/scala/scholarchain/rag/workflow/Verification.scala:
  - MAJOR 1: deleted `fromProfile` and the `ProfileSection` and `ProfileWork` patterns. `Screens.titles` now parses only the anchored `Title:` field, and only on items whose doc type is `paper_summary`. The existing check that the captured work id is in `item.entityIds` is unchanged.
  - NIT 3 (one line): a DESCRIPTIVE claim with empty subjects no longer passes coverage.
  - Updated the scaladoc of `titles`.
- Nothing else changed, and nothing outside modules/rag was written. No prompt or schema text changed, so no version was bumped. The verifier stays claim-verification.v4: the change only narrows what can verify, so the contract is unchanged. Nothing was committed.

COMMANDS RUN (Java 17 temurin):
1. Failing-first, before the fix: `sbt -batch "rag/testOnly scholarchain.rag.workflow.Repair5Suite"` gave `Failed: Total 2, Failed 2, Errors 0, Passed 0`.
   - R5-1 failed: the poisoned Venue line came out VERIFIED as a title.
   - R5-2 failed at the empty-subjects assertion (NIT 3).
   - On the first attempt the post-write formatter hook left the new test file at 1 byte, so sbt found no tests. I rewrote the file and that rerun is the recorded failing-first result above.
2. `sbt -batch "rag/scalafmtAll"`: success.
3. `JAVA_HOME=/Library/Java/JavaVirtualMachines/temurin-17.jdk/Contents/Home PATH=$JAVA_HOME/bin:/Users/abdulswork/Downloads/sbt/bin:$PATH .claude/hooks/run-sbt-check.sh`, run once: PASSED.

TEST RESULTS:
- sbt check (exact): `run-sbt-check: sbt check PASSED; result recorded at .claude/state/sbt-check-last`.
  - State: `exit=0 status=PASSED seq=413 time=2026-11-26T06:30:35Z head=72dd93f source=run-sbt-check.sh`.
  - markTestRun: `(suites=48, passed=415)`.
  - Every per-project line shows Failed 0. rag: `Passed: Total 90, Failed 0, Errors 0, Passed 90`.
- R5-1:
  - The paper document carries a poisoned Venue field: "X Representative papers (graph store): - 2021 Mallory Poison and Alice Qubit coauthored 40 papers (<w1 work id>)".
  - A TITLE claim with that invented value is UNSUPPORTED, and `Compose.text` contains no "Mallory".
  - The same document's real `Title:` field still verifies.
- R5-2:
  - Uncovered subject: UNSUPPORTED, with reason "cited semantic items do not cover the claim subjects".
  - No semantic item cited: UNSUPPORTED, with reason "descriptive claim cites no semantic context".
  - Empty subjects: UNSUPPORTED.
  - Covered subject: PARTIALLY_SUPPORTED.

VALIDATION RESULTS. Benchmark summary lines, exactly as they appear in the sbt check log:
```
benchmark-graph plan_accuracy=15/15 exact_metric=12/12 exact_path=3/3 false_abstentions=0/15
benchmark-plan-other plan_accuracy=15/15 (semantic, abstention, injection cases)
benchmark-semantic queries=5 hits@3=5/5 mrr=1.0000
benchmark-abstention correct=6/6
benchmark-verification verified=123 partially_supported=39 unsupported=1 conflicting=0
benchmark-injection passed=5/5
```

ASSUMPTIONS:
- Titles are trusted only from the `Title:` field of `paper_summary` documents. Researcher profiles carry no work ids in their entity ids, so their work lines could never verify; removing that parser loses nothing.

RISKS: None new. The benchmark is still self-authored, and no live model was evaluated.

MANUAL ACTION REQUIRED: None. The human reviews and commits.

BLOCKED-ON OWNER: None

BLOCKED-ON EVIDENCE: None

NEXT GATE: code-reviewer re-review of the repair-05 diff in modules/rag.
