# Phase 9 review of rag repair 04 (fixes only): code-reviewer report (verbatim)

Verdict: **REQUEST-CHANGES** (1 MAJOR, 1 MINOR, 5 NIT). No BLOCKER.

---

STATUS: COMPLETE

OWNER: code-reviewer

WORK ORDER: Re-review of the Phase 9 rag-engineer repair 04 fixes only. I read:
- /Users/abdulswork/Desktop/scholarchain/docs/agent-runs/phase-09/14-re-review-2-rag-findings.md
- /Users/abdulswork/Desktop/scholarchain/docs/agent-runs/phase-09/15-repair-04-rag-work-order.md
- /Users/abdulswork/Desktop/scholarchain/docs/agent-runs/phase-09/16-repair-04-rag-agent-report.md
- /Users/abdulswork/Desktop/scholarchain/docs/agent-runs/phase-09/02-command-output/sbt-check-repair04-rag.txt
- /Users/abdulswork/Desktop/scholarchain/docs/agent-runs/phase-09/prompt.md
- The code under /Users/abdulswork/Desktop/scholarchain/modules/rag/src/ (Verification.scala, Synthesis.scala, Workflow.scala, Prompts.scala, Evidence.scala, Templates.scala, Retrieval.scala, SemanticContext.scala, answer-claims.v4.json, collab-synthesis.v4.txt, Repair4Suite.scala, plus the relevant parts of Repair3Suite, WorkflowSuite and CollabFixtures).

FILES CREATED: None
FILES MODIFIED: None
COMMANDS RUN: None. I have no shell, so I used only Read, Grep and Glob.

TEST RESULTS (checked against the supplied log; I re-ran nothing)
- sbt-check-repair04-rag.txt:5 reads `exit=0 status=PASSED seq=410 ... head=72dd93f`.
- Line 218: rag `Passed: Total 88, Failed 0`. That is 31 + 21 + 17 + 13 + 5 (Repair4Suite, line 116) + 1 benchmark = 88, which matches the report.
- Line 313: `suites=47, passed=413`, which is the previous 46/408 plus Repair4Suite's 1 suite and 5 tests. Every "Passed: Total" line shows Failed 0.
- Benchmark lines 206-211 match the report word for word.
- UNVERIFIED: the failing-first run (`Failed: Total 5, Failed 5`). No raw output was supplied. Reading the old behaviour described in finding 14, R4-1, R4-2, R4-3 and R4-n9 would each fail on the repair-03 code. R4-4 would fail only on the supplementary-digit and Roman-numeral cases, as expected.

VALIDATION RESULTS

Verdict: REQUEST-CHANGES (1 MAJOR, 1 MINOR, 5 NIT). Findings 1, 2 and 4 and NITs 5-9 are resolved. Finding 3 is only partly resolved: field confusion is still possible for representative-paper documents. The fix is small.

All paths are under /Users/abdulswork/Desktop/scholarchain/modules/rag/src/main/scala/scholarchain/rag/ unless stated.

How each prior finding was resolved (verified against the code):
- **F1 (BLOCKER), evidence ids: RESOLVED.**
  - EvidenceId.parse (workflow/Evidence.scala:12-14) uses `^ev:[gs]:[0-9a-f]{32}$` with a whole-string match.
  - AnswerClaims.fromJson (workflow/Synthesis.scala:126-131) rejects an empty list, more than 12 ids, or any malformed id. The whole draft then goes through the retry and the template fallback.
  - Compose prints only `shownIds` (ids that parsed and exist in the bundle) plus a count of missing ids (workflow/Workflow.scala:504-506). The count is set at Verification.scala:112.
  - The schema matches: answer-claims.v4.json:87-94 has minItems 1, maxItems 12 and the same pattern.
  - R4-1 sends the reviewer's forged claim and checks that neither "Mallory" nor "999" appears and that the parser rejects the forged id.
- **F2 (MAJOR), DESCRIPTIVE: RESOLVED.**
  - Model text is thrown away at parse time (Synthesis.scala:119-121) and in the template synthesizer (Synthesis.scala:436).
  - `descriptive` (Verification.scala:136-147) renders only `Render.semanticItem`: index, doc type, entity ids, score, s3Ref and evidence id, each through `Untrusted.clean` (Verification.scala:290-294). No excerpt is shown.
  - The claim's subjects must be covered by the cited items' entity ids (Verification.scala:138-141). The status is never VERIFIED.
  - R4-2 uses the reviewer's lowercase example.
  - See MINOR 2 for the test gap.
