package scholarchain.storage

import scholarchain.core.*

/** Phase 9 runtime read ports (plus the append-only audit sink) for the collaboration-analysis
  * workflow. `rag` reaches stores only through these traits; AWS adapters implement [[GraphReader]]
  * and [[KeyValueStore]], and every port here is built on those two.
  */

// ---------------------------------------------------------------- graph query templates

/** Hard caps for every graph query template. Values outside the range are clamped, never refused,
  * so a caller cannot widen a query.
  */
object GraphQueryLimits:
  val MaxDepth: Int = 4
  val MaxLimit: Int = 100

  /** Default per-query timeout passed to Neptune as the `QUERY:TIMEOUTMILLISECONDS` hint. */
  val DefaultTimeoutMs: Int = 5000
  val MinTimeoutMs: Int = 100
  val MaxTimeoutMs: Int = 30000

  /** Bound on user-derived string parameters (names, community IDs). */
  val MaxParamChars: Int = 256

  /** Coauthor IDs returned per resolution candidate. */
  val TopCoauthors: Int = 10

  def depth(d: Int): Int = math.max(1, math.min(d, MaxDepth))
  def limit(l: Int): Int = math.max(1, math.min(l, MaxLimit))
  def timeout(t: Int): Int = math.max(MinTimeoutMs, math.min(t, MaxTimeoutMs))

/** The closed catalogue of openCypher texts. Every text is a constant; user values enter only as
  * `$`-parameters. Variable-length bounds cannot be parameters in openCypher, so the shortest-path
  * template has exactly one fixed text per depth 1..[[GraphQueryLimits.MaxDepth]].
  */
object CypherTexts:
  private val CoauthorsHead =
    "MATCH (a:Researcher {`~id`: $rid})-[e:COAUTHORED_WITH]-(b:Researcher) " +
      "WHERE e.windowStart = $ws AND e.windowEnd = $we AND e.policyVersion = $pv"
  private val CoauthorsTail =
    " RETURN id(b) AS id, id(e) AS edgeId, e.supportingWorkIds AS supportingWorkIds, " +
      "e.evidenceRef AS evidenceRef ORDER BY id LIMIT $limit"
  val CoauthorsOfAnyRun: String = CoauthorsHead + CoauthorsTail
  val CoauthorsOfRun: String = CoauthorsHead + " AND e.runId = $run" + CoauthorsTail

  def shortestPath(depth: Int): String =
    "MATCH p = (a:Researcher {`~id`: $a})-[:COAUTHORED_WITH*1.." + GraphQueryLimits.depth(depth) +
      "]-(b:Researcher {`~id`: $b}) " +
      "WHERE all(e IN relationships(p) WHERE e.windowStart = $ws AND e.windowEnd = $we " +
      "AND e.policyVersion = $pv AND e.runId = $run) " +
      "WITH p, [n IN nodes(p) | id(n)] AS ids ORDER BY length(p), ids LIMIT 1 " +
      "UNWIND range(0, length(p) - 1) AS i " +
      "WITH i, ids, relationships(p)[i] AS e " +
      "RETURN i AS hop, ids[i] AS fromId, ids[i + 1] AS toId, id(e) AS edgeId, " +
      "e.jointPublicationCount AS weight, e.supportingWorkIds AS supportingWorkIds, " +
      "e.firstCollaborationYear AS firstYear, e.lastCollaborationYear AS lastYear, " +
      "e.evidenceRef AS evidenceRef ORDER BY hop"

  val ComponentOf: String =
    "MATCH (r:Researcher {`~id`: $rid}) WHERE r.runId = $run " +
      "RETURN id(r) AS id, r.componentId AS componentId, r.componentSize AS componentSize LIMIT 1"

  val CommunityOf: String =
    "MATCH (r:Researcher {`~id`: $rid}) WHERE r.runId = $run " +
      "RETURN id(r) AS id, r.communityId AS communityId, r.communitySize AS communitySize, " +
      "r.coreness AS coreness LIMIT 1"

  val CommunityMembers: String =
    "MATCH (r:Researcher) WHERE r.communityId = $cid AND r.runId = $run " +
      "RETURN id(r) AS id, r.name AS displayName, r.coreness AS coreness ORDER BY id LIMIT $limit"

  val CrossCommunityEdges: String =
    "MATCH (a:Researcher)-[e:COAUTHORED_WITH]-(b:Researcher) " +
      "WHERE a.communityId = $cid AND a.runId = $run AND b.runId = $run AND e.runId = $run " +
      "AND b.communityId <> $cid " +
      "RETURN id(a) AS fromId, id(b) AS toId, b.communityId AS otherCommunityId, " +
      "id(e) AS edgeId, e.jointPublicationCount AS weight, e.windowStart AS windowStart, " +
      "e.windowEnd AS windowEnd, e.supportingWorkIds AS supportingWorkIds, " +
      "e.evidenceRef AS evidenceRef ORDER BY edgeId, fromId LIMIT $limit"

  val ResearcherCandidatesByName: String =
    "MATCH (r:Researcher) WHERE r.normalizedName = $name " +
      "WITH r ORDER BY id(r) LIMIT $limit " +
      "OPTIONAL MATCH (r)-[:AFFILIATED_WITH]->(i:Institution) " +
      "WITH r, collect(DISTINCT id(i)) AS affiliations " +
      "OPTIONAL MATCH (r)-[e:COAUTHORED_WITH]-(c:Researcher) " +
      "WITH r, affiliations, c, sum(e.jointPublicationCount) AS w ORDER BY w DESC, id(c) " +
      "WITH r, affiliations, collect(id(c))[0..$coauthors] AS topCoauthorIds " +
      "RETURN id(r) AS id, r.name AS displayName, r.sourceIds AS sourceIds, affiliations, " +
      "topCoauthorIds, r.matchConfidence AS matchConfidence, r.policyVersion AS policyVersion " +
      "ORDER BY id"

  enum Kind:
    case CoauthorsOf, ShortestPath, ComponentOf, CommunityOf, CommunityMembers,
      CrossCommunityEdges, ResearcherCandidatesByName

  /** Exact-text lookup: anything not in the catalogue is `None` (unsupported). */
  val catalogue: Map[String, Kind] =
    Map(
      CoauthorsOfAnyRun -> Kind.CoauthorsOf,
      CoauthorsOfRun -> Kind.CoauthorsOf,
      ComponentOf -> Kind.ComponentOf,
      CommunityOf -> Kind.CommunityOf,
      CommunityMembers -> Kind.CommunityMembers,
      CrossCommunityEdges -> Kind.CrossCommunityEdges,
      ResearcherCandidatesByName -> Kind.ResearcherCandidatesByName
    ) ++ (1 to GraphQueryLimits.MaxDepth).map(d => shortestPath(d) -> Kind.ShortestPath)

  def identify(text: String): Option[Kind] = catalogue.get(text)

