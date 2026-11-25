# Phase 7 work order 04 — storage-engineer (AWS adapters and remaining items)

Date: 2026-11-25. Routed by: orchestrator. Agent: `storage-engineer`.
Prereq: build-engineer work order 03 (AWS SDK v2 in `storageDeps`). Read its result in this folder if present.
Requirements: `prompt.md` (both prompts). Prior slice: `01-agent-report.md`. OpenSearch skipped.

## Scope (priority order)
1. AWS SDK v2 adapters in `modules/storage/src/main/scala/scholarchain/storage/aws/**` implementing the existing ports:
   S3ObjectStore (put-if-absent via `If-None-Match: *`, SHA-256 checksum, metadata for runId/sourceRefs),
   DynamoKeyValueStore (ConditionExpression `attribute_not_exists` / version check; map ConditionalCheckFailedException to the existing Left),
   NeptuneGraphReader (neptunedata `executeOpenCypherQuery` with parameters JSON; read-only) and NeptuneBulkLoader (neptunedata `startLoaderJob` from S3 manifests + status polling, bounded),
   S3VectorsStore (createVectorBucket/createIndex/putVectors in batches/queryVectors with metadata filter; retry transient errors via existing RetryPolicy; record rejected vectors).
   Clients are injected (constructor params); no client construction from ambient credentials inside adapters except a small factory taking region/profile explicitly. No AWS calls in `sbt check`.
2. Service limits: use `mcp__aws-docs` to capture current limits (S3 Vectors: max vectors per PutVectors, metadata size/filterable keys, dimensions, topK; DynamoDB item size, BatchWrite 25; Neptune loader formats/limits). Adjust guards/batch sizes to documented values. Cite doc URLs; mark anything unchecked UNVERIFIED.
3. Spark conformance: read `modules/spark/**` outputs and add a test proving the Neptune node/edge validators accept Spark's emitted IDs/columns (fixture built from Spark's documented schema; do not edit spark).
4. ResearcherMetricCache table only if justified; checkpointed batch resume for vector/graph loads (resume from last committed batch recorded in RunLedger).
5. Unit tests for adapters using hand-written fakes of the SDK client interfaces (e.g. stub `S3Client` via interface implementation) covering conditional failure mapping, batching, retry, rejected vectors.
6. Live suite `LiveStorageIntegrationSuite`: real adapter round-trips (S3, DynamoDB, S3 Vectors, Neptune read), tagged `aws`, gated by `SCHOLARCHAIN_STORAGE_IT_PROFILE`, bounded (≤10 records, ≤60 s), test-scoped name prefixes, and cleanup steps in the suite teardown that delete only what it created. Keep it `.pending` until Phase 14 but fully written.
7. Cleanup procedure documented in the report.

## Run
`JAVA_HOME=/Library/Java/JavaVirtualMachines/temurin-17.jdk/Contents/Home PATH=$JAVA_HOME/bin:/Users/abdulswork/Downloads/sbt/bin:$PATH .claude/hooks/run-sbt-check.sh`
Write only under `modules/storage/**`. Never commit. Report exact results.
