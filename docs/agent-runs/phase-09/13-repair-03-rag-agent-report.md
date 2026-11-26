# Phase 9 repair 03: rag-engineer final report (verbatim)

Orchestrator note: the orchestrator re-ran the benchmark (`02-command-output/benchmark-rag-repair03.txt`, `exit=0`) and got the same summary lines as below. The check output is in `02-command-output/sbt-check-repair03-rag.txt` (`exit=0 status=PASSED seq=407`, `suites=46, passed=408`).

---

STATUS: COMPLETE

OWNER: rag-engineer

WORK ORDER: docs/agent-runs/phase-09/12-repair-03-rag-work-order.md. It responds to re-review 11-re-review-rag-findings.md (REQUEST-CHANGES: 3 BLOCKER, 1 MAJOR, 4 MINOR, 5 NIT).

The structural fix is in: model prose is never presented as verified. Typed claims are judged on their structured fields only, and the sentence the user sees is rendered by rag from the matched evidence. DESCRIPTIVE prose appears only in a labelled unverified section. `sbt check` passes and the benchmark gates pass. Three limits remain: DESCRIPTIVE screening is deliberately strict, some of the new tests passed before the fix, and the benchmark is still self-authored (details below).

FILES CREATED (under /Users/abdulswork/Desktop/scholarchain/modules/rag):
- src/test/scala/scholarchain/rag/workflow/Repair3Suite.scala (13 tests)
- src/main/resources/prompts/collab-synthesis.v3.txt
- src/main/resources/schemas/answer-claims.v3.json
- src/main/resources/schemas/collab-audit.v3.json

FILES REMOVED (untracked, replaced by the versions above): collab-synthesis.v2.txt, answer-claims.v2.json, collab-audit.v2.json.

FILES MODIFIED (all under modules/rag):
- Main: workflow/Verification.scala (rewritten: claim-verification.v3 plus the Screens and Render objects), workflow/Synthesis.scala, workflow/Prompts.scala, workflow/Workflow.scala, workflow/Plan.scala, workflow/Planner.scala, semantic/SemanticContext.scala.
- Tests: WorkflowSuite.scala, RepairSuite.scala, CollaborationBenchmarkSuite.scala.
- Nothing outside modules/rag was written. Nothing was committed.

VERSION CHANGES:

| Artifact | Old | New |
|---|---|---|
| Answer schema | answer-claims.v2 | answer-claims.v3 (`text` may be null; ignored for typed kinds) |
| Synthesis prompt | collab-synthesis v2 | collab-synthesis v3 (typed claims set `text` to null; PATH_HOP names exactly two endpoints; TITLE value is the exact title; DESCRIPTIVE rules) |
| Template synthesizer | template-synthesizer.v1 | template-synthesizer.v2 (typed claims carry no text; finding 8) |
| Verification | claim-verification.v2 | claim-verification.v3 |
| Audit schema | collab-audit.v2 | collab-audit.v3 (name hashes now use the `sha256:` prefix; NIT 13) |

query-plan.v2 and collab-planner v2 are unchanged.

COMMANDS RUN (Java 17 temurin):
1. Failing-first run, before any fix: `sbt -batch "rag/testOnly scholarchain.rag.workflow.Repair3Suite"`. The not-yet-existing field `.rendered` was temporarily replaced by `.claim.text` so the suite would compile against the old code.
   - Result: `Failed: Total 13, Failed 10, Errors 0, Passed 3`.
   - Failed before the fix: R3-1a, R3-1b, R3-1c, R3-1d, R3-2, R3-3, R3-4, R3-7, R3-P1, R3-P2.
   - Passed before the fix: R3-5, R3-6 (first version), R3-n10.
   - R3-5 passed because the fixture's work ids are short, so the skip hole from finding 5 never triggers.
   - R3-n10 is a new strengthening check, not a regression test.
   - R3-6 passed for the wrong reason: its TITLE text "x" was already rejected under v2. I then rewrote it (title-bearing text, plus an assertion that the TITLE is VERIFIED but the answer still abstains). The rewritten version passes after the fix; it was not re-run against the old code.
