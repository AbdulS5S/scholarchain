# Phase 8 work order 00 — storage-engineer (embedding ingestion path)

Date: 2026-11-25. Routed by: orchestrator. Agent: `storage-engineer`.
Requirements: `docs/agent-runs/phase-08/prompt.md` (storage-engineer section and gate). Builds on Phase 7
(`VectorIndex`, `VectorRecord`, `VectorMetadata`, `VectorBatching`, `VectorBatchWriter`, `S3VectorsStore`,
RunLedger checkpointing in `Loads.scala`). Live AWS ingestion is PENDING until Phase 14: no AWS calls.

## Ownership
Write only under `modules/storage/**`. `rag` depends on `storage`, never the reverse, so storage defines
generic ports; rag-engineer (next work order) supplies templates, chunking, and the model-version policy.

## Scope
1. **Queue: manifest-driven batch design** (SQS is not on the classpath; do not request a build change).
   An `EmbeddingJobManifest` (runId, index, model ref, list of work items with key + S3 text pointer + text
   hash), written to S3 under the reports/semantic-context prefix with put-if-absent. Bounded: max items per
   manifest, max batch size, max in-flight batches; resumable from the last committed batch in RunLedger.
2. **Ports** (rag will implement/consume these; keep them small and documented):
   - `EmbeddingModelRef(modelId: String, version: String, dimension: Int)` with `render` used in metadata.
   - `trait Embedder { def model: EmbeddingModelRef; def embed(texts: List[String]): Either[String, List[Vector[Float]]] }`
   - `SemanticDocument(key, index, docType, text, sourceRefs, entityIds/communityId, timeWindow, topicIds,
     institutionIds, sourceDatasetId, runId)` — generic; no template logic in storage.
   - `EmbeddingIngestor.ingest(docs, embedder, ...)`: store authoritative text in ordinary S3 (content-addressed,
     put-if-absent, SHA-256), build compact metadata (vector key, researcher/community id, time window,
     topic/institution ids, doc type, source dataset, model version, text hash, run id, S3 text pointer),
     call S3 Vectors in batches via the existing writer, return an `IngestReport` (written, skipped-unchanged,
     rejected with reason codes, duplicates, retries, batches, elapsed).
3. **Change detection & key integrity:** a vector key → (textHash, modelVersion) registry (DynamoDB via the
   existing KeyValueStore port, e.g. ArtifactRegistry or a documented new table — justify). Same key + same hash +
   same model version → skip. Same key + different text under the same model version within a run, or an
   attempt to rebind a key without an explicit new version → reject with reason code (gate: a key can never
   silently point to different text). Same key + new model version → re-embed and record.
4. **Failures and retries** in RunLedger per batch (attempt count, last error, status), using existing RetryPolicy.
5. **Fetch-back:** a function from a vector query result (metadata) to the S3 text via its pointer, with hash verify.
6. Metadata sizing: respect the 2 KB filterable limit; mark non-filterable keys (text pointer, source refs)
   per S3 Vectors docs (use `mcp__aws-docs`, cite URLs, mark anything unchecked UNVERIFIED).
7. Tests (in-memory fakes, deterministic): skip-unchanged, key rebind rejection, model-version bump re-embed,
   batch failure → retry count in RunLedger → resume, metadata schema round trip, fetch-back with hash check,
   bounded queue limits, rejected records retained with reason codes. Extend `LiveStorageIntegrationSuite`
   with a pending (`aws`-tagged) bounded ingestion test, ≥10,000-vector harness parameterised, kept pending.
8. Report: exact metadata schema table, the port signatures (rag-engineer will read your report), cost/object
   count formula for a 10,000-vector run (from documented pricing, cited, or UNVERIFIED).

## Run
`JAVA_HOME=/Library/Java/JavaVirtualMachines/temurin-17.jdk/Contents/Home PATH=$JAVA_HOME/bin:/Users/abdulswork/Downloads/sbt/bin:$PATH .claude/hooks/run-sbt-check.sh`
Never commit. Report exact results with every report-contract field. Work fast.
