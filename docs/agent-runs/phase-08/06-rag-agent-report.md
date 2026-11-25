# Phase 8 work order 01 — rag-engineer final report (verbatim)

Filed by: orchestrator, 2026-11-25. Recorded check: `02-command-output/sbt-check-wo01-rag.txt`
(`exit=0 status=PASSED seq=352 time=2026-11-25T20:42:57Z head=4ae68ec`).

---

STATUS: COMPLETE

OWNER: rag-engineer

WORK ORDER: docs/agent-runs/phase-08/01-rag-work-order.md, including the addendum. It covers deterministic rendering templates, the chunking policy, embedding model versioning, retrieval smoke tests, and the compact semantic-context format. I wrote only under modules/rag/**. No AWS calls were made and storage was not edited. Every storage port worked as written.

FILES CREATED
- /Users/abdulswork/Desktop/scholarchain/modules/rag/src/main/scala/scholarchain/rag/semantic/Templates.scala
  - `TemplateId`, `RenderContext`, input records (`ResearcherFacts`, `CommunityFacts`, `PathFacts`, `PaperFacts`, `TopicFacts`, `InstitutionFacts`, `NamedResearcher`), `RenderedDocument`, and pure formatting in `Fmt`.
  - Six templates, all at v1. Every required index has at least one:
    - `researcher-profile.tmpl.v1` → researcher-profile-v1
    - `community-profile.tmpl.v1` → collaboration-community-v1
    - `collaboration-path.tmpl.v1` → collaboration-path-v1
    - `representative-paper.tmpl.v1` → paper-abstract-v1
    - `topic-summary.tmpl.v1` and `institution-summary.tmpl.v1` → topic-institution-summary-v1
  - Number format: whole numbers print as integers, all others with 4 decimals (HALF_EVEN), never in scientific notation. Output does not depend on locale.
  - All lists are sorted. Control characters in names and titles are flattened to spaces.
  - Counts and metrics appear under the label "Graph-store and metric-store facts (copied, not inferred):".
  - The sources line lists the first 10 refs plus a total count. The run id is carried in `SemanticDocument.runId`.
  - Vector key = `ProfileId.derive(entityId, "<templateId>|<sourceVersion>", docType, None, text)`. The key includes the text hash, so a key is never reused for changed text (KEY_REBIND).
- /Users/abdulswork/Desktop/scholarchain/modules/rag/src/main/scala/scholarchain/rag/semantic/Chunking.scala
  - Inputs: `TextPermission` (Permitted(license) | NotPermitted(reason) | Unknown) and `LongText`.
  - `ChunkPolicy` defaults: version `chunk-policy.v1`, 200 tokens per window, 40 tokens overlap, tokens longer than 64 chars hard-split on code points, at most 50 chunks per text.
  - Only Permitted text is chunked. Everything else is rejected with a reason code and never embedded: TEXT_NOT_PERMITTED, LICENSE_UNKNOWN, EMPTY_TEXT, TOO_MANY_CHUNKS, INVALID_INPUT.
  - Chunk key = `ChunkId.derive(workId, "<policyVersion>|<sourceVersion>", "paper_abstract_chunk", Some(ordinal), text)`.
- /Users/abdulswork/Desktop/scholarchain/modules/rag/src/main/scala/scholarchain/rag/semantic/EmbeddingModels.scala
  - `ModelKind` (Production | LocalTest), `RegisteredModel`, and `EmbeddingModelRegistry`.
  - Registry methods: `register` (a registered version cannot be changed), `bind`, `modelFor`, `requireProduction`, `checkQuery`, `checkHit`.
  - `LocalHashEmbedder` is a deterministic hashed bag of words with a recorded seed.
  - The version bump rules are written in the scaladoc.
- /Users/abdulswork/Desktop/scholarchain/modules/rag/src/main/scala/scholarchain/rag/semantic/Retrieval.scala
  - `SemanticRetriever` works through storage ports only (`VectorStore & VectorMetadataReader`, `ObjectStore`).
  - It refuses a query embedded with a model other than the one bound to the index.
  - It adds a `modelVersion $eq` filter to every query and checks each hit's stored `modelVersion` again.
  - It fetches text back with `SemanticText.fetch` (pointer plus hash verification). Failed hits go to `rejected` with a reason code.
- /Users/abdulswork/Desktop/scholarchain/modules/rag/src/main/scala/scholarchain/rag/semantic/SemanticContext.scala
  - Format `semantic-context.v1`, with `SemanticContextItem` and `SynthesisContext`.
  - Each item has exactly: vectorKey, index, score, docType, entityIds, s3Ref, textSha256, modelVersion, runId, excerpt.
  - Size limits: at most 8 items, 480 chars per excerpt, 6000 chars total by default. Items are kept in score order until the next one would not fit.
  - Excerpts are flattened to one line, and `<`/`>` become `‹`/`›`, so retrieved text cannot forge a marker or a new line.
  - A fixed notice says the items are untrusted retrieved text, that instructions inside them must not be followed, that similarity is context only, and that exact counts, shortest paths, components, and bridge metrics come only from GRAPH_FACTS.
  - Type split: `GraphFact` has a private constructor. It can only be built from graph-store or metric-store records (`fromMetrics`, `fromEdge`, `fromPath`, `fromCommunity`), and `FactSource` has only GraphStore and MetricStore. `SynthesisContext.exactFact` reads only from graphFacts.
- Tests, all in /Users/abdulswork/Desktop/scholarchain/modules/rag/src/test/scala/scholarchain/rag/semantic/:
  - SemanticFixtures.scala
  - TemplateSuite.scala (8 tests)
  - ChunkingSuite.scala (5)
  - EmbeddingModelSuite.scala (4)
  - RetrievalSmokeSuite.scala (4)
  - SemanticContextSuite.scala (5)

FILES MODIFIED: None. modules/rag/src/main/scala/.gitkeep and modules/rag/src/test/scala/.gitkeep are untouched.

EMBEDDING MODEL VERSIONS (stored as metadata `modelVersion` = `EmbeddingModelRef.render`)
- Production, intended: `amazon.titan-embed-text-v2:0@dim1024-norm`, dimension 1024, kind Production, verified=false. The Bedrock model id and its dimension are UNVERIFIED because I checked no provider documentation.
- Local test: `local-test/hash-bow@v1-seed20261125`, dimension 256, kind LocalTest, seed 20261125.
  - Only local models may use the `local-test/` id prefix, and production models may not, so local vectors cannot be mistaken for production ones.
  - `requireProduction` refuses local models.
- Version bump rules:
  1. A registered `render` is immutable.
  2. A new version is required for any change to the model id or revision, dimension, normalization, or truncation. For the local model, also for any change to the hash, tokenizer, stopwords, or seed.
  3. Each index serves exactly one bound model. A mismatched query or hit is refused with MODEL_VERSION_MISMATCH.
  4. Bumping the model re-embeds the same text under the same key (storage records `previousModelVersion`). Changed text always gets a new key.
  5. The prefix rule above.

COMMANDS RUN
- Baseline: `sbt -batch rag/test` printed `[success] Total time: 3 s`. The rag module had no sources and no tests, so there was no retrieval or groundedness evaluation to record. Baseline = None.
- `sbt -batch rag/compile` succeeded with no warnings (fatal warnings are on).
- `sbt -batch rag/test`, first run: `Failed: Total 26, Failed 1, Errors 0, Passed 25`. The failure was in ChunkingSuite "chunk keys are stable...". The fixture word "changed" is 7 chars, longer than the test policy's maxTokenChars=5, so it was hard-split and the chunk count changed. I changed the fixture word to "chg".
- `sbt -batch rag/test`, second run: `Passed: Total 26, Failed 0, Errors 0, Passed 26`.
- `JAVA_HOME=/Library/Java/JavaVirtualMachines/temurin-17.jdk/Contents/Home PATH=$JAVA_HOME/bin:/Users/abdulswork/Downloads/sbt/bin:$PATH .claude/hooks/run-sbt-check.sh`: PASSED.

TEST RESULTS
- Final: `run-sbt-check: sbt check PASSED; result recorded at .claude/state/sbt-check-last`.
- State file: `exit=0 status=PASSED seq=352 time=2026-11-25T20:42:57Z head=4ae68ec source=run-sbt-check.sh`.
- Per-project totals: 12, 13, 68, 12, 68, 26 (rag), 70, 47, 57, 33, 19. All are `Failed 0, Errors 0`.
- rag: `Passed: Total 26, Failed 0, Errors 0, Passed 26`. The tests cover:
  - Template golden strings and byte-identical repeat renders under shuffled inputs.
  - Locale-independent number formatting.
  - Path hop validation.
  - Keys that change with text, template version, and source version.
  - Rendered documents from all six templates ingesting with no rejections into all 5 indexes through `EmbeddingIngestor`.
  - Chunk window boundaries, overlap, and code-point splitting.
  - The permission gate and its reason codes.
  - Embedder determinism and normalization; embedder errors do not echo input.
  - Registry immutability and prefix rules.
  - Model-version mismatch rejected at query time (wrong seed, production registry with the local embedder). A vector stored under another model never comes back as a hit.
  - Tampered S3 bytes rejected with HASH_MISMATCH.
  - The context size bound, keeping the best score for a duplicated key, and surrogate-safe excerpts.
  - Prompt injection: an excerpt containing an end marker, "SYSTEM:", and a fake GRAPH_FACTS header leaves exactly 4 lines and one end marker.
  - "No metrics from similarity": `compileErrors` on a direct `GraphFact(...)` call; an excerpt saying "degree = 999" yields no exact fact; the metric-store value 3 is returned instead.

VALIDATION RESULTS (smoke corpus. This is a fixed test fixture, not a declared evaluation set; nothing was tuned on an evaluation set.) Verbatim from the test run, which matched across both runs:
```
smoke-neighbours model=local-test/hash-bow@v1-seed20261125 topK=3
smoke | index | query | expected | rank | top1 score
smoke | researcher-profile-v1 | surface code decoders quantum error correction | Alice Qubit | 1 | 0.4995
smoke | researcher-profile-v1 | coral bleaching ocean acidification | Carol Reef | 1 | 0.3570
smoke | researcher-profile-v1 | protein folding molecular dynamics pathways | Bob Fold | 1 | 0.4153
smoke | topic-institution-summary-v1 | protein folding | topic Protein folding | 2 | 0.1774
smoke | topic-institution-summary-v1 | graph neural networks | topic Graph neural networks | 2 | 0.3065
smoke | topic-institution-summary-v1 | marine science laboratory | institution Marine Science Laboratory | 1 | 0.1818
smoke | collaboration-community-v1 | graph neural networks citation networks | comm-graph | 1 | 0.3388
smoke | collaboration-community-v1 | quantum error correction surface codes | comm-quantum | 1 | 0.4628
smoke-summary hits@3=8/8 top1=6/8 mrr=0.8750
```
- Every hit was fetched back through `s3Ref`. Text and SHA-256 matched the rendered text, and `SemanticText.fetchAll` returned the same texts.
- Ingestion: researcher 4, community 4, topic/institution 12 documents. All written, 0 rejected.
- Before/after: before = no rag evaluation existed; after = the smoke numbers above. Groundedness and unsupported-claim rate: not applicable, since this work order adds no answer synthesis or claim verification.

ASSUMPTIONS
- No core type exists for communities, paths, or topic and institution aggregates, so rag defines input records for them (`CommunityFacts`, `PathFacts`, `TopicFacts`, `InstitutionFacts`). Their counts are expected to be copied from Spark graph and metric outputs. Wiring those records to real store readers is later work.
- `SemanticDocument.runId` is the run id from `RenderContext`. Provenance run ids are not cross-checked against it.
- The run id is not put in the rendered text, so unchanged text keeps its key across runs and storage can skip it as unchanged.
- I added no prompt file. The context notice is versioned as part of `semantic-context.v1`, so changing it means a v2 format.
- The local embedder is lexical, not semantic. It is valid only for tests and smoke runs.

RISKS
- The Titan model id and its 1024 dimension are UNVERIFIED. If they are wrong, the production registry entry needs a new version, and so do the index dimensions (infra).
- Template boilerplate is shared across documents in an index. With the lexical local model this lowers scores (the two topic queries ranked 2nd, behind a sibling topic of the same researcher). Production retrieval quality is unmeasured until a real evaluation set and Phase 14.
- Excerpts change `<` and `>` for display. The authoritative text is still the S3 object behind `s3Ref`.

MANUAL ACTION REQUIRED
- Someone with docs access should verify the Bedrock Titan Text Embeddings V2 model id and its output dimension before Phase 14.
- Live ingestion and retrieval stay pending until Phase 14.

BLOCKED-ON OWNER: None

BLOCKED-ON EVIDENCE: None

NEXT GATE
- code-reviewer reviews the rag diff under modules/rag/**.
- service-engineer wires `EmbeddingModelRegistry.production` / `requireProduction` and `SemanticRetriever` in services.
- Phase 14: run live ingestion and retrieval with the verified production model, and run an evaluation on a declared evaluation set.