/** Sealed catalogue of bounded, parameterized graph queries. `render` always yields a catalogue
  * text from [[CypherTexts]] with every value in `params`/`intParams`; `validate` refuses malformed
  * or oversized user-derived parameters before any call.
  */
sealed trait GraphQueryTemplate:
  def timeoutMs: Int
  def render: CypherQuery
  def validate: Either[String, Unit] = Right(())

object GraphQueryTemplate:
  import GraphQueryLimits.*

  private def userString(what: String, s: String): Either[String, Unit] =
    if s.trim.isEmpty then Left(s"empty $what")
    else if s.length > MaxParamChars then Left(s"$what longer than $MaxParamChars chars")
    else Right(())

  final case class CoauthorsOf(
      researcherId: ResearcherId,
      window: TimeWindow,
      policyVersion: String,
      runId: Option[RunId],
      limit: Int,
      timeoutMs: Int = DefaultTimeoutMs
  ) extends GraphQueryTemplate:
    override def validate: Either[String, Unit] = userString("policyVersion", policyVersion)
    def render: CypherQuery = CypherQuery(
      runId.fold(CypherTexts.CoauthorsOfAnyRun)(_ => CypherTexts.CoauthorsOfRun),
      Map("rid" -> researcherId.value, "pv" -> policyVersion) ++ runId.map("run" -> _.value),
      Map(
        "ws" -> window.startYear,
        "we" -> window.endYear,
        "limit" -> GraphQueryLimits.limit(limit)
      ),
      timeout(timeoutMs)
    )

  final case class ShortestCoauthorPath(
      a: ResearcherId,
      b: ResearcherId,
      window: TimeWindow,
      policyVersion: String,
      runId: RunId,
      maxDepth: Int,
      timeoutMs: Int = DefaultTimeoutMs
  ) extends GraphQueryTemplate:
    override def validate: Either[String, Unit] =
      if a.value == b.value then Left("shortest path endpoints are identical")
      else userString("policyVersion", policyVersion)
    def render: CypherQuery = CypherQuery(
      CypherTexts.shortestPath(depth(maxDepth)),
      Map("a" -> a.value, "b" -> b.value, "pv" -> policyVersion, "run" -> runId.value),
      Map("ws" -> window.startYear, "we" -> window.endYear),
      timeout(timeoutMs)
    )

  final case class ComponentOf(
      researcherId: ResearcherId,
      runId: RunId,
      timeoutMs: Int = DefaultTimeoutMs
  ) extends GraphQueryTemplate:
    def render: CypherQuery = CypherQuery(
      CypherTexts.ComponentOf,
      Map("rid" -> researcherId.value, "run" -> runId.value),
      Map.empty,
      timeout(timeoutMs)
    )

  final case class CommunityOf(
      researcherId: ResearcherId,
      runId: RunId,
      timeoutMs: Int = DefaultTimeoutMs
  ) extends GraphQueryTemplate:
    def render: CypherQuery = CypherQuery(
      CypherTexts.CommunityOf,
      Map("rid" -> researcherId.value, "run" -> runId.value),
      Map.empty,
      timeout(timeoutMs)
    )

  final case class CommunityMembers(
      communityId: String,
      runId: RunId,
      limit: Int,
      timeoutMs: Int = DefaultTimeoutMs
  ) extends GraphQueryTemplate:
    override def validate: Either[String, Unit] = userString("communityId", communityId)
    def render: CypherQuery = CypherQuery(
      CypherTexts.CommunityMembers,
      Map("cid" -> communityId, "run" -> runId.value),
      Map("limit" -> GraphQueryLimits.limit(limit)),
      timeout(timeoutMs)
    )

  final case class CrossCommunityEdges(
      communityId: String,
      runId: RunId,
      limit: Int,
      timeoutMs: Int = DefaultTimeoutMs
  ) extends GraphQueryTemplate:
    override def validate: Either[String, Unit] = userString("communityId", communityId)
    def render: CypherQuery = CypherQuery(
      CypherTexts.CrossCommunityEdges,
      Map("cid" -> communityId, "run" -> runId.value),
      Map("limit" -> GraphQueryLimits.limit(limit)),
      timeout(timeoutMs)
    )

  final case class ResearcherCandidatesByName(
      normalizedName: String,
      limit: Int,
      timeoutMs: Int = DefaultTimeoutMs
  ) extends GraphQueryTemplate:
    override def validate: Either[String, Unit] = userString("normalizedName", normalizedName)
    def render: CypherQuery = CypherQuery(
      CypherTexts.ResearcherCandidatesByName,
      Map("name" -> normalizedName),
      Map("limit" -> GraphQueryLimits.limit(limit), "coauthors" -> TopCoauthors),
      timeout(timeoutMs)
    )

