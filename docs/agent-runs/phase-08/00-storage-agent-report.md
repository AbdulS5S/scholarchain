# Phase 8 work order 00 — storage-engineer final report (verbatim)

Filed by: orchestrator, 2026-11-25.

---

STATUS: COMPLETE

OWNER: storage-engineer

WORK ORDER: docs/agent-runs/phase-08/00-storage-work-order.md (Phase 8, storage side of the embedding ingestion path). No AWS calls were made. Live ingestion is still pending until Phase 14.

FILES CREATED
- /Users/abdulswork/Desktop/scholarchain/modules/storage/src/main/scala/scholarchain/storage/Embedding.scala
- /Users/abdulswork/Desktop/scholarchain/modules/storage/src/test/scala/scholarchain/storage/EmbeddingIngestorSuite.scala

FILES MODIFIED
- /Users/abdulswork/Desktop/scholarchain/modules/storage/src/main/scala/scholarchain/storage/Storage.scala
  - Added `MetaValue.StrList`.
  - Added `VectorMetadata.NonFilterable`, `ListKeys`, `MaxNonFilterableValueChars`, `MaxAllBytes`, and new allowed and filterable keys.
  - The 2 KB limit now applies only to filterable keys. A 40 KB limit applies to all metadata.
  - `$eq`/`$in` filters on list keys match if any element matches.
  - New trait `VectorMetadataReader`, implemented by `InMemoryVectorStore` (which also gained `record(index, key)`).
  - New `TableKeys.vectorKey`.
  - New `EitherOps.traverseInOrder`: runs left to right and stops at the first `Left`. The existing `traverse` runs right to left and calls `f` on every element; I left it unchanged.
  - Updated the ArtifactRegistry doc comment.
- /Users/abdulswork/Desktop/scholarchain/modules/storage/src/main/scala/scholarchain/storage/aws/S3VectorsStore.scala
  - Implements `VectorMetadataReader` with `GetVectors` (`returnMetadata=true`, `returnData=false`, 100 keys per call).
  - `StrList` is sent as a Document list.
  - Added `fromDocument`/`fromValue` to parse metadata back.
- /Users/abdulswork/Desktop/scholarchain/modules/storage/src/test/scala/scholarchain/storage/StorageContractSuite.scala: the Filterable set assertion now includes the new keys, plus a NonFilterable assertion.
- /Users/abdulswork/Desktop/scholarchain/modules/storage/src/test/scala/scholarchain/storage/aws/AwsAdapterSuite.scala: the fake now has `getVectors`, plus a new GetVectors metadata round-trip test.
- /Users/abdulswork/Desktop/scholarchain/modules/storage/src/test/scala/scholarchain/storage/LiveStorageIntegrationSuite.scala: added the pending, `aws`-tagged bounded ingestion harness described below.

