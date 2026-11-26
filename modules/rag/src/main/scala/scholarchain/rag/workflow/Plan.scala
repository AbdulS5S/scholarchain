package scholarchain.rag.workflow

import scholarchain.core.{TimeWindow}
import scholarchain.storage.{CypherTexts, GraphQueryLimits, MetricNames, VectorIndex}

/** Closed set of operations a [[QueryPlan]] may request. Wire names are the `query-plan.v2` enum.
  */
enum PlanOperation(val wire: String):
  case ResearcherRanking extends PlanOperation("RESEARCHER_RANKING")
  case MaxTeamSize extends PlanOperation("MAX_TEAM_SIZE")
  case DirectCoauthors extends PlanOperation("DIRECT_COAUTHORS")
  case ShortestPath extends PlanOperation("SHORTEST_PATH")
  case ComponentLookup extends PlanOperation("COMPONENT_LOOKUP")
  case CommunityComparison extends PlanOperation("COMMUNITY_COMPARISON")
  case BridgeRanking extends PlanOperation("BRIDGE_RANKING")
  case TemporalComparison extends PlanOperation("TEMPORAL_COMPARISON")
  case TopicFilter extends PlanOperation("TOPIC_FILTER")
  case InstitutionFilter extends PlanOperation("INSTITUTION_FILTER")
  case SemanticExplanation extends PlanOperation("SEMANTIC_EXPLANATION")

object PlanOperation:
  def fromWire(s: String): Option[PlanOperation] = values.find(_.wire == s)

/** Ranking metrics, each bound to one stored Spark metric column. There is no composite score:
  * every ranking is a single stored metric, so components, weights and normalization never arise.
  *
  *   - `DistinctCoauthors`: C_r = `distinctCoauthorCount` (collaboration breadth).
  *   - `CollaborationIntensity`: W_r = `weightedDegree`, the sum of `jointPublicationCount` over
  *     the researcher's coauthor edges (strongest repeated collaboration, researcher level). The
  *     per-pair measure is the edge `jointPublicationCount`, used for path and edge claims.
  *   - `MaxTeamSize` / `AverageTeamSize`: `maximumCoauthorsOnOnePaper` /
  *     `averageCoauthorsPerPaper`.
  *   - `BridgeParticipation`: `participationCoefficient` (default bridge metric);
  *     `BridgeCrossCommunity`: `crossCommunityDegree` (count of edges into other communities).
  *   - `Degree` (direct connectivity), `PublicationCount`, `Coreness`.
  */
enum RankingMetric(val wire: String, val metric: String):
  case DistinctCoauthors extends RankingMetric("DISTINCT_COAUTHORS", "distinctCoauthorCount")
  case CollaborationIntensity extends RankingMetric("COLLABORATION_INTENSITY", "weightedDegree")
  case MaxTeamSize extends RankingMetric("MAX_TEAM_SIZE", "maximumCoauthorsOnOnePaper")
  case AverageTeamSize extends RankingMetric("AVERAGE_TEAM_SIZE", "averageCoauthorsPerPaper")
  case BridgeParticipation extends RankingMetric("BRIDGE_PARTICIPATION", "participationCoefficient")
  case BridgeCrossCommunity extends RankingMetric("BRIDGE_CROSS_COMMUNITY", "crossCommunityDegree")
  case Degree extends RankingMetric("DEGREE", "degree")
  case PublicationCount extends RankingMetric("PUBLICATION_COUNT", "publicationCount")
  case Coreness extends RankingMetric("CORENESS", "coreness")

object RankingMetric:
  def fromWire(s: String): Option[RankingMetric] = values.find(_.wire == s)
  val bridge: Set[RankingMetric] = Set(BridgeParticipation, BridgeCrossCommunity)

/** One read the workflow may perform. Accesses are derived from operations by [[PlanAllowlist]]
  * only; no plan field and no user text can add one.
  */
enum DataAccess:
  case Graph(kind: CypherTexts.Kind)
  case MetricGet
  case MetricTopK
  case Directory
  case Vector(index: VectorIndex)

