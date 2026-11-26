# Phase 9 repair 02: rag-engineer final report (verbatim)

Orchestrator note: the orchestrator re-ran the benchmark (`02-command-output/benchmark-rag-repair02.txt`, `exit=0`) and got the same summary lines as below. The check output is in `02-command-output/sbt-check-repair02-rag.txt` (`exit=0 status=PASSED seq=398`).

---

STATUS: COMPLETE

OWNER: rag-engineer

WORK ORDER: docs/agent-runs/phase-09/09-repair-02-rag-work-order.md. It addresses review 08-review-rag-findings.md (REQUEST-CHANGES: blockers B1 and B2, majors M1 and M2, minors m1 to m7, nits n1 and n2).

All 14 findings are fixed. I wrote the failing tests first and `sbt check` passes on the final tree. The benchmark numbers did not change, and they still come from a small fixture I wrote myself. Two weaknesses remain and are listed under RISKS: the relation-word and instruction screens are keyword lists, and the verifier skips a number token of 8 or more characters if it appears verbatim in an evidence string.

FILES CREATED (under /Users/abdulswork/Desktop/scholarchain/modules/rag):
- src/test/scala/scholarchain/rag/workflow/RepairSuite.scala: 17 tests, one per finding.
- src/main/resources/prompts/collab-planner.v2.txt
- src/main/resources/prompts/collab-synthesis.v2.txt
- src/main/resources/schemas/query-plan.v2.json
- src/main/resources/schemas/answer-claims.v2.json
- src/main/resources/schemas/collab-audit.v2.json

FILES REMOVED (all untracked, and nothing uses them any more): collab-planner.v1.txt, collab-synthesis.v1.txt, query-plan.v1.json, answer-claims.v1.json, collab-audit.v1.json.

FILES MODIFIED (under modules/rag only):
- Workflow code: workflow/Verification.scala, Synthesis.scala, Plan.scala, Planner.scala, Prompts.scala, Resolver.scala, Evidence.scala, Stages.scala, Workflow.scala.
- semantic/SemanticContext.scala (GraphFact provenance factories).
- Tests: CollabFixtures.scala (added two "Lee Park" researchers: lp1 with confidence 0.3 at the biophysics centre, lp2 at the marine lab), WorkflowSuite.scala (version strings, the new resolver signature, uncertainty codes), CollaborationBenchmarkSuite.scala (m6 summary lines, schema constant).
- Storage and core are not touched. Nothing is committed.

VERSIONS:

| Artifact | Old | New |
|---|---|---|
| Planner prompt | collab-planner v1 | collab-planner v2 (adds institutionOf and venue rules) |
| Synthesis prompt | collab-synthesis v1 | collab-synthesis v2 (fact lines start with their evidence id; uncertainty is reason codes only; relations must be typed claims) |
| Plan schema | query-plan.v1 | query-plan.v2 (adds institutionOf) |
| Answer schema | answer-claims.v1 | answer-claims.v2 (uncertainty is a closed enum) |
| Audit schema | collab-audit.v1 | collab-audit.v2 (redacted plan; resolution basis and competing ids; prompt sha256) |
| Verification rules | claim-verification.v1 | claim-verification.v2 |
| Resolver policy | resolver-policy.v1 | resolver-policy.v2 |
| Rule planner | rule-planner.v1 | rule-planner.v2 |
| Graph facts block | — | graph-facts-evidence.v1 (new) |

Before-and-after evaluation for these version bumps:
- The benchmark summary lines are the same before and after, apart from the planned m6 split of the plan-accuracy line.
- The prompts are not evaluated against a live model. Only scripted fakes exercise them.

COMMANDS RUN (Java 17 temurin):
1. `sbt -batch "rag/testOnly scholarchain.rag.workflow.*"` with RepairSuite added before any fix, to record the failures: `Failed: Total 38, Failed 16, Errors 0, Passed 22`. All 16 new runtime tests failed; the 22 existing ones passed.
2. Iterative runs after the fixes:
   - Two unused-variable compile errors, fixed.
   - 5 test failures: version strings in W2, W4 and W19; R-n2 assumed the prompt was recorded on a failed plan, so I switched it to a successful model plan; and W14 exposed a real hole in my first B2 fix (below), which I fixed.
3. `sbt -batch "rag/scalafmtAll" "rag/test"`: `smoke-summary hits@3=8/8 top1=6/8 mrr=0.8750` and `Passed: Total 70, Failed 0, Errors 0, Passed 70`.
4. `JAVA_HOME=/Library/Java/JavaVirtualMachines/temurin-17.jdk/Contents/Home PATH=$JAVA_HOME/bin:/Users/abdulswork/Downloads/sbt/bin:$PATH .claude/hooks/run-sbt-check.sh`: PASSED (exit 0).
5. `sbt -batch "rag/testOnly *Benchmark*"`: `Passed: Total 1, Failed 0, Errors 0, Passed 1`.

