package scholarchain.services

import scholarchain.core.RunId
import scholarchain.core.config.{ConfParser, ConfigLoader}
import scholarchain.storage.{GraphQueryLimits, VectorMetadata}

import java.nio.charset.StandardCharsets
import java.nio.file.{Files, Path}
import scala.collection.mutable.ListBuffer
import scala.util.Try

enum RuntimeMode:
  case Local, Aws

/** Typed services configuration (`services.configVersion = 1`), loaded with the core config
  * contracts ([[ConfParser]] syntax, [[ConfigLoader.envKey]] environment mapping) and validated at
  * startup; every error is collected and startup fails on any.
  */
final case class ServiceConfig(
    mode: RuntimeMode,
    host: String,
    port: Int,
    maxBodyBytes: Int,
    runId: RunId,
    metricVersion: String,
    syncTimeoutMs: Int,
    minTimeoutMs: Int,
    workers: Int,
    queueCapacity: Int,
    maxRetained: Int,
    idempotencyTtlMs: Long,
    idempotencyMaxEntries: Int,
    downstreamTimeoutMs: Int,
    downstreamMaxAttempts: Int,
    downstreamBackoffMs: Long,
    breakerFailureThreshold: Int,
    breakerOpenMs: Long,
    downstreamThreads: Int,
    graphMaxDepth: Int,
    graphDefaultLimit: Int,
    graphDefaultTimeoutMs: Int,
    graphMaxTimeoutMs: Int,
    metricsEnabled: Boolean,
    apiKeysSecretName: String,
    aws: ServiceAwsConfig,
    loader: ServiceLoaderConfig
)

/** `services.aws.*`: the AWS storage settings that the core contract does not carry. Region, the
  * Neptune endpoint and the curated bucket come from core (`aws.region`, `endpoints.neptune`,
  * `storage.curatedBucket`). Local defaults are placeholders, refused in aws mode by [[AwsMode]].
  */
final case class ServiceAwsConfig(
    tablePrefix: String,
    vectorBucket: String,
    vectorDimension: Int,
    graphTimeoutMs: Int,
    secretCacheTtlMs: Long
)

/** `services.loader.*`: settings of the `load` entrypoint ([[LoaderMain]]). */
final case class ServiceLoaderConfig(
    neptuneLoadRoleArn: String,
    maxPolls: Int,
    pollIntervalMs: Long,
    maxRowsPerTable: Int,
    maxBytesPerFile: Long,
    metricBatchSize: Int
)

