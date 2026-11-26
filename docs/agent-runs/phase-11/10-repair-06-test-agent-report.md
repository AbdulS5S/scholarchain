# Phase 11 repair 06: test-engineer final report (verbatim)

Copied by the orchestrator on 2026-11-26. Check log: `02-command-output/sbt-check-repair06-test.txt`
(`exit=1 status=FAILED seq=479 time=2026-11-26T15:50:50Z head=54fc436 source=run-sbt-check.sh`).
Orchestrator note: the agent's defect labels N3/N4 are renamed S1/S2 in later records to avoid clashing with the
reviewer's nits N1/N2.

---

STATUS: FAILED. `.claude/hooks/run-sbt-check.sh` exited 1, and `.claude/state/sbt-check-last` reads `exit=1 status=FAILED seq=479 time=2026-11-26T15:50:50Z head=54fc436 source=run-sbt-check.sh`. Every Phase 11 adversarial suite now passes, including D1-D5 and LlmGroundingSuite. The only failures are 2 tests in the restored Spark suite. They expose real production defects in `modules/spark`, so I left them failing.

OWNER: test-engineer

WORK ORDER: /Users/abdulswork/Desktop/scholarchain/docs/agent-runs/phase-11/10-repair-06-test-work-order.md (Phase 11 repair 06, items 1-6)

FILES CREATED:
- /Users/abdulswork/Desktop/scholarchain/tests/src/test/scala/scholarchain/tests/spark/GraphKnownCasesSuite.scala: the parked suite, restored with the N2 fixes. It compiled unchanged against the current Spark classpath.

FILES MODIFIED:
- /Users/abdulswork/Desktop/scholarchain/tests/src/test/scala/scholarchain/tests/core/ConfigAndUnicodeSuite.scala (N1): the raw invisible characters are now `"­", "​", "‍", "﻿", "⁠"`. A new check asserts their code points, so the test fails loudly if they are ever lost.
- /Users/abdulswork/Desktop/scholarchain/tests/src/test/scala/scholarchain/tests/hadoop/UnicodeAndMissingFieldsSuite.scala (item 4): `Names.normalize("Wei​Wang")` is now expected to give `"weiwang"` (the V3 / D5 contract). I added `Names.normalize("Wei　Wang") == "wei wang"` to prove a real Unicode space still separates tokens.
- /Users/abdulswork/Desktop/scholarchain/tests/src/test/scala/scholarchain/tests/services/Harness.scala (item 5):
  - `evidenceIdsIn` now matches `evidence:sc:(?:v2:(?:graph|semantic):|v1:)[0-9a-f]{32}`.
  - It now fails if the prompt contains no ids, so a future change to the id scheme cannot silently turn the scripts into ones that cite nothing.
- /Users/abdulswork/Desktop/scholarchain/tests/src/test/scala/scholarchain/tests/services/LlmGroundingSuite.scala (item 5): the fabricated id is now `EvidenceId.GraphV2Prefix + "f"*32`, a well-formed v2 id that is not in the bundle. An added check confirms that `EvidenceId.parse` accepts it. No assertion was weakened.
- Deleted: `tests/fixtures/pending-spark/GraphKnownCasesSuite.scala.pending` and its now-empty directory (item 3).
- N2 fixes in the restored suite:
  - The title now reads "distinct versus weighted degree: three joint works with b plus one with c is C=2, W=4".
  - The comment now says that w1 appears twice, as a reversed duplicate from the same source `dblp-sample`, and must count once.

