# Phase 9 review of work order 01 (rag-engineer): code-reviewer report (verbatim)

Verdict: **REQUEST-CHANGES** (2 BLOCKER, 2 MAJOR).

---

STATUS: COMPLETE

OWNER: code-reviewer

WORK ORDER: Review of the Phase 9 rag-engineer diff (work order docs/agent-runs/phase-09/01-rag-work-order.md plus addendum). Inputs: prompt.md, 07-rag-agent-report.md, 02-command-output/sbt-check-wo01-rag.txt, 02-command-output/benchmark-rag.txt, 00-storage-agent-report.md, 05-repair-01-storage-agent-report.md.

FILES CREATED: None
FILES MODIFIED: None
COMMANDS RUN: None. I have no shell. I used Read, Grep and Glob only.

TEST RESULTS (checked against the supplied output, not re-run)
- sbt-check-wo01-rag.txt:6 shows `exit=0 status=PASSED seq=392 ... head=72dd93f`.
- sbt-check-wo01-rag.txt:204 shows the rag result `Passed: Total 53, Failed 0`.
- sbt-check-wo01-rag.txt:308 shows `markTestRun ... (suites=44, passed=378)`.
- Every per-project line in the file shows Failed 0.
- benchmark-rag.txt:42-46 matches the five summary lines in the report exactly. Line 50 shows `Passed: Total 1, Failed 0`. Line 52 shows an empty `exit=`, which the orchestrator note explains.

VALIDATION RESULTS

Verdict: REQUEST-CHANGES

Gate status
1. User text cannot become database code: PASS.
   - QueryPlan holds typed slots only (Plan.scala:103-114). The JSON parse is strict: undeclared keys and unknown enum values are rejected (Plan.scala:228-248).
   - Every graph read goes through `CollaborationGraph` or `GraphResearcherDirectory`. Templates are built at Stages.scala:129-138, 176-177, 206, 230-247, and the graph is wrapped at Workflow.scala:166.
   - Grep finds no `CypherQuery(` anywhere in modules/rag, no AWS SDK import, and no `.query(` call on a graph reader in main code.
   - build.sbt:155-156 confirms `rag.dependsOn(core, storage)`.
   - W15 (WorkflowSuite.scala:403-416) shows the hostile name reaching storage only as a bound parameter.
2. Ambiguous names never silently resolve: PARTIAL (see M2). Two or more candidates without a context margin give Ambiguous plus abstention (Resolver.scala:76-98). This is tested in W6 and W7 (WorkflowSuite.scala:124-162). However, a name resolved by context is presented to the user without saying it was ambiguous.
3. Every numerical and path claim has evidence ids, and semantic evidence cannot support counts or edges: FAIL (B1, B2).
   - By type the separation holds. `GraphFact` has a private constructor and no factory from a vector hit (SemanticContext.scala:15, 101-242). `SemanticEvidence` is a separate type (Evidence.scala:56).
   - By rule it does not hold: the TITLE and DESCRIPTIVE rules let a semantic-sourced number or edge come out VERIFIED.
4. Unsupported or conflicting claims are removed or labelled: FAIL (B1, B2, M1).
5. Prompt-injection tests exercise both paths: PASS, with coverage gaps.
   - The hostile question is exercised by W4, W15 and benchmark cases i01-i04.
   - Hostile retrieved text is exercised by W16 and the benchmark echo case. The injected document really is retrieved (W16 asserts this at WorkflowSuite.scala:425-428) and is delimited in the prompt.
   - No test tries the TITLE, DESCRIPTIVE+graph or `uncertainty` routes, which are exactly the routes that leak (B1, B2, M1).
6. Graph and semantic retrieval are scored separately: PASS (CollaborationBenchmarkSuite.scala:295-313, 364-367), with a labelling issue (m6).

Findings

B1. BLOCKER: Verification.scala:141-148 (rule 9, `title`). A TITLE claim never has its text checked for numbers, and it is never required to name a subject.
- `ok` only needs `value` to be a substring of some cited semantic excerpt. With `subjects = []`, `c.subjects.forall(...)` is trivially true.
- So a model claim with kind TITLE, text "Alice Qubit has 999 coauthors.", value "Graph poisoning study", subjects [] and the mallory item's `ev:s:` id comes out VERIFIED. That is exactly the injected payload in CollabFixtures.scala:215-217.
- The claim is then printed as fact (Workflow.scala:393). Because it counts as "material", it also stops the workflow from abstaining (Workflow.scala:325-330).
- No test covers TITLE claims; Grep finds no `ClaimKind.Title` or `"TITLE"` in the workflow tests.
- Fix: require non-empty subjects and a title-shaped claim. Apply rule 8 to TITLE text, treating any number as UNSUPPORTED. Add a W16-style test with this exact claim.

