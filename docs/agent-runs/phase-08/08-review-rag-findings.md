# Phase 8 work order 07 — code-reviewer findings on rag diff (verbatim)

Filed by: orchestrator, 2026-11-25. Verdict: **APPROVE** (MINOR follow-ups).
Note: the reviewer ran before `06-rag-agent-report.md` was filed and checked claims against the orchestrator's
summary in its prompt; the filed report matches that summary.

---

STATUS: COMPLETE
OWNER: code-reviewer
WORK ORDER: /Users/abdulswork/Desktop/scholarchain/docs/agent-runs/phase-08/07-review-rag-work-order.md (review of rag work order 01)
FILES CREATED: None
FILES MODIFIED: None
COMMANDS RUN: None. I have no shell. I used Read, Grep, and Glob only.
TEST RESULTS: None run by me. In the recorded output (/Users/abdulswork/Desktop/scholarchain/docs/agent-runs/phase-08/02-command-output/sbt-check-wo01-rag.txt), the run-sbt-check.sh result is `exit=0 status=PASSED seq=352 head=4ae68ec`. The rag project shows "Passed: Total 26, Failed 0": SemanticContextSuite 5, RetrievalSmokeSuite 4, ChunkingSuite 5, TemplateSuite 8, EmbeddingModelSuite 4. markTestRun reports suites=41, passed=332.

VALIDATION RESULTS

Verdict: APPROVE. There are no BLOCKER or MAJOR findings. The MINOR items below should become follow-ups and do not block the gate.

