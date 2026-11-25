# Phase 7 work order 04 report — storage-engineer (filed by orchestrator)

STATUS: COMPLETE (sbt check PASSED on Java 17). Open: service limits UNVERIFIED (mcp__aws-docs unavailable), no src/it emulator load test, live suite pending Phase 14.

FILES CREATED (modules/storage/src/): main/.../storage/Loads.scala; main/.../storage/aws/{AwsSupport,S3ObjectStore,DynamoKeyValueStore,Neptune,S3VectorsStore}.scala; test/.../storage/aws/AwsAdapterSuite.scala (12 tests, hand-written SDK client fakes); test/.../storage/SparkConformanceSuite.scala (3 tests).
FILES MODIFIED: Storage.scala (ContentHash fixed to real SHA-256 over raw bytes, with regression test; CypherQuery intParams; `k:String(single)` CSV headers; TableKeys.batch; MaxDimension 4096, MaxBatchSize 500, MaxTopK 30; VectorBatchWriter port); StorageContractSuite.scala; LiveStorageIntegrationSuite.scala.

## Design
- S3: PutObject `ifNoneMatch("*")` + checksumSHA256; user metadata `scholarchain-run-id`, `scholarchain-content-sha256`, `scholarchain-source-refs`; 412 → HeadObject → Unchanged/Conflict; metadata >2048 B → METADATA_TOO_LARGE; get/list throw after retries exhausted (ports lack error channel).
- DynamoDB: table `<prefix><table>`; PK/SK strings, `version` Number, `expiresAt` Number; single conditional PutItem (`attribute_not_exists(PK)` / `#ver = :expected`, new = v+1); ConditionalCheckFailedException → Left; ConsistentRead; ITEM_TOO_LARGE >~400 KB; no BatchWriteItem (no conditions). ResearcherMetricCache not built (no runtime read path yet).
- Neptune: `executeOpenCypherQuery` with JSON parameters; mutating keywords (CREATE, MERGE, DELETE, DETACH, SET, REMOVE, DROP, LOAD CSV, CALL, FOREACH) refused locally. Bulk loader: s3:// source, csv, AUTO, failOnError, MEDIUM, updateSingleCardinalityProperties, queueRequest, dependencies chain nodes→edges; status polling bounded maxPolls=120 × 5000 ms; ≤64 files per manifest.
- S3 Vectors: PutVectors batches (default 100, max 500), Document metadata, per-batch retry, failed batch → WRITE_FAILED rejects; queryVectors topK 1..30, `$eq`/`$and` filters, score = -distance, key tie-break. Adapter does not create buckets/indexes (Terraform owns resources).
- Retry: 5 attempts, 100 ms base, 5000 ms cap, exponential; retries throttling, 429, 5xx, S3 409 ConditionalRequestConflict, SdkClientException; SDK retries disabled; errors log class/status/code only.
- Idempotency: stable/versioned keys; S3 no-overwrite; conditional DynamoDB; vector keyed upsert (reload count unchanged, tested); Neptune `~id` + `(single)` + updateSingleCardinalityProperties.
- Checkpointed resume: RunLedger `RUN#<runId>` / `STAGE#<stage>#BATCH#%06d` (COMMITTED, batchSha256, size; NotExists); rerun skips matching committed batches; fingerprint mismatch halts. Tested.

## Spark conformance (no spark edits)
Fixture from Spark `nodes` / `coauthor_edges` columns via the same core ID functions; all five labels validate; zero rejects. Mismatches bridged by mapper:
1. Spark `neptune.json` uses `COAUTHORED`; storage uses `COAUTHORED_WITH` (renamed).
2. Spark emits no evidence IDs; mapper derives `EvidenceId.derive(SourceRecord, refId = coauthorEdgeId, ds, rec, content = "<ds>/<rec>")` — not defined in core; possible invariant-1 conflict; needs domain-engineer / spark-engineer ruling.

## Service limits — ALL UNVERIFIED (from agent memory, not docs)
S3 Vectors: 500 vectors/PutVectors, dimension 1..4096, 2 KB filterable metadata (40 KB total), topK ≤30 (maybe 100); local 256-char per-value guard. DynamoDB: 400 KB item, BatchWrite 25 / 16 MB. S3: 2 KB user metadata. Neptune: formats/parallelism from SDK enum (confirmed), 64 queued jobs, `(single)` syntax unverified.
URLs to verify: s3-vectors-limitations.html, DynamoDB ServiceQuotas.html, S3 UsingMetadata.html and conditional-writes.html, Neptune load-api-reference-load.html, bulk-load-tutorial-format-gremlin.html, access-graph-opencypher.html.

## Live suite (pending Phase 14)
Tag `aws`, `.pending("Phase 14")`, 60 s timeout, ≤10 records; requires `SCHOLARCHAIN_STORAGE_IT_PROFILE`; `_BUCKET`, `_TABLE_PREFIX`, `_VECTOR_BUCKET` must start with `scholarchain-it-`; also `_REGION`, `_VECTOR_DIMENSION`, `_NEPTUNE_ENDPOINT`. Per-run `it-<uuid>` namespace: 3 S3 objects, 1 RunLedger item, 3 vectors, read-only Neptune count.

## Cleanup
No delete ops in production code. Live `afterAll` deletes only recorded keys (DeleteObject, DeleteItem, DeleteVectors), each in its own Try; nothing in Neptune. Teardown failure → human deletes `it-<uuid>` keys; stack resources only via infra `cleanup.sh`.

## Results
- `storage/test`: `Passed: Total 22, Failed 0, Errors 0, Passed 22, Ignored 1`
- run-sbt-check.sh (Java 17): exit=0, `[success] Total time: 361 s`; `exit=0 status=PASSED seq=304 time=2026-11-25T18:52:12Z head=a3d400d source=run-sbt-check.sh`
- `.claude/.last-test-run`: result=PASSED, projects=9, suites=35, passed=281, failed=0, skipped=1, run_id=aa597e51-d979-4af5-9ae4-54fdc3a92805

## Follow-ups
Terraform (infra-engineer): vector bucket + five indexes, `<prefix>` tables with TTL on `expiresAt` for entity-link-cache and query-session, Neptune loader role. Config fields (domain-engineer) and wiring (service-engineer). Evidence-ID / COAUTHORED ruling.
