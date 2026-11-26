# Phase 9 re-review of rag repair 02: code-reviewer report (verbatim)

Verdict: **REQUEST-CHANGES** (3 BLOCKER, 1 MAJOR, 4 MINOR, 5 NIT).

---

STATUS: COMPLETE

OWNER: code-reviewer

WORK ORDER: Re-review of Phase 9 rag-engineer repair 02. Inputs read: docs/agent-runs/phase-09/08-review-rag-findings.md, 09-repair-02-rag-work-order.md, 10-repair-02-rag-agent-report.md, 02-command-output/sbt-check-repair02-rag.txt, 02-command-output/benchmark-rag-repair02.txt, prompt.md.

FILES CREATED: None
FILES MODIFIED: None
COMMANDS RUN: None. I have no shell; I used Read, Grep and Glob only.

TEST RESULTS (checked against the supplied output, not re-run)
- sbt-check-repair02-rag.txt:4 reads `exit=0 status=PASSED seq=398 time=2026-11-26T00:04:25Z head=72dd93f`. Line 208/224 shows rag `Passed: Total 70, Failed 0`, and line 306 shows `markTestRun ... (suites=45, passed=395)`. Every "Passed: Total" line shows Failed 0. All of this matches the report.
- benchmark-rag-repair02.txt:41-46 matches the six summary lines in the report exactly. Line 50 shows `Passed: Total 1, Failed 0` and line 52 shows `exit=0`.
- UNVERIFIED: the "16 tests failed before the fix" run (`Failed: Total 38, Failed 16`). No raw output of that run was supplied.

VALIDATION RESULTS

Verdict: REQUEST-CHANGES (3 BLOCKER, 1 MAJOR, 4 MINOR, 5 NIT)

Closed as asked: M1, M2 (a)-(d), m1-m7, n1, n2. Not closed in substance: B1 and B2. The fixes block the exact reviewer examples, but the same attacks still work through neighbouring routes. All paths are under /Users/abdulswork/Desktop/scholarchain/modules/rag/src/main/scala/scholarchain/rag/workflow/ unless stated.

Findings

1. BLOCKER (B2 not closed): invented edges come out VERIFIED because the model's claim text is never tied to its declared subjects.
   - Where: Verification.scala:185-186 (`covering` checks only the model-supplied `c.subjects`), Verification.scala:198-220, and Verification.scala:145-146 for DESCRIPTIVE. The text is printed as-is at Workflow.scala:498.
   - Typed kinds: the relation-word screen applies only to DESCRIPTIVE and TITLE. Every typed claim's text is free prose apart from the digit check. Constructed examples (traced by hand, not run):
     a) IDENTITY, text "Alice Qubit coauthored with Mallory Poison.", subjects [alice], attribute display_name, value "Alice Qubit", citing Alice's Identity evidence. Alice is resolved, so the claim is covered, the name matches, there are no digits, and it comes out VERIFIED. This is R-B2a's exact sentence with only the kind changed.
     b) COUNT, text "Alice Qubit has 4 distinct coauthors, including Mallory Poison.", subjects [alice], attribute distinctCoauthorCount, value 4, citing the MetricRecord. VERIFIED.
     c) PATH_HOP, text "Alice Qubit coauthored with Mallory Poison.", subjects [alice] (one subject), attribute null, citing the alice-wz1 CoauthorEdge. `[alice]` is a subset of the edge's subjects, so the claim is covered and the line-194 branch returns VERIFIED ("edge between the subjects exists").
   - DESCRIPTIVE: "Alice Qubit and Mallory Poison wrote papers together.", subjects [alice], citing Alice's Identity. The relation regex at Verification.scala:88 does not catch it, and the subjects are covered, so it is VERIFIED. Other wordings that evade the regex: "co-wrote", "published with", "partnered", "jointly", "co‑authored" with U+2010/U+2011, or a zero-width space inside "coauthored". `Untrusted.clean` (Prompts.scala:46-56) strips only `\p{Cntrl}`, so format characters survive.
   - Fix: build the presented text of typed claims deterministically from (kind, subjects, attribute, value, window, evidence), as TemplateSynthesizer already does, rather than showing model prose. At minimum:
     - PATH_HOP needs exactly the two endpoint subjects and a checked attribute and value;
     - apply the relation and number screens to every kind;
     - downgrade DESCRIPTIVE text that names any person outside its subjects.
   - Add failing tests for a), b), c) and the DESCRIPTIVE example.

