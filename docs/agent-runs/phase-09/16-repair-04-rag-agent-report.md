# Phase 9 repair 04: rag-engineer final report (verbatim)

Orchestrator notes:
- The first repair-04 run stopped on a usage limit before it wrote any file. The agent was resumed with the instruction to finish only the open items and to run `sbt check` and the benchmark once.
- The check output is in `02-command-output/sbt-check-repair04-rag.txt` (`exit=0 status=PASSED seq=410`, `suites=47, passed=413`). That log also contains the benchmark lines from the same run.

---

STATUS: COMPLETE

OWNER: rag-engineer

WORK ORDER: docs/agent-runs/phase-09/15-repair-04-rag-work-order.md. It answers re-review 14-re-review-2-rag-findings.md (REQUEST-CHANGES: 1 BLOCKER, 2 MAJOR, 1 MINOR, 5 NIT).

The rule is now applied to every remaining carrier: no model-authored string reaches the answer. sbt check passed and the benchmark passed. One limit: TITLE claims can now verify only against representative-paper documents. The declared benchmark corpus has none, so no TITLE can verify there (details under ASSUMPTIONS).

Resume note: the earlier run stopped on the usage limit before any repair-04 file was written. `git status` at resume showed only the repair-03 tree, so every item below was done in this run.

FILES CREATED (under /Users/abdulswork/Desktop/scholarchain/modules/rag):
- src/test/scala/scholarchain/rag/workflow/Repair4Suite.scala (5 tests)
- src/main/resources/prompts/collab-synthesis.v4.txt
- src/main/resources/schemas/answer-claims.v4.json

FILES REMOVED (untracked, replaced by the files above): collab-synthesis.v3.txt, answer-claims.v3.json.

FILES MODIFIED (all under modules/rag):
- Main:
  - workflow/Verification.scala: claim-verification.v4; `VerifiedClaim.shownIds` and `missingIds`; new DESCRIPTIVE and TITLE rules; `Screens.titles(item)`; `Render.semanticItem`; `hasNumber`. The old prose screens were removed.
  - workflow/Synthesis.scala: answer-claims.v4 parsing; template-synthesizer.v3.
  - workflow/Prompts.scala: loads collab-synthesis v4.
  - workflow/Workflow.scala: Compose prints existing ids only; semantic-only line; abstain text cleaning.
- Tests:
  - CollabFixtures.scala: `paperDocs` plus `Env(withPapers)`. These are off by default, so the declared benchmark corpus is unchanged.
  - Repair3Suite.scala: R3-6 and R3-P1 now use a representative-paper document.
  - WorkflowSuite.scala: W13, W16 and W17 updated to the v4 contract.
  - RepairSuite.scala: R-B2c rewritten for v4.
- Nothing was written outside modules/rag. Nothing was committed.

VERSION CHANGES:
- answer-claims v3 to v4:
  - `evidenceIds` must hold 1 to 12 ids matching `^ev:[gs]:[0-9a-f]{32}$`; anything else rejects the claim at parse time;
  - `text` is ignored for every kind.
- collab-synthesis v3 to v4: `text` is null for every kind; ids must be copied exactly from EVIDENCE_IDS; DESCRIPTIVE cites semantic ids covering its subjects; TITLE's subject is the work id.
- claim-verification v3 to v4.
- template-synthesizer v2 to v3: no claim text at all.
- Unchanged: query-plan.v2, collab-planner v2, collab-audit.v3.

COMMANDS RUN (Java 17 temurin):
1. Failing-first: `sbt -batch "rag/testOnly scholarchain.rag.workflow.Repair4Suite"` before any main-code change, after fixing a name clash in the test itself (`run` versus `CollabFixtures.run`).
   - Result: `Failed: Total 5, Failed 5, Errors 0, Passed 0`.
   - The failing tests were R4-1, R4-2, R4-3, R4-4 and R4-n9.
2. `sbt -batch "rag/scalafmtAll" "rag/test"`:
   - First run: 3 failures. W13, W16 and R-B2c still encoded the v3 DESCRIPTIVE-text semantics, so I updated them to v4.
   - Then: `Passed: Total 88, Failed 0, Errors 0, Passed 88`.
3. `JAVA_HOME=/Library/Java/JavaVirtualMachines/temurin-17.jdk/Contents/Home PATH=$JAVA_HOME/bin:/Users/abdulswork/Downloads/sbt/bin:$PATH .claude/hooks/run-sbt-check.sh` (once): PASSED.
4. `sbt -batch "rag/testOnly *Benchmark*"` (once): `Passed: Total 1, Failed 0, Errors 0, Passed 1`.

TEST RESULTS:
- sbt check (exact): `run-sbt-check: sbt check PASSED; result recorded at .claude/state/sbt-check-last`.
- State: `exit=0 status=PASSED seq=410 time=2026-11-26T06:10:08Z head=72dd93f source=run-sbt-check.sh`.
- markTestRun: `(suites=47, passed=413)`.
- Every per-project line shows Failed 0.
- rag: `Passed: Total 88, Failed 0, Errors 0, Passed 88` = 31 Phase 8 + 21 WorkflowSuite + 17 RepairSuite + 13 Repair3Suite + 5 Repair4Suite + 1 benchmark.