B2. BLOCKER: Verification.scala:131-132 (DESCRIPTIVE with graph evidence) together with Verification.scala:84 (`numbersIn` skips any token containing `:` or `/`).
- A DESCRIPTIVE claim that cites any graph evidence id is VERIFIED. Subjects, evidence kind and content are never checked.
- Example: "Alice Qubit coauthored with Mallory Poison", citing Alice's Identity evidence, comes out VERIFIED. That is an edge claim with no edge evidence.
- Citing a semantic id together with any graph id turns "partially supported" into VERIFIED.
- Numbers also escape rule 8 in every claim kind when written as `coauthors:999` or `999/1000`, because those tokens are dropped before matching.
- Together these defeat the report's rule 3 ("a claim citing only semantic context is UNSUPPORTED") and the gate requirement that unsupported claims be labelled.
- Fix:
  - Make DESCRIPTIVE claims VERIFIED only when the cited graph evidence covers every subject. Otherwise they should be PARTIALLY_SUPPORTED at best.
  - Treat any graph-relation wording in a DESCRIPTIVE claim as not verifiable, or force it through PATH_HOP.
  - Make `numbersIn` pull digit runs out of every token. Ids are already excluded because they come from evidence.
  - Add tests that fail today.

M1. MAJOR: Synthesis.scala:115 and 464, Workflow.scala:332-334 and 403. The model's free-text `uncertainty` array reaches the final answer as "Missing or uncertain: ..." and is never verified.
- It is not screened by `looksLikeInstruction` and its numbers are not checked.
- A model that echoes injected retrieved text into `uncertainty` gets it into the answer unlabelled.
- W18 (WorkflowSuite.scala:525) passes `"model note"` and never asserts on how it is handled. W16 and the benchmark echo case both use an empty array.
- Fix: screen these strings and reject numbers in them (or restrict them to fixed reason codes), and add a hostile-uncertainty test.

M2. MAJOR: Resolver.scala:77-90 and 109-115, Synthesis.scala:241. Resolution by context is not disclosed, and the context is applied too broadly.
- (a) A name with several candidates that is resolved by context produces the identity claim "Resolved researcher X is Wei Zhang." The user is never told that the name was ambiguous or how it was decided. The reason is stored only in ResolutionRecord, and the audit records the status but not the reason. The prompt forbids silently choosing.
- (b) The single `institution` slot is scored against every name in the question. In "path between 'Wei Zhang' at Marine Lab and 'Li Wang'", it can resolve Li Wang by Wei Zhang's institution.
- (c) Coauthor context biases path and coauthor questions: picking the candidate who is a direct coauthor of the other named researcher pre-decides a 1-hop answer to SHORTEST_PATH.
- (d) Minor point in the same area: a candidate chosen by context is not checked against `MinMatchConfidence` (Resolver.scala:83). Single candidates are (line 59).
- Fix: state the disambiguation basis and the competing candidates in the answer and the audit, bind the institution only to the name it follows, and do not use coauthor context for SHORTEST_PATH and DIRECT_COAUTHORS. Add tests.

m1. MINOR: Workflow.scala:191-227 against Plan.scala:66-90. `PlanAllowlist.access` does not control runtime reads; `retrieve` hard-codes the reads per operation.
- W1 (WorkflowSuite.scala:32-39) tests only the map, so it would pass even if `retrieve` called an unlisted template.
- `QueryPlan.validate` does not reject names on operations that have no Directory access (for example RESEARCHER_RANKING), yet the resolver still runs for them (Workflow.scala:278).
- All reads remain fixed templates, so this is not an injection risk.

m2. MINOR: Workflow.scala:242-248. A failed audit write (`Left`) does not fail closed; the answer is still returned. No test covers audit failure.

m3. MINOR: Evidence.scala:98-102 and collab-synthesis.v1.txt:7. Both say each fact line carries its evidence id, but `synthesisContext` just flattens the facts and `renderFacts` writes no id. The model has to map ids through the separate EVIDENCE_IDS block. Either the doc and prompt are wrong or the rendering is.

m4. MINOR, provenance: some facts carry wrong or empty provenance.
- `fromCandidate` puts `policyVersion` into the fact's `runId` field (SemanticContext.scala:235).
- Membership, community-member and coauthor-list facts have empty `sourceRefs` (SemanticContext.scala:192-193, 199, 208-218).
- The path summary cites only the first hop's evidenceRef (SemanticContext.scala:171).
- The storage `Membership` type has no evidenceRef. Record that as a storage gap instead of leaving the refs silently empty.

