# Phase 9 review of rag repair 05 (changes only): code-reviewer report (verbatim)

Verdict: **APPROVE**. No BLOCKER, MAJOR or MINOR finding; 2 optional NITs.

---

STATUS: COMPLETE

OWNER: code-reviewer

WORK ORDER: Review of the Phase 9 rag-engineer repair 05 changes only: MAJOR 1, MINOR 2 and NIT 3 from /Users/abdulswork/Desktop/scholarchain/docs/agent-runs/phase-09/17-re-review-3-rag-findings.md. I read:
- 19-repair-05-rag-work-order.md
- 20-repair-05-rag-agent-report.md
- 02-command-output/sbt-check-repair05-rag.txt
- prompt.md
- /Users/abdulswork/Desktop/scholarchain/modules/rag/src/main/scala/scholarchain/rag/workflow/Verification.scala
- /Users/abdulswork/Desktop/scholarchain/modules/rag/src/test/scala/scholarchain/rag/workflow/Repair5Suite.scala
- for context only: Templates.scala:349-384, the docType constants in rag/semantic, and R3-P1 at Repair3Suite.scala:246-271

FILES CREATED: None
FILES MODIFIED: None
COMMANDS RUN: None. I have no shell, so I used only Read and Grep.

TEST RESULTS (from the supplied log; I re-ran nothing)
- Line 5 of the log: `exit=0 status=PASSED seq=413 ... head=72dd93f source=run-sbt-check.sh`.
- Repair5Suite (line 170): `0 failed, 0 ignored, 2 total`.
- Repair3Suite (line 167): 13/13 passed. That suite contains R3-P1.
- rag (line 248): `Passed: Total 90, Failed 0`. That is the previous 88 plus 2.
- Line 318: `suites=48, passed=415`. That is the previous 47/413 plus 1 suite and 2 tests.
- Every "Passed: Total" line shows Failed 0.
- Benchmark lines 236-241 match the report word for word:
  - graph 15/15, 12/12, 3/3, false_abstentions 0/15
  - plan-other 15/15
  - semantic hits@3=5/5, mrr=1.0000
  - abstention 6/6
  - verification 123/39/1/0
  - injection 5/5
- UNVERIFIED: the failing-first result (`Failed: Total 2, Failed 2`). No raw output was supplied. My own trace of the repair-04 code agrees with it (see item 2 below).

VALIDATION RESULTS

Verdict: APPROVE. MAJOR 1, MINOR 2 and NIT 3 are closed. There is no BLOCKER, MAJOR or MINOR finding. The two NITs below are optional.

How each item checks out:

1. MAJOR 1 is CLOSED.
   - `fromProfile`, `ProfileSection` and `ProfileWork` are gone. Grep across modules/rag/src finds none of them.
   - `Screens.titles` (Verification.scala:272-278) returns Nil unless `item.docType == "paper_summary"`.
   - The only pattern left is `PaperTitle` (Verification.scala:265-266): `^Representative paper \[[^\]]*\] Title: (.+?) Work: (work:\S+) Year: `.
     - It has no MULTILINE flag, so `^` matches only at the start of the excerpt.
     - The capture is lazy, so group 1 always starts right after the fixed `Title: ` header and ends at the first ` Work: work:… Year: ` sequence.
     - In the template (Templates.scala:360-363), Title sits directly between the fixed header and the Work and Year lines. Venue, Topics and Authors all come after `Year:`, so they cannot reach group 1.
   - The work-id check is kept: `case (t, w) if item.entityIds.contains(w)` at line 277.
   - The subject-coverage, instruction-screen and normalization checks in `title` are unchanged (lines 156-162).
   - Other document types: only Templates.scala:374 produces `"paper_summary"`. Profiles, communities, topics, institutions and `paper_abstract_chunk` (Chunking.scala:43, whose own `Title:`/`Work: …; year` format would not match anyway) return Nil.
   - I found no remaining path from a non-title field to a VERIFIED title. The one leftover edge case is NIT 1.