PORT SIGNATURES (package `scholarchain.storage`, for rag-engineer)
```scala
final case class EmbeddingModelRef(modelId: String, version: String, dimension: Int):
  def render: String = s"$modelId@$version"      // stored as metadata `modelVersion` and in the registry
object EmbeddingModelRef { def validate(m: EmbeddingModelRef): Either[String, EmbeddingModelRef] }
  // modelId/version must match ^[A-Za-z0-9][A-Za-z0-9._:/-]{0,127}$; dimension must be 1..4096

trait Embedder:
  def model: EmbeddingModelRef
  def embed(texts: List[String]): Either[String, List[Vector[Float]]]   // one vector per text, in input order

final case class SemanticDocument(
  key: String,                     // core ChunkId or ProfileId
  index: VectorIndex,
  docType: String,                 // ^[a-z][a-z0-9_]*$
  text: String,                    // exact text embedded and stored in S3 (<= maxTextBytes UTF-8)
  sourceRefs: List[SourceRef],     // must be non-empty
  entityId: String, entityType: String,
  researcherId: Option[ResearcherId], communityId: Option[String],
  timeWindow: Option[TimeWindow],
  topicIds: List[TopicId], institutionIds: List[InstitutionId],
  sourceDatasetId: String, runId: RunId)

final case class EmbeddingQueueConfig(maxItemsPerManifest: Int = 20000, batchSize: Int = 100,
  maxBatchesPerInvocation: Int = 1000, maxTextBytes: Int = 65536):
  val maxInFlightBatches: Int = 1

final class EmbeddingIngestor(objects: ObjectStore, kv: KeyValueStore, vectors: VectorBatchWriter,
  config: EmbeddingQueueConfig = EmbeddingQueueConfig(), retry: RetryPolicy = RetryPolicy.Default,
  sleep: Long => Unit = ..., clockMs: () => Long = ...):
  def ingest(index: VectorIndex, runId: RunId, docs: Seq[SemanticDocument],
             embedder: Embedder): Either[String, IngestReport]
  // Left = fail fast: invalid model, model/index dimension mismatch, QUEUE_LIMIT, MANIFEST_CONFLICT

final case class IngestReport(index: VectorIndex, modelVersion: String, manifestKey: String,
  items: Int, batches: Int, batchesCommitted: Int, batchesResumed: Int, pendingBatches: Int,
  written: Int, reembedded: Int, skippedUnchanged: Int, duplicates: Int, textObjectsWritten: Int,
  rejected: List[RejectedRecord], retries: Int, failedAt: Option[Int], error: Option[String], elapsedMs: Long)

final case class EmbeddingWorkItem(key: String, textRef: String, textSha256: String, sourceRefs: List[SourceRef])
final case class EmbeddingJobManifest(manifestVersion: Int, runId: RunId, index: String,
  model: EmbeddingModelRef, batchSize: Int, items: List[EmbeddingWorkItem])

trait VectorMetadataReader:
  def getMetadata(index: VectorIndex, keys: List[String]): Either[String, Map[String, Map[String, MetaValue]]]

object SemanticText:
  def fetch(objects: ObjectStore, key: String, md: Map[String, MetaValue]): Either[String, String]
  def fetchAll(reader: VectorMetadataReader, objects: ObjectStore, index: VectorIndex,
               keys: List[String]): Either[String, List[(String, Either[String, String])]]

object EmbeddingMetadata:
  val SchemaVersion = 2L
  def textRef(index, sha256): String     // semantic-context/<index>/v1/text/<sha256>.txt
  def manifestKey(index, runId): String  // reports/semantic-context/<index>/run=<runHash>/manifest.json
  def rejectedKey(index, runId, part)    // .../rejected/preflight.json and .../rejected/batch-<n %06d>.json
  def build(d: SemanticDocument, sha256: String, model: EmbeddingModelRef): Map[String, MetaValue]

object VectorKeyRegistry  // get / claim / activate; Decision = Unchanged | Proceed(reembed) | Reject(code, detail)
```
- `VectorStore.query` still returns only `(key, score)`.
- To get text back, call `SemanticText.fetchAll` with the hit keys. `S3VectorsStore` and `InMemoryVectorStore` both implement `VectorMetadataReader`.

METADATA SCHEMA (written by EmbeddingIngestor, schemaVersion 2; the Phase 7 required keys are unchanged)

| Key | Type | Filterable | Required | Source |
|---|---|---|---|---|
| entityId | String | yes | yes | doc.entityId |
| entityType | String | yes | yes | doc.entityType |
| runId | String (core RunId) | yes | yes | doc.runId |
| schemaVersion | Number | yes | yes | 2 |
| documentType | String | yes | ingestor always | doc.docType |
| source | String | yes | ingestor always | doc.sourceDatasetId |
| modelVersion | String | yes | ingestor always | model.render (`modelId@version`) |
| researcherId | String (core ResearcherId) | yes | optional | doc.researcherId |
| communityId | String | yes | optional | doc.communityId |
| yearStart / yearEnd | Number | yes (`$gte`/`$lte`) | optional | doc.timeWindow |
| topicIds | String list (TopicId) | yes (any-element `$eq`/`$in`) | optional, non-empty | doc.topicIds, sorted and distinct |
| institutionIds | String list (InstitutionId) | yes (any-element) | optional, non-empty | doc.institutionIds, sorted and distinct |
| s3Ref | String | NO (non-filterable) | yes | textRef pointer |
| textSha256 | String (64 hex) | NO | ingestor always | SHA-256 of the UTF-8 text |
| vectorKey | String (must equal the vector key) | NO | ingestor always | doc.key |
| sourceRefs | String, `;`-joined `<dataset>/<record>`, sorted | NO | ingestor always | doc.sourceRefs |

- The legacy keys `topicId`, `institutionId` and `year` are still allowed but the ingestor does not write them.
- Limits:
  - Filterable string values: at most 256 chars (per element for lists).
  - Non-filterable values: at most 8192 chars.
  - Filterable bytes: at most 2048.
  - All metadata: at most 40960 bytes.
- Every non-filterable key must also be declared in the index's `nonFilterableMetadataKeys` (see MANUAL ACTION REQUIRED).

