package scholarchain.tests.services

import scholarchain.rag.workflow.*
import scholarchain.services.*
import scholarchain.services.ServiceFixtures.*
import scholarchain.storage.*

import java.nio.charset.StandardCharsets
import java.util.concurrent.atomic.AtomicInteger
import scala.collection.mutable.ListBuffer

/** Runtime builder over caller-supplied ports, a scripted fake LLM, and a reflective logback
  * capture. No network, no AWS, no model.
  */
object Harness:

  /** Every graph query the workflow sends, plus the inner reader's answer. */
  final class RecordingReader(inner: GraphReader) extends GraphReader:
    val texts: ListBuffer[String] = ListBuffer.empty
    def query(q: CypherQuery): Either[String, List[Map[String, String]]] =
      synchronized(texts += q.text)
      inner.query(q)

  final class Rt(
      val reader: GraphReader = graph(),
      val kv: KeyValueStore = new InMemoryKeyValueStore,
      planner: Planner = RuleBasedPlanner,
      synthesizer: Synthesizer = TemplateSynthesizer,
      overrides: Seq[(String, String)] = Nil
  ):
    val cfg: ServiceConfig = config(overrides*)
    val ports: WorkflowPorts =
      WorkflowPorts(
        planner,
        synthesizer,
        reader,
        None,
        metrics(),
        None,
        KeyValueAuditSink(kv),
        wcfg
      )
    val runtime: ServiceRuntime = ServiceRuntime
      .build(cfg, ports, TestSecrets, ids = SequentialIds(), sleep = _ => ())
      .fold(e => sys.error(e.mkString), identity)

    def call(
        method: String,
        target: String,
        body: String = "",
        token: Option[String] = Some(querierToken),
        headers: Map[String, String] = Map.empty
    ): HttpResponse =
      val (path, query) = target.indexOf('?') match
        case -1 => (target, None)
        case i => (target.substring(0, i), Some(target.substring(i + 1)))
      val hs = headers.map((k, v) => k.toLowerCase -> v) ++
        token.map(t => "authorization" -> s"Bearer $t") ++
        (if method == "POST" && !headers.keySet.exists(_.equalsIgnoreCase("content-type")) then
           Map("content-type" -> "application/json")
         else Map.empty)
      runtime.router.handle(
        HttpRequest(method, path, query, hs, body.getBytes(StandardCharsets.UTF_8))
      )
    def rawCall(req: HttpRequest): HttpResponse = runtime.router.handle(req)
    def post(
        body: String,
        token: Option[String] = Some(querierToken),
        h: Map[String, String] = Map.empty
    ) =
      call("POST", "/v1/query", body, token, h)
    def get(target: String, token: Option[String] = Some(querierToken)) =
      call("GET", target, token = token)

  /** Scripted model: `script(n, request)` gives the text of call n (1-based). */
  final class FakeLlm(script: (Int, LlmRequest) => Either[String, String]) extends LlmClient:
    val calls = new AtomicInteger(0)
    val requests: ListBuffer[LlmRequest] = ListBuffer.empty
    def complete(req: LlmRequest): Either[String, LlmResponse] =
      val n = calls.incrementAndGet()
      synchronized(requests += req)
      script(n, req).map(t => LlmResponse(t, "fake-model@p11", Some(10), Some(10)))

  // Core evidence id schemes: v2 graph and semantic ids, and v1 ids (EvidenceId.parse).
  private val EvRe = "evidence:sc:(?:v2:(?:graph|semantic):|v1:)[0-9a-f]{32}".r

  /** Evidence ids offered to the model in its prompt. Fails if none are found, so a scheme change
    * cannot silently turn "cite bundle evidence" scripts into "cite nothing" scripts.
    */
  def evidenceIdsIn(text: String): List[String] =
    val ids = EvRe.findAllIn(text).toList.distinct
    assert(ids.nonEmpty, s"no evidence ids found in the model prompt: ${text.take(400)}")
    ids

  def claimsJson(claims: ujson.Value*): String =
    ujson.write(
      ujson.Obj(
        "schema" -> AnswerClaims.SchemaVersion,
        "claims" -> ujson.Arr(claims*),
        "uncertainty" -> ujson.Arr()
      )
    )

  def claim(
      kind: String,
      subjects: List[String],
      evidence: List[String],
      attribute: Option[String] = None,
      value: Option[String] = None,
      text: String = ""
  ): ujson.Obj =
    ujson.Obj(
      "kind" -> kind,
      "text" -> text,
      "subjects" -> ujson.Arr.from(subjects.map(ujson.Str(_))),
      "attribute" -> attribute.fold[ujson.Value](ujson.Null)(ujson.Str(_)),
      "value" -> value.fold[ujson.Value](ujson.Null)(ujson.Str(_)),
      "window" -> ujson.Null,
      "evidenceIds" -> ujson.Arr.from(evidence.map(ujson.Str(_)))
    )

  /** Attaches a logback `ListAppender` to the root logger by reflection (logback is a Runtime
    * dependency of services, so it is not on the compile classpath). Returns formatted messages.
    */
  final class LogCapture extends AutoCloseable:
    private val factory = org.slf4j.LoggerFactory.getILoggerFactory
    private val root = org.slf4j.LoggerFactory.getLogger(org.slf4j.Logger.ROOT_LOGGER_NAME)
    private val appCls = Class.forName("ch.qos.logback.core.read.ListAppender")
    private val app = appCls.getDeclaredConstructor().newInstance()
    appCls
      .getMethod("setContext", Class.forName("ch.qos.logback.core.Context"))
      .invoke(app, factory)
    appCls.getMethod("start").invoke(app)
    private val appenderCls = Class.forName("ch.qos.logback.core.Appender")
    root.getClass.getMethod("addAppender", appenderCls).invoke(root, app)

    def messages: List[String] =
      val list = appCls.getField("list").get(app).asInstanceOf[java.util.List[AnyRef]]
      list.synchronized {
        import scala.jdk.CollectionConverters.*
        list.asScala.toList.map(e =>
          e.getClass.getMethod("getFormattedMessage").invoke(e).asInstanceOf[String]
        )
      }

    def close(): Unit =
      root.getClass.getMethod("detachAppender", appenderCls).invoke(root, app)
      ()
