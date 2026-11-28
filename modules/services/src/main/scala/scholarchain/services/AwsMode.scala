package scholarchain.services

import scholarchain.core.config.{ConfigLoader, ScholarChainConfig}
import scholarchain.rag.workflow.{RuleBasedPlanner, TemplateSynthesizer, WorkflowConfig}
import scholarchain.storage.SparkLoadLimits
import scholarchain.storage.aws.{
  AwsCall,
  AwsClientSet,
  AwsLoaderConfig,
  AwsRuntimePorts,
  AwsStorageConfig
}

import scala.collection.mutable.ListBuffer
import scala.util.control.NonFatal

/** A running HTTP application: the handler to serve, whether it is ready, and how to release it.
  * `shutdown` stops the executors and closes every AWS client; it never throws.
  */
final class ServiceApp(
    val handler: HttpHandler,
    val ready: Boolean,
    val runtime: Option[ServiceRuntime],
    closeables: List[AutoCloseable]
):
  def shutdown(): Unit =
    runtime.foreach(rt =>
      try rt.shutdown()
      catch case NonFatal(_) => ()
    )
    closeables.foreach(c =>
      try c.close()
      catch case NonFatal(_) => ()
    )

/** `services.runtime.mode=aws` composition: validated configuration becomes [[AwsStorageConfig]]
  * (or [[AwsLoaderConfig]]), the storage AWS port factories are wired to SDK clients built by
  * storage ([[AwsClientSet.default]]), and the ports are mapped into [[WorkflowPorts]]. Services
  * never calls an AWS SDK itself.
  *
  * Configuration errors fail fast with every error listed (by configuration key, never by value).
  * Failures after validation (clients cannot be built, the API key secret cannot be read) start a
  * [[NotReadyHandler]] instead: liveness ok, readiness 503.
  *
  * Semantic (vector) retrieval is disabled in aws mode: it needs a rag Embedder, which is not
  * available, so `semantic = None` and answers carry only graph and metric evidence (the same
  * degradation as local mode; no claim is made without evidence).
  */