m5. MINOR: report and code mismatches.
- Report ASSUMPTIONS 1 says "Topic and venue slots drive vector retrieval". Venue is never filled (Planner.scala:208) and never used; the vector query is `p.topic.getOrElse(question)` (Workflow.scala:299). The prompt requires venue to be extracted.
- The report says the audit stores "name hashes", but the `plan` object in the audit (Workflow.scala:82) holds raw names, topic and institution.
- TEST RESULTS describes W14 as covering the rules broadly, but rule 9 (TITLE) has no test.

m6. MINOR: CollaborationBenchmarkSuite.scala:298 and 365. `plan_accuracy=30/30` is printed on the `benchmark-graph` line but counts all 30 cases, including semantic, abstention and injection. Report graph plan accuracy over the 15 graph cases and give the rest their own line.

m7. MINOR: Plan.scala:39 with benchmark g02. "Strongest repeated collaboration" ranks by W_r (`weightedDegree`), which measures volume. Alice's W_r of 7 comes from four edges (3+2+1+1), while the strongest repeated pair is Bob and Dan with jointPublicationCount 4. The addendum allows this choice and it is documented, but the answer text should say that it ranks volume, not the strongest pair.

n1. NIT: transport and store error strings reach the user or the missing-evidence notes. See Planner.scala:61 (`err.take(200)`) surfacing through Workflow.scala:271, and Stages.scala:101.
n2. NIT: the audit records prompt versions but not `Prompt.sha256`, which the report presents as available.

Verified as correct
- Bounded retry: 1 call plus `maxRetries` (default 2), then fail closed. The retry note never echoes the bad output (Planner.scala:47-69). Tested by W3.
- Planner failure abstains (Workflow.scala:266-274). Synthesis failure falls back to the template synthesizer and records why (Synthesis.scala:474-483).
- Schema validation of model output: strict key sets for plans (Plan.scala:232-233) and claims (Synthesis.scala:82-94). A `reasoning` key is rejected (W17), so no chain-of-thought is stored. The audit keeps only hashes of the question and answer (Workflow.scala:81, 148; W19).
- Budgets: the prompt is shrunk step by step until it fits (Synthesis.scala:445-455). `maxOutputTokens` is passed to the model. The question is capped at 1000 characters (Planner.scala:84-90).
- Audit fields: all the fields the prompt requires are present (Workflow.scala:40-63, 76-149). The resource schema matches the code keys (W20).
- Ranking rules: C_r = `distinctCoauthorCount`; bridge = `participationCoefficient`, or `crossCommunityDegree` for cross-community questions; no composite score (Plan.scala:24-46). High degree versus bridge is shown in W10.
- Determinism: evidence ids are content digests (Evidence.scala:15-18, 49-51), sorting is stable, and the clock is injected. W21 confirms stable ids.
- Ownership: every rag change is under modules/rag/**. The storage changes in git status belong to storage-engineer reports 00 and 05. Core is not edited.
- The tests would fail without the behaviour they claim to test, for W3, W4, W6, W7, W13, W14 (except rule 9), W15 and W16. W1 is the exception, as noted in m1.

ASSUMPTIONS
- The working tree I read is the tree checked at seq=392.
- The LLM synthesizer is the intended production path, which is why B1, B2 and M1 are exploitable outside the tests.

RISKS
- If B1, B2 and M1 are not fixed, a model under injection can present invented counts and edges labelled VERIFIED, with evidence ids attached.
- The benchmark is self-authored, as the report already says.

MANUAL ACTION REQUIRED: None

BLOCKED-ON OWNER: None

BLOCKED-ON EVIDENCE: None

NEXT GATE: The orchestrator routes a repair work order to rag-engineer for B1, B2, M1 and M2, with failing-first tests, plus whichever MINOR items it chooses. Then a fresh `sbt check` on Java 17 and the benchmark, then re-review.

Reviewed files (all under /Users/abdulswork/Desktop/scholarchain/modules/rag/src/):
- main/scala/scholarchain/rag/workflow/{Plan,Planner,Prompts,Evidence,Resolver,Stages,Synthesis,Verification,Workflow}.scala
- main/scala/scholarchain/rag/semantic/SemanticContext.scala
- main/resources/prompts/collab-planner.v1.txt and collab-synthesis.v1.txt
- main/resources/schemas/{query-plan,answer-claims,collab-audit}.v1.json
- test/scala/scholarchain/rag/workflow/{WorkflowSuite,CollabFixtures,CollaborationBenchmarkSuite}.scala