object PlanAllowlist:
  import PlanOperation.*
  import CypherTexts.Kind
  private val resolve = List(DataAccess.Directory)
  val access: Map[PlanOperation, List[DataAccess]] = Map(
    ResearcherRanking -> List(DataAccess.MetricTopK),
    MaxTeamSize -> (resolve ++ List(DataAccess.MetricGet, DataAccess.MetricTopK)),
    DirectCoauthors -> (resolve ++ List(DataAccess.Graph(Kind.CoauthorsOf), DataAccess.MetricGet)),
    ShortestPath -> (resolve ++ List(DataAccess.Graph(Kind.ShortestPath))),
    ComponentLookup -> (resolve ++ List(DataAccess.Graph(Kind.ComponentOf))),
    CommunityComparison -> (resolve ++ List(
      DataAccess.Graph(Kind.CommunityOf),
      DataAccess.Graph(Kind.CommunityMembers),
      DataAccess.Graph(Kind.CrossCommunityEdges),
      DataAccess.MetricGet
    )),
    BridgeRanking -> List(DataAccess.MetricTopK, DataAccess.MetricGet),
    TemporalComparison -> (resolve ++ List(DataAccess.MetricGet)),
    TopicFilter -> List(DataAccess.Vector(VectorIndex.TopicInstitutionSummary)),
    InstitutionFilter -> List(DataAccess.Vector(VectorIndex.TopicInstitutionSummary)),
    SemanticExplanation -> List(
      DataAccess.Vector(VectorIndex.ResearcherProfile),
      DataAccess.Vector(VectorIndex.CollaborationCommunity),
      DataAccess.Vector(VectorIndex.PaperAbstract),
      DataAccess.Vector(VectorIndex.CollaborationPath),
      DataAccess.Vector(VectorIndex.TopicInstitutionSummary)
    )
  )
  def of(ops: List[PlanOperation]): List[DataAccess] = ops.flatMap(access).distinct

  /** Operations that need named researchers, and how many (min, max). */
  val names: Map[PlanOperation, (Int, Int)] = Map(
    MaxTeamSize -> (0, 4),
    DirectCoauthors -> (1, 1),
    ShortestPath -> (2, 2),
    ComponentLookup -> (1, 2),
    CommunityComparison -> (1, 2),
    TemporalComparison -> (1, 1)
  )

/** Typed query plan (`query-plan.v2`). Holds slots only; it never holds query text. */
final case class QueryPlan(
    operations: List[PlanOperation],
    names: List[String],
    window: Option[TimeWindow],
    compareWindow: Option[TimeWindow],
    topic: Option[String],
    venue: Option[String],
    institution: Option[String],
    rankingMetric: Option[RankingMetric],
    k: Option[Int],
    maxDepth: Option[Int],
    institutionOf: Option[String] = None
):
  def accesses: List[DataAccess] = PlanAllowlist.of(operations)
  def has(op: PlanOperation): Boolean = operations.contains(op)