The W14 hole: my first `numbersIn` fix allowed any digit run that occurs inside an evidence id. "Alice has 9 distinct coauthors" then passed, because a hex id contained a 9. Now a token is skipped only when the whole token (at least 8 characters) occurs verbatim in an evidence string. Every other digit run must equal a whole evidence value.

TEST RESULTS:
- sbt check (exact): `run-sbt-check: sbt check PASSED; result recorded at .claude/state/sbt-check-last`.
  - The state record reads `exit=0 status=PASSED seq=398 time=2026-11-26T00:04:25Z head=72dd93f source=run-sbt-check.sh`.
  - markTestRun wrote `.claude/.last-test-run (suites=45, passed=395)`.
  - Every per-project line shows Failed 0. The rag project is `Passed: Total 70, Failed 0, Errors 0, Passed 70` (31 Phase 8 tests, 21 WorkflowSuite, 17 RepairSuite, 1 benchmark).
- Tests that failed before the fix:
  - These 16 ran and failed on the work-order-01 code: R-B1, R-B2a, R-B2b, R-B2c, R-M1, R-M2a, R-M2b, R-M2c, R-M2d, R-m2, R-m3, R-m4, R-m5, R-m7, R-n1, R-n2.
  - R-m1 was added after that run because it needs new API (AccessGuard, declaredReads), so its before-fix failure is a compile error, not a recorded run.
  - The m6 benchmark lines have no separate failing-first test; the benchmark asserts on them now.

VALIDATION RESULTS. Benchmark summary lines (exact, from the separate run):
```
benchmark-graph plan_accuracy=15/15 exact_metric=12/12 exact_path=3/3 false_abstentions=0/15
benchmark-plan-other plan_accuracy=15/15 (semantic, abstention, injection cases)
benchmark-semantic queries=5 hits@3=5/5 mrr=1.0000
benchmark-abstention correct=6/6
benchmark-verification verified=123 partially_supported=39 unsupported=1 conflicting=0
benchmark-injection passed=5/5
```
The only change from work order 01 is m6: plan accuracy is now reported over the 15 graph cases on the graph line, and on its own line for the other 15 cases.

FINDING RESOLUTIONS:

B1 (TITLE rule), Verification.scala `title`. A TITLE claim is now UNSUPPORTED unless all of these hold:
- it names at least one subject;
- its text contains no number and no relation wording;
- its text states the title;
- one cited semantic item's excerpt contains the title, and that item's entity ids cover every subject.

R-B1 uses the reviewer's exact claim. It is UNSUPPORTED and removed, and "999" is absent from the answer.

B2 (DESCRIPTIVE and numbers):
- DESCRIPTIVE claims:
  - Relation wording makes the claim UNSUPPORTED; it must be a typed claim instead. The wording list is coauthor*, collaborat*, path*, connect*, bridg*, communit*, worked with, edge(s), linked, neighbo(u)r*, component*, degree.
  - VERIFIED only when the cited graph evidence covers every subject and no semantic id is cited.
  - Mixing semantic and graph citations, or leaving a subject uncovered, gives PARTIALLY_SUPPORTED at best.
- `numbersIn` now extracts digit runs from every token, including tokens with `:` or `/`.
- The number check (`unbacked`) is as described under COMMANDS RUN.
- Tests: R-B2a ("Alice Qubit coauthored with Mallory Poison" citing Identity evidence is UNSUPPORTED), R-B2b (`coauthors:999` and `999/1000` are CONFLICTING; a DESCRIPTIVE claim with `coauthors:999` is UNSUPPORTED), R-B2c (mixed, uncovered and no-subject claims are PARTIALLY_SUPPORTED; covered is VERIFIED).
- The template synthesizer's descriptive text no longer includes index names or docTypes, which held digits and the word "community".

M1 (uncertainty):
- answer-claims.v2 limits `uncertainty` to a closed set of codes: MISSING_EVIDENCE, AMBIGUOUS_IDENTITY, TRUNCATED_RESULTS, NOT_WINDOW_SCOPED, SEMANTIC_ONLY, LOW_CONFIDENCE.
- Only a fixed sentence per code reaches the answer.
- Any other string fails schema validation, which triggers the bounded retry and then the template fallback.
- R-M1: hostile uncertainty text (an injection, "999" and an AWS operation) never appears in the answer.