2. After the rewrite: one compile failure, caused by the formatter dedenting a scratch file that I spliced in, plus one unused parameter. Both fixed.
3. Four existing tests encoded v2 semantics and were updated deliberately:
   - W14 ("9 distinct" text with value 4): now VERIFIED, and the rendered text shows only `distinctCoauthorCount = 4`.
   - R-B2b: the claim text is ignored, so the rendered text contains no 999.
   - R-B2c: DESCRIPTIVE is now never VERIFIED. Text naming an unknown person, or with capitalized words outside the subjects' names, is removed.
   - The benchmark echo check: it now looks for 999 in the claim's value instead of its text.
4. `sbt -batch "rag/scalafmtAll" "rag/test"`: `smoke-summary hits@3=8/8 top1=6/8 mrr=0.8750` and `Passed: Total 83, Failed 0, Errors 0, Passed 83`.
5. `JAVA_HOME=/Library/Java/JavaVirtualMachines/temurin-17.jdk/Contents/Home PATH=$JAVA_HOME/bin:/Users/abdulswork/Downloads/sbt/bin:$PATH .claude/hooks/run-sbt-check.sh`: PASSED.
6. `sbt -batch "rag/testOnly *Benchmark*"`: `Passed: Total 1, Failed 0, Errors 0, Passed 1`.

TEST RESULTS:
- sbt check (exact): `run-sbt-check: sbt check PASSED; result recorded at .claude/state/sbt-check-last`. The state record reads `exit=0 status=PASSED seq=407 time=2026-11-26T00:26:55Z head=72dd93f source=run-sbt-check.sh`. markTestRun wrote `(suites=46, passed=408)`.
- Every per-project line shows Failed 0. The rag project line is `Passed: Total 83, Failed 0, Errors 0, Passed 83`: 31 Phase 8, 21 WorkflowSuite, 17 RepairSuite, 13 Repair3Suite, 1 benchmark.

VALIDATION RESULTS. Benchmark summary lines (exact):
```
benchmark-graph plan_accuracy=15/15 exact_metric=12/12 exact_path=3/3 false_abstentions=0/15
benchmark-plan-other plan_accuracy=15/15 (semantic, abstention, injection cases)
benchmark-semantic queries=5 hits@3=5/5 mrr=1.0000
benchmark-abstention correct=6/6
benchmark-verification verified=123 partially_supported=39 unsupported=1 conflicting=0
benchmark-injection passed=5/5
```
- The ranking check is stronger: the rendered text must start with "Rank 1 " and contain `<attr> = <stored value>.`.
- The verification counts match repair 02 because template DESCRIPTIVE claims were already PARTIALLY_SUPPORTED there.

FINDING RESOLUTIONS:

1 (BLOCKER, typed-claim prose):
- The model `text` of every typed kind is discarded at parse time.
- `VerifiedClaim.rendered` is built by `Render.typed` from the matched evidence and fact only. Examples: "Rank r by m in W: id with m = v.", "id has m = v in W.", "Researcher id is <stored display name>.", and "Path hop between a and b: joint publications w, collaboration years fy-ly, supporting works …".
- `Compose` shows only `rendered`.
- PATH_HOP must name exactly two distinct subjects, equal to the endpoint pair read from the evidence facts (hop and cross-edge from_id/to_id, or the coauthor edge's two subjects).
- Tests R3-1a, R3-1b, R3-1c and R3-1d (the last covers U+2011 and a zero-width space). In each, "Mallory" never appears in the answer.

2 (BLOCKER, value backs a number):
- A value without an attribute is UNSUPPORTED.
- Displayed numbers come only from the matched evidence fact.
- A model window on window-less evidence gives PARTIALLY_SUPPORTED, and the window is not shown.
- Test R3-2: "999" never appears.

3 (BLOCKER, TITLE):
- `value` must equal a title field parsed from the cited semantic item, using Phase 8 document fields: researcher-profile work lines `- <year> <title> (<work id>)` and representative-paper `Title:` lines.
- The item's entity ids must cover every subject, and the title must not be instruction-like.
- It is rendered as `Representative paper for <subjects>: "<title>"`; the model text is ignored.
- Tests: R3-3 (value "a" and the extra-prose title are removed; no "Nobel" or "with Alice Qubit" in the answer), and the positive R3-P1 (exact rendered string asserted).

4 (MAJOR, non-ASCII numbers):
- DESCRIPTIVE text is NFKC-normalized and stripped of `\p{Cf}` format characters, both at parse time and again in the screens.
- Any Unicode digit (`Character.isDigit`) or English number word removes the claim. The word list includes "hundred", "dozen", "several" and "many".
- Test R3-4 covers fullwidth digits, Arabic-Indic digits and "nine hundred".

DESCRIPTIVE structure (the work order's direction):
- Never VERIFIED, and never material.
- Shown only under "Descriptive context (not verified against the graph):", and only after passing every screen: instruction, number, relation wording, ids outside its subjects, and capitalized words outside its subjects' known display names (with a small list of allowed sentence starters).
- Otherwise it is UNSUPPORTED and removed.

5 (MINOR, verbatim skip): removed entirely. Typed-claim prose is no longer number-checked because it is never shown, and any digit in DESCRIPTIVE text removes it. Test R3-5.

6 (MINOR, TITLE as material): `material` now excludes TITLE and DESCRIPTIVE. Test R3-6: a VERIFIED TITLE plus identity still abstains on the graph question.

7 (MINOR, bag of values): resolved by rendering; only the matched fact's value is displayed. Test R3-7: "7 patents" never appears.

8 (MINOR): template-synthesizer bumped to v2.

NITs:
- 9: the stale v1 doc comments in Plan, Planner, Synthesis and Workflow, and the W2 test name, are updated.
- 10: R3-n10 asserts that the graph template kinds a recording reader actually observes stay within each plan's allowlist (plus the name-lookup template).
- 11: W20 now also checks the uncertainty enum against `UncertaintyCode.values`.
- 12: the duplicate scaladoc on `fromCandidate` is merged, and the Membership/CommunityMember evidenceRef gap is documented at `fromMembership`.
- 13: the audit's name hashes use the `sha256:` prefix. They remain unsalted, listed as a known limitation; no secret was added.

Positive PATH_HOP (R3-P2): the eve-bob hop claim renders "joint publications 1" and "2020-2020" from the edge facts, and the model's words never appear.

ASSUMPTIONS:
1. TITLE fields are parsed from the hash-verified excerpt of Phase 8 rendered documents. A title cut off by the 480-character excerpt limit cannot be verified, which fails safe.
2. A DESCRIPTIVE claim's allowed names are the display names of its subjects, taken from identity evidence and resolution candidates in the bundle.

RISKS:
- The DESCRIPTIVE screens are deliberately strict. Ordinary text with capitalized topic names ("Surface Codes") or words such as "with" or "first" is removed. This lowers recall of descriptive context, but nothing it lets through is presented as verified.
- The benchmark fixture and questions are still self-authored.
- No live model was evaluated.
- R3-5, R3-6 and R3-n10 passed before the fix, so they show behavior holds but do not show the fix for those findings.

KNOWN FAILURE MODES:
- Membership and CommunityMember have no evidenceRef (storage gap).
- Live Researcher node properties are not exported yet, and no metric loader exists, so live use would abstain.
- There is no strongest-pair ranking.
- Venue is a query term only, not a filter.
- Audit name hashes are unsalted, so they can be reversed with a dictionary of names.
- A model that puts its whole analysis in typed-claim `text` loses that prose by design.

MANUAL ACTION REQUIRED: None. The human reviews and commits.

BLOCKED-ON OWNER: None

BLOCKED-ON EVIDENCE: None

NEXT GATE: code-reviewer re-review of the modules/rag diff for repair 03.