object QueryPlan:
  val SchemaVersion: String = "query-plan.v2"
  val MaxNames: Int = 4
  val MaxK: Int = 20
  val MaxSlotChars: Int = GraphQueryLimits.MaxParamChars
  val Keys: List[String] = List(
    "schema",
    "operations",
    "names",
    "window",
    "compareWindow",
    "topic",
    "venue",
    "institution",
    "rankingMetric",
    "k",
    "maxDepth",
    "institutionOf"
  )

  private def slot(what: String, s: String): Either[String, String] =
    val t = s.trim
    if t.isEmpty then Left(s"empty $what")
    else if t.length > MaxSlotChars then Left(s"$what longer than $MaxSlotChars chars")
    else if t.exists(c => Character.isISOControl(c)) then Left(s"$what has control characters")
    else Right(t)

  private def win(w: TimeWindow): Either[String, TimeWindow] =
    if w.startYear < 1900 || w.endYear > 2100 || w.startYear > w.endYear then
      Left("invalid time window")
    else Right(w)

  /** Structural and semantic validation shared by every planner. */
  def validate(p: QueryPlan): Either[String, QueryPlan] =
    for
      _ <- Either.cond(p.operations.nonEmpty, (), "plan has no operations")
      _ <- Either.cond(p.operations.distinct == p.operations, (), "duplicate operations")
      _ <- Either.cond(p.names.size <= MaxNames, (), s"more than $MaxNames names")
      names <- traverse(p.names)(slot("name", _))
      topic <- opt(p.topic)(slot("topic", _))
      venue <- opt(p.venue)(slot("venue", _))
      inst <- opt(p.institution)(slot("institution", _))
      _ <- opt(p.window)(win)
      cw <- opt(p.compareWindow)(win)
      _ <- Either.cond(p.k.forall(k => k >= 1 && k <= MaxK), (), s"k outside 1..$MaxK")
      _ <- Either.cond(
        p.maxDepth.forall(d => d >= 1 && d <= GraphQueryLimits.MaxDepth),
        (),
        s"maxDepth outside 1..${GraphQueryLimits.MaxDepth}"
      )
      _ <- Either.cond(
        !p.has(PlanOperation.TemporalComparison) || cw.isDefined,
        (),
        "temporal comparison needs compareWindow"
      )
      _ <- Either.cond(
        !p.has(PlanOperation.TopicFilter) || topic.isDefined,
        (),
        "topic filter needs topic"
      )
      _ <- Either.cond(
        !p.has(PlanOperation.InstitutionFilter) || inst.isDefined,
        (),
        "institution filter needs institution"
      )
      _ <- traverse(p.operations.flatMap(o => PlanAllowlist.names.get(o).map(o -> _))) {
        case (o, (lo, hi)) =>
          Either.cond(
            names.size >= lo && names.size <= hi,
            (),
            s"${o.wire} needs $lo..$hi names, got ${names.size}"
          )
      }
      _ <- Either.cond(
        p.rankingMetric.forall(m => MetricNames.Numeric.contains(m.metric)),
        (),
        "ranking metric not allowlisted"
      )
      instOf <- opt(p.institutionOf)(slot("institutionOf", _))
      _ <- Either.cond(
        instOf.forall(n => inst.isDefined && names.contains(n)),
        (),
        "institutionOf must name one of the plan's names and needs an institution"
      )
      _ <- Either.cond(
        names.isEmpty || PlanAllowlist.of(p.operations).contains(DataAccess.Directory),
        (),
        "names are given but no operation resolves researchers"
      )
    yield p.copy(
      names = names,
      topic = topic,
      venue = venue,
      institution = inst,
      institutionOf = instOf
    )

  private[workflow] def traverse[A, B](xs: List[A])(f: A => Either[String, B]) =
    xs.foldRight[Either[String, List[B]]](Right(Nil))((x, acc) =>
      f(x).flatMap(b => acc.map(b :: _))
    )
  private def opt[A, B](o: Option[A])(f: A => Either[String, B]): Either[String, Option[B]] =
    o.fold[Either[String, Option[B]]](Right(None))(a => f(a).map(Some(_)))

  // ---------------------------------------------------------------- JSON codec (strict)

  def toJson(p: QueryPlan): ujson.Obj =
    def w(o: Option[TimeWindow]) =
      o.fold[ujson.Value](ujson.Null)(t => ujson.Obj("start" -> t.startYear, "end" -> t.endYear))
    def s(o: Option[String]) = o.fold[ujson.Value](ujson.Null)(ujson.Str(_))
    def i(o: Option[Int]) = o.fold[ujson.Value](ujson.Null)(ujson.Num(_))
    ujson.Obj(
      "schema" -> SchemaVersion,
      "operations" -> ujson.Arr.from(p.operations.map(o => ujson.Str(o.wire))),
      "names" -> ujson.Arr.from(p.names.map(ujson.Str(_))),
      "window" -> w(p.window),
      "compareWindow" -> w(p.compareWindow),
      "topic" -> s(p.topic),
      "venue" -> s(p.venue),
      "institution" -> s(p.institution),
      "rankingMetric" -> p.rankingMetric.fold[ujson.Value](ujson.Null)(m => ujson.Str(m.wire)),
      "k" -> i(p.k),
      "maxDepth" -> i(p.maxDepth),
      "institutionOf" -> s(p.institutionOf)
    )

  /** Parses and validates model output against `query-plan.v2`: exactly the declared keys, typed
    * values, closed enums, then [[validate]]. Error messages never echo the input.
    */
  def fromJson(text: String): Either[String, QueryPlan] =
    for
      js <- scala.util.Try(ujson.read(text)).toEither.left.map(_ => "plan is not JSON")
      obj <- js.objOpt.toRight("plan is not a JSON object")
      _ <- Either.cond(obj.keySet.subsetOf(Keys.toSet), (), "plan has undeclared keys")
      _ <- Either.cond(Keys.forall(obj.contains), (), "plan is missing required keys")
      _ <- Either.cond(obj("schema").strOpt.contains(SchemaVersion), (), "wrong plan schema")
      opsRaw <- strs(obj("operations"), "operations")
      ops <- traverse(opsRaw)(o => PlanOperation.fromWire(o).toRight("unknown operation"))
      names <- strs(obj("names"), "names")
      w <- winJ(obj("window"))
      cw <- winJ(obj("compareWindow"))
      topic <- optStr(obj("topic"), "topic")
      venue <- optStr(obj("venue"), "venue")
      inst <- optStr(obj("institution"), "institution")
      rmRaw <- optStr(obj("rankingMetric"), "rankingMetric")
      rm <- opt(rmRaw)(r => RankingMetric.fromWire(r).toRight("unknown ranking metric"))
      k <- optInt(obj("k"), "k")
      d <- optInt(obj("maxDepth"), "maxDepth")
      instOf <- optStr(obj("institutionOf"), "institutionOf")
      plan <- validate(QueryPlan(ops, names, w, cw, topic, venue, inst, rm, k, d, instOf))
    yield plan

  private def strs(v: ujson.Value, what: String): Either[String, List[String]] =
    v.arrOpt
      .toRight(s"$what is not an array")
      .flatMap(a => traverse(a.toList)(_.strOpt.toRight(s"$what has a non-string")))
  private def optStr(v: ujson.Value, what: String): Either[String, Option[String]] =
    if v.isNull then Right(None) else v.strOpt.map(Some(_)).toRight(s"$what is not a string")
  private def optInt(v: ujson.Value, what: String): Either[String, Option[Int]] =
    if v.isNull then Right(None)
    else
      v.numOpt
        .filter(n => n.isWhole && math.abs(n) < 1e6)
        .map(n => Some(n.toInt))
        .toRight(s"$what is not an integer")
  private def winJ(v: ujson.Value): Either[String, Option[TimeWindow]] =
    if v.isNull then Right(None)
    else
      for
        o <- v.objOpt.toRight("window is not an object")
        _ <- Either.cond(o.keySet == Set("start", "end"), (), "window keys must be start, end")
        s <- optInt(o("start"), "window.start").flatMap(_.toRight("window.start is null"))
        e <- optInt(o("end"), "window.end").flatMap(_.toRight("window.end is null"))
      yield Some(TimeWindow(s, e))