M2 (resolver), resolver-policy.v2:
- (a) ResolutionRecord gains `basis` (SingleCandidate, Institution, CoauthorContext, InstitutionAndCoauthor, NotDistinguished, NoCandidate) and `competing` ids.
  - The answer adds the line "Identity note: the name ... matches N researchers; <id> was chosen by <basis>. Other candidates: ...".
  - The audit records `basis` and `competing`.
  - Test R-M2a.
- (b) The new plan field `institutionOf` binds the institution to one name. The rule planner sets it to the only name, or to the name written directly before "at <institution>"; otherwise it stays unbound and is not used. Validation requires it to be one of the names. Test R-M2b.
- (c) Coauthor context is off when the plan includes SHORTEST_PATH or DIRECT_COAUTHORS. Test R-M2c: "Wei Zhang" with "Carol Reef" in a path question now abstains.
- (d) A candidate chosen by context with a stored confidence below 0.5 gives LowConfidence and the workflow abstains. Test R-M2d.

m1 (allowlist at runtime):
- Every retrieval step declares the reads it performs, and `AccessGuard.check` rejects any read missing from `plan.accesses` before the step runs.
- The directory is read only through the same guard.
- `QueryPlan.validate` rejects names when no operation has Directory access.
- Test R-m1 covers the guard rejections and checks that `declaredReads` stays within the allowlist for every operation.

m2: a failed audit write fails closed. The status becomes Failed, the answer is withheld ("The answer is withheld because its audit record could not be written."), and no claims are returned. Test R-m2.

m3: `EvidenceBundle.renderGraphFacts` (graph-facts-evidence.v1) writes each fact line starting with its evidence id, using the Phase 8 `SynthesisContext.safe` escaping and the same bounds. Prompt rule 1 now says this and the prompt is v2. Test R-m3.

m4 (provenance):
- `fromCandidate` now takes the graph run id and cites the candidate's source ids.
- Coauthor-list facts cite every hit's evidenceRef.
- The path summary cites every hop's evidenceRef.
- Membership and community-member facts still have empty refs, because the storage `Membership` and `CommunityMember` types carry no evidenceRef. This is listed as a known failure mode. Test R-m4.

m5 (venue and audit redaction):
- The rule planner extracts `venue` ("published in", "appearing in", "venue"). Venue is used as a vector query term only, combined with the topic; there is no venue metadata filter.
- The audited plan replaces names, topic, venue, institution and institutionOf with SHA-256 values.
- Test R-m5.

m6: graph plan accuracy is printed over the 15 graph cases, and a separate `benchmark-plan-other` line covers the remaining 15. Both are asserted.

m7:
- The weightedDegree ranking claims now read "(collaboration volume W_r, not the single strongest pair)", and the method note says the same. Test R-m7.
- A strongest-pair answer is not implemented: no port ranks edges by jointPublicationCount. This is documented.

n1:
- Transport and store errors never reach the answer.
- Model call failures become "model call failed", store failures "store_read_failed", and semantic failures "semantic retrieval unavailable for <index>".
- An unloaded ranking becomes the fixed note "no stored ranking for <metric> in this run".
- The plan-failure text is fixed, and the synthesis fallback note is fixed.
- Test R-n1.

n2: the audit `prompts` field now holds `{id: {version, sha256}}` for each prompt used. Test R-n2.

ASSUMPTIONS:
1. A token of at least 8 characters that appears verbatim in a cited evidence string is treated as an identifier, not a stated number.
2. The audit records prompts only when a planner or synthesis result exists. A plan that fails outright records no prompt entry.
3. With several names and an unclear binding, the institution is not used at all.

RISKS:
- The benchmark fixture and questions are self-authored and small. A separately authored evaluation set is still needed.
- The relation-word list and the instruction regexes are keyword lists. Paraphrases could evade them, though the structural rules still require typed evidence for numbers.
- The prompts are not validated against a live model; only scripted fakes exercise them.
- The verbatim skip in the number check is a narrow hole. A text token of 8 or more characters that appears verbatim in a cited evidence string is not checked as a number. An example is a long work-id list or a fragment of one.

KNOWN FAILURE MODES:
- Membership and CommunityMember facts have no evidenceRef: a storage port gap, recorded and not worked around.
- Live Researcher node properties are not yet exported by Spark, and no metric loader exists. Live queries would therefore return empty results and the workflow would abstain.
- There is no strongest-pair (edge-level) ranking.
- Venue is not a filter.
- A rule-planner binding needs the "<name> at <institution>" form.

MANUAL ACTION REQUIRED: None. The human reviews and commits.

BLOCKED-ON OWNER: None

BLOCKED-ON EVIDENCE: None

NEXT GATE: code-reviewer re-review of the modules/rag diff (repair 02). After that, the storage-engineer items for evidenceRef on Membership and CommunityMember (optional), then the service-engineer wiring work order.