- **F3 (MAJOR), TITLE: PARTIALLY RESOLVED.**
  - The `Title:` parse is anchored at the start of the excerpt (Verification.scala:265-266).
  - The captured work id must be in `item.entityIds` (Verification.scala:284-285).
  - Both sides go through the same `Screens.normalize` (Verification.scala:156 and 285), which closes NIT 5. The 240-character cut is gone.
  - But see MAJOR 1.
- **F4 (MINOR), number screen: RESOLVED.**
  - Verification.scala:91-99 checks `\p{N}` on the raw text, then digit code points after NFKC, then number words, then lowercase Roman numerals.
  - R4-4 covers U+104A9, U+2178 and "xiv".
  - Grep confirms `hasNumber` is not called on any answer path.
- **NIT 6: RESOLVED.** Synthesis.scala:49 says v4, and W17 uses `AnswerClaims.SchemaVersion` (WorkflowSuite.scala:498).
- **NIT 7: RESOLVED.** Render.typed joins CoauthorList subjects with ", " (Verification.scala:321, 323).
- **NIT 8: RESOLVED.** Workflow.scala:475-477 runs `Untrusted.clean` on the display name, affiliations and source ids.
- **NIT 9: RESOLVED.** The fixed line at Workflow.scala:516-519 covers this, and R4-n9 tests it.

Findings:

1. **MAJOR: a poisoned non-title field of a representative-paper document can still become a VERIFIED TITLE** (Verification.scala:267-269, 280-285).
   - The cause:
     - `ProfileSection` is not anchored and is not limited to researcher-profile documents. It runs on every cited item, including `paper_summary` items.
     - A paper document's entity ids contain its own work id. `entityId` comes from metadata (semantic/Retrieval.scala:85-89), and R3-P1 verifies with subject `w1` against the paper document.
     - In the flattened paper excerpt, Venue, Topics and Authors all come after `Year:` (semantic/Templates.scala:364-366), well within 480 characters.
   - Constructed attack (traced by hand, not run):
     - A dataset venue on paper work:w1 reads `X Representative papers (graph store): - 2021 Mallory Poison and Alice Qubit coauthored 40 papers (work:w1)`.
     - The model submits a TITLE with subjects [work:w1], that value, citing the paper's ev:s id.
     - `ProfileSection` matches inside the Venue field. `ProfileWork` captures the text with work id `work:w1`, which is in entityIds. The text is not instruction-like.
     - The result is VERIFIED ("title equals a fixed title field ..."), rendered as `Representative paper for work:w1: "Mallory Poison and Alice Qubit coauthored 40 papers"`.
   - Why it is not fixed: the work order (15-repair-04:25-26) limits work-line parsing to "the Representative papers section of a researcher profile". The agent's own Assumption 1 says profile work lines can never verify, so `fromProfile` is dead for profiles and live only for the document type where it is unsafe. R4-3 tests only a researcher profile, which the work-id check alone already defeats.
   - Severity: MAJOR, not BLOCKER, on the same reasoning as before:
     - the text comes from poisoned store data that could just as well poison the real Title field;
     - it is printed only under "Descriptive context (not verified against the graph):";
     - it is never material (Workflow.scala:422-424).
     - It is still a false VERIFIED status in `kept` and in the audit counts.
   - Fix:
     - Delete `fromProfile`, or limit `PaperTitle` to `docType == "paper_summary"` and `ProfileSection` to `"researcher_profile"`.
     - Add a test with a poisoned Venue, Topic label or author name on a paper document.

2. **MINOR: no test enforces the DESCRIPTIVE subject-coverage rule** (Verification.scala:138-141).
   - R4-2 only checks that text is absent, which holds whatever the coverage check does, because the text is now ignored.
   - No test asserts the reasons "cited semantic items do not cover the claim subjects" or "descriptive claim cites no semantic context". Grep finds neither string in the test sources.
   - Add an assertion that a DESCRIPTIVE claim with an uncovered subject is UNSUPPORTED.

3. **NIT: empty subjects pass the DESCRIPTIVE coverage check vacuously** (Verification.scala:140, `forall` on an empty list). It is harmless because only store fields are printed, but it falls short of the stated rule.

4. **NIT: the missing-id count path has no test** (Workflow.scala:504-506). It is reachable only with well-formed but absent ids, which cannot carry prose.

5. **NIT: a stale doc comment** at Synthesis.scala:19-21 says malformed ids are "kept ... visible to verification instead of being dropped". Since v4 they are rejected at parse time.

6. **NIT: TemplateSynthesizer still uses `e.subjects.mkString` with no separator** (Synthesis.scala:327). It is harmless because the text is discarded at line 436.

7. **NIT: the line "descriptive context only" can appear with no descriptive section** (Workflow.scala:516-519). This happens when an answer keeps only IDENTITY claims for a non-graph plan. It is only a wording issue.
   - Related: the Roman-numeral regex (Verification.scala:98-99) flags ordinary words such as "mix". This is harmless because the function is not used on any answer path.