// ---------------------------------------------------------------- typed graph results

final case class PathHop(
    hop: Int,
    fromId: ResearcherId,
    toId: ResearcherId,
    edgeId: String,
    weight: Long,
    supportingWorkIds: List[String],
    firstYear: Int,
    lastYear: Int,
    evidenceRef: String
)

final case class Membership(
    researcherId: ResearcherId,
    groupId: String,
    groupSize: Option[Long],
    coreness: Option[Long]
)

final case class CommunityMember(
    researcherId: ResearcherId,
    displayName: String,
    coreness: Option[Long]
)

final case class CrossCommunityEdge(
    fromId: ResearcherId,
    toId: ResearcherId,
    otherCommunityId: String,
    edgeId: String,
    weight: Long,
    window: TimeWindow,
    supportingWorkIds: List[String],
    evidenceRef: String
)

final case class CoauthorHit(
    researcherId: ResearcherId,
    edgeId: String,
    supportingWorkIds: List[String],
    evidenceRef: String
)

/** Typed read port over the template catalogue. Every value is decoded exactly as stored; a row
  * that does not decode fails the whole call (no silent drop).
  */
final class CollaborationGraph(reader: GraphReader):
  import GraphQueryTemplate.*
  import Rows.*

  def coauthorsOf(t: CoauthorsOf): Either[String, List[CoauthorHit]] =
    reader
      .run(t)
      .flatMap(EitherOps.traverse(_) { r =>
        for
          id <- rid(r, "id")
          e <- s(r, "edgeId")
          ev <- s(r, "evidenceRef")
        yield CoauthorHit(id, e, list(r, "supportingWorkIds"), ev)
      })

  /** Hops in order from `a` to `b`; `Nil` when no path exists within the depth cap. */
  def shortestCoauthorPath(t: ShortestCoauthorPath): Either[String, List[PathHop]] =
    reader
      .run(t)
      .flatMap(EitherOps.traverse(_) { r =>
        for
          hop <- num(r, "hop")
          f <- rid(r, "fromId")
          to <- rid(r, "toId")
          e <- s(r, "edgeId")
          w <- num(r, "weight")
          fy <- num(r, "firstYear")
          ly <- num(r, "lastYear")
          ev <- s(r, "evidenceRef")
        yield PathHop(hop.toInt, f, to, e, w, list(r, "supportingWorkIds"), fy.toInt, ly.toInt, ev)
      })

  def componentOf(t: ComponentOf): Either[String, Option[Membership]] =
    reader
      .run(t)
      .flatMap(_.headOption.fold(Right(None)) { r =>
        for
          id <- rid(r, "id")
          c <- s(r, "componentId")
        yield Some(Membership(id, c, optNum(r, "componentSize"), None))
      })

  def communityOf(t: CommunityOf): Either[String, Option[Membership]] =
    reader
      .run(t)
      .flatMap(_.headOption.fold(Right(None)) { r =>
        for
          id <- rid(r, "id")
          c <- s(r, "communityId")
        yield Some(Membership(id, c, optNum(r, "communitySize"), optNum(r, "coreness")))
      })

  def communityMembers(t: CommunityMembers): Either[String, List[CommunityMember]] =
    reader
      .run(t)
      .flatMap(EitherOps.traverse(_) { r =>
        rid(r, "id").map(CommunityMember(_, r.getOrElse("displayName", ""), optNum(r, "coreness")))
      })

  def crossCommunityEdges(t: CrossCommunityEdges): Either[String, List[CrossCommunityEdge]] =
    reader
      .run(t)
      .flatMap(EitherOps.traverse(_) { r =>
        for
          f <- rid(r, "fromId")
          to <- rid(r, "toId")
          o <- s(r, "otherCommunityId")
          e <- s(r, "edgeId")
          w <- num(r, "weight")
          ws <- num(r, "windowStart")
          we <- num(r, "windowEnd")
          ev <- s(r, "evidenceRef")
        yield CrossCommunityEdge(
          f,
          to,
          o,
          e,
          w,
          TimeWindow(ws.toInt, we.toInt),
          list(r, "supportingWorkIds"),
          ev
        )
      })

