# Phase 8 work order 01 — rag-engineer (rendering, chunking, model versioning, retrieval smoke tests)

Date: 2026-11-25. Routed by: orchestrator. Agent: `rag-engineer`.
Requirements: `docs/agent-runs/phase-08/prompt.md` (rag-engineer section and gate).
Prerequisite: storage work order 00 — read `docs/agent-runs/phase-08/00-storage-agent-report.md` for the
exact storage ports (`EmbeddingModelRef`, `Embedder`, `SemanticDocument`, `EmbeddingIngestor`, fetch-back,
metadata schema). Consume them as-is; if a port is missing or wrong, report BLOCKED-ON storage-engineer
rather than working around it. Live AWS ingestion is PENDING until Phase 14: no AWS calls.

## Ownership
Write only under `modules/rag/**` (prompts under `modules/rag/src/main/resources/prompts/**`). `rag` depends
on `core` and `storage` only. No AWS SDK calls.

## Scope
1. **Deterministic rendering templates** (pure functions, stable field order, fixed number formatting, sorted
   lists, no clock/locale dependence, versioned template id such as `researcher-profile.tmpl.v1`) for:
   researcher profiles, community profiles, collaboration paths, representative-paper summaries, and
   topic/institution summaries — one per required index (`researcher-profile-v1`, `collaboration-community-v1`,
   `paper-abstract-v1`, `collaboration-path-v1`, `topic-institution-summary-v1`). Inputs are records produced
   by graph/metric stores (core/storage types); rendered text carries source refs and run id into the
   `SemanticDocument`. Counts and metrics in rendered text are copied from graph/metric inputs, labelled as such.
2. **Chunking policy** for permitted abstracts and longer text: license/permission flag gate (non-permitted →
   rejected with reason code, never embedded), deterministic token/char windows with overlap, stable chunk
   keys derived from the core stable identifier + chunk ordinal + policy version.
3. **Embedding model versioning**: a registry of `EmbeddingModelRef`s (intended production model, e.g. an
   Amazon Bedrock Titan text embedding model — record id/dimension as UNVERIFIED unless checked), plus a
   deterministic local embedder (e.g. hashed bag-of-words, seed recorded) used for tests and smoke runs,
   clearly versioned so its vectors can never be mistaken for production vectors. Version bump rules documented.
4. **Retrieval smoke tests**: small fixed corpus through the storage ingestor into the in-memory vector store,
   with known expected nearest researcher, topic, and community neighbours; assert top-k contains the expected
   keys, and that each hit fetches back its S3 text via the pointer with hash verification.
5. **Compact semantic-context format** for the synthesis agent: versioned, size-bounded, each item = vector key,
   index, score, doc type, entity ids, S3 pointer, text hash, model version, run id, excerpt. Explicitly marks
   vector similarity as *context only*; exact counts, shortest paths, components, and bridge metrics must come
   from graph/metric store fields in the bundle and never from similarity — enforce with a type split and a test.
6. Tests in `modules/rag/src/test/**`: template determinism (byte-identical repeat renders, golden strings),
   chunking boundaries and permission gate, model-version mismatch rejection at query time, smoke neighbours,
   context-format size bound and the "no metrics from similarity" rule.

## Run
`JAVA_HOME=/Library/Java/JavaVirtualMachines/temurin-17.jdk/Contents/Home PATH=$JAVA_HOME/bin:/Users/abdulswork/Downloads/sbt/bin:$PATH .claude/hooks/run-sbt-check.sh`
Never commit. Report exact results with every report-contract field, including the embedding model version(s)
and smoke-test neighbour table. Work fast.

## Addendum from storage report (orchestrator, before dispatch)
- A vector key can never be rebound to different text, even across model versions (`KEY_REBIND`). Derive
  keys from core stable ids (ChunkId/ProfileId) that already include the text hash; never reuse a key for
  changed text.
- `Embedder` errors must not echo input text (storage writes `lastError` into RunLedger).
- Text fetch-back: `SemanticText.fetchAll(reader, objects, index, keys)`; `InMemoryVectorStore` implements
  `VectorMetadataReader`.