Ownership and boundaries
- Changed rag paths are all under modules/rag/src/{main,test}/scala/scholarchain/rag/semantic/ (5 main files, 6 test files), all owned by rag-engineer. The other entries in git status (modules/storage/**, Embedding.scala, EmbeddingIngestorSuite.scala) belong to the concurrent storage work order and are not part of this diff.
- No AWS SDK, scholarchain.storage.aws, spark, hadoop, services, or entity-resolution import appears anywhere in modules/rag (grep found nothing). The only imports are scholarchain.core, scholarchain.storage ports, and upickle. The build log reports "Module graph matches CLAUDE.md (10 projects)".
- Determinism: there is no clock, Random, or locale use in rag. Fmt.num uses toPlainString with HALF_EVEN rounding. Lists are sorted before rendering. LocalHashEmbedder iterates tokens in sorted order and its seed (20261125) is recorded.

Gate items, checked against the code
- Model version is stored and enforced at query time. SemanticRetriever.search (Retrieval.scala:44-59) checks the query model with checkQuery, adds a store filter `modelVersion == bound`, and re-checks each hit's stored metadata with checkHit. Tests: EmbeddingModelSuite:54-64 and RetrievalSmokeSuite:131-148.
- Fetch-back through the S3 pointer. Every hit goes through storage SemanticText.fetch (vectorKey check, recorded hash, fresh SHA-256). A tampered object is rejected with HASH_MISMATCH (RetrievalSmokeSuite:150-175).
- Key rebinding. ProfileId and ChunkId derive from core over (entity, template or policy version plus sourceVersion, doc type, ordinal, text), so new text always gets a new key.
- No metrics from similarity. GraphFact is a `final case class GraphFact private (...)`. Its only factories are fromMetrics, fromEdge, fromPath, and fromCommunity, and FactSource has only GraphStore and MetricStore. SemanticContextItem has no metric field.
- Chunking. The permission gate rejects NotPermitted (TEXT_NOT_PERMITTED) and Unknown (LICENSE_UNKNOWN) texts with reason codes before tokenizing. I traced the window rule for n=200 and n=201 with maxTokens 200 / overlap 40 and it is correct.
- Prompt injection. Excerpts are flattened with Fmt.clean, `<` and `>` are replaced by ‹ and ›, and each item is one line of upickle JSON. The test covers a forged END marker and a forged GRAPH_FACTS marker.

Report claims checked
- 6 templates: matches Templates.All.
- chunk-policy.v1: matches Chunking.scala:29.
- Models: amazon.titan-embed-text-v2:0@dim1024-norm is marked verified=false / UNVERIFIED in code; local-test/hash-bow@v1-seed20261125 matches.
- SemanticRetriever uses the modelVersion filter, the hit check, and SemanticText.fetch: matches.
- semantic-context.v1 with a private-constructor GraphFact: matches.
- rag 26/26: matches the log.
- Smoke hits@3=8/8, top1=6/8, mrr=0.8750: matches log lines 116-124. The ranks are 1,1,1,2,2,1,1,1, so MRR = 7/8 = 0.875.
- UNVERIFIED: 06-rag-agent-report.md was not in docs/agent-runs/phase-08/ when I reviewed, so I checked the orchestrator's summary of its claims, not the filed report.

Findings, ranked
1. MINOR, SemanticContext.scala:126-134. SynthesisContext.render is not size-bounded and does not escape anything. graphFacts are unlimited, and subjectId, name, value, and sourceRefs are printed raw. The template path validates pathId and communityId with Ids.plain, but GraphFact.fromPath and fromCommunity do not. A pathId or communityId containing a newline plus `<<END_GRAPH_FACTS>>`, or a sourceRecordId derived from the dataset, could forge a marker line. Fix: run Fmt.clean plus the `<`/`>` replacement on fact fields (or validate them with Ids.plain), and bound the fact count.
2. MINOR, SemanticContextSuite.scala:102-104. The "private constructor" test only asserts that compileErrors(...).nonEmpty, so any unrelated compile error would also pass it. Assert on the access error text instead, and add a `copy` case.
3. MINOR, SemanticContext.scala:67-78. GraphFact.fromPath does not check that the hops connect consecutive researchers (Templates.collaborationPath does). A malformed PathFacts can therefore yield a "path_length_hops" fact. The name also does not claim "shortest", so the caller has to guarantee the path really is the shortest one from the graph store.
4. MINOR, Templates.scala:101-102 and Chunking.scala:135. sourceVersion is part of every key. Unchanged text under a new graph snapshot therefore gets a new key and is re-embedded, so storage's unchanged-text skip only works within one snapshot. This is a defensible design choice (it never rebinds a key), but the cost and dedup effect should go in the Phase 8 report.
5. NIT, RetrievalSmokeSuite.scala:131-148. The "alien model vector" case is excluded by the store-side modelVersion filter, so it never reaches registry.checkHit in Retrieval.scala:59. The hit-level check is only unit-tested in EmbeddingModelSuite. An integration case with a store that ignores filters would test it end to end.
6. NIT. The smoke tests cover the researcher-profile-v1, topic-institution-summary-v1, and collaboration-community-v1 indexes. paper-abstract-v1 and collaboration-path-v1 are ingest-tested only (TemplateSuite:159). This is enough for the prompt's "researcher, topic, or community neighbors".

ASSUMPTIONS: Storage ports (SemanticText.fetch, EmbeddingMetadata, InMemoryVectorStore) are taken as reviewed under the storage work orders. I checked only rag's use of them, as the work order says. I did not run the code; I took the recorded sbt output at face value.
RISKS: The Titan model id and dimension are UNVERIFIED until checked against Bedrock documentation in Phase 14. The local hash embedder is lexical, not semantic, so the smoke results say nothing about production retrieval quality. Storage is being repaired concurrently, so this sbt check result applies only to the tree at seq=352. Re-run `sbt check` after the storage repair lands.
MANUAL ACTION REQUIRED: None for this review. The human commits.
BLOCKED-ON OWNER: None
BLOCKED-ON EVIDENCE: None. The filed 06-rag-agent-report.md was not present, so the claims were checked against the orchestrator summary.
NEXT GATE: The orchestrator files this review and routes the MINOR findings to rag-engineer as an optional follow-up. After the storage repair, a final `sbt check` must pass on the combined tree before the Phase 8 human decision.