private[storage] object Rows:
  type Row = Map[String, String]
  def s(r: Row, k: String): Either[String, String] =
    r.get(k).filter(_.nonEmpty).toRight(s"row missing $k")
  def rid(r: Row, k: String): Either[String, ResearcherId] = s(r, k).flatMap(ResearcherId.parse)
  def parseLong(v: String): Option[Long] =
    v.toLongOption.orElse(v.toDoubleOption.filter(d => d.isWhole).map(_.toLong))
  def num(r: Row, k: String): Either[String, Long] =
    s(r, k).flatMap(v => parseLong(v).toRight(s"row $k is not an integer"))
  def optNum(r: Row, k: String): Option[Long] = r.get(k).flatMap(parseLong)
  def list(r: Row, k: String): List[String] = r.get(k).toList.flatMap(GraphValidation.list)

/** In-memory evaluation of every catalogue template over [[InMemoryGraph]] state. Text not in the
  * catalogue is refused as unsupported.
  */
private[storage] object InMemoryTemplates:
  import CypherTexts.Kind

  def eval(
      nodes: collection.Map[String, GraphNodeRow],
      edges: collection.Map[String, GraphEdgeRow],
      q: CypherQuery
  ): Either[String, List[Map[String, String]]] =
    def ps(k: String) = q.params.get(k).toRight(s"missing param $k")
    def pi(k: String) = q.intParams.get(k).toRight(s"missing param $k")
    def np(n: GraphNodeRow, k: String): Option[String] = n.props.get(k).map(_.render)
    def ep(e: GraphEdgeRow, k: String): String = e.props.get(k).fold("")(_.render)
    val researchers = nodes.values.filter(_.label == NodeLabel.Researcher).toList.sortBy(_.id)
    def onRun(n: GraphNodeRow, run: String) = np(n, "runId").contains(run)
    lazy val co = edges.values.filter(_.label == EdgeLabel.COAUTHORED_WITH).toList.sortBy(_.id)
    def lim = q.intParams.get("limit").fold(GraphQueryLimits.MaxLimit)(GraphQueryLimits.limit)

    CypherTexts.identify(q.text) match
      case None => Left("unsupported query in fake: text is not in the template catalogue")
      case Some(Kind.CoauthorsOf) =>
        for
          rid <- ps("rid")
          ws <- pi("ws")
          we <- pi("we")
          pv <- ps("pv")
        yield
          val want = Map("windowStart" -> ws.toString, "windowEnd" -> we.toString) ++
            Map("policyVersion" -> pv) ++ q.params.get("run").map("runId" -> _)
          co.filter(e => e.from == rid || e.to == rid)
            .filter(e => want.forall((k, v) => ep(e, k) == v))
            .map(e =>
              Map(
                "id" -> (if e.from == rid then e.to else e.from),
                "edgeId" -> e.id,
                "supportingWorkIds" -> ep(e, "supportingWorkIds"),
                "evidenceRef" -> ep(e, "evidenceRef")
              )
            )
            .sortBy(_("id"))
            .take(lim)
      case Some(Kind.ShortestPath) =>
        for
          a <- ps("a")
          b <- ps("b")
          ws <- pi("ws")
          we <- pi("we")
          pv <- ps("pv")
          run <- ps("run")
          depth <- (1 to GraphQueryLimits.MaxDepth)
            .find(d => CypherTexts.shortestPath(d) == q.text)
            .toRight("unknown depth")
        yield
          val want = Map(
            "windowStart" -> ws.toString,
            "windowEnd" -> we.toString,
            "policyVersion" -> pv,
            "runId" -> run
          )
          val es = co.filter(e => want.forall((k, v) => ep(e, k) == v))
          shortest(es, a, b, depth).zipWithIndex.map { case ((from, to, e), i) =>
            Map(
              "hop" -> i.toString,
              "fromId" -> from,
              "toId" -> to,
              "edgeId" -> e.id,
              "weight" -> ep(e, "jointPublicationCount"),
              "supportingWorkIds" -> ep(e, "supportingWorkIds"),
              "firstYear" -> ep(e, "firstCollaborationYear"),
              "lastYear" -> ep(e, "lastCollaborationYear"),
              "evidenceRef" -> ep(e, "evidenceRef")
            )
          }
      case Some(k @ (Kind.ComponentOf | Kind.CommunityOf)) =>
        for
          rid <- ps("rid")
          run <- ps("run")
        yield nodes
          .get(rid)
          .filter(n => n.label == NodeLabel.Researcher && onRun(n, run))
          .toList
          .map { n =>
            if k == Kind.ComponentOf then
              Map("id" -> n.id) ++ np(n, "componentId").map("componentId" -> _) ++
                np(n, "componentSize").map("componentSize" -> _)
            else
              Map("id" -> n.id) ++ np(n, "communityId").map("communityId" -> _) ++
                np(n, "communitySize").map("communitySize" -> _) ++
                np(n, "coreness").map("coreness" -> _)
          }
      case Some(Kind.CommunityMembers) =>
        for
          cid <- ps("cid")
          run <- ps("run")
        yield researchers
          .filter(n => onRun(n, run) && np(n, "communityId").contains(cid))
          .take(lim)
          .map(n =>
            Map("id" -> n.id, "displayName" -> np(n, "name").getOrElse("")) ++
              np(n, "coreness").map("coreness" -> _)
          )
      case Some(Kind.CrossCommunityEdges) =>
        for
          cid <- ps("cid")
          run <- ps("run")
        yield
          def node(id: String) = nodes.get(id).filter(onRun(_, run))
          def comm(n: GraphNodeRow) = np(n, "communityId")
          co.filter(e => ep(e, "runId") == run)
            .flatMap { e =>
              List((e.from, e.to), (e.to, e.from)).flatMap { (x, y) =>
                for
                  nx <- node(x)
                  ny <- node(y)
                  if comm(nx).contains(cid)
                  cy <- comm(ny)
                  if cy != cid
                yield Map(
                  "fromId" -> x,
                  "toId" -> y,
                  "otherCommunityId" -> cy,
                  "edgeId" -> e.id,
                  "weight" -> ep(e, "jointPublicationCount"),
                  "windowStart" -> ep(e, "windowStart"),
                  "windowEnd" -> ep(e, "windowEnd"),
                  "supportingWorkIds" -> ep(e, "supportingWorkIds"),
                  "evidenceRef" -> ep(e, "evidenceRef")
                )
              }
            }
            .sortBy(r => (r("edgeId"), r("fromId")))
            .take(lim)
      case Some(Kind.ResearcherCandidatesByName) =>
        for
          name <- ps("name")
          cap <- pi("coauthors")
        yield researchers
          .filter(n => np(n, "normalizedName").contains(name))
          .take(lim)
          .map { n =>
            val affs = edges.values
              .filter(e => e.label == EdgeLabel.AFFILIATED_WITH && e.from == n.id)
              .map(_.to)
              .toList
              .distinct
              .sorted
            val top = co
              .filter(e => e.from == n.id || e.to == n.id)
              .groupMapReduce(e => if e.from == n.id then e.to else e.from)(e =>
                Rows.parseLong(ep(e, "jointPublicationCount")).getOrElse(0L)
              )(_ + _)
              .toList
              .sortBy((c, w) => (-w, c))
              .map(_._1)
              .take(cap)
            Map(
              "id" -> n.id,
              "displayName" -> np(n, "name").getOrElse(""),
              "sourceIds" -> np(n, "sourceIds").getOrElse(""),
              "affiliations" -> affs.mkString(";"),
              "topCoauthorIds" -> top.mkString(";")
            ) ++ np(n, "matchConfidence").map("matchConfidence" -> _) ++
              np(n, "policyVersion").map("policyVersion" -> _)
          }

  /** Depth-bounded BFS. Among the shortest paths of at most `depth` hops, returns the one whose
    * node-ID sequence is lexicographically smallest (the openCypher template's `ORDER BY length(p),
    * ids`), as (from, to, edge) hops; `Nil` when none exists within the cap.
    */
  def shortest(
      es: List[GraphEdgeRow],
      a: String,
      b: String,
      depth: Int
  ): List[(String, String, GraphEdgeRow)] =
    val adj: Map[String, List[(String, GraphEdgeRow)]] = es
      .flatMap(e => List(e.from -> (e.to, e), e.to -> (e.from, e)))
      .groupMap(_._1)(_._2)
      .view
      .mapValues(_.sortBy((n, e) => (n, e.id)))
      .toMap
    // Distance to `b`, bounded by `depth`.
    @annotation.tailrec
    def bfs(frontier: List[String], dist: Map[String, Int], d: Int): Map[String, Int] =
      if frontier.isEmpty || d >= depth then dist
      else
        val next = frontier
          .flatMap(n => adj.getOrElse(n, Nil).map(_._1))
          .distinct
          .filterNot(dist.contains)
        bfs(next, dist ++ next.map(_ -> (d + 1)), d + 1)
    val dist = bfs(List(b), Map(b -> 0), 0)
    if a == b || !dist.contains(a) then Nil
    else
      @annotation.tailrec
      def walk(cur: String, acc: List[(String, String, GraphEdgeRow)]): List[
        (String, String, GraphEdgeRow)
      ] =
        if cur == b then acc.reverse
        else
          val (n, e) = adj(cur).find((n, _) => dist.get(n).contains(dist(cur) - 1)).get
          walk(n, (cur, n, e) :: acc)
      walk(a, Nil)

