package scholarchain.services

import com.sun.net.httpserver.{HttpExchange, HttpServer}
import org.slf4j.LoggerFactory
import scholarchain.core.{ResearcherId, TimeWindow}
import scholarchain.core.config.{ConfigLoader, ScholarChainConfig}
import scholarchain.rag.workflow.{RuleBasedPlanner, TemplateSynthesizer, WorkflowConfig}
import scholarchain.storage.{
  CollaborationGraph,
  GraphQueryTemplate,
  InMemoryGraph,
  InMemoryKeyValueStore,
  InMemoryMetricReader,
  KeyValueAuditSink
}

import java.io.InputStream
import java.net.InetSocketAddress
import java.nio.charset.StandardCharsets
import java.nio.file.Path
import java.util.concurrent.{
  ArrayBlockingQueue,
  ExecutorService,
  Executors,
  ThreadFactory,
  ThreadPoolExecutor,
  TimeUnit
}
import java.util.concurrent.atomic.AtomicInteger
import scala.jdk.CollectionConverters.*
import scala.util.control.NonFatal

/** The composition root: the only place configuration becomes running components. */
final class ServiceRuntime(
    val router: Router,
    val downstreams: Downstreams,
    val metrics: Metrics,
    executors: List[ExecutorService]
):
  def shutdown(): Unit = executors.foreach(_.shutdownNow().forEach(_ => ()))

object ServiceRuntime:
  private def daemon(prefix: String): ThreadFactory =
    val n = new AtomicInteger(0)
    r =>
      val t = new Thread(r, s"$prefix-${n.incrementAndGet()}")
      t.setDaemon(true)
      t

  /** Workflow settings from validated configuration: run and metric version from services
    * configuration, policy version and default window from the core contract.
    */
  def workflowConfig(cfg: ServiceConfig, core: ScholarChainConfig): WorkflowConfig =
    WorkflowConfig(
      cfg.runId,
      cfg.metricVersion,
      core.entityResolution.policyVersion,
      TimeWindow(core.graph.windowStartYear, core.graph.windowEndYear),
      queryTimeoutMs = math.min(cfg.downstreamTimeoutMs, 30000),
      deadlineMs = cfg.syncTimeoutMs.toLong
    )

  /** Local ports: empty in-memory stores, the rule-based planner and template synthesizer (no
    * model, no network).
    */
  def localPorts(wcfg: WorkflowConfig): WorkflowPorts =
    WorkflowPorts(
      RuleBasedPlanner,
      TemplateSynthesizer,
      InMemoryGraph(),
      None,
      InMemoryMetricReader(Nil),
      None,
      KeyValueAuditSink(new InMemoryKeyValueStore),
      wcfg
    )

  def build(
      cfg: ServiceConfig,
      ports: WorkflowPorts,
      secrets: SecretSource,
      clock: () => Long = () => System.currentTimeMillis(),
      ids: IdGenerator = RandomIds,
      sleep: Long => Unit = ms => Thread.sleep(ms)
  ): Either[List[String], ServiceRuntime] =
    for
      secret <- secrets
        .fetch(cfg.apiKeysSecretName)
        .left
        .map(e => List(s"api key secret unavailable: $e"))
      keys <- Authenticator.parseKeys(cfg.apiKeysSecretName, secret).left.map(List(_))
    yield
      val metrics = Metrics()
      val dsPool = ThreadPoolExecutor(
        cfg.downstreamThreads,
        cfg.downstreamThreads,
        60L,
        TimeUnit.SECONDS,
        ArrayBlockingQueue[Runnable](cfg.downstreamThreads * 16),
        daemon("downstream")
      )
      val workPool = ThreadPoolExecutor(
        cfg.workers,
        cfg.workers,
        60L,
        TimeUnit.SECONDS,
        ArrayBlockingQueue[Runnable](cfg.queueCapacity),
        daemon("query")
      )
      val policy =
        CallPolicy(cfg.downstreamTimeoutMs, cfg.downstreamMaxAttempts, cfg.downstreamBackoffMs)
      def ds(name: String) =
        Downstream(
          name,
          policy,
          CircuitBreaker(name, cfg.breakerFailureThreshold, cfg.breakerOpenMs, clock),
          dsPool,
          metrics,
          sleep
        )
      val downstreams = Downstreams(ds("graph"), ds("metrics"), ds("audit"))
      val queryStore = InMemoryQueryStore(cfg.maxRetained)
      val qs = QueryService(
        ports,
        downstreams,
        InMemoryJobStore(cfg.maxRetained),
        queryStore,
        InMemoryIdempotencyStore(cfg.idempotencyTtlMs, cfg.idempotencyMaxEntries, clock),
        workPool,
        ids,
        clock,
        cfg.syncTimeoutMs,
        metrics
      )
      val wcfg = ports.config
      val probeId = ResearcherId.derive("mention:readiness-probe")
      val graphProbe = () =>
        CollaborationGraph(downstreams.graphReader(ports.graph, FaultLog()))
          .componentOf(GraphQueryTemplate.ComponentOf(probeId, wcfg.runId, wcfg.queryTimeoutMs))
          .isRight
      val metricsProbe = () =>
        downstreams
          .metricReader(ports.metrics, FaultLog())
          .get(probeId, wcfg.runId, wcfg.defaultWindow, wcfg.metricVersion)
          .isRight
      val router = Router(
        qs,
        EvidenceService(queryStore),
        GraphExplorationService(
          ports.graph,
          downstreams,
          wcfg,
          cfg.graphMaxDepth,
          cfg.graphDefaultLimit,
          cfg.graphDefaultTimeoutMs,
          cfg.graphMaxTimeoutMs,
          clock
        ),
        ExplainService(queryStore),
        Authenticator(keys),
        List(
          ReadinessCheck("graph", graphProbe, Some(downstreams.graph.breaker)),
          ReadinessCheck("metrics", metricsProbe, Some(downstreams.metrics.breaker)),
          ReadinessCheck("audit", () => true, Some(downstreams.audit.breaker))
        ),
        metrics,
        cfg.metricsEnabled,
        cfg.minTimeoutMs,
        cfg.syncTimeoutMs,
        cfg.maxBodyBytes
      )
      ServiceRuntime(router, downstreams, metrics, List(dsPool, workPool))

