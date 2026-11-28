package scholarchain.storage.aws

import scholarchain.core.RunId
import scholarchain.storage.*
import software.amazon.awssdk.services.dynamodb.DynamoDbClient
import software.amazon.awssdk.services.neptunedata.NeptunedataClient
import software.amazon.awssdk.services.s3.S3Client
import software.amazon.awssdk.services.s3vectors.S3VectorsClient
import software.amazon.awssdk.services.secretsmanager.SecretsManagerClient

import scala.collection.mutable.ListBuffer
import scala.util.control.NonFatal

/** Typed AWS storage settings. `services` fills this from validated configuration (Terraform
  * outputs reach the task as `SCHOLARCHAIN_*` variables); storage never reads the environment or
  * files. Names match `infra/terraform`:
  *
  *   - `region`: `aws.region` (stack output `region`).
  *   - `neptuneEndpoint`: `https://<cluster endpoint>:<port>` (`endpoints.neptune`; stack output
  *     `neptune_endpoint` plus port 8182).
  *   - `tablePrefix`: `<name>-` (stack output `dynamodb_table_prefix`); physical table names are
  *     `<prefix><Table.tableName>` (see [[DynamoKeyValueStore.physicalName]]).
  *   - `curatedBucket`: `bucket_names["curated"]` (`storage.curatedBucket`).
  *   - `vectorBucket`: stack output `vector_bucket_name`; index names are [[VectorIndex]] values,
  *     the same list as stack output `vector_index_names`.
  *   - `vectorDimension`: the S3 Vectors index dimension (Terraform `var.dimension`).
  *   - `secretNames`: the Secrets Manager names the process may read (stack output `secret_names`:
  *     `scholarchain/<env>/llm-api-key`, `scholarchain/<env>/api-keys.v1`).
  */
final case class AwsStorageConfig(
    region: String,
    neptuneEndpoint: String,
    tablePrefix: String,
    curatedBucket: String,
    vectorBucket: String,
    vectorDimension: Int,
    secretNames: Set[String],
    graphTimeoutMs: Int = GraphQueryLimits.DefaultTimeoutMs,
    profile: Option[String] = None,
    secretCacheTtlMs: Long = SecretsManagerSecretSource.DefaultCacheTtlMs,
    retry: RetryPolicy = RetryPolicy.Default
)

object AwsStorageConfig:
  private val Region = "^[a-z]{2}(-gov)?-[a-z]+-[0-9]{1,2}$".r
  private val NeptuneEndpoint = "^https://[a-z0-9]([a-z0-9.-]{0,251}[a-z0-9])?:[0-9]{1,5}$".r
  private val TablePrefix = "^[A-Za-z0-9_.-]{1,200}$".r
  private val Bucket = "^[a-z0-9][a-z0-9.-]{1,61}[a-z0-9]$".r
  private val VectorBucket = "^[a-z0-9][a-z0-9-]{1,61}[a-z0-9]$".r
  private val Profile = "^[A-Za-z0-9_.+=@-]{1,128}$".r

  /** Local placeholder markers from the reference configuration; never valid in AWS mode. */
  val PlaceholderMarkers: List[String] = List("local-placeholder", "localhost", "127.0.0.1")

  private def placeholder(v: String): Boolean =
    PlaceholderMarkers.exists(m => v.toLowerCase.contains(m))

  /** Every problem is collected; values are named by key only where they could be sensitive. */
  def validate(c: AwsStorageConfig): Either[List[String], AwsStorageConfig] =
    val errs = ListBuffer.empty[String]
    def check(key: String, v: String, ok: Boolean, want: String): Unit =
      if placeholder(v) then errs += s"$key: local placeholder value is not valid in aws mode"
      else if !ok then errs += s"$key: $want"
    check("region", c.region, Region.matches(c.region), "expected an AWS region such as us-east-1")
    check(
      "neptuneEndpoint",
      c.neptuneEndpoint,
      NeptuneEndpoint.matches(c.neptuneEndpoint) &&
        c.neptuneEndpoint.reverse
          .takeWhile(_ != ':')
          .reverse
          .toIntOption
          .exists(p => p >= 1 && p <= 65535),
      "expected https://<cluster endpoint>:<port>"
    )
    check(
      "tablePrefix",
      c.tablePrefix,
      TablePrefix.matches(c.tablePrefix),
      "expected [A-Za-z0-9_.-]{1,200}"
    )
    check(
      "curatedBucket",
      c.curatedBucket,
      Bucket.matches(c.curatedBucket),
      "invalid S3 bucket name"
    )
    check(
      "vectorBucket",
      c.vectorBucket,
      VectorBucket.matches(c.vectorBucket),
      "invalid S3 Vectors bucket name (3-63 of a-z, 0-9, -)"
    )
    if c.vectorDimension < 1 || c.vectorDimension > VectorMetadata.MaxDimension then
      errs += s"vectorDimension: expected 1..${VectorMetadata.MaxDimension}"
    if c.secretNames.isEmpty then errs += "secretNames: at least one Secrets Manager name"
    c.secretNames.toList.sorted.foreach(n =>
      if SecretNames.validate(n).isLeft then
        errs += "secretNames: every name must match ^scholarchain/[A-Za-z0-9/_+=.@-]{1,500}$"
    )
    if c.graphTimeoutMs < GraphQueryLimits.MinTimeoutMs || c.graphTimeoutMs > GraphQueryLimits.MaxTimeoutMs
    then
      errs += s"graphTimeoutMs: expected ${GraphQueryLimits.MinTimeoutMs}..${GraphQueryLimits.MaxTimeoutMs}"
    c.profile.foreach(p => if !Profile.matches(p) then errs += "profile: invalid AWS profile name")
    if c.secretCacheTtlMs < 0 then errs += "secretCacheTtlMs: expected >= 0"
    if errs.isEmpty then Right(c) else Left(errs.distinct.toList)