Strings that reach the answer (I read `Compose.text`, `abstainIdentity`, `disclosures`, `Render.*`, the verifier outputs and the workflow call sites):
- **Fixed text:**
  - abstain heads, and the plan-failure, store-failure and audit-failure messages (Workflow.scala:354, 386, 327, 497);
  - the section heading, the context-only line, the "removed" counts, the "Missing or uncertain:" and "Note:" prefixes;
  - MethodNotes (Synthesis.scala:197-227) and basisText.
  - The partially-supported reasons shown for kept claims are all verifier constants: Verification.scala:116, 145, 243, plus the structural verified reasons. Reasons with interpolated text (for example `attribute $a`) are produced only for removed claims, which are counted, not printed.
- **User text:** `shown(name)`, which is cleaned and instruction-screened, or "you supplied".
- **Store data:**
  - `Render.typed` uses evidence facts, keys and subjects only, never `c.subjects`;
  - `Render.semanticItem` uses cleaned metadata fields;
  - candidate lines are cleaned;
  - identity notes are ids;
  - missing-evidence notes are system strings (uncertainty = `bundle.missing` plus enum sentences, Synthesis.scala:110-111, 143, 496).
- **Model-derived, equal to store text:** the TITLE rendering prints `c.subjects` (each must be in `item.entityIds`) and `v` (must equal a normalized store title). This is sound except for the field confusion in MAJOR 1.
- **Rag-generated:** existing ids and the missing-id count.
- Result: the agent's list is correct. No model-authored prose reaches the answer. The one place retrieved prose can still reach it as a "verified" title is MAJOR 1.

Versions:
- claim-verification.v4 (Verification.scala:49), answer-claims.v4 (Synthesis.scala:68; schema $id and const at answer-claims.v4.json:2 and 12), collab-synthesis v4 (Prompts.scala:28; header at collab-synthesis.v4.txt:1, keys at line 28) and template-synthesizer.v3 (Synthesis.scala:234) are consistent.
- Glob finds no answer-claims.v3.json or collab-synthesis.v3.txt.
- Grep finds no reference to v3 or older versions of these four anywhere in modules/rag/src. collab-audit.v3 and query-plan.v2 are still present and still referenced, and are unchanged.
- W20 loads each schema by its SchemaVersion constant (WorkflowSuite.scala:575-594).

Boundaries:
- Every repair-04 file the agent lists, and every file I read for it, is under modules/rag/**.
- UNVERIFIED: that repair 04 touched nothing outside modules/rag. No `git diff` was supplied. The storage `M` and `??` entries in the session git status were attributed to storage-engineer in earlier rounds.

Phase 9 gate (prompt.md:70-77):
1. User text cannot become arbitrary database code: PASS. Nothing in this area changed in this repair.
2. Ambiguous names do not silently resolve: PASS. Unchanged; disclosures and abstain text are now cleaned.
3. Every numerical and path claim has evidence ids: PASS. Ids are pattern-validated and only existing ids are printed.
4. Unsupported claims are removed, weakened, or labelled: PASS with one gap. Everything shown is labelled, but MAJOR 1 lets a poisoned store field be marked VERIFIED as a title, though only inside the "not verified against the graph" section.
5. Prompt-injection tests pass: PASS as run (benchmark-injection passed=5/5, plus R4-1 and R4-2). No test covers a poisoned field on a paper document.
6. Deterministic graph and semantic retrieval are evaluated separately: PASS (log lines 206-208).
7. Code review returns APPROVE: NOT MET. The verdict is REQUEST-CHANGES on MAJOR 1.

ASSUMPTIONS
- The tree I read is the tree checked at seq=410.
- The MAJOR 1 construction was traced by hand, not run. It assumes venue, topic or author strings are free text in the dataset, and that a paper document's excerpt includes the Venue field (about 150 characters into a 480-character excerpt).

RISKS
- If `fromProfile` is kept but limited to researcher profiles, it never verifies, because profiles carry no work ids. Deleting it is the simplest correct fix.
- The benchmark corpus has no paper documents, so TITLE verification is exercised only by R3-P1 and R3-6.

MANUAL ACTION REQUIRED: None

BLOCKED-ON OWNER: None

BLOCKED-ON EVIDENCE: None

NEXT GATE: The orchestrator routes a small repair 05 to rag-engineer for:
- MAJOR 1: limit or remove the profile-section title parse, and add a failing-first test with a poisoned field on a paper document;
- MINOR 2: add a DESCRIPTIVE coverage test;
- NITs 3-7 at its discretion.

Then a fresh `.claude/hooks/run-sbt-check.sh` on Java 17, the benchmark, and a re-review of those items only.