VALIDATION RESULTS (benchmark summary lines, exact):
```
benchmark-graph plan_accuracy=15/15 exact_metric=12/12 exact_path=3/3 false_abstentions=0/15
benchmark-plan-other plan_accuracy=15/15 (semantic, abstention, injection cases)
benchmark-semantic queries=5 hits@3=5/5 mrr=1.0000
benchmark-abstention correct=6/6
benchmark-verification verified=123 partially_supported=39 unsupported=1 conflicting=0
benchmark-injection passed=5/5
```

FINDING RESOLUTIONS:

Finding 1 (BLOCKER, evidence ids):
- `AnswerClaims.fromJson` rejects a claim with an empty id list, more than 12 ids, or any malformed id. The rejection goes through the bounded retry and then the template fallback.
- Compose prints only `VerifiedClaim.shownIds`, which are parsed ids that exist in the bundle. Missing ids are reported as "N cited ids not found".
- R4-1 uses the reviewer's forged-id claim. "Mallory" and "999" never appear, and the parser rejects a forged id.

Finding 2 (MAJOR, DESCRIPTIVE prose):
- Model DESCRIPTIVE text is ignored entirely. No screen is involved.
- The labelled section is rendered from the cited semantic items' store fields only: index, doc type, entity ids, similarity, source pointer and evidence id, with no excerpt.
- The cited items' entity ids must cover every subject. A claim with no cited semantic item is UNSUPPORTED.
- R4-2 uses the reviewer's lowercase example, citing both identity evidence and a semantic item. "mallory" does not appear in any letter case, and the prose does not appear.

Finding 3 (MAJOR, TITLE parsing):
- `Screens.titles(item)` reads only two places:
  - the representative-paper `Title:` field at its fixed position, anchored as `^Representative paper [..] Title: … Work: … Year:`;
  - work lines inside the "Representative papers (graph store …):" section of a researcher profile.
- The captured work id must be in `item.entityIds`.
- Both sides of the comparison are normalized the same way (NFKC, format characters removed, cleaned), which also closes NIT 5.
- Rendered as `Representative paper for <subjects>: "<title>" [<semantic item fields>]`, and shown only in the labelled descriptive section.
- R4-3 (poisoned topic label) is UNSUPPORTED. The positive R3-P1 still verifies, now against a representative-paper document.

Finding 4 (MINOR, number screen):
- `hasNumber` now checks `\p{N}` on the raw text, then digit code points after NFKC, then number words, then lowercase Roman numerals of two or more letters.
- R4-4 covers Osmanya digits, U+2178 and "xiv".
- No answer path runs model prose through this screen any more; it stays as a tested utility.

NITs:
- 6: the stale v2 text in Synthesis.scala is fixed, and W17 uses `AnswerClaims.SchemaVersion`.
- 7: the CoauthorList render joins subjects with ", ".
- 8: candidate affiliations and source ids in the abstain text go through `Untrusted.clean`.
- 9: a semantic-only answer stays Answered and gets the explicit line "This answer is descriptive context only, no verified graph claims." Test R4-n9.

STRINGS THAT REACH THE ANSWER (Compose and everything it calls). None of these is model-authored text:
1. Fixed text:
   - abstain heads;
   - plan-failure, store-failure and audit-failure messages;
   - the "Descriptive context (not verified against the graph):" heading;
   - the semantic-only line;
   - the "N unsupported and M conflicting claims were removed" line;
   - "Missing or uncertain:" and "Note:" prefixes;
   - MethodNotes;
   - partially-supported reasons, which are verifier constants;
   - resolver reasons (fixed text with counts and basis enum names);
   - basis texts.
2. User text:
   - names, through `Compose.shown`, which echoes a name only when it is short and not instruction-like, cleaned, and otherwise prints "you supplied".
3. Store data:
   - typed-claim renderings (`Render.typed`), built from matched GraphFacts only: ids, metric names and values, display names, community and component ids, years and work ids;
   - descriptive and title lines (`Render.semanticItem`): index, doc type, entity ids, score, s3Ref and evidence id, all cleaned;
   - TITLE text, which is equal to a fixed title field of the store document;
   - candidate lines in the abstain text, cleaned;
   - identity notes, made of ids plus fixed basis text;
   - missing-evidence notes, made of system strings with ids, years and enum metric names.
4. Rag-generated:
   - evidence ids that exist in the bundle;
   - missing-id counts;
   - uncertainty sentences, mapped from the closed `UncertaintyCode` enum.
5. Model-derived but not model text: a model's TITLE `value` is displayed only when it equals the normalized store title, so the displayed string is the store string.

ASSUMPTIONS:
1. Researcher-profile entity ids hold the researcher, topic and institution ids, not work ids. Their work-line titles therefore never verify. This fails safe; titles verify against representative-paper documents.
2. The representative-paper document is added only through `Env(withPapers = true)` for the TITLE tests. The declared benchmark corpus is unchanged.
3. NIT 9 choice: keep the answer Answered and add the explicit line, rather than abstaining.

RISKS:
- The benchmark fixture is self-authored.
- No live model was evaluated.
- The declared benchmark corpus has no representative-paper documents, so no TITLE claim can verify there.

KNOWN FAILURE MODES:
- Membership and CommunityMember facts have no evidenceRef (storage gap).
- Live Researcher node properties are not exported, and no metric loader exists, so live use would abstain.
- There is no strongest-pair ranking.
- Venue is a query term only.
- Audit name hashes are unsalted.
- A model's prose is never shown, by design.

MANUAL ACTION REQUIRED: None. The human reviews and commits.

BLOCKED-ON OWNER: None

BLOCKED-ON EVIDENCE: None

NEXT GATE: code-reviewer re-review of the modules/rag diff for repair 04.
