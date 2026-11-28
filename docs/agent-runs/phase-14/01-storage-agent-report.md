# Phase 14 report 01: storage-engineer (verbatim final report)

STATUS: COMPLETE (work items 1, 2 and 4 are done. Item 3 is partly done: the storage-side loader API exists, but nothing can read the Spark Parquet files yet. That gap is listed under RISKS and needs a decision outside storage.)

OWNER: storage-engineer

WORK ORDER: docs/agent-runs/phase-14/00-storage-work-order.md (base bccf3f1). No AWS calls were made. No files were written outside modules/storage/**.

FILES CREATED
- modules/storage/src/main/scala/scholarchain/storage/Secrets.scala
- modules/storage/src/main/scala/scholarchain/storage/aws/SecretsManagerSecretSource.scala
- modules/storage/src/main/scala/scholarchain/storage/aws/AwsRuntime.scala
- modules/storage/src/main/scala/scholarchain/storage/SparkLoad.scala
- modules/storage/src/test/scala/scholarchain/storage/aws/SecretsManagerSecretSourceSuite.scala (5 tests)
- modules/storage/src/test/scala/scholarchain/storage/aws/AwsRuntimeSuite.scala (5 tests)
- modules/storage/src/test/scala/scholarchain/storage/SparkLoadSuite.scala (9 tests)

FILES MODIFIED
- modules/storage/src/main/scala/scholarchain/storage/aws/AwsSupport.scala: adds `AwsClients.secretsManager(region, profile)`. It uses the same sync UrlConnection client as the others, with SDK retries off.

PUBLIC API FOR service-engineer
The `secretsmanager` SDK module was already on the storage classpath (project/Dependencies.scala), so no build change was needed.

Secrets (package `scholarchain.storage`):
  trait SecretReader { def fetch(name: String): Either[String, String] }
  object SecretNames { def validate(name: String): Either[String, String] }
  final class aws.SecretsManagerSecretSource(client: SecretsManagerClient, allowed: Set[String], cacheTtlMs: Long = 300000, retry: RetryPolicy = RetryPolicy.Default, sleep: Long => Unit = AwsCall.realSleep, clockMs: () => Long = ...) extends SecretReader
- It refuses any name outside `allowed` or the `^scholarchain/...` pattern before making a call.
- It reads only string values. It refuses binary or blank secrets.
- Error text is the secret name plus the exception class, status and code. It never contains the value or the SDK message, and tests check this with sentinels.
- It retries throttling, 5xx and 408. It does not retry not-found or credential failures.
- Services' `SecretSource` has the same single method, so it can be wired as `val s: SecretSource = ports.secrets.fetch(_)`.

Runtime ports (package `scholarchain.storage.aws`):
  final case class AwsStorageConfig(region: String, neptuneEndpoint: String, tablePrefix: String, curatedBucket: String, vectorBucket: String, vectorDimension: Int, secretNames: Set[String], graphTimeoutMs: Int = 5000, profile: Option[String] = None, secretCacheTtlMs: Long = 300000, retry: RetryPolicy = RetryPolicy.Default)
  object AwsStorageConfig { def validate(c): Either[List[String], AwsStorageConfig] }
- `validate` collects every error. It rejects local placeholders (`local-placeholder`, `localhost`, `127.0.0.1`) and requires `https://host:port` for Neptune.
  final class AwsClientSet(s3, dynamo, s3Vectors, neptune, secrets) extends AutoCloseable; object AwsClientSet { def default(c: AwsStorageConfig): AwsClientSet }
- `default` makes no network call when it builds the clients.
  final case class AwsRuntimePorts(graph: GraphReader, directory: ResearcherDirectory, metrics: MetricReader, audit: AuditSink, keyValue: KeyValueStore, objects: ObjectStore, vectors: VectorStore & VectorMetadataReader, secrets: SecretReader)
  object AwsRuntimePorts { def build(cfg: AwsStorageConfig, clients: AwsClientSet, sleep: Long => Unit = AwsCall.realSleep): Either[List[String], AwsRuntimePorts] }

Mapping to `WorkflowPorts`:
- graph = ports.graph (NeptuneGraphReader)
- directory = Some(ports.directory)
- metrics = ports.metrics (ArtifactRegistryMetricReader on `<prefix>artifact-registry`)
- audit = ports.audit (KeyValueAuditSink on `<prefix>query-session`, which the API role may write)
- semantic: rag wiring. `SemanticRetriever(ports.vectors, ports.objects, registry)` plus a rag Embedder.

Loader ports:
  final case class AwsLoaderConfig(storage: AwsStorageConfig, neptuneLoadRoleArn: String, maxPolls: Int = 120, pollIntervalMs: Long = 5000); object AwsLoaderConfig { def validate(...) }
  final class AwsLoaderPorts { keyValue; objects; vectors: S3VectorsStore; def graphLoader(runId: RunId, loadName: String): Either[String, GraphLoader]; def embeddingIngestor(queue: EmbeddingQueueConfig = ...): EmbeddingIngestor }
  object AwsLoaderPorts { def build(cfg: AwsLoaderConfig, clients: AwsClientSet, sleep = ...): Either[List[String], AwsLoaderPorts] }
- `graphLoader` writes CSVs to the curated bucket under `graph/neptune-csv/v1/run=<hash>/` and runs the Neptune bulk loader (nodes, then edges).
- Each `graphLoader` call gets a fresh bulk loader, so it never depends on a failed job from an earlier load.
- Checkpoints go in `<prefix>run-ledger`.

Spark output loader (package `scholarchain.storage`):
  type SparkRow = Map[String, ujson.Value]
  SparkLoadManifest.parse(text: String): Either[String, SparkLoadManifest]
- Reads the `_load-manifests/{neptune,dynamodb,s3-vectors,s3}.json` shape from CollaborationJob.
  trait SparkRowSource { def rows(table: SparkLoadTable, maxRows: Int): Either[String, List[SparkRow]] }; InMemorySparkRowSource; SparkRows.parseJsonLines(text, maxRows)
  final case class SparkLoadLimits(maxRowsPerTable: Int = 2000000, metricBatchSize: Int = 25)
  SparkOutputLoader.loadGraph(m: SparkLoadManifest, src: SparkRowSource, loader: GraphLoader, limits = SparkLoadLimits()): Either[String, SparkLoadReport]
  SparkOutputLoader.loadMetrics(m, src, kv: KeyValueStore, metricVersion: String, limits = ...): Either[String, SparkLoadReport]
  SparkLoadReport(target, runId, rowsRead, written, rejected: List[RejectedRecord], skippedTables, checkpoints, error)

How the loader behaves:
- Every row must carry the manifest runId. Others are rejected `RUN_MISMATCH`.
- Rows that cannot be decoded are rejected `MALFORMED_ROW`.
- Each table's row count must equal the manifest `rowCount`, or the load fails (`ROW_COUNT_MISMATCH`). A table over the row limit is refused before reading (`LOAD_LIMIT`).
- Tables the loader does not load are named in `skippedTables`.
- Researcher nodes now get the `normalizedName` property. The GraphResearcherDirectory query matches on it, and nothing loaded it before.
- Metric rows from metrics, communities, bridges and components are merged by (researcher, window). If tables disagree on a value, that researcher is rejected `METRIC_CONFLICT`.
- Metric records and rankings are written with put-if-absent in checkpointed batches. A rerun with the same input is skipped. Changed input under the same run is refused and nothing is overwritten.

What was already there and is reused:
- `SparkGraphRows` (row-to-graph mapping)
- `NeptuneGraphLoader` and `ResumableLoads`/`BatchCheckpoint`
- `MetricArtifacts.recordItem`/`rankingItem` (no loader called them before)
- `EmbeddingIngestor`, which is the complete S3 Vectors loader

CONFIG KEYS service-engineer must add (suggested names; none exist in the core or services config yet):
- table prefix: Terraform already sets SCHOLARCHAIN_DEPLOY_DYNAMO_TABLE_PREFIX and ENDPOINTS_DYNAMO_TABLE to the prefix.
- vector bucket: Terraform already sets SCHOLARCHAIN_DEPLOY_VECTOR_BUCKET.
- vector dimension (Terraform var.dimension, 1024 for Titan v2).
- the list of allowed secret names (api-keys and llm-api-key; both are already in the environment).
- graph timeout.
- loader only: the Neptune load role ARN and poll bounds.
Region, the Neptune endpoint (`https://<endpoint>:8182`) and the curated bucket already exist in core config.

COMMANDS RUN
- sbt -batch storage/compile (first run: one unused-parameter error, fixed; then success)
- sbt -batch "storage/testOnly scholarchain.storage.SparkLoadSuite scholarchain.storage.aws.AwsRuntimeSuite scholarchain.storage.aws.SecretsManagerSecretSourceSuite" (first run: 2 test compile type errors, fixed; then Passed: Total 19, Failed 0)
- Mutation check: I disabled `withNormalizedName` and ran SparkLoadSuite, which failed 2 of 9 as expected. I then restored the file from a scratch copy.
- .claude/hooks/run-sbt-check.sh (first run: FAILED, scalafmtCheck on SparkLoad.scala)
- sbt -batch storage/scalafmtAll storage/Test/scalafmt, then .claude/hooks/run-sbt-check.sh: PASSED (seq 511). This was recorded before the dirty mark (seq 512), so I ran the check again on its own.
- .claude/hooks/run-sbt-check.sh: PASSED (seq 513)

TEST RESULTS (final run, verbatim tail)
[info] Passed: Total 21, Failed 0, Errors 0, Passed 21
[info] Passed: Total 119, Failed 0, Errors 0, Passed 119
[info] Passed: Total 58, Failed 0, Errors 0, Passed 58
[info] markTestRun: wrote /Users/abdulswork/Desktop/scholarchain/.claude/.last-test-run (suites=63, passed=583)
[success] Total time: 484 s (0:08:04.0), completed Nov 27, 2026, 4:31:10 AM
run-sbt-check: sbt check PASSED; result recorded at .claude/state/sbt-check-last
State file: exit=0 status=PASSED seq=513 time=2026-11-27T10:31:11Z head=bccf3f1 source=run-sbt-check.sh

VALIDATION RESULTS
- All new tests use hand-written fake SDK clients or in-memory ports and are untagged, so `sbt check` runs them. There was no network.
- No bounded load test was run, and none was needed: I did not change throughput or batching in existing adapters. The new metric batching uses the existing `BatchCheckpoint`.
- No aws-docs lookup was available in this session. The Secrets Manager API details are UNVERIFIED and come from the SDK 2.59.9 model classes: GetSecretValue, secretString/secretBinary, ResourceNotFoundException, DecryptionFailureException.

ASSUMPTIONS
- I assume the Spark Parquet columns match the existing `SparkGraphRows` case classes. I spot-checked this against Spark `.as(...)` names.
- I assume ResourceNotFoundException also covers an empty Terraform secret with no AWSCURRENT version. The error tells the human to set the value.
- I assume the S3 Vectors bucket name rule is 3-63 characters of a-z, 0-9 and hyphen (UNVERIFIED).

RISKS
1. Nothing can read Spark Parquet yet (item 3 gap). Spark writes Parquet only, and no Parquet library is on the storage or services classpath. `SparkRowSource` is the format-neutral interface. Two ways to close the gap:
   - (a) build-engineer adds a Parquet reader dependency (for example parquet-hadoop plus hadoop-common, which is heavy), or
   - (b) spark-engineer also writes JSON Lines staging, which `SparkRows.parseJsonLines` already reads.
   This needs an orchestrator or human decision.
2. Vector loading from Spark `semantic_summaries` is not mapped. Its `sourceIds` are work and edge IDs, not `<dataset>/<record>` source refs, for 3 of its 4 document types, so a direct mapping would lose provenance. The vector load path is rag-rendered `SemanticDocument`s, plus a rag Embedder, through `AwsLoaderPorts.embeddingIngestor`. Route to rag-engineer and spark-engineer.
3. Infra gaps for infra-engineer:
   - The stack does not output `module.neptune.s3_load_role_arn`, and it is not in the loader environment.
   - The vector dimension is not passed to the task environment.
   - Metric `evidenceRef` points to `graph/metrics/v1/run=<hash>/`, but nothing copies the Spark output there yet. The `s3` manifest copy is not implemented.
4. `path_evidence` and the other non-metric DynamoDB manifest tables are reported in `skippedTables` and not loaded. No storage port reads them; paths come from Neptune.

MANUAL ACTION REQUIRED: None for this work order. Before running on AWS, the human must set values for both Secrets Manager secrets.

BLOCKED-ON OWNER: None for the storage deliverables. Follow-ups:
- service-engineer: config keys, AWS wiring in Main, and the loader entrypoint.
- build-engineer or spark-engineer: the Parquet reader decision.
- infra-engineer: the load role ARN output and environment, and the vector dimension environment variable.
- rag-engineer: semantic document loading.

BLOCKED-ON EVIDENCE: The storage and services classpaths have no Parquet library; project/Dependencies.scala lists storageDeps as AWS SDK, slf4j and munit. CollaborationJob.scala around lines 600-812 writes Parquet and the load manifests only. infra/terraform/stack/outputs.tf has no Neptune load role output.

NEXT GATE: code-reviewer review of the storage diff, then the service-engineer work order for AWS runtime wiring and the loader entrypoint.