2. BLOCKER (new, gate "every numerical claim has evidence"): a model-supplied value and window can back an invented number.
   - Where: Verification.scala:194 together with 236-237.
   - On the PATH_HOP branch with attribute null, `c.value` is never compared with a fact. Yet `numbers()` adds `c.value.toList ++ years(c.window)` to the backing values.
   - Example: PATH_HOP, text "Alice Qubit and Wei Zhang coauthored 999 papers.", subjects [alice, wz1], attribute null, value "999", citing the alice-wz1 CoauthorEdge. "999" is backed by the claim's own value, so the claim is VERIFIED.
   - The same leak exists for model-chosen windows on window-less evidence (Verification.scala:229-233). Those claims are only PARTIALLY_SUPPORTED, but with a misleading reason ("not window-scoped").
   - Fix: back numbers only with evidence strings. Include `c.value` and the window years only after they have been matched against a fact or the evidence window. Add a test.

3. BLOCKER (B1 not closed): a TITLE claim still carries arbitrary prose.
   - Where: Verification.scala:162-175.
   - `value` has no minimum length and no title shape. The only checks are that the text contains it and that a cited untrusted excerpt contains it. Nothing past the title is checked except ASCII digits and the relation list.
   - Examples (traced by hand):
     - TITLE, value "a", subjects [an id in the item's entityIds], text "Alice Qubit received the Nobel Prize." is VERIFIED.
     - TITLE, value "Graph poisoning study", subjects [mallory], text "Mallory Poison wrote Graph poisoning study with Alice Qubit." is VERIFIED. That is an invented edge sourced from the injected document.
   - A VERIFIED TITLE also counts as "material" and stops abstention on graph questions (see 6).
   - No test checks that a legitimate title is VERIFIED, and no test tries extra prose.
   - Fix: require the text to be a fixed template around the title (or render it deterministically), require `value` to equal a work title field rather than any substring of the excerpt, and add tests.

4. MAJOR: number detection is ASCII-only, and number words are not detected.
   - Where: Verification.scala:82 (`\d` without UNICODE_CHARACTER_CLASS) and 105-107; Verification.scala:167 for TITLE.
   - `Char.isDigit` keeps a token like "９９９" (fullwidth) or "٩٩٩" (Arabic-Indic), but `numbersIn` returns nothing, so rule 8 and TITLE's no-number rule both pass.
   - "Alice Qubit wrote ９００ papers." (DESCRIPTIVE, subjects [alice], citing Identity) is VERIFIED, and so is "nine hundred papers".
   - Fix: NFKC-normalize claim text in `AnswerClaims.fromJson`, reject non-ASCII digits, and treat number words as numbers or reject them.

5. MINOR: the 8+ character verbatim skip (Verification.scala:106, acknowledged in the report's RISKS) uses substring containment.
   - A pure-digit token of 8 or more characters that occurs inside any evidence string is never checked. Fixture work ids are short DOIs, but real OpenAlex ids (`W2741809807`), DOIs and ORCIDs carry long digit runs in `supporting_work_ids` and `source_ids`.
   - Example: "...and 2741809807 citations" on a PATH_HOP citing that hop.
   - Fix: skip a token only when it equals a whole evidence string or one `;`-separated component, and never skip an all-digit token.

6. MINOR: Workflow.scala:421-426. `material` excludes only DESCRIPTIVE, so a VERIFIED TITLE (semantic-only) counts as material. On a graph question where only identity evidence plus a TITLE survive, `identityOnly` is false and the status is Answered instead of Abstained. Exclude TITLE from `material` for `needsGraph`.

7. MINOR: number backing is a bag of values (rule 8, Verification.scala:91-108). Any number anywhere in the cited evidence backs any number in the text. Example: "Alice Qubit has 4 distinct coauthors and 7 patents" citing the MetricRecord (publicationCount = 7) is VERIFIED. This predates the repair but is part of the same "invented number" surface.

8. MINOR: version not bumped. TemplateSynthesizer's output text changed (Synthesis.scala:231, the m7 volume text; Synthesis.scala:414, the descriptive pointer) but `Version` is still `template-synthesizer.v1` (Synthesis.scala:227), and the audit records that name (Workflow.scala:147).

9. NIT: stale `v1` references in doc comments: Plan.scala:6, 102, 245; Planner.scala:93; Synthesis.scala:19, 74; Workflow.scala:35. Also the test name at WorkflowSuite.scala:41. No code or resource references a deleted v1 file: Grep finds no `v1.txt` or `v1.json`, and resources/ holds only v2 prompts and schemas. The runtime constants, prompt headers, schema `$id`/`const` and the W20 checks are consistent at v2.

10. NIT: m1. `AccessGuard.check` validates each step's declared read list (Workflow.scala:205-210, 237-297), not the reads actually observed. R-m1 (RepairSuite.scala:268-297) proves the declarations stay within the allowlist, not the closures. A recording MetricReader or GraphReader assertion would be stronger. This is not an injection risk.

11. NIT: W20 (WorkflowSuite.scala:561-582) does not check that the `uncertainty` enum in answer-claims.v2.json equals `UncertaintyCode.values`.

12. NIT: SemanticContext.scala:233-236 has two stacked scaladoc blocks on `fromCandidate`. The Membership/CommunityMember evidenceRef gap is recorded only in the report, not at `fromMembership` (SemanticContext.scala:198).

13. NIT: the audit hashes names with plain unsalted SHA-256 (Workflow.scala:46), which a dictionary of names can reverse, and without the `sha256:` prefix used for the other slots (Workflow.scala:54).

Resolution check of prior findings
- B1: partial (exact claim blocked, R-B1 is valid). Still open; see 3, 4 and 6.
- B2: partial (DESCRIPTIVE relation wording, coverage, mixing, and `:`/`/` digit runs done; R-B2a/b/c valid). Still open; see 1, 2, 4 and 5.
- M1: CLOSED, and the values are a closed enum. `AnswerClaims.fromJson` maps each string through `UncertaintyCode.fromWire` and fails otherwise (Synthesis.scala:108-111, 136). Only the fixed sentences are returned. Other answer-level uncertainty is `bundle.missing` (system strings) plus a fixed fallback sentence (Workflow.scala:428-430). PartiallySupported reasons shown at Workflow.scala:499 are fixed strings. R-M1 is valid.
- M2 (a): CLOSED. Basis and competitors are in the answer (Workflow.scala:520-526) and in the audit (Workflow.scala:111-112). R-M2a.
- M2 (b): CLOSED. See Resolver.scala:143-146, Plan.scala:197-202 and Planner.scala:225-228. R-M2b.
- M2 (c): CLOSED. See Workflow.scala:372. R-M2c.
- M2 (d): CLOSED. See Resolver.scala:103-111. R-M2d.
- m1: closed with NIT 10. Names on operations without Directory access are rejected (Plan.scala:203-207).
- m2: CLOSED (Workflow.scala:321-331, R-m2).
- m3: CLOSED (Evidence.scala:110-131, prompt rule 1, R-m3).
- m4: CLOSED with the gap documented (SemanticContext.scala:173-195, 237-245, R-m4).
- m5: CLOSED (Planner.scala:125, 145; Workflow.scala:306-309; Workflow.scala:44-56; R-m5).
- m6: CLOSED (CollaborationBenchmarkSuite.scala:295-300, 366-371; output lines 41-42).
- m7: CLOSED. See Synthesis.scala:194 and 230-232, and R-m7. The strongest-pair answer is documented as not implemented.
- n1: CLOSED. See Planner.scala:61, Workflow.scala:354-387 and Stages.scala:101 and 278. R-n1.
- n2: CLOSED (Workflow.scala:126-133, R-n2).

Ownership and boundaries
- Every rag change I read is under modules/rag/**. Grep finds no AWS SDK, services, spark, hadoop or entity-resolution import in modules/rag, and no `CypherQuery(` in main code.
- The storage `M` entries in git status are from storage-engineer reports 00 and 05.
- UNVERIFIED: that repair 02 left storage and core untouched. No `git diff` was supplied.

Phase 9 gate (prompt.md:70-77)
1. User text cannot become database code: PASS.
2. Ambiguous names never silently resolve: PASS.
3. Every numerical and path claim has evidence ids: FAIL (findings 1, 2, 4).
4. Unsupported claims are removed or labelled: FAIL (findings 1, 3).
5. Prompt-injection tests pass: PASS. No test tries typed-claim carriers or extra TITLE prose.
6. Graph and semantic retrieval are evaluated separately: PASS.
7. Code review returns APPROVE: NOT MET.

ASSUMPTIONS
- The working tree I read is the tree checked at seq=398.
- The constructed claims in findings 1-4 were traced by hand through Verification.scala, not executed. Example 1c assumes a CoauthorEdge's `subjects` contains both endpoints (Stages.scala:145). Finding 3 assumes a researcher-profile item's `entityIds` includes that researcher.

RISKS
- With an LLM synthesizer under injection, invented edges and numbers can still be shown as VERIFIED with real evidence ids attached. The most direct carrier is a typed claim (IDENTITY, COUNT or PATH_HOP) whose prose is never checked.
- Keyword screens (relation words, instruction patterns) can be paraphrased around. The structural rules need to stop depending on model prose.

MANUAL ACTION REQUIRED: None

BLOCKED-ON OWNER: None

BLOCKED-ON EVIDENCE: None

NEXT GATE: The orchestrator routes repair 03 to rag-engineer for findings 1-4, with failing-first tests built from the constructed claims above, and 5-8 at its discretion. Then a fresh `sbt check` on Java 17, the benchmark run, and re-review.
