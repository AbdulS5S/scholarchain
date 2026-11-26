package scholarchain.services

import scholarchain.core.{
  CanonicalPair,
  CoauthorEdgeId,
  InstitutionId,
  ResearcherId,
  RunId,
  RunManifest,
  TimeWindow,
  WorkId
}
import scholarchain.core.config.ConfigLoader
import scholarchain.rag.workflow.{RuleBasedPlanner, TemplateSynthesizer, WorkflowConfig}
import scholarchain.storage.*

import java.nio.charset.StandardCharsets
import java.util.concurrent.{CountDownLatch, TimeUnit}

/** Bounded in-memory fixtures for the API tests: four researchers, three coauthor edges, stored
  * metrics, an in-memory audit sink, and fake API keys. No network, no AWS, no model.
  *
  * {{{eve - alice - bob - dan   (window 2019-2021, policy er-v1, one run)}}}
  */
object ServiceFixtures:
  val run: RunId = RunManifest(1, "p10", "cfg", List("snap-p10"), 7L).runId
  val W: TimeWindow = TimeWindow(2019, 2021)
  val pv = "er-v1"
  val mv = "metrics.v1"

  final case class R(key: String, name: String, inst: String, community: String):
    val id: ResearcherId = ResearcherId.derive(s"mention:p10-$key")
    val instId: String = InstitutionId.fromName(inst).value

  val alice = R("alice", "Alice Qubit", "Institute of Quantum Computing", "c-quantum")
  val bob = R("bob", "Bob Fold", "Biophysics Research Center", "c-bio")
  val dan = R("dan", "Dan Graph", "Data Systems University", "c-bio")
  val eve = R("eve", "Eve Bridge", "Institute of Quantum Computing", "c-quantum")
  val all: List[R] = List(alice, bob, dan, eve)

  def paper(i: Int): WorkId = WorkId.fromSource("doi", s"10.10/p10w$i").toOption.get

  final case class E(a: R, b: R, n: Int, works: List[Int]):
    val pair: CanonicalPair = CanonicalPair.of(a.id, b.id).toOption.get
    val edgeId: String = CoauthorEdgeId.derive(pair, W, pv).value

  val edges: List[E] =
    List(E(alice, bob, 2, List(1, 2)), E(alice, eve, 1, List(3)), E(bob, dan, 3, List(4, 5, 6)))

  def graph(): InMemoryGraph =
    val nodes = all.map(r =>
      GraphNodeRow(
        r.id.value,
        NodeLabel.Researcher,
        Map(
          "name" -> Prop.S(r.name),
          "normalizedName" -> Prop.S(ResearcherDirectory.normalize(r.name)),
          "sourceIds" -> Prop.S(s"dblp/${r.key}"),
          "matchConfidence" -> Prop.S("0.9"),
          "policyVersion" -> Prop.S(pv),
          "runId" -> Prop.S(run.value),
          "componentId" -> Prop.S("comp-main"),
          "componentSize" -> Prop.L(all.size.toLong),
          "communityId" -> Prop.S(r.community),
          "communitySize" -> Prop.L(all.count(_.community == r.community).toLong),
          "coreness" -> Prop.L(1)
        )
      )
    ) ++ all.map(_.instId).distinct.map(i => GraphNodeRow(i, NodeLabel.Institution, Map.empty))
    val es = edges.map(e =>
      GraphEdgeRow(
        e.edgeId,
        e.pair.a.value,
        e.pair.b.value,
        EdgeLabel.COAUTHORED_WITH,
        Map(
          "windowStart" -> Prop.L(W.startYear.toLong),
          "windowEnd" -> Prop.L(W.endYear.toLong),
          "policyVersion" -> Prop.S(pv),
          "jointPublicationCount" -> Prop.L(e.n.toLong),
          "firstCollaborationYear" -> Prop.L(2019),
          "lastCollaborationYear" -> Prop.L(2021),
          "supportingWorkIds" -> Prop.S(e.works.map(paper(_).value).mkString(";")),
          "evidenceRef" -> Prop.S(CoauthorEvidence.ref(run, e.edgeId).toOption.get),
          "runId" -> Prop.S(run.value)
        )
      )
    ) ++ all.map(r =>
      GraphEdgeRow(
        GraphEdgeIds.of(EdgeLabel.AFFILIATED_WITH, r.id.value, r.instId),
        r.id.value,
        r.instId,
        EdgeLabel.AFFILIATED_WITH,
        Map.empty
      )
    )
    val g = InMemoryGraph()
    val rej = g.upsert(nodes, es)
    require(rej.isEmpty, s"fixture graph rejected rows: $rej")
    g

  def metrics(): InMemoryMetricReader =
    InMemoryMetricReader(all.map { r =>
      val deg = edges.count(e => e.a == r || e.b == r).toDouble
      ResearcherMetricRecord(
        r.id,
        run,
        W,
        mv,
        Map(
          "publicationCount" -> 3.0,
          "distinctCoauthorCount" -> deg,
          "weightedDegree" -> deg,
          "maximumCoauthorsOnOnePaper" -> 2.0,
          "averageCoauthorsPerPaper" -> 1.5,
          "degree" -> deg,
          "participationCoefficient" -> 0.0,
          "crossCommunityDegree" -> 0.0
        ),
        Map("communityId" -> r.community, "componentId" -> "comp-main"),
        MetricArtifacts.evidenceRef(run, r.id.value).toOption.get
      )
    })

  val wcfg: WorkflowConfig = WorkflowConfig(run, mv, pv, W)

  val question = "List the coauthors of \"Alice Qubit\" from 2019 to 2021"

  // ---------------------------------------------------------------- keys and config

  val querierToken = "test-querier-token-not-a-secret"
  val readerToken = "test-reader-token-not-a-secret"
  val otherToken = "test-other-token-not-a-secret"
  val SecretName = "scholarchain/test/api-keys"

  private def sha(s: String) = scholarchain.core.StableHash.sha256Hex(s)
  val keysJson: String = ujson.write(
    ujson.Obj(
      "schema" -> "api-keys.v1",
      "keys" -> ujson.Arr(
        ujson.Obj(
          "id" -> "querier",
          "sha256" -> sha(querierToken),
          "scopes" -> ujson.Arr("read", "query")
        ),
        ujson.Obj("id" -> "reader", "sha256" -> sha(readerToken), "scopes" -> ujson.Arr("read")),
        ujson.Obj(
          "id" -> "other",
          "sha256" -> sha(otherToken),
          "scopes" -> ujson.Arr("read", "query")
        )
      )
    )
  )

  object TestSecrets extends SecretSource:
    def fetch(name: String): Either[String, String] =
      if name == SecretName then Right(keysJson) else Left("unknown secret")

  def reference: String = ServiceConfig.readReference().fold(e => sys.error(e.mkString), identity)

  def config(overrides: (String, String)*): ServiceConfig =
    val env = (Map("services.auth.apiKeysSecretName" -> SecretName) ++ overrides).map((k, v) =>
      ConfigLoader.envKey(k) -> v
    )
    ServiceConfig.fromText(env, reference, None).fold(e => sys.error(e.mkString("; ")), identity)

  // ---------------------------------------------------------------- fakes

  /** Wraps a reader: counts calls and applies `before` (sleep, block, or fail) first. */
  final class FakeReader(inner: GraphReader, before: () => Option[String] = () => None)
      extends GraphReader:
    val calls = new java.util.concurrent.atomic.AtomicInteger(0)
    def query(q: CypherQuery): Either[String, List[Map[String, String]]] =
      val _ = calls.incrementAndGet()
      before() match
        case Some(err) => Left(err)
        case None => inner.query(q)

  final class Gate:
    val latch = new CountDownLatch(1)
    def await(): Option[String] =
      val _ = latch.await(10, TimeUnit.SECONDS)
      None
    def open(): Unit = latch.countDown()

  final class Env(
      val reader: FakeReader = FakeReader(graph()),
      overrides: Seq[(String, String)] = Nil,
      metricReader: MetricReader = metrics()
  ):
    val audit = KeyValueAuditSink(new InMemoryKeyValueStore)
    val cfg: ServiceConfig = config(overrides*)
    val ports: WorkflowPorts = WorkflowPorts(
      RuleBasedPlanner,
      TemplateSynthesizer,
      reader,
      None,
      metricReader,
      None,
      audit,
      wcfg
    )
    val runtime: ServiceRuntime =
      ServiceRuntime
        .build(cfg, ports, TestSecrets, ids = SequentialIds(), sleep = _ => ())
        .fold(e => sys.error(e.mkString), identity)
    def router: Router = runtime.router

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
      router.handle(HttpRequest(method, path, query, hs, body.getBytes(StandardCharsets.UTF_8)))

    def post(
        body: String,
        token: Option[String] = Some(querierToken),
        headers: Map[String, String] = Map.empty
    ) =
      call("POST", "/v1/query", body, token, headers)
    def get(target: String, token: Option[String] = Some(querierToken)) =
      call("GET", target, token = token)

  def queryBody(q: String = question, mode: String = "sync", extra: String = ""): String =
    s"""{"question":${ujson.write(ujson.Str(q))},"mode":"$mode"$extra}"""

  def js(r: HttpResponse): ujson.Value = ujson.read(r.body)