2. R5-1 is valid (Repair5Suite.scala:48-72).
   - It builds a real `Templates.representativePaper` document (docType paper_summary) whose Venue holds the reviewer's poisoned line with w1's own work id.
   - It asserts that the poisoned text is inside the 480-character excerpt, that the TITLE claim is UNSUPPORTED, and that `Compose.text` has no "Mallory".
   - It asserts that the real title on the same document still verifies. That is a positive control: it proves the docType and entityIds preconditions hold, so the negative result is not passing for an unrelated reason.
   - On the repair-04 code, the unanchored `ProfileSection` would have matched inside Venue and returned VERIFIED (my review 17 trace), so this test fails before the fix.
3. MINOR 2 and NIT 3 are CLOSED.
   - Verification.scala:140 now reads `if c.subjects.isEmpty || !c.subjects.forall(covered.contains)`.
   - R5-2 (Repair5Suite.scala:74-103) checks the status, and the reason where one applies, for each case:

| Case | Asserted status | Asserted reason |
|---|---|---|
| Uncovered subject (alice on a paper item) | UNSUPPORTED | "cited semantic items do not cover the claim subjects" |
| Cites only graph IDENTITY evidence, no semantic item | UNSUPPORTED | "descriptive claim cites no semantic context" |
| Empty subjects | UNSUPPORTED | (status only) |
| Covered subject (positive control) | PARTIALLY_SUPPORTED | (status only) |

   - Without line 140's `isEmpty` guard, the empty-subjects assertion would fail. That matches the reported failing-first result for R5-2.
4. No other behaviour changed, as far as the files show.
   - The `descriptive` and `title` bodies, the class scaladoc (lines 40-45) and `Render.semanticItem` match the report and review 17.
   - The verifier stays claim-verification.v4 (line 49). That is acceptable under the work order: the change only narrows what can verify.
   - R3-P1 (Repair3Suite.scala:246-271) cites a paper_summary item, and Repair3Suite passed 13/13. It still verifies.
   - The benchmark verification counts (123/39/1/0) are the same as before the repair.
   - UNVERIFIED: that only these two files changed, and nothing outside modules/rag. No `git diff` was supplied. Both files are under modules/rag/**, which rag-engineer owns. The storage entries in the git status belong to earlier rounds.
5. The log is confirmed: PASSED, Repair5Suite 2/2, and the benchmark lines (see TEST RESULTS).

Findings:
1. NIT (Verification.scala:266): if a paper's own Title text contains ` Work: work:<own id> Year: `, the lazy capture returns a shorter, earlier part of that same title. It is still Title-field text, so this is not field confusion and needs no change. A tighter alternative is to take the capture from the template's fixed line break or field order.
2. NIT (20-repair-05-rag-agent-report.md:26): the failing-first result is stated but no raw output was filed. If you want it on record, add it to 02-command-output.

Phase 9 gate (prompt.md:70-77):
1. User text cannot become arbitrary database code: PASS. Unchanged in this repair.
2. Ambiguous researcher names do not silently resolve to one identity: PASS. Unchanged.
3. Every numerical and path claim has evidence IDs: PASS. Unchanged.
4. Unsupported claims are removed, weakened, or explicitly labelled: PASS. The MAJOR 1 gap is closed, and DESCRIPTIVE coverage, including empty subjects, is now enforced and tested.
5. Prompt injection tests pass: PASS. benchmark-injection passed=5/5, and R5-1 now covers a poisoned field on a paper document.
6. Deterministic graph and semantic retrieval are evaluated separately: PASS (log lines 236 and 238).
7. Code review returns APPROVE: MET for the repair-05 scope, with this verdict.

ASSUMPTIONS
- The tree I read is the tree checked at seq=413.
- `SemanticContextFormat.excerpt` turns the template's line breaks into spaces, so `PaperTitle` can match. R3-P1 and R5-1 verifying against real template output confirms this.

RISKS
- A poisoned real Title field remains the accepted residual risk. It is shown only under the "not verified against the graph" section and is never material.
- The benchmark corpus is self-authored, and no live model was evaluated.

MANUAL ACTION REQUIRED: The human reviews and commits.

BLOCKED-ON OWNER: None

BLOCKED-ON EVIDENCE: None. The optional items are the raw failing-first output and a `git diff --stat` to confirm scope.

NEXT GATE: The orchestrator files this review under docs/agent-runs/phase-09/. The human records the Phase 9 decision and commits.