/** Loader-only settings on top of [[AwsStorageConfig]]. `neptuneLoadRoleArn` is the role the
  * Neptune bulk loader assumes to read `graph/neptune-csv/` (Terraform `module.neptune`
  * `s3_load_role_arn`, role `<name>-neptune-s3-load`; the stack does not output it yet).
  */
final case class AwsLoaderConfig(
    storage: AwsStorageConfig,
    neptuneLoadRoleArn: String,
    maxPolls: Int = 120,
    pollIntervalMs: Long = 5000
)

object AwsLoaderConfig:
  private val RoleArn = "^arn:aws[a-z-]*:iam::[0-9]{12}:role/[A-Za-z0-9+=,.@_/-]{1,512}$".r

  def validate(c: AwsLoaderConfig): Either[List[String], AwsLoaderConfig] =
    val own = List(
      Option.when(!RoleArn.matches(c.neptuneLoadRoleArn))(
        "neptuneLoadRoleArn: expected an IAM role ARN"
      ),
      Option.when(c.neptuneLoadRoleArn.contains(":iam::000000000000:"))(
        "neptuneLoadRoleArn: placeholder account 000000000000 is not valid in aws mode"
      ),
      Option.when(c.maxPolls < 1 || c.maxPolls > 10000)("maxPolls: expected 1..10000"),
      Option.when(c.pollIntervalMs < 0 || c.pollIntervalMs > 600000)(
        "pollIntervalMs: expected 0..600000"
      )
    ).flatten
    val base = AwsStorageConfig.validate(c.storage).left.toOption.toList.flatten
    if base.isEmpty && own.isEmpty then Right(c) else Left(base ++ own)

/** The SDK clients one process uses. Building them makes no network call; [[AwsClientSet.default]]
  * uses the default credential chain (or a named profile) and [[AwsClients]] settings. Tests pass
  * fakes. `close` closes every client and never throws.
  */
final class AwsClientSet(
    val s3: S3Client,
    val dynamo: DynamoDbClient,
    val s3Vectors: S3VectorsClient,
    val neptune: NeptunedataClient,
    val secrets: SecretsManagerClient
) extends AutoCloseable:
  def close(): Unit =
    List[AutoCloseable](s3, dynamo, s3Vectors, neptune, secrets).foreach(c =>
      try c.close()
      catch case NonFatal(_) => ()
    )

object AwsClientSet:
  def default(c: AwsStorageConfig): AwsClientSet =
    AwsClientSet(
      AwsClients.s3(c.region, c.profile),
      AwsClients.dynamo(c.region, c.profile),
      AwsClients.s3Vectors(c.region, c.profile),
      AwsClients.neptune(c.region, c.profile, c.neptuneEndpoint),
      AwsClients.secretsManager(c.region, c.profile)
    )

/** The storage ports the API runtime needs, backed by AWS adapters. These are the AWS counterparts
  * of `ServiceRuntime.localPorts` in `services`: `graph` (Neptune openCypher, catalogue-only and
  * read-only), `directory` (researcher candidates over the graph), `metrics` (ArtifactRegistry
  * table), `audit` (append-only, QuerySession table). `vectors` and `objects` are what rag's
  * semantic retriever takes; `secrets` reads only the configured Secrets Manager names.
  */
final case class AwsRuntimePorts(
    graph: GraphReader,
    directory: ResearcherDirectory,
    metrics: MetricReader,
    audit: AuditSink,
    keyValue: KeyValueStore,
    objects: ObjectStore,
    vectors: VectorStore & VectorMetadataReader,
    secrets: SecretReader
)

