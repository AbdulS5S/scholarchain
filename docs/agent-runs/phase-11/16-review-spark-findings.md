# Phase 11: code-reviewer review of repair 07 (spark) (verbatim)

Copied by the orchestrator on 2026-11-26. Verdict for scope (modules/spark/** + GraphKnownCasesSuite N2): **APPROVE**.
Orchestrator note: the reviewer's R1-R3 in this report are referred to as SR1-SR3 elsewhere, to avoid clashing with
`13-re-review-findings.md` R1-R9. SR1 (minor), SR2 and SR3 (nits) are recorded as residual risks and not routed in
this phase.

---

STATUS: COMPLETE

OWNER: code-reviewer

WORK ORDER: /Users/abdulswork/Desktop/scholarchain/docs/agent-runs/phase-11/11-repair-07-spark-work-order.md (review of spark-engineer repair 07, S1/S2, plus N2 in GraphKnownCasesSuite)

FILES CREATED: None
FILES MODIFIED: None

COMMANDS RUN: None. I have no shell. I only read and searched files.

TEST RESULTS: I did not run any tests. The recorded evidence at /Users/abdulswork/Desktop/scholarchain/docs/agent-runs/phase-11/02-command-output/sbt-check-repair07-spark-status.txt reads `exit=0 status=PASSED seq=482 head=54fc436`, and `.last-test-run` shows result=PASSED, suites=60, passed=556, failed=0, run_id=9cda0565-c6e8-43e4-9854-d13e158e53f4. That matches the agent report line by line. The per-suite pass for GraphKnownCasesSuite :289 and :326 rests on the agent's `testOnly` claim (Total 15, Failed 0). No raw log of that run was supplied, so it is UNVERIFIED beyond the aggregate marker.

VALIDATION RESULTS

Verdict: APPROVE for this scope (modules/spark/** and the GraphKnownCasesSuite N2 check). No critical or major findings.

What I checked:
- **S1 is fixed.** In `/Users/abdulswork/Desktop/scholarchain/modules/spark/src/main/scala/scholarchain/spark/Authorship.scala`:
  - Lines 45-52: accepted links are grouped by `mentionId` with `countDistinct(researcherId)`. A mention with more than one distinct researcher is a conflict.
  - Lines 53-62: each conflicting mention is recorded once in `violations` with `conflicting_resolution`, a null `researcherId`, and sorted `candidateResearcherIds` and `decisionIds`. Both decision ids are kept, so the conflict is explainable (invariant 3).
  - Line 64: conflicting mentions are removed with `left_anti` before the join, so they are withheld from AUTHORED.
- **S2 is fixed.** In `/Users/abdulswork/Desktop/scholarchain/modules/spark/src/main/scala/scholarchain/spark/Coauthorship.scala`:
  - Lines 34-41: the mention map is reduced to one row per mention (min and max researcherId; conflict when they differ) before the two joins at line 52, so the joins cannot fan out.
  - Lines 57-60: `conflicting_resolution` has the highest priority among the reject reasons.
  - Both stages use the same constant, `Authorship.ConflictingResolution`, and the same meaning of conflict (more than one distinct researcher).
  - All-null map entries become `unresolved_endpoint` through the `coalesce` at line 58, which is correct.
- **Distribution safety and determinism.**
  - Only `groupBy`/`agg`, joins and `sort_array(collect_set(...))` are used, plus deterministic `min`/`max`.
  - No `collect`, `toLocalIterator`, `rand` or `monotonically_increasing_id` appears in Authorship.scala or Coauthorship.scala (grep found none).
- **Provenance in rejected records.**
  - `/Users/abdulswork/Desktop/scholarchain/modules/spark/src/main/scala/scholarchain/spark/CollaborationJob.scala:512-520`: authorship violations keep `rejectStage`, `reasonCode`, `recordRef` = mentionId and `workId`, and `detail` now also carries the candidates and decision ids. The rejected-record column shape is unchanged.
  - Coauthorship conflict rejects keep `mentionA`/`mentionB`, `sourceDatasetId` and `sourceRecordId` (Coauthorship.scala:77-89).
- **No contract drift into core.** The only core import in the Spark files is `scholarchain.core.TimeWindow`. Core has no reason-code enum (grep for `dangling_researcher|unresolved_endpoint|ReasonCode|RejectReason` under modules/core found nothing), so the new code is a Spark-internal string, consistent with the existing codes.
- **The tests would fail if the fix were reverted.**
  - `/Users/abdulswork/Desktop/scholarchain/modules/spark/src/test/scala/scholarchain/spark/CollaborationPipelineSuite.scala:274-278`: the old code produces AUTHORED edges for r1, r2 and r3, not `List(r3)`, and its violations have no `candidateResearcherIds` column. The test checks the decision ids `d1, d2` and the count reconciliation (lines 288-291).
  - Same file, lines 310-315: the old code produces 2 edges and 0 rejects, so `edges.count() == 0` fails.
  - GraphKnownCasesSuite :320-323 and :334-338 also fail on the old behavior.
- **N2 is fixed.** In `/Users/abdulswork/Desktop/scholarchain/tests/src/test/scala/scholarchain/tests/spark/GraphKnownCasesSuite.scala`:
  - Line 210: the title now reads "three joint works with b plus one with c is C=2, W=4". This matches the asserts at lines 250-251.
  - Lines 221-222: the comment now says "reversed duplicate, same source dataset dblp-sample". This matches the fixture at line 31, where every row is `dblp-sample`.
- **Ownership.** All four changed Spark files are under `modules/spark/**`, which spark-engineer owns. GraphKnownCasesSuite belongs to test-engineer. The repair 07 report lists no change to it, but no `git diff` was supplied, so "spark-engineer did not touch tests/**" is UNVERIFIED.

Findings:

- **R1. Severity: minor (existing edge cases, not introduced by this repair). Owner: spark-engineer.**
  - Where: Authorship.scala:21-23 (the doc claim) and :80-89, :105-124.
  - Problem: the claim "each violating mention appears exactly once, so authored mentions + unresolved + violations = mentions", repeated in the report, does not hold in three cases:
    - (a) A mention with two accepted `match` links to the same malformed id (different decision ids) gives two `malformed_researcher_id` rows. Conflict detection does not catch it because there is only one distinct researcher, and the join at line 65 duplicates the row.
    - (b) An AUTHORED aggregate whose researcher and work are both missing gives one `dangling_researcher` row and one `dangling_work` row for each of its mentions.
    - (c) A mention with one `match` link to r1 and another `match` link with a null `researcherId` is counted as both unresolved (line 69) and authored. `countDistinct` and `collect_set` ignore nulls, so this is not seen as a conflict.
  - Failure input: (a) links `(m, "researcher:bad", d1, match)` and `(m, "researcher:bad", d2, match)`. (b) a mention on a work that is not in `works`, linked to a researcher who is not in `researchers`.
  - Impact: in these malformed-input cases the count reconciliation is off by one per affected mention. This is reporting accuracy only. Nothing is silently dropped or fanned into AUTHORED.
  - Fix: dedupe violations per `(mentionId, reasonCode)` with a priority order, or correct the stated invariant.
- **R2. Severity: nit. Owner: spark-engineer.**
  - Where: Coauthorship.scala:57-60 and 77-89.
  - Problem: a `conflicting_resolution` pair reject does not record which researchers the conflicting endpoint mapped to. In the pipeline, Authorship already withholds conflicting mentions from `mentionMap`, so this branch is defensive and Authorship's violation row carries the candidates. For a direct caller of `Coauthorship.build`, the reject is less explainable than the Authorship one.
- **R3. Severity: nit. Owner: test-engineer.**
  - Where: GraphKnownCasesSuite.scala:320-323.
  - Problem: `authoredBy.size <= 1 || flagged > 0` would also pass if the code silently picked one researcher. The module test at CollaborationPipelineSuite.scala:274-291 pins the exact withholding behavior, so coverage is adequate overall.

ASSUMPTIONS:
- The four Spark files as they stand in the working tree are the repair 07 diff. No `git diff` was supplied, so I reviewed the current file contents rather than a delta.

RISKS:
- Downstream readers of the authorship rejected `detail` JSON now see the extra fields `candidateResearcherIds` and `decisionIds`, an additive change. No core contract governs this JSON (verified by grep).

MANUAL ACTION REQUIRED: None

BLOCKED-ON OWNER: None

BLOCKED-ON EVIDENCE: None for the verdict. The supplied evidence lacks a `git diff` for modules/spark and tests/ and a raw log of the GraphKnownCasesSuite `testOnly` run, so those two points are UNVERIFIED as noted above.

NEXT GATE: test-engineer re-runs GraphKnownCasesSuite (as the repair report proposes). Optionally, R1 is routed to spark-engineer as a follow-up minor work order.