// ---------------------------------------------------------------- metric read port

/** Spark metric columns (`metrics`, `communities`, `bridges`, `components` outputs) that the metric
  * port stores and can rank by. Labels are string-valued group IDs, never ranked.
  */
object MetricNames:
  val Numeric: List[String] = List(
    "publicationCount",
    "distinctCoauthorCount",
    "totalCoauthorOccurrences",
    "averageCoauthorsPerPaper",
    "maximumCoauthorsOnOnePaper",
    "weightedDegree",
    "degree",
    "crossCommunityDegree",
    "adjacentForeignCommunities",
    "participationCoefficient",
    "coreness",
    "componentSize",
    "communitySize"
  )
  val Labels: List[String] = List("componentId", "communityId")
  val MaxTopK: Int = 100

/** One researcher's stored metrics for (run, window, metric version), exactly as loaded. */
final case class ResearcherMetricRecord(
    researcherId: ResearcherId,
    runId: RunId,
    window: TimeWindow,
    metricVersion: String,
    values: Map[String, Double],
    labels: Map[String, String],
    evidenceRef: String
)

final case class RankedMetric(rank: Int, researcherId: ResearcherId, value: Double)

/** Top entries by one metric, descending value then ascending researcher ID. */
final case class MetricRanking(
    runId: RunId,
    window: TimeWindow,
    metricVersion: String,
    metric: String,
    entries: List[RankedMetric],
    evidenceRef: String
)

