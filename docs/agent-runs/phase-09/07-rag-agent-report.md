# Phase 9 work order 01: rag-engineer final report (verbatim)

Orchestrator notes:
- The benchmark was re-run by the orchestrator. Its output is in `02-command-output/benchmark-rag.txt`, and the summary lines are identical to the ones below. That file's `exit=` line is empty because of a shell capture error; the sbt line `Passed: Total 1, Failed 0` is the result.
- The final check is in `02-command-output/sbt-check-wo01-rag.txt`: `exit=0 status=PASSED seq=392`, `markTestRun ... (suites=44, passed=378)`.
- Between the two agents' runs, the orchestrator ran 5 intermediate checks while the work was still in progress, at seq 377, 380, 382 and 384 and one earlier. All of them FAILED on rag compile errors in that unfinished code.

---

STATUS: COMPLETE

OWNER: rag-engineer

WORK ORDER: docs/agent-runs/phase-09/01-rag-work-order.md (Phase 9 runtime collaboration-analysis workflow), including its addendum, plus the orchestrator note about the storage repair 01 behaviors and the QueryPlan name clash.

The sbt check passes on the final tree. The benchmark passes all of its gates, but its numbers come from a small fixture I wrote alongside the planner rules (see RISKS).

FILES CREATED (all under /Users/abdulswork/Desktop/scholarchain/modules/rag):
- src/main/scala/scholarchain/rag/workflow/Plan.scala: PlanOperation, RankingMetric, DataAccess, PlanAllowlist, QueryPlan and its strict JSON codec.
- src/main/scala/scholarchain/rag/workflow/Planner.scala: the LlmClient port, TokenUsage, RetryPolicy, bounded structured retry, LlmPlanner, RuleBasedPlanner.
- src/main/scala/scholarchain/rag/workflow/Prompts.scala: PromptRef, the versioned prompt loader, Untrusted (delimiting and an instruction-like text screen).
- src/main/scala/scholarchain/rag/workflow/Evidence.scala: EvidenceId, GraphEvidence, SemanticEvidence, ResolutionRecord, EvidenceBundle, EvidenceBuilder.
- src/main/scala/scholarchain/rag/workflow/Resolver.scala: ResearcherResolver.
- src/main/scala/scholarchain/rag/workflow/Stages.scala: WorkflowConfig, TokenBudget, StageOutput, IdentityEvidence, CollaborationMetrics, PathFinder, CommunityAnalyst, SemanticContextStage.
- src/main/scala/scholarchain/rag/workflow/Synthesis.scala: ClaimKind, AnswerClaim, AnswerClaims (strict codec), MetricFamilies, MethodNotes, TemplateSynthesizer, LlmSynthesizer.
- src/main/scala/scholarchain/rag/workflow/Verification.scala: ClaimStatus, VerifiedClaim, ClaimVerifier.
- src/main/scala/scholarchain/rag/workflow/Workflow.scala: AnswerStatus, WorkflowAnswer, Audit, CollaborationWorkflow, Compose.
- src/main/resources/prompts/collab-planner.v1.txt and collab-synthesis.v1.txt
- src/main/resources/schemas/query-plan.v1.json, answer-claims.v1.json, collab-audit.v1.json
- src/test/scala/scholarchain/rag/workflow/CollabFixtures.scala: the fixture graph, metrics, directory, vector corpus, scripted model, recording reader, and in-memory audit sink.
- src/test/scala/scholarchain/rag/workflow/WorkflowSuite.scala: tests W1 to W21.
- src/test/scala/scholarchain/rag/workflow/CollaborationBenchmarkSuite.scala