(Orchestrator note: in the agent's message the N1 escapes were rendered as the raw characters; they are shown here as the `\uXXXX` escapes the report describes.)

COMMANDS RUN:
- `sbt -batch tests/scalafmtAll tests/test`: every non-Spark tests suite passed.
- `sbt -batch "tests/testOnly scholarchain.tests.spark.*"`: `Failed: Total 15, Failed 2, Errors 0, Passed 13`.
- `.claude/hooks/run-sbt-check.sh`: exit 1, status FAILED, seq=479.

TEST RESULTS (final `sbt check`, per-project summary lines in log order):
- Six empty aggregates: Total 0 each.
- datasets: Total 12, Passed 12.
- storage contract: Total 13, Passed 13.
- core: Total 82, Passed 82.
- services contract: Total 8, Passed 8.
- hadoop: Total 27, Passed 27.
- rag: Total 100, Passed 100.
- entity-resolution: Total 70, Passed 70.
- storage: Total 68, Passed 68.
- Two more aggregates (one includes services ApiSuite 19, the other the spark module suites): Total 19, Passed 19 and Total 57, Passed 57.
- **tests: `Failed: Total 119, Failed 2, Errors 0, Passed 117`** (104 previously, plus 15 Spark tests). Ignored 0.

Previously failing tests, current results:
- D1 (StorageFaultsSuite, S3 Vectors 408 retry): PASS. Suite 12/12.
- D2 (SemanticAdversarialSuite, Unicode-blank abstract): PASS. Suite 11/11.
- D3 (SemanticAdversarialSuite, metadata marker neutralization): PASS.
- D4 (ApiAdversarialSuite, cross-principal evidence): PASS. Suite 16/16.
- D5 (ConfigAndUnicodeSuite, invisible characters do not split tokens): PASS. Suite 11/11.
- UnicodeAndMissingFieldsSuite "fullwidth forms and emoji...": PASS. Suite 11/11.
- LlmGroundingSuite `:74` "fabricated evidence ids are never shown..." and `:95` "fabricated researcher ids and invented values...": both PASS. Suite 10/10.
- The other tests suites also pass: DuplicatesBlocksTeams 11/11, AdversarialXml 9/9, GraphStoreEdgeCases 6/6, MalformedDblp 5/5, BuildMarker 2/2.

Spark suite (GraphKnownCasesSuite): 15 total, 13 passed, 2 failed, 0 ignored. The two failures are the two conflicting-endpoint tests that were predicted to fail, and they did:
1. "conflicting match decisions: one mention is never authored by two researchers silently" (GraphKnownCasesSuite.scala:323):
   - Output: `mention m-conf produced AUTHORED edges for List(researcher:sc:v1:c17d624f811fc3bfc340787bfcec6c68, researcher:sc:v1:c5a741929cf850e247102756ed3b881f) with no violation recorded`.
   - Input: one mention `m-conf` with two accepted `match` links, to r1 (d1) and to r2 (d2).
   - Observed: 2 AUTHORED edges, and nothing in `violations` or `unresolved`.
   - Expected: at most 1 AUTHORED edge, or the conflict recorded as a violation or rejection.
2. "conflicting mention map: each input pair row is accounted for exactly once" (GraphKnownCasesSuite.scala:338):
   - Output: `one pair row became 2 edge supports and 0 rejects`, obtained 2, expected 1.
   - Input: mention map `m1->a, m2->b, m2->c` and one pair row (m1, m2, w1, 2020).
   - Observed: two coauthor edges (a-b and a-c) and 0 rejects.
   - Expected: the single row is accounted for exactly once. Either it becomes one edge support, or it is rejected with a reason code.

LlmGroundingSuite triage: the cause was in the test fixtures, not in production. The harness regex only matched legacy `ev:[gs]:` ids, so after rag repair 04 the scripted fake model cited no evidence. The `:74` fixture fabricated a legacy id, which is now malformed. Either way the response was rejected at the schema level, the synthesizer fell back to template claims, and the answer came back ANSWERED with 0 removed claims. With v2-aware fixtures, both adversarial assertions pass unchanged against production: fabricated ids are never shown, and the claims are counted as removed. No rag defect was found.

VALIDATION RESULTS: Format checks and compile with fatal warnings passed for all projects. The only failing step is the `tests / Test / test` stage (`sbt.TestsFailedException`).

ASSUMPTIONS:
- One mention resolved to two researchers by two accepted match decisions is a conflict. It must be recorded, never silently fanned out; this follows the explainable-merge and provenance invariants. On that basis I judged the tests correct and production wrong.
- "Accounted for exactly once" means a pair row must not inflate the coauthor graph because of an ambiguous mention map.

RISKS:
- If `spark-engineer` or the human decides the fan-out is intended, these two tests need an orchestrator-approved change of intent. I did not change them.
- The `evidenceIdsIn` non-empty assertion runs inside the fake model's script. If a future prompt carries no ids, the failure could surface indirectly, as a fallback, rather than as a direct assertion.

MANUAL ACTION REQUIRED: None.

BLOCKED-ON OWNER: spark-engineer, for defects N3 and N4:
- N3: modules/spark/src/main/scala/scholarchain/spark/Authorship.scala:28-31 and :57-62. Accepted links are left-joined on `mentionId` and grouped by `(researcherId, workId)`. Nothing detects a mention that has more than one accepted researcher.
- N4: modules/spark/src/main/scala/scholarchain/spark/Coauthorship.scala:30. `pairs.join(mA, ...).join(mB, ...)` fans out when a mention maps to several researchers, with no reject reason code.

BLOCKED-ON EVIDENCE: the final check log at /private/tmp/claude-503/-Users-abdulswork-Desktop-scholarchain/a91bf82c-a0de-4ac7-996d-f96096759695/scratchpad/check.log has the two `==> X` lines quoted above and `[error] Failed: Total 119, Failed 2, Errors 0, Passed 117`. The `.claude/state/sbt-check-last` line is `exit=1 status=FAILED seq=479`.

NEXT GATE: The orchestrator routes N3 and N4 to spark-engineer (or the human decides the intended conflict semantics). After that, rerun `.claude/hooks/run-sbt-check.sh` and send the change to code-reviewer.