DESIGN NOTES
- **Queue:**
  - One put-if-absent manifest per (run, index). Items are sorted by key, then split into batches.
  - Each batch is checkpointed in RunLedger at `RUN#<runId>` / `STAGE#embed-<index>#BATCH#<n %06d>`.
  - Ledger row attrs: `status` (COMMITTED or FAILED), `batchSha256` (a hash over the model and each key=textSha), `size`, `attempts` (adds up across calls), `lastError` (one line, at most 200 chars), `written`, `skippedUnchanged`, `rejected`.
  - Batches run one at a time. A batch is retried under `RetryPolicy`. A batch that still fails is written as FAILED and the call stops; the next call resumes from that batch.
- **Registry:** I reused `Table.ArtifactRegistry` with a second entity type rather than adding a table.
  - Key: `VKEY#<vectorKey>` / `INDEX#<indexName>`. Attrs: `status` (PENDING or ACTIVE), `textSha256`, `modelVersion`, `runId`, `s3Ref`, `previousModelVersion`.
  - Why: no new Terraform resource, the same PK/SK string schema, conditional puts only, and the access is a single-key get.
  - A key is claimed as PENDING before its vector is written and set to ACTIVE afterwards. So even a crash between the two steps cannot let a key be bound to a second text.
- **Decisions per key:**
  - Same hash and same model, ACTIVE: skip (counted as unchanged).
  - Different hash: reject `KEY_REBIND`, whatever the model version.
  - Same hash, new model version: re-embed and record `previousModelVersion`.
- **Reason codes:**
  - Preflight: INDEX_MISMATCH, RUN_MISMATCH, EMPTY_TEXT, TEXT_TOO_LARGE, INVALID_DOC_TYPE, MISSING_PROVENANCE, DUPLICATE_KEY, KEY_REBIND, and the VectorMetadata codes (INVALID_KEY, MALFORMED_METADATA, METADATA_TOO_LONG/LARGE, ...).
  - Batch: TEXT_CONFLICT, KEY_REBIND, EMBEDDING_<code> (for example EMBEDDING_NON_FINITE, EMBEDDING_DIMENSION_MISMATCH).
  - Rejections are saved as JSON under the run's report prefix.

COMMANDS RUN
- `sbt -batch "storage/Test/compile"`: one compile error (tuple pattern in a for over Either), fixed. Then success.
- `sbt -batch "storage/test"`: 1 failure (GetVectors call order, caused by `EitherOps.traverse` running right to left). Fixed with `traverseInOrder`.
- `.claude/hooks/run-sbt-check.sh` (with the JAVA_HOME/PATH from the work order): FAILED, scalafmtCheck on Storage.scala.
- `sbt -batch storage/scalafmtAll storage/Test/scalafmtAll`: reformatted 1 file.
- `.claude/hooks/run-sbt-check.sh` (same command line): PASSED, seq=335.
- `.claude/hooks/run-sbt-check.sh` again on its own, so the record comes after the formatter command: PASSED.

TEST RESULTS
- Final: `run-sbt-check: sbt check PASSED; result recorded at .claude/state/sbt-check-last`.
- State file: `exit=0 status=PASSED seq=337 time=2026-11-25T20:24:54Z head=4ae68ec source=run-sbt-check.sh`.
- Per-project totals from that run: 12, 13, 68, 12, 68, 70, 47 (storage), 57, 19, 33. All `Failed 0, Errors 0`.
- Storage: `Passed: Total 47, Failed 0, Errors 0, Passed 47`. EmbeddingIngestorSuite has 9 tests, all passing:
  - skip unchanged / resume
  - key rebind rejection (across calls, across a model bump, and within one input)
  - model-version bump re-embed
  - batch failure: retry count in RunLedger, FAILED row, resume (attempts 2 then 4)
  - metadata schema round trip through the S3 Vectors Document
  - fetch-back with hash and key verification, including tampered bytes
  - queue limits and manifest put-if-absent
  - rejected records retained with reason codes
  - 10,000-vector local harness
- One new AwsAdapterSuite test (GetVectors).
- The live ingestion test is pending, tagged `aws`, and excluded.

VALIDATION RESULTS
- Local bounded harness (in-memory fakes; declared bounds MaxVectors=10000, MaxSeconds=120). Verbatim from the final check run:
  `local-harness vectors=10000 batches=100 seconds=4.108 vectorsPerSecond=2435 objects=10002`
  - Earlier runs printed `seconds=4.026 vectorsPerSecond=2484` and `seconds=4.341 vectorsPerSecond=2304`.
  - All 10,000 written, 0 rejected, 100 embed calls. A rerun under a second run ID skipped all 10,000 as unchanged.
  - These are in-memory numbers, not AWS throughput.