trait MetricReader:
  def get(
      researcherId: ResearcherId,
      runId: RunId,
      window: TimeWindow,
      metricVersion: String
  ): Either[String, Option[ResearcherMetricRecord]]

  /** `k` is clamped to 1..[[MetricNames.MaxTopK]]; an unknown metric name is `Left`. */
  def topK(
      metric: String,
      runId: RunId,
      window: TimeWindow,
      metricVersion: String,
      k: Int
  ): Either[String, MetricRanking]

/** ArtifactRegistry layout (existing table and key schema, no new table):
  *
  *   - record: `RUN#<runId>` / `ARTIFACT#metrics.<metricVersion>.<ws>-<we>.<researcherId>`
  *   - ranking: `RUN#<runId>` / `ARTIFACT#metric-rank.<metricVersion>.<ws>-<we>.<metric>`, holding
  *     the top [[MetricNames.MaxTopK]] entries precomputed at load time.
  *
  * Attributes: `schemaVersion` (`1`), `payload` (JSON), `evidenceRef` (versioned S3 prefix of the
  * Spark `metrics` output for the run, plus `#<researcherId>` or `#rank:<metric>`).
  */
object MetricArtifacts:
  val SchemaVersion: Int = 1
  val Dataset: String = "metrics"
  private val Version = "^[a-z0-9][a-z0-9._-]*$".r

  private def checkVersion(v: String) =
    EitherOps.cond(Version.matches(v), s"invalid metricVersion '$v'")
  private def win(w: TimeWindow) = s"${w.startYear}-${w.endYear}"

  def evidenceRef(runId: RunId, fragment: String): Either[String, String] =
    ObjectKeys.datasetPrefix(Zone.Graph, Dataset, SchemaVersion, runId).map(p => s"$p#$fragment")

  def recordKey(r: ResearcherId, run: RunId, w: TimeWindow, mv: String): TableKeys.Key =
    checkVersion(mv).flatMap(_ => TableKeys.artifact(run, s"metrics.$mv.${win(w)}.${r.value}"))

  def rankingKey(metric: String, run: RunId, w: TimeWindow, mv: String): TableKeys.Key =
    for
      _ <- checkVersion(mv)
      _ <- EitherOps.cond(MetricNames.Numeric.contains(metric), s"unknown metric '$metric'")
      k <- TableKeys.artifact(run, s"metric-rank.$mv.${win(w)}.$metric")
    yield k

  def recordItem(m: ResearcherMetricRecord): Either[String, Item] =
    val unknown = m.values.keySet.diff(MetricNames.Numeric.toSet) ++
      m.labels.keySet.diff(MetricNames.Labels.toSet)
    for
      _ <- EitherOps.cond(unknown.isEmpty, s"unknown metric names: ${unknown.toList.sorted}")
      _ <- EitherOps.cond(
        m.values.values.forall(v => !v.isNaN && !v.isInfinite),
        "non-finite metric value"
      )
      key <- recordKey(m.researcherId, m.runId, m.window, m.metricVersion)
      ev <- evidenceRef(m.runId, m.researcherId.value)
    yield
      val payload = ujson.Obj(
        "values" -> ujson.Obj.from(m.values.toList.sortBy(_._1).map((k, v) => k -> ujson.Num(v))),
        "labels" -> ujson.Obj.from(m.labels.toList.sortBy(_._1).map((k, v) => k -> ujson.Str(v)))
      )
      Item(
        key._1,
        key._2,
        Map(
          "schemaVersion" -> SchemaVersion.toString,
          "payload" -> ujson.write(payload),
          "evidenceRef" -> ev
        ),
        1
      )

  /** Deterministic ranking item from loaded records: descending value, ascending researcher ID,
    * records without the metric excluded, top [[MetricNames.MaxTopK]].
    */
  def rankingItem(
      metric: String,
      run: RunId,
      w: TimeWindow,
      mv: String,
      records: List[ResearcherMetricRecord]
  ): Either[String, Item] =
    for
      key <- rankingKey(metric, run, w, mv)
      ev <- evidenceRef(run, s"rank:$metric")
    yield
      val entries = rank(metric, records, MetricNames.MaxTopK)
      val arr = ujson.Arr.from(
        entries.map(e => ujson.Obj("id" -> e.researcherId.value, "value" -> e.value))
      )
      Item(
        key._1,
        key._2,
        Map(
          "schemaVersion" -> SchemaVersion.toString,
          "payload" -> ujson.write(arr),
          "evidenceRef" -> ev
        ),
        1
      )

  def rank(metric: String, records: List[ResearcherMetricRecord], k: Int): List[RankedMetric] =
    records
      .flatMap(r => r.values.get(metric).map(r.researcherId -> _))
      .sortBy((id, v) => (-v, id.value))
      .take(k)
      .zipWithIndex
      .map { case ((id, v), i) => RankedMetric(i + 1, id, v) }

  private def parse(item: Item): Either[String, ujson.Value] =
    if !item.attrs.get("schemaVersion").contains(SchemaVersion.toString) then
      Left(s"unsupported metric artifact schemaVersion in ${item.sk}")
    else
      item.attrs
        .get("payload")
        .toRight(s"no payload in ${item.sk}")
        .flatMap(p =>
          scala.util.Try(ujson.read(p)).toEither.left.map(_ => s"malformed payload in ${item.sk}")
        )

  def decodeRecord(
      item: Item,
      r: ResearcherId,
      run: RunId,
      w: TimeWindow,
      mv: String
  ): Either[String, ResearcherMetricRecord] =
    for
      ev <- evidence(item)
      js <- parse(item)
      out <- scala.util
        .Try(
          ResearcherMetricRecord(
            r,
            run,
            w,
            mv,
            js("values").obj.toMap.map((k, v) => k -> v.num),
            js("labels").obj.toMap.map((k, v) => k -> v.str),
            ev
          )
        )
        .toEither
        .left
        .map(_ => s"malformed metric record in ${item.sk}")
    yield out

  /** A missing or empty `evidenceRef` is a decode failure, never an empty pointer. */
  def evidence(item: Item): Either[String, String] =
    item.attrs.get("evidenceRef").filter(_.nonEmpty).toRight(s"no evidenceRef in ${item.sk}")

  def decodeRanking(item: Item): Either[String, List[RankedMetric]] =
    parse(item).flatMap(js =>
      scala.util
        .Try(js.arr.toList.map(e => (e("id").str, e("value").num)))
        .toEither
        .left
        .map(_ => s"malformed ranking in ${item.sk}")
        .flatMap(es =>
          EitherOps.traverse(es.zipWithIndex) { case ((id, v), i) =>
            ResearcherId.parse(id).map(RankedMetric(i + 1, _, v))
          }
        )
    )

