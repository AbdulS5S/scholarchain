# Phase 9 work order 01: rag-engineer (runtime collaboration-analysis workflow)

Date: 2026-11-25. Routed by: orchestrator. Agent: `rag-engineer`.
Requirements: `docs/agent-runs/phase-09/prompt.md` (all ten stages, required controls, ranking rules, gate).
Prerequisite: storage work order 00. Read `docs/agent-runs/phase-09/00-storage-agent-report.md` for the exact ports
(graph query templates, `MetricReader`, `ResearcherDirectory`, `AuditSink`). Use them as they are. If a port is
missing or wrong, report BLOCKED-ON storage-engineer instead of working around it. Reuse the Phase 8 semantic layer
(`scholarchain.rag.semantic`: `SemanticRetriever`, `GraphFact`, `SemanticContext`, `SynthesisContext`,
`EmbeddingModelRegistry`). Make no AWS calls and no live LLM calls.

## Ownership
Write only under `modules/rag/**`. Prompts go in `modules/rag/src/main/resources/prompts/**`. `rag` depends on
`core` and `storage` only and must not use the AWS SDK. HTTP and runtime wiring belong to service-engineer and are
out of scope.

## Scope
1. **Stages as typed components** (pure where possible, each with a versioned input/output schema):
   QueryPlanner, ResearcherResolver, CollaborationMetrics, PathFinder, CommunityAnalyst, SemanticContext,
   EvidenceBuilder, AnswerSynthesis, ClaimVerification, and Audit, plus an orchestrating `CollaborationWorkflow`.
2. **QueryPlan.** Use a closed `PlanOperation` enum covering researcher ranking, max team size, direct coauthors,
   shortest path, component lookup, community comparison, bridge ranking, temporal comparison, topic filter,
   institution filter, and semantic explanation. Extract names, windows, topic, venue, institution, and ranking
   metric as typed slots. The plan maps operations to storage templates only through a fixed allowlist. User text is
   never placed into query text. Put the model-facing planner behind an `LlmClient` port, and also provide a
   deterministic rule-based planner used for tests and benchmarks. Validate every model JSON output against its
   versioned schema. Retry malformed output under a bounded policy (for example at most 2 retries), then fail closed.
3. **Resolver.** Return candidates with source ids, affiliations, coauthor context, and confidence. When ambiguity
   remains (thresholds and margin documented), return multiple candidates and abstain. Never pick one silently.
4. **Ranking rules.** Most distinct coauthors ranks by C_r (distinct coauthor count). Strongest repeated
   collaboration ranks by the documented weighted measure. Bridge researchers rank by the selected bridge metric.
   Composite scores are allowed only with explicit components, normalization, weights, missing-data behavior, and
   the reason for use. Explain breadth vs intensity vs team size vs connectivity vs bridge importance, and high
   degree vs structural bridge.
5. **PathFinder and CommunityAnalyst.** Enforce depth, result-count, and timeout limits. Every hop carries researcher
   ids, edge weight, supporting publication ids, years, and provenance.
6. **EvidenceBundle.** Bounded, with stable `EvidenceId`s. Deterministic graph and metric evidence (`GraphFact`) is
   kept apart from semantic context by type. Semantic context items are never cited as support for counts, edges,
   or paths.
7. **AnswerSynthesis.** Produce typed `AnswerClaim` records. Each material claim cites one or more evidence ids and
   carries a claim kind (identity, count, team size, path hop, community, bridge, time window, title, descriptive).
   State uncertainty and missing evidence. Retrieved text goes into prompts inside clearly delimited untrusted-data
   blocks. Enforce context and token budgets. Never request, store, or expose chain-of-thought.
8. **ClaimVerification.** For each claim, check that the cited evidence exists, then check identity, title, count,
   team size, path hop, community, bridge score, window, and numeric value against the bundle. Return VERIFIED,
   PARTIALLY_SUPPORTED, UNSUPPORTED, or CONFLICTING. The final answer removes, weakens, or labels unsupported and
   conflicting claims.
9. **Abstention.** Abstain when identity is ambiguous or unresolved, or when evidence is insufficient.
10. **Audit.** Write a versioned JSON audit record through `AuditSink` with the plan, resolved ids, evidence ids,
    metric versions, graph run id, prompt and model versions, token counts (when known), latency, verification
    result, and the SHA-256 answer hash.
11. **Prompts and schemas.** Each prompt is a versioned file (for example `planner.v1.txt`). Each JSON schema has a
    version. Both versions are recorded in the audit record.
12. **Tests and benchmark** in `modules/rag/src/test/**`:
    - Unit tests per stage.
    - Prompt-injection tests: hostile questions, and hostile retrieved text that tries to override instructions,
      inject Cypher, or request AWS operations. The plan stays allowlisted, query text stays fixed, and the injected
      text never becomes a claim.
    - Ambiguous-name tests.
    - Tests for malformed model output with bounded retry.
    - Tests that a claim citing semantic context for a number is UNSUPPORTED.
    - A **benchmark-query suite** (at least 20 fixed questions over a fixed in-memory fixture graph, metric store,
      directory, and vector corpus, using the deterministic planner and a scripted or fake LLM). It must print one
      parseable summary line per category and score **deterministic graph retrieval** (plan accuracy, exact metric
      and path correctness) **separately from semantic retrieval** (hits@k, MRR), plus abstention accuracy,
      verification outcomes, and injection pass rate.

## Run
`JAVA_HOME=/Library/Java/JavaVirtualMachines/temurin-17.jdk/Contents/Home PATH=$JAVA_HOME/bin:/Users/abdulswork/Downloads/sbt/bin:$PATH .claude/hooks/run-sbt-check.sh`
Also run the benchmark suite on its own (`sbt "rag/testOnly *Benchmark*"` with the same JAVA_HOME) and include its
exact summary lines. Never commit. The report must list every report-contract field, plus: prompt versions,
schemas, allowed plan operations, identity-resolution behavior, graph query templates used, verification rules,
abstention behavior, benchmark results (exact lines), and known failure modes. Work fast.

## Addendum from storage report 00 (orchestrator, before dispatch)
- Run graph queries only through `GraphReader.run(GraphQueryTemplate.*)` or `CollaborationGraph`; there are
  11 catalogue texts. Never build a `CypherQuery` in rag. Caps: depth 1..4, limit 1..100, timeout 100..30000 ms
  (default 5000), user strings 256 characters at most.
- Metrics: `MetricReader.get` and `topK` with the allowlisted names in `MetricNames`. Ranking mapping:
  distinct coauthors uses `distinctCoauthorCount` (C_r); strongest repeated collaboration uses `weightedDegree`
  (or per-edge `jointPublicationCount`; document which); bridge uses `participationCoefficient`, or
  `crossCommunityDegree` if documented; team size uses `maximumCoauthorsOnOnePaper` and `averageCoauthorsPerPaper`.
- Resolution: `ResearcherDirectory.candidates(ResearcherDirectory.normalize(name), limit)`. The directory never
  picks one candidate; rag owns the ambiguity policy.
- Audit: `AuditSink.put(AuditRecord(sessionId, turn, schemaVersion, payloadJson))`, with payload of at most
  300000 bytes. An identical resend returns `AlreadyRecorded`.
- Live Researcher node properties (community, component, normalizedName, and so on) are not yet exported by Spark,
  so test against the in-memory fakes. Note this as a known failure mode for live data.