- Live harness: `LiveStorageIntegrationSuite` "live bounded embedding ingestion (>= 10,000 vectors)".
  - Tagged `aws` and `.pending("Phase 14")`. Bounds: MaxIngestVectors=10000 (`SCHOLARCHAIN_STORAGE_IT_INGEST_COUNT`, default 10000), MaxIngestSeconds=900.
  - Targets must use the `scholarchain-it-` prefix and an `it-<uuid>` namespace. Cleanup deletes exactly the recorded keys.
  - It prints throughput, retries, query latency samples, and a fetch-back check. It has not been run.
- Cost and object-count formula for N=10,000 vectors. Every price is UNVERIFIED (docs tool unavailable, see ASSUMPTIONS):
  - S3 objects:
    - Up to N content-addressed text objects (identical texts share one).
    - 1 manifest, plus up to 1 + ceil(N/batchSize) rejection objects.
    - At batchSize 100 that is at most 10,102 objects and about 10,001 PUTs, plus HEADs on 412.
  - S3 Vectors:
    - ceil(N/100) = 100 PutVectors calls, N vectors.
    - Logical size per vector is about 4*dim + key + metadata, about 5.3 KB at dim 1024, so about 53 MB for N.
    - At the UNVERIFIED prices ($0.20/GB upload, $0.06/GB-month storage, about $2.50 per million query calls): about $0.011 upload and about $0.003 per month.
  - DynamoDB (on demand):
    - About 2N registry writes (claim + activate) and N registry reads, plus 2 reads and 1 write per batch in RunLedger. That is about 20,100 writes and about 10,200 reads.
    - At the UNVERIFIED $0.625 per million WRU, writes cost about $0.013.
  - S3 PUTs at the UNVERIFIED $0.005 per 1,000: about $0.05.
  - Bedrock embedding cost belongs to rag and is not included.

ASSUMPTIONS
- `mcp__aws-docs` was not available as a tool in this session, so I checked no AWS docs page and cite none. Everything below is UNVERIFIED:
  - S3 Vectors limits: 2 KB filterable metadata, 40 KB total metadata, non-filterable keys declared at index creation (I believe at most 10), 500 vectors per PutVectors, 100 keys per GetVectors, topK 30, dimension 1..4096.
  - String-list metadata support and any-element `$eq`/`$in` behaviour.
  - All prices.
- The registry is stricter than the work order's wording: a key can never be bound to a different text, even with a new model version. A new text needs a new key; the core ChunkId/ProfileId already includes sha256(text) and sourceVersion.
- At most one batch runs at a time (`maxInFlightBatches` = 1). `maxBatchesPerInvocation` is the bound on how much work one call does.
- Text objects in S3 store only the text. `ObjectMeta.sourceRefs` is empty because one content-addressed object can be shared by several documents. Each document's provenance is in the manifest work item and in the vector's `sourceRefs`.
- Re-running with the same run ID but different documents or a different model is refused with MANIFEST_CONFLICT. A model bump needs a new run ID.

RISKS
- If the real S3 Vectors limits or array-filter semantics differ from the UNVERIFIED values, list filters on `topicIds`/`institutionIds` or the size limits may need adjusting.
- If the Terraform index config does not declare the non-filterable keys, `s3Ref` and `sourceRefs` count against the 2 KB filterable limit at the service, and PutVectors may fail for documents with many source refs.
- `lastError` is truncated, but an embedder error that echoes its input could still put up to 200 chars of that input into RunLedger. rag's Embedder should not echo input in its errors.
- Batches that fail deterministically (for example, an embedder that always errors) get attempts added on every call. Nothing caps attempts across calls.
- The registry costs two DynamoDB writes per vector.
- `S3ObjectStore.get` throws on failure. `SemanticText.fetch` wraps it and returns `FETCH_FAILED`.

MANUAL ACTION REQUIRED
- infra-engineer (through the orchestrator): every vector index (researcher-profile-v1, collaboration-community-v1, paper-abstract-v1, collaboration-path-v1, topic-institution-summary-v1) must declare `nonFilterableMetadataKeys = ["s3Ref", "textSha256", "sourceRefs", "vectorKey"]` at creation.
- IAM for the ingestion role needs `s3vectors:PutVectors` and `s3vectors:GetVectors`. The runtime query role needs `s3vectors:QueryVectors` and `s3vectors:GetVectors`.
- Someone with docs access should verify the UNVERIFIED limits and prices before Phase 14.
- The live run itself stays pending: the human invokes `/run-pipeline`, then it is routed to deploy-engineer.

BLOCKED-ON OWNER: None

BLOCKED-ON EVIDENCE: None

NEXT GATE
- rag-engineer: implement `Embedder`, render `SemanticDocument`s, write the retrieval smoke tests, and fetch text through `SemanticText.fetchAll`.
- code-reviewer: review the storage diff.
- Phase 14: run the live bounded ingestion and report the measured throughput, latency, and index counts.