/** [[MetricReader]] over the ArtifactRegistry table (see [[MetricArtifacts]]). */
final class ArtifactRegistryMetricReader(kv: KeyValueStore) extends MetricReader:
  def get(
      researcherId: ResearcherId,
      runId: RunId,
      window: TimeWindow,
      metricVersion: String
  ): Either[String, Option[ResearcherMetricRecord]] =
    MetricArtifacts.recordKey(researcherId, runId, window, metricVersion).flatMap { (pk, sk) =>
      kv.get(Table.ArtifactRegistry, pk, sk) match
        case None => Right(None)
        case Some(it) =>
          MetricArtifacts.decodeRecord(it, researcherId, runId, window, metricVersion).map(Some(_))
    }

  def topK(
      metric: String,
      runId: RunId,
      window: TimeWindow,
      metricVersion: String,
      k: Int
  ): Either[String, MetricRanking] =
    for
      key <- MetricArtifacts.rankingKey(metric, runId, window, metricVersion)
      it <- kv
        .get(Table.ArtifactRegistry, key._1, key._2)
        .toRight(s"no ranking for $metric in this run")
      es <- MetricArtifacts.decodeRanking(it)
      ev <- MetricArtifacts.evidence(it)
    yield MetricRanking(
      runId,
      window,
      metricVersion,
      metric,
      es.take(math.max(1, math.min(k, MetricNames.MaxTopK))),
      ev
    )

/** In-memory [[MetricReader]]: same ordering, caps and errors as [[ArtifactRegistryMetricReader]].
  * An invalid `metricVersion` is `Left`; a (run, window, metricVersion) slice with no records
  * stands for "no ranking loaded" and `topK` returns `Left`, as the registry does for a missing
  * ranking item.
  */
final class InMemoryMetricReader(records: List[ResearcherMetricRecord]) extends MetricReader:
  private def slice(run: RunId, w: TimeWindow, mv: String) =
    records.filter(r => r.runId == run && r.window == w && r.metricVersion == mv)
  def get(
      researcherId: ResearcherId,
      runId: RunId,
      window: TimeWindow,
      metricVersion: String
  ): Either[String, Option[ResearcherMetricRecord]] =
    MetricArtifacts
      .recordKey(researcherId, runId, window, metricVersion)
      .map(_ => slice(runId, window, metricVersion).find(_.researcherId == researcherId))
  def topK(
      metric: String,
      runId: RunId,
      window: TimeWindow,
      metricVersion: String,
      k: Int
  ): Either[String, MetricRanking] =
    for
      _ <- MetricArtifacts.rankingKey(metric, runId, window, metricVersion)
      loaded = slice(runId, window, metricVersion)
      _ <- EitherOps.cond(loaded.nonEmpty, s"no ranking for $metric in this run")
      ev <- MetricArtifacts.evidenceRef(runId, s"rank:$metric")
    yield MetricRanking(
      runId,
      window,
      metricVersion,
      metric,
      MetricArtifacts.rank(
        metric,
        loaded,
        math.max(1, math.min(k, MetricNames.MaxTopK))
      ),
      ev
    )

// ---------------------------------------------------------------- researcher resolution port

/** One resolution candidate, with the stored match confidence and policy version when the
  * entity-resolution output carries them (`None` means not stored; callers must not invent one).
  */
final case class ResearcherCandidate(
    researcherId: ResearcherId,
    displayName: String,
    sourceIds: List[String],
    affiliations: List[String],
    /** Strongest coauthors by summed joint publications across every window, policy version and run
      * of the stored COAUTHORED_WITH edges (not filtered to one window), ties by ascending ID.
      */
    topCoauthorIds: List[ResearcherId],
    matchConfidence: Option[Double],
    policyVersion: Option[String]
)

trait ResearcherDirectory:
  /** Every candidate whose normalized name equals `normalizedName`, ascending by ID, at most
    * `limit` (clamped to 1..[[GraphQueryLimits.MaxLimit]]). Never picks one: ambiguity is the
    * caller's.
    */
  def candidates(normalizedName: String, limit: Int): Either[String, List[ResearcherCandidate]]