object AwsRuntimePorts:
  /** Validates `cfg` (fails fast with every error) and wires the adapters to `clients`. */
  def build(
      cfg: AwsStorageConfig,
      clients: AwsClientSet,
      sleep: Long => Unit = AwsCall.realSleep
  ): Either[List[String], AwsRuntimePorts] =
    AwsStorageConfig.validate(cfg).map { c =>
      val kv = DynamoKeyValueStore(clients.dynamo, c.tablePrefix, c.retry, sleep)
      val graph = NeptuneGraphReader(clients.neptune, c.retry, sleep)
      AwsRuntimePorts(
        graph = graph,
        directory = GraphResearcherDirectory(graph, c.graphTimeoutMs),
        metrics = ArtifactRegistryMetricReader(kv),
        audit = KeyValueAuditSink(kv),
        keyValue = kv,
        objects = S3ObjectStore(clients.s3, c.curatedBucket, c.retry, sleep),
        vectors = S3VectorsStore(
          clients.s3Vectors,
          c.vectorBucket,
          c.vectorDimension,
          retry = c.retry,
          sleep = sleep
        ),
        secrets = SecretsManagerSecretSource(
          clients.secrets,
          c.secretNames,
          c.secretCacheTtlMs,
          c.retry,
          sleep
        )
      )
    }

/** Storage ports for the loader entrypoint, backed by AWS adapters. Graph files go to the curated
  * bucket under `graph/neptune-csv/` (the only prefix the Neptune load role can read) and are bulk
  * loaded; checkpoints live in the RunLedger table. Each [[graphLoader]] call gets a fresh
  * [[NeptuneBulkLoader]], so a failed job from an earlier load is never a queue dependency.
  */
final class AwsLoaderPorts private (
    val config: AwsLoaderConfig,
    val keyValue: KeyValueStore,
    val objects: ObjectStore & RawObjectReader,
    val vectors: S3VectorsStore,
    newBulkLoader: () => BulkFileLoader
):
  def graphLoader(runId: RunId, loadName: String): Either[String, GraphLoader] =
    scala.util
      .Try(
        NeptuneGraphLoader(
          objects,
          config.storage.curatedBucket,
          newBulkLoader(),
          keyValue,
          runId,
          loadName
        )
      )
      .toEither
      .left
      .map(_ => s"invalid loadName '$loadName' (want ^[a-z0-9][a-z0-9-]*$$)")

  /** Spark output in the curated bucket (`s3://<curatedBucket>/...`); other buckets are refused. */
  def sparkFiles: SparkFileReader = ObjectStoreSparkFiles(objects, config.storage.curatedBucket)

  /** One Spark run's output under `outputPrefix` (the Spark `--out` URI, for example
    * `s3://<curated>/graph/spark/v1/run=<label>/`): evidence copies, graph bulk load (load name
    * [[AwsLoaderPorts.SparkGraphLoadName]]), then metrics. See [[SparkRunLoader.load]].
    */
  def loadSparkRun(
      outputPrefix: String,
      metricVersion: String,
      limits: SparkLoadLimits = SparkLoadLimits()
  ): Either[String, SparkRunLoadReport] =
    SparkRunLoader.load(
      outputPrefix,
      sparkFiles,
      run => graphLoader(run, AwsLoaderPorts.SparkGraphLoadName),
      keyValue,
      objects,
      metricVersion,
      limits
    )

  def embeddingIngestor(queue: EmbeddingQueueConfig = EmbeddingQueueConfig()): EmbeddingIngestor =
    EmbeddingIngestor(objects, keyValue, vectors, queue, config.storage.retry)

object AwsLoaderPorts:
  val SparkGraphLoadName: String = "spark-graph"

  def build(
      cfg: AwsLoaderConfig,
      clients: AwsClientSet,
      sleep: Long => Unit = AwsCall.realSleep
  ): Either[List[String], AwsLoaderPorts] =
    AwsLoaderConfig.validate(cfg).map { c =>
      val s = c.storage
      AwsLoaderPorts(
        c,
        DynamoKeyValueStore(clients.dynamo, s.tablePrefix, s.retry, sleep),
        S3ObjectStore(clients.s3, s.curatedBucket, s.retry, sleep),
        S3VectorsStore(
          clients.s3Vectors,
          s.vectorBucket,
          s.vectorDimension,
          retry = s.retry,
          sleep = sleep
        ),
        () =>
          NeptuneBulkLoader(
            clients.neptune,
            c.neptuneLoadRoleArn,
            s.region,
            c.maxPolls,
            c.pollIntervalMs,
            s.retry,
            sleep
          )
      )
    }