object ServiceConfig:
  val ReferenceResource: String = "scholarchain-services-reference.conf"
  private val SecretName = "^scholarchain/[A-Za-z0-9/_+=.@-]{1,500}$".r
  private val Version = "^[a-z0-9][a-z0-9._-]*$".r

  /** Environment variables that Terraform already sets under another name (`infra/terraform/stack`
    * `runtime_environment`). The canonical `SCHOLARCHAIN_SERVICES_*` variable wins when both are
    * set.
    */
  val EnvAliases: Map[String, String] = Map(
    "services.aws.tablePrefix" -> "SCHOLARCHAIN_DEPLOY_DYNAMO_TABLE_PREFIX",
    "services.aws.vectorBucket" -> "SCHOLARCHAIN_DEPLOY_VECTOR_BUCKET"
  )

  def readReference(): Either[List[String], String] =
    Option(getClass.getClassLoader.getResourceAsStream(ReferenceResource)) match
      case None => Left(List(s"$ReferenceResource not found on classpath"))
      case Some(in) =>
        try Right(new String(in.readAllBytes(), StandardCharsets.UTF_8))
        finally in.close()

  def load(env: Map[String, String], file: Option[Path]): Either[List[String], ServiceConfig] =
    for
      ref <- readReference()
      text <- file match
        case None => Right(None)
        case Some(p) =>
          Try(Files.readString(p, StandardCharsets.UTF_8)).toEither.left
            .map(_ => List(s"cannot read services config file $p"))
            .map(Some(_))
      cfg <- fromText(env, ref, text)
    yield cfg

  def fromText(
      env: Map[String, String],
      reference: String,
      explicit: Option[String]
  ): Either[List[String], ServiceConfig] =
    for
      r <- ConfParser.parse(reference, ReferenceResource)
      f <- explicit.fold[Either[List[String], Map[String, String]]](Right(Map.empty))(
        ConfParser.parse(_, "services-file")
      )
      unknown = (f.keySet -- r.keySet).toList.sorted.map(k => s"services-file: unknown key '$k'")
      aliased = EnvAliases.flatMap((k, v) => env.get(v).map(k -> _))
      merged = r ++ f ++ aliased ++ r.keySet.flatMap(k =>
        env.get(ConfigLoader.envKey(k)).map(k -> _)
      )
      cfg <- build(merged, unknown)
    yield cfg

  private def build(
      m: Map[String, String],
      pre: List[String]
  ): Either[List[String], ServiceConfig] =
    val errs = ListBuffer.from(pre)
    def s(k: String): String =
      m.get(k).map(_.trim).filter(_.nonEmpty).getOrElse { errs += s"$k: missing or empty"; "" }
    def i(k: String, lo: Int, hi: Int): Int =
      s(k).toIntOption.filter(v => v >= lo && v <= hi).getOrElse {
        errs += s"$k: expected an integer in $lo..$hi"; lo
      }
    def l(k: String, lo: Long, hi: Long): Long =
      s(k).toLongOption.filter(v => v >= lo && v <= hi).getOrElse {
        errs += s"$k: expected an integer in $lo..$hi"; lo
      }
    def b(k: String): Boolean =
      s(k).toBooleanOption.getOrElse { errs += s"$k: expected true or false"; false }
    if i("services.configVersion", 1, 1) != 1 then errs += "services.configVersion: unsupported"
    val mode = s("services.runtime.mode") match
      case "local" => RuntimeMode.Local
      case "aws" => RuntimeMode.Aws
      case _ => errs += "services.runtime.mode: expected local or aws"; RuntimeMode.Local
    val run = RunId
      .parse(s("services.workflow.runId"))
      .left
      .map(_ => errs += "services.workflow.runId: malformed run id")
    val mv = s("services.workflow.metricVersion")
    if !Version.matches(mv) then errs += "services.workflow.metricVersion: malformed"
    val secret = s("services.auth.apiKeysSecretName")
    if secret != ConfigLoader.LocalPlaceholder && !SecretName.matches(secret) then
      errs += "services.auth.apiKeysSecretName: must be a Secrets Manager name under 'scholarchain/' or the local placeholder"
    val minT = i("services.query.minTimeoutMs", 1, 600000)
    val syncT = i("services.query.syncTimeoutMs", 1, 600000)
    if minT > syncT then errs += "services.query.minTimeoutMs must be <= syncTimeoutMs"
    val gDef = i(
      "services.graph.defaultTimeoutMs",
      GraphQueryLimits.MinTimeoutMs,
      GraphQueryLimits.MaxTimeoutMs
    )
    val gMax =
      i("services.graph.maxTimeoutMs", GraphQueryLimits.MinTimeoutMs, GraphQueryLimits.MaxTimeoutMs)
    if gDef > gMax then errs += "services.graph.defaultTimeoutMs must be <= maxTimeoutMs"
    val cfg = ServiceConfig(
      mode = mode,
      host = s("services.http.host"),
      port = i("services.http.port", 0, 65535),
      maxBodyBytes = i("services.http.maxBodyBytes", 256, 1048576),
      runId =
        run.getOrElse(RunId.parse("run:sc:v1:" + "0" * 32).getOrElse(sys.error("unreachable"))),
      metricVersion = mv,
      syncTimeoutMs = syncT,
      minTimeoutMs = minT,
      workers = i("services.query.workers", 1, 256),
      queueCapacity = i("services.query.queueCapacity", 1, 100000),
      maxRetained = i("services.query.maxRetained", 1, 1000000),
      idempotencyTtlMs = l("services.idempotency.ttlMs", 1000L, 7L * 86400000L),
      idempotencyMaxEntries = i("services.idempotency.maxEntries", 1, 1000000),
      downstreamTimeoutMs = i("services.downstream.timeoutMs", 1, 60000),
      downstreamMaxAttempts = i("services.downstream.maxAttempts", 1, 5),
      downstreamBackoffMs = l("services.downstream.backoffMs", 0L, 10000L),
      breakerFailureThreshold = i("services.downstream.breakerFailureThreshold", 1, 1000),
      breakerOpenMs = l("services.downstream.breakerOpenMs", 1L, 3600000L),
      downstreamThreads = i("services.downstream.threads", 1, 512),
      graphMaxDepth = i("services.graph.maxDepth", 1, 2),
      graphDefaultLimit = i("services.graph.defaultLimit", 1, GraphQueryLimits.MaxLimit),
      graphDefaultTimeoutMs = gDef,
      graphMaxTimeoutMs = gMax,
      metricsEnabled = b("services.metrics.enabled"),
      apiKeysSecretName = secret,
      aws = ServiceAwsConfig(
        tablePrefix = s("services.aws.tablePrefix"),
        vectorBucket = s("services.aws.vectorBucket"),
        vectorDimension = i("services.aws.vectorDimension", 1, VectorMetadata.MaxDimension),
        graphTimeoutMs = i(
          "services.aws.graphTimeoutMs",
          GraphQueryLimits.MinTimeoutMs,
          GraphQueryLimits.MaxTimeoutMs
        ),
        secretCacheTtlMs = l("services.aws.secretCacheTtlMs", 0L, 86400000L)
      ),
      loader = ServiceLoaderConfig(
        neptuneLoadRoleArn = s("services.loader.neptuneLoadRoleArn"),
        maxPolls = i("services.loader.maxPolls", 1, 10000),
        pollIntervalMs = l("services.loader.pollIntervalMs", 0L, 600000L),
        maxRowsPerTable = i("services.loader.maxRowsPerTable", 1, 2000000),
        maxBytesPerFile = l("services.loader.maxBytesPerFile", 1L, 1L << 30),
        metricBatchSize = i("services.loader.metricBatchSize", 1, 25)
      )
    )
    if errs.isEmpty then Right(cfg) else Left(errs.toList)