/** JDK built-in HTTP server adapter (module `jdk.httpserver`); no extra dependency. */
final class JdkHttpServer(router: Router, host: String, port: Int, maxBodyBytes: Int, threads: Int):
  private val server = HttpServer.create(InetSocketAddress(host, port), 128)
  private val pool = Executors.newFixedThreadPool(threads)

  private def readBounded(in: InputStream): Array[Byte] =
    val bytes = in.readNBytes(maxBodyBytes + 1)
    while in.read() >= 0 do ()
    bytes

  server.createContext(
    "/",
    (ex: HttpExchange) =>
      try
        val headers = ex.getRequestHeaders.asScala.toMap.collect {
          case (k, vs) if k != null && !vs.isEmpty => k.toLowerCase -> vs.get(0)
        }
        val uri = ex.getRequestURI
        val req = HttpRequest(
          ex.getRequestMethod.toUpperCase,
          Option(uri.getRawPath).getOrElse("/"),
          Option(uri.getRawQuery),
          headers,
          readBounded(ex.getRequestBody)
        )
        val resp = router.handle(req)
        val bytes = resp.body.getBytes(StandardCharsets.UTF_8)
        val h = ex.getResponseHeaders
        h.set("Content-Type", resp.contentType)
        resp.headers.foreach((k, v) => h.set(k, v))
        ex.sendResponseHeaders(resp.status, if bytes.isEmpty then -1L else bytes.length.toLong)
        if bytes.nonEmpty then ex.getResponseBody.write(bytes)
      catch case NonFatal(_) => ()
      finally ex.close()
  )
  server.setExecutor(pool)

  def start(): Unit = server.start()
  def boundPort: Int = server.getAddress.getPort
  def stop(): Unit =
    server.stop(0)
    pool.shutdownNow().forEach(_ => ())

/** Entry point. Configuration is loaded and validated first; any error stops startup. Usage:
  * `scholarchain-services [core-config-file] [services-config-file]`.
  */
object Main:
  private val log = LoggerFactory.getLogger("scholarchain.services.Main")

  def main(args: Array[String]): Unit =
    val env = sys.env
    val coreCfg = ConfigLoader.load(env, args.lift(0).map(Path.of(_)))
    val svcCfg = ServiceConfig.load(env, args.lift(1).map(Path.of(_)))
    val runtime = for
      core <- coreCfg
      cfg <- svcCfg
      _ <- cfg.mode match
        case RuntimeMode.Local => Right(())
        case RuntimeMode.Aws =>
          Left(
            List(
              "services.runtime.mode=aws needs the storage Secrets Manager adapter and runtime port factory, which are not available"
            )
          )
      rt <- ServiceRuntime.build(
        cfg,
        ServiceRuntime.localPorts(ServiceRuntime.workflowConfig(cfg, core)),
        LocalSecretSource
      )
    yield (cfg, rt)
    runtime match
      case Left(errors) =>
        (coreCfg.left.toOption.toList.flatten ++ errors).distinct.foreach(e =>
          log.error("config error: {}", e)
        )
        System.exit(2)
      case Right((cfg, rt)) =>
        val server = JdkHttpServer(rt.router, cfg.host, cfg.port, cfg.maxBodyBytes, 16)
        server.start()
        log.info("scholarchain-services listening port={}", server.boundPort.toString)
        Runtime.getRuntime.addShutdownHook(Thread(() => { server.stop(); rt.shutdown() }))