object ResearcherDirectory:
  /** The name normalization the directory keys on (core `StableHash.normalizeTextV2`). */
  def normalize(raw: String): String = StableHash.normalizeTextV2(raw)

/** [[ResearcherDirectory]] over graph Researcher nodes (`normalizedName`, `name`, `sourceIds`,
  * `matchConfidence`, `policyVersion` properties; AFFILIATED_WITH and COAUTHORED_WITH edges).
  */
final class GraphResearcherDirectory(
    reader: GraphReader,
    timeoutMs: Int = GraphQueryLimits.DefaultTimeoutMs
) extends ResearcherDirectory:
  import Rows.*
  def candidates(normalizedName: String, limit: Int): Either[String, List[ResearcherCandidate]] =
    reader
      .run(GraphQueryTemplate.ResearcherCandidatesByName(normalizedName, limit, timeoutMs))
      .flatMap(EitherOps.traverse(_) { r =>
        for
          id <- rid(r, "id")
          co <- EitherOps.traverse(list(r, "topCoauthorIds").distinct)(ResearcherId.parse)
          conf <- r.get("matchConfidence").filter(_.nonEmpty) match
            case None => Right(None)
            case Some(v) => v.toDoubleOption.toRight("matchConfidence is not a number").map(Some(_))
        yield ResearcherCandidate(
          id,
          r.getOrElse("displayName", ""),
          list(r, "sourceIds"),
          list(r, "affiliations").distinct.sorted,
          co.take(GraphQueryLimits.TopCoauthors),
          conf,
          r.get("policyVersion").filter(_.nonEmpty)
        )
      })

final class InMemoryResearcherDirectory(byName: Map[String, List[ResearcherCandidate]])
    extends ResearcherDirectory:
  def candidates(normalizedName: String, limit: Int): Either[String, List[ResearcherCandidate]] =
    if normalizedName.trim.isEmpty then Left("empty normalizedName")
    else if normalizedName.length > GraphQueryLimits.MaxParamChars then
      Left(s"normalizedName longer than ${GraphQueryLimits.MaxParamChars} chars")
    else
      Right(
        byName
          .getOrElse(normalizedName, Nil)
          .sortBy(_.researcherId.value)
          .take(GraphQueryLimits.limit(limit))
      )

// ---------------------------------------------------------------- audit write port

/** Opaque, versioned audit payload. `rag` owns the JSON schema; storage checks only that the
  * payload is a JSON object within the size cap, and never logs or echoes it.
  */
final case class AuditRecord(
    sessionId: String,
    turn: Int,
    schemaVersion: String,
    payloadJson: String
)

enum AuditOutcome:
  case Written, AlreadyRecorded

trait AuditSink:
  /** Append-only: an identical record is `AlreadyRecorded`; a different record at the same key is
    * `Left` (never overwritten).
    */
  def put(record: AuditRecord): Either[String, AuditOutcome]

object AuditSink:
  /** DynamoDB items are at most 400 KB; leave room for keys and attributes. */
  val MaxPayloadBytes: Int = 300000
  private val Version = "^[a-z0-9][a-z0-9._-]*$".r

  def validate(r: AuditRecord): Either[String, Array[Byte]] =
    val bytes = r.payloadJson.getBytes("UTF-8")
    for
      _ <- EitherOps.cond(Version.matches(r.schemaVersion), "invalid audit schemaVersion")
      _ <- EitherOps.cond(bytes.length <= MaxPayloadBytes, s"audit payload > $MaxPayloadBytes B")
      js <- scala.util.Try(ujson.read(r.payloadJson)).toEither.left.map(_ => "payload not JSON")
      _ <- EitherOps.cond(js.objOpt.isDefined, "payload is not a JSON object")
    yield bytes

/** [[AuditSink]] in the existing QuerySession table, next to the session's turn rows: `PK =
  * SESSION#<sessionId>`, `SK = AUDIT#<turn %06d>` (see [[TableKeys.audit]]). Conditional put
  * `NotExists`; attributes `kind=audit`, `schemaVersion`, `payload`, `payloadSha256`.
  */
final class KeyValueAuditSink(kv: KeyValueStore) extends AuditSink:
  def put(record: AuditRecord): Either[String, AuditOutcome] =
    for
      bytes <- AuditSink.validate(record)
      key <- TableKeys.audit(record.sessionId, record.turn)
      sha = ContentHash.of(bytes)
      (pk, sk) = key
      item = Item(
        pk,
        sk,
        Map(
          "kind" -> "audit",
          "schemaVersion" -> record.schemaVersion,
          "payload" -> record.payloadJson,
          "payloadSha256" -> sha
        ),
        1
      )
      out <- kv.put(Table.QuerySession, item, Condition.NotExists) match
        case Right(()) => Right(AuditOutcome.Written)
        case Left(err) =>
          scala.util.Try(kv.get(Table.QuerySession, pk, sk)).toEither match
            case Left(_) =>
              Left(s"audit put failed for $pk/$sk and the existing item is unreadable")
            case Right(Some(cur))
                if cur.attrs.get("payloadSha256").contains(sha) &&
                  cur.attrs.get("schemaVersion").contains(record.schemaVersion) =>
              Right(AuditOutcome.AlreadyRecorded)
            case Right(Some(_)) =>
              Left(s"audit record $pk/$sk exists with different content; not overwritten")
            case Right(None) => Left(s"audit put failed for $pk/$sk: $err")
    yield out