object AwsMode:
  private val PlaceholderRun = "run:sc:v1:" + "0" * 32
  private val PlaceholderAccount = "000000000000"

  /** Storage validation messages start with the field name; report them by configuration key. */
  private val KeyOf: Map[String, String] = Map(
    "region" -> "aws.region",
    "neptuneEndpoint" -> "endpoints.neptune",
    "tablePrefix" -> "services.aws.tablePrefix",
    "curatedBucket" -> "storage.curatedBucket",
    "vectorBucket" -> "services.aws.vectorBucket",
    "vectorDimension" -> "services.aws.vectorDimension",
    "secretNames" -> "services.auth.apiKeysSecretName/secrets.llmApiKeySecretName",
    "graphTimeoutMs" -> "services.aws.graphTimeoutMs",
    "secretCacheTtlMs" -> "services.aws.secretCacheTtlMs",
    "profile" -> "profile",
    "neptuneLoadRoleArn" -> "services.loader.neptuneLoadRoleArn",
    "maxPolls" -> "services.loader.maxPolls",
    "pollIntervalMs" -> "services.loader.pollIntervalMs"
  )

  private def rekey(e: String): String =
    e.indexOf(": ") match
      case -1 => e
      case i => KeyOf.get(e.substring(0, i)).fold(e)(k => k + e.substring(i))

  private def placeholder(v: String): Boolean =
    AwsStorageConfig.PlaceholderMarkers.exists(m => v.toLowerCase.contains(m))

  /** Checks shared by the API and the loader that storage does not make. */
  private def common(core: ScholarChainConfig, cfg: ServiceConfig): List[String] =
    val errs = ListBuffer.empty[String]
    if core.aws.accountId == PlaceholderAccount then
      errs += "aws.accountId: placeholder account 000000000000 is not valid in aws mode"
    if cfg.apiKeysSecretName == ConfigLoader.LocalPlaceholder then
      errs += "services.auth.apiKeysSecretName: local placeholder is not valid in aws mode"
    errs.toList

  private def secretNames(core: ScholarChainConfig, cfg: ServiceConfig): Set[String] =
    Set(cfg.apiKeysSecretName, core.secrets.llmApiKeySecretName)
      .filter(_ != ConfigLoader.LocalPlaceholder)

  /** The storage config with no validation; [[storageConfig]] validates it. */
  def rawStorageConfig(core: ScholarChainConfig, cfg: ServiceConfig): AwsStorageConfig =
    AwsStorageConfig(
      region = core.aws.region,
      neptuneEndpoint = core.endpoints.neptune,
      tablePrefix = cfg.aws.tablePrefix,
      curatedBucket = core.storage.curatedBucket,
      vectorBucket = cfg.aws.vectorBucket,
      vectorDimension = cfg.aws.vectorDimension,
      secretNames = secretNames(core, cfg),
      graphTimeoutMs = cfg.aws.graphTimeoutMs,
      secretCacheTtlMs = cfg.aws.secretCacheTtlMs
    )

  private def collect[A](
      own: List[String],
      storage: Either[List[String], A]
  ): Either[List[String], A] =
    val apiKeyPlaceholder = own.exists(_.startsWith("services.auth.apiKeysSecretName"))
    val st = storage.left.toOption.toList.flatten
      .filterNot(e => apiKeyPlaceholder && e.startsWith("secretNames: at least one"))
      .map(rekey)
    val all = (own ++ st).distinct
    storage match
      case Right(a) if all.isEmpty => Right(a)
      case _ => Left(all)

  /** Storage settings for the loader (no API-only checks). */
  def storageConfig(
      core: ScholarChainConfig,
      cfg: ServiceConfig
  ): Either[List[String], AwsStorageConfig] =
    collect(common(core, cfg), AwsStorageConfig.validate(rawStorageConfig(core, cfg)))

  /** API settings: storage settings plus the run and policy the API answers from. */
  def apiConfig(
      core: ScholarChainConfig,
      cfg: ServiceConfig
  ): Either[List[String], AwsStorageConfig] =
    val own = common(core, cfg) ++ List(
      Option.when(cfg.runId.value == PlaceholderRun)(
        "services.workflow.runId: placeholder run id is not valid in aws mode (set the loaded Spark run id)"
      ),
      Option.when(placeholder(core.entityResolution.policyVersion))(
        "entityResolution.policyVersion: local placeholder is not valid in aws mode (set the Spark --policy value)"
      )
    ).flatten
    collect(own, AwsStorageConfig.validate(rawStorageConfig(core, cfg)))

  /** Loader settings: storage settings plus the Neptune load role and poll bounds. */
  def loaderConfig(
      core: ScholarChainConfig,
      cfg: ServiceConfig
  ): Either[List[String], AwsLoaderConfig] =
    val raw = AwsLoaderConfig(
      rawStorageConfig(core, cfg),
      cfg.loader.neptuneLoadRoleArn,
      cfg.loader.maxPolls,
      cfg.loader.pollIntervalMs
    )
    collect(common(core, cfg), AwsLoaderConfig.validate(raw))

  def loadLimits(cfg: ServiceConfig): SparkLoadLimits =
    SparkLoadLimits(
      cfg.loader.maxRowsPerTable,
      cfg.loader.metricBatchSize,
      cfg.loader.maxBytesPerFile
    )

  /** The storage report 01 mapping: graph, directory, metrics, audit; no semantic stage. */
  def workflowPorts(p: AwsRuntimePorts, wcfg: WorkflowConfig): WorkflowPorts =
    WorkflowPorts(
      RuleBasedPlanner,
      TemplateSynthesizer,
      p.graph,
      Some(p.directory),
      p.metrics,
      None,
      p.audit,
      wcfg
    )

  def secretSource(p: AwsRuntimePorts): SecretSource = name => p.secrets.fetch(name)

  /** Builds the API over AWS ports. `storage` must come from [[apiConfig]]. Every failure here
    * yields a not-ready app (reasons returned for the startup log, never served); the clients are
    * closed on failure and on [[ServiceApp.shutdown]].
    */
  def start(
      cfg: ServiceConfig,
      core: ScholarChainConfig,
      storage: AwsStorageConfig,
      clients: AwsStorageConfig => AwsClientSet = AwsClientSet.default,
      sleep: Long => Unit = AwsCall.realSleep,
      ids: IdGenerator = RandomIds
  ): (ServiceApp, List[String]) =
    def notReady(reasons: List[String], cs: List[AutoCloseable]) =
      cs.foreach(c =>
        try c.close()
        catch case NonFatal(_) => ()
      )
      (ServiceApp(NotReadyHandler(), false, None, Nil), reasons)
    val built =
      try Right(clients(storage))
      catch case NonFatal(e) => Left(s"AWS clients could not be built: ${e.getClass.getSimpleName}")
    built match
      case Left(reason) => notReady(List(reason), Nil)
      case Right(cs) =>
        AwsRuntimePorts.build(storage, cs, sleep) match
          case Left(errs) => notReady(errs.map(rekey), List(cs))
          case Right(ports) =>
            val wcfg = ServiceRuntime.workflowConfig(cfg, core)
            ServiceRuntime.build(
              cfg,
              workflowPorts(ports, wcfg),
              secretSource(ports),
              ids = ids,
              sleep = sleep
            ) match
              case Left(errs) => notReady(errs, List(cs))
              case Right(rt) => (ServiceApp(rt.router, true, Some(rt), List(cs)), Nil)