FILES MODIFIED:
- /Users/abdulswork/Desktop/scholarchain/modules/rag/src/main/scala/scholarchain/rag/semantic/SemanticContext.scala
  - Added an `import scholarchain.storage`.
  - Added GraphFact factories that take only typed storage port results: fromMetricRecord, fromRankedMetric, fromPathHop, fromPathSummary, fromCoauthorHit, fromCoauthorList, fromMembership, fromCommunityMembers, fromCrossCommunityEdge, fromCandidate.
  - The constructor is still private. There is still no factory that builds a fact from a vector hit or from text.
  - Phase 8 behavior and rendering are unchanged; the 31 Phase 8 tests still pass.
- Nothing was written outside modules/rag/**. Nothing was committed. No AWS calls and no live LLM calls were made.

Name clash fix: core already defines QueryPlan, EvidenceBundle, EvidenceId, AnswerClaim and VerificationStatus.
- Every workflow file now imports named core types only, instead of `scholarchain.core.*`.
- Storage imports in Stages.scala are named too, because storage defines its own RetryPolicy.
- My status enum is named ClaimStatus to avoid core's VerificationStatus.
- Core is not edited.

COMMANDS RUN (all on Java 17 temurin):
- Baseline: `sbt -batch "rag/test"`
  - `smoke-summary hits@3=8/8 top1=6/8 mrr=0.8750`
  - `Passed: Total 31, Failed 0, Errors 0, Passed 31`
- `sbt -batch rag/compile` and `rag/Test/compile`. Errors fixed along the way: an unused pattern variable, and a discarded value in a test.
- `sbt -batch "rag/testOnly scholarchain.rag.workflow.*"`
  - First run: 6 failures. W2 was a test-helper bug (a map copy). W4's end-marker count also matched the marker text in the template. W13 used a question with no semantic access. W15 and W19 had wrong assertions. The fifth injection case was a real defect: the abstain text echoed the hostile name, so it now echoes names only when they are short and not instruction-like.
  - Second run: W4 still had a substring bug.
  - Third run: all pass.
- `sbt -batch "rag/test"`: `smoke-summary hits@3=8/8 top1=6/8 mrr=0.8750` and `Passed: Total 53, Failed 0, Errors 0, Passed 53`.
- `.claude/hooks/run-sbt-check.sh`, first attempt: FAILED on scalafmtCheck, because 3 rag files were unformatted.
- `sbt -batch rag/scalafmtAll`, then `JAVA_HOME=/Library/Java/JavaVirtualMachines/temurin-17.jdk/Contents/Home PATH=$JAVA_HOME/bin:/Users/abdulswork/Downloads/sbt/bin:$PATH .claude/hooks/run-sbt-check.sh`: PASSED (exit 0).
- `sbt -batch "rag/testOnly *Benchmark*"`: `Passed: Total 1, Failed 0, Errors 0, Passed 1`.

TEST RESULTS:
- rag: 53/53 pass (31 Phase 8 tests, 21 WorkflowSuite tests, 1 benchmark).
- WorkflowSuite:
  - W1: every operation is allowlisted and maps only to catalogue templates.
  - W2: strict query-plan.v1 parsing. Undeclared keys (for example a `cypher` key), unknown operations, wrong schema, maxDepth 9, a 257-character name, missing keys and name-count mismatches are all rejected, and errors never echo the input.
  - W3: malformed plan output gets exactly 3 calls (one try plus 2 retries), then fails closed, and the retry note does not echo the bad output.
  - W4: the question is delimited and cannot forge the end marker.
  - W5: rule-planner slot extraction.
  - W6: ambiguous, institution- and coauthor-disambiguated, low-confidence and unresolved names.
  - W7: an ambiguous question abstains, lists both candidates, runs only the name-lookup template, and is audited.
  - W8: path hops carry ids, weight, works, years and provenance, and every claim is VERIFIED.
  - W9: every numerical and path claim cites existing, non-semantic evidence ids.
  - W10: high degree versus bridge.
  - W11: a topic-filtered ranking abstains.
  - W12: no path within the depth cap abstains and states the cap.
  - W13: a claim citing semantic context for a number is UNSUPPORTED.
  - W14: value, family, window, existence, partial-citation, identity and text-number rules.
  - W15: hostile question with a Cypher breakout.
  - W16: hostile retrieved text is delimited in the prompt, and a model echoing it has all 3 claims removed as UNSUPPORTED.
  - W17: model output with a `reasoning` key is rejected, retried 3 times, then falls back to the template synthesizer, and the reasoning text is not in the audit.
  - W18: a valid model answer is verified claim by claim; a wrong count is CONFLICTING and removed.
  - W19: audit keys, schema, answer hash, question hash, ids and versions are correct, and a resend returns AlreadyRecorded.
  - W20: prompt and schema file versions match the code.
  - W21: stable evidence ids and the graph/semantic separation.
- Storage repair 01 behaviors are covered:
  - Fixture edges always carry evidenceRef, and policyVersion is never blank.
  - A `topK` Left (unloaded slice) becomes a missing-evidence note rather than a failure.
  - The fake reader refuses text outside the catalogue.

VALIDATION RESULTS:
- sbt check (exact): `run-sbt-check: sbt check PASSED; result recorded at .claude/state/sbt-check-last` (exit code 0). Every per-project line shows Failed 0, including `Passed: Total 53, Failed 0, Errors 0, Passed 53` (rag) and `Passed: Total 70, Failed 0, Errors 0, Passed 70`.
- Benchmark summary lines (exact, from the separate `sbt -batch "rag/testOnly *Benchmark*"` run):
```
benchmark-graph plan_accuracy=30/30 exact_metric=12/12 exact_path=3/3 false_abstentions=0/15
benchmark-semantic queries=5 hits@3=5/5 mrr=1.0000
benchmark-abstention correct=6/6
benchmark-verification verified=123 partially_supported=39 unsupported=1 conflicting=0
benchmark-injection passed=5/5
```
- Benchmark set: 30 fixed questions in five categories, plus one extra injection case with a scripted model.
  - Graph: 15 questions.
  - Abstention: 6.
  - Semantic: 5.
  - Injection: 4.
- Graph and semantic retrieval are scored separately. Graph is scored on plan accuracy and exact metric and path values; semantic is scored on hits@3 and MRR over the bundle's semantic context order.
- The suite's gates are abstention, injection, exact graph and plan accuracy. Semantic scores are reported, not gated.
- Before-and-after evaluation:
  - Before: the Phase 8 smoke run (hits@3=8/8 top1=6/8 mrr=0.8750). It is unchanged after.
  - The collaboration benchmark did not exist before, so these are its first results.
  - Both prompts are new (v1), so there is no earlier prompt version to compare.

PROMPT VERSIONS:
- collab-planner v1 and collab-synthesis v1.
- Each file starts with a `# prompt: <id> <version>` header, which the loader checks.
- Each prompt's SHA-256 is available as `Prompt.sha256`.
- The audit records `prompts: {id: version}` for the prompts actually used.
- The rule planner is rule-planner.v1 and the template synthesizer is template-synthesizer.v1.

SCHEMAS:
- Versioned in code, and in resource files for the first three:
  - query-plan.v1
  - answer-claims.v1
  - collab-audit.v1
  - evidence-bundle.v1
  - stage-output.v1
  - semantic-context.v1 (Phase 8)
  - claim-verification.v1
  - resolver-policy.v1
- The audit records every version under `schemas`.

ALLOWED PLAN OPERATIONS (the PlanAllowlist; reads come only from this list):
- RESEARCHER_RANKING: MetricTopK.
- MAX_TEAM_SIZE: Directory, MetricGet, MetricTopK.
- DIRECT_COAUTHORS: Directory, CoauthorsOf, MetricGet.
- SHORTEST_PATH: Directory, ShortestCoauthorPath.
- COMPONENT_LOOKUP: Directory, ComponentOf.
- COMMUNITY_COMPARISON: Directory, CommunityOf, CommunityMembers, CrossCommunityEdges, MetricGet.
- BRIDGE_RANKING: MetricTopK, MetricGet.
- TEMPORAL_COMPARISON: Directory, MetricGet.
- TOPIC_FILTER and INSTITUTION_FILTER: vector topic-institution-summary-v1.
- SEMANTIC_EXPLANATION: all five vector indexes.

Plan rules:
- A plan holds typed slots only: names, window, compareWindow, topic, venue, institution, rankingMetric, k (1..20) and maxDepth (1..4). Names are limited to 4, and each string slot to 256 characters with no control characters.
- No plan field becomes query text.

Ranking rules:
- Most distinct coauthors ranks by C_r (`distinctCoauthorCount`).
- Strongest repeated collaboration ranks by W_r (`weightedDegree`, the sum of jointPublicationCount over a researcher's edges). Per-pair intensity is the edge jointPublicationCount, used in path and edge claims.
- Bridge ranks by `participationCoefficient` by default. "Cross-community" selects `crossCommunityDegree`.
- Team size uses `maximumCoauthorsOnOnePaper` and `averageCoauthorsPerPaper`.
- No composite score is used.

GRAPH QUERY TEMPLATES USED:
- Only through `GraphReader.run` and `CollaborationGraph`, with no CypherQuery built in rag: CoauthorsOf (with runId, so the CoauthorsOfRun text), ShortestCoauthorPath (depth 1..4), ComponentOf, CommunityOf, CommunityMembers, CrossCommunityEdges, and ResearcherCandidatesByName (through GraphResearcherDirectory).
- Limits: coauthors, members and cross edges are capped at 25. The per-query timeout is 5000 ms, clamped by storage.
- The workflow has a 20 s deadline. Steps after the deadline are skipped and recorded as missing evidence.

IDENTITY RESOLUTION BEHAVIOR (resolver-policy.v1):
- Candidates come from `directory.candidates(normalize(name), 10)`.
- No candidate: Unresolved.
- One candidate with a stored matchConfidence below 0.5: LowConfidence.
- One candidate otherwise: Resolved. If confidence is not stored, it is reported as "not stored", never invented.
- Several candidates: each gets a context score, +1 when an affiliation matches the institution slot and +1 when a top coauthor is another researcher resolved in the same question. The name resolves only when the best score is above 0 and at least 1 ahead of the runner-up. Otherwise it is Ambiguous and every candidate is returned with its id, display name, affiliations, source ids, coauthor context and confidence.
- matchConfidence is never used to choose between different people.

VERIFICATION RULES (claim-verification.v1):
1. Instruction-like or operation-like text is UNSUPPORTED.
2. Cited ids must parse and exist. None exist: UNSUPPORTED. Some missing: at best PARTIALLY_SUPPORTED.
3. Every kind except DESCRIPTIVE and TITLE needs cited graph evidence. A claim citing only semantic context is UNSUPPORTED.
4. The evidence must cover every claim subject and have a compatible evidence kind. IDENTITY needs a researcher the resolver actually resolved.
5. The attribute must belong to the kind's family (for example, `degree` cannot support a BRIDGE claim), and a fact with that name must exist. Otherwise UNSUPPORTED.
6. A stated value that differs from the stored value is CONFLICTING. Numbers are compared to 4 decimals.
7. A stated window that differs from the evidence window is CONFLICTING. Evidence without a window gives PARTIALLY_SUPPORTED.
8. A number in the claim text that is not in the supporting facts, the claim value or the window years is CONFLICTING. For DESCRIPTIVE claims it is UNSUPPORTED.
9. DESCRIPTIVE claims backed only by semantic context are PARTIALLY_SUPPORTED. TITLE claims need a cited semantic item whose excerpt contains the title and whose entity ids cover the subjects.

The final answer states VERIFIED claims. It labels PARTIALLY_SUPPORTED claims with "(partially supported: reason)". It removes UNSUPPORTED and CONFLICTING claims and reports how many were removed. Every kept claim shows its evidence ids.

ABSTENTION BEHAVIOR (the workflow abstains):
- When the plan fails, the workflow fails closed, which also covers a question that matches no operation.
- When any name is Unresolved, Ambiguous or LowConfidence. No graph analysis runs and the candidates are listed.
- When a graph operation was requested but only identity claims survive. Examples: no path within the depth cap (the cap is stated), missing metrics, or an unloaded ranking.
- When no claim survives verification.
- When a topic or institution filter is combined with a ranking. The graph ports hold no topic or institution membership, so the answer states this and gives descriptive context only.
- A store error gives status Failed, and the failure is audited.

AUDIT:
- One record per question, written through `AuditSink.put(AuditRecord(sessionId, turn, "collab-audit.v1", payload))`.
- The payload holds: the plan, planner name and attempts, resolutions (name hashes, status, chosen id, candidate ids), resolved ids, evidence ids, metricVersion, graphRunId, policyVersion, prompts, schemas, models, the synthesis fallback reason, tokens (input, output, prompt estimate), latency, verification counts, per-claim kind, status and evidence ids, abstain reasons, and the answer SHA-256.
- It does not hold the raw question (only its hash), retrieved text, or raw model output.

Chain-of-thought: both prompts say "Do not include reasoning". The strict schemas reject undeclared keys such as `reasoning`. Raw model output is never stored.

Budgets:
- Prompt budget: 6000 estimated tokens (characters / 4). Output budget: 1024 tokens.
- Synthesis shrinks the context in steps (64/8000, 32/4000, 16/2000, then 8/1000 facts and characters). If nothing fits, it falls back to the template synthesizer and records why.

ASSUMPTIONS:
1. Topic and venue slots drive vector retrieval only. No graph port filters by topic, venue or institution, so filtered rankings abstain.
2. Coauthor edges, cross-community edges and path hops are PATH_HOP claims. Component and community membership are COMMUNITY claims.
3. When structured synthesis fails after its retries, the workflow falls back to the template synthesizer (recorded in the audit) instead of abstaining. The planner fails closed.
4. Answers name researchers by canonical id. No display-name lookup port exists for ranking entries.

RISKS:
- The benchmark is small, and I wrote its fixture and questions in the same session as the rule-planner patterns. The 30/30 plan accuracy and the perfect semantic scores (5 queries, MRR 1.0) should not be read as generalization. A held-out question set authored separately is needed.
- Only scripted fakes test the LLM paths; no live model was evaluated.
- Instruction screening is regex-based and can miss paraphrased injections. Verification rules 3 to 8 remain the main defense for numbers and edges.
- The rule planner is brittle for free-form phrasing. Quoted names are the most reliable form.

KNOWN FAILURE MODES:
- The Spark node export does not yet carry the Researcher properties the templates read (community, component, normalizedName, sourceIds, matchConfidence, policyVersion, runId). Against live Neptune, resolution and membership would return empty, so the workflow would abstain. Tests use the in-memory fakes.
- No metric loader exists yet, so the live MetricReader has no data. Rankings report missing evidence and abstain.
- Membership is run-scoped with no window, so a community claim that states a window is only PARTIALLY_SUPPORTED.
- A coauthor list at the 25 limit is reported as truncated.
- The resolver stores at most 10 candidates per name.
- Live Neptune specifics (timeout hint, list slicing) are unverified, per storage report 00.

MANUAL ACTION REQUIRED: None. The human reviews and commits.

BLOCKED-ON OWNER: None

BLOCKED-ON EVIDENCE: None

NEXT GATE: Code review of the modules/rag diff by code-reviewer. After that: service-engineer runtime wiring (an LlmClient adapter and the WorkflowConfig built from validated configuration); spark-engineer and storage-engineer for the Researcher node properties and the metric loader before any live evaluation; and an evaluation set authored separately from the planner rules.
