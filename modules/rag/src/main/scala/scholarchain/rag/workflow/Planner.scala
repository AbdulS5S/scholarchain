package scholarchain.rag.workflow

import scholarchain.core.{TimeWindow}
import scholarchain.storage.GraphQueryLimits

/** Model-facing port. Implementations live outside `rag` (wired by `services`); tests use scripted
  * fakes. Requests never ask for, and responses are never stored with, reasoning text.
  */
trait LlmClient:
  def complete(req: LlmRequest): Either[String, LlmResponse]

final case class LlmRequest(prompt: PromptRef, text: String, maxOutputTokens: Int)
final case class LlmResponse(
    text: String,
    modelVersion: String,
    inputTokens: Option[Int],
    outputTokens: Option[Int]
)

final case class TokenUsage(input: Option[Int], output: Option[Int]):
  def +(o: TokenUsage): TokenUsage =
    def add(a: Option[Int], b: Option[Int]) = (a, b) match
      case (Some(x), Some(y)) => Some(x + y)
      case (x, None) => x
      case (None, y) => y
    TokenUsage(add(input, o.input), add(output, o.output))
object TokenUsage:
  val None0: TokenUsage = TokenUsage(None, None)

/** Bounded retry of malformed structured output: at most `maxRetries` retries after the first
  * attempt (so `maxRetries + 1` calls), then fail closed.
  */
final case class RetryPolicy(maxRetries: Int = 2):
  require(maxRetries >= 0 && maxRetries <= 5, "maxRetries in 0..5")

private[workflow] object Structured:
  final case class Outcome[A](
      value: Either[String, A],
      attempts: Int,
      model: Option[String],
      tokens: TokenUsage
  )

  /** Calls the model until `parse` accepts the output or the retry budget is spent. The retry note
    * carries only the validation error (which never echoes the output).
    */
  def run[A](
      llm: LlmClient,
      prompt: PromptRef,
      text: String,
      maxOutputTokens: Int,
      policy: RetryPolicy
  )(parse: String => Either[String, A]): Outcome[A] =
    @annotation.tailrec
    def loop(n: Int, note: Option[String], model: Option[String], t: TokenUsage): Outcome[A] =
      val body = note.fold(text)(e =>
        text + "\n\nYour previous output was rejected: " + e +
          ". Return only one JSON object that matches the schema."
      )
      val (res, m, t2) = llm.complete(LlmRequest(prompt, body, maxOutputTokens)) match
        case Left(_) => (Left("model call failed"), model, t)
        case Right(r) =>
          (parse(r.text), Some(r.modelVersion), t + TokenUsage(r.inputTokens, r.outputTokens))
      res match
        case Right(a) => Outcome(Right(a), n, m, t2)
        case Left(e) if n > policy.maxRetries =>
          Outcome(Left(s"structured output invalid after $n attempts: $e"), n, m, t2)
        case Left(e) => loop(n + 1, Some(e), m, t2)
    loop(1, None, None, TokenUsage.None0)

final case class PlannerResult(
    plan: QueryPlan,
    planner: String,
    prompt: Option[PromptRef],
    model: Option[String],
    attempts: Int,
    tokens: TokenUsage
)

trait Planner:
  def plan(question: String): Either[String, PlannerResult]

object Planner:
  val MaxQuestionChars: Int = 1000

  def checkQuestion(q: String): Either[String, String] =
    val t = q.trim
    if t.isEmpty then Left("empty question")
    else if t.length > MaxQuestionChars then Left(s"question longer than $MaxQuestionChars chars")
    else Right(t)

/** Model-backed planner: the question goes into the `collab-planner` prompt inside an untrusted
  * block; the output must parse as `query-plan.v2` ([[QueryPlan.fromJson]]); malformed output is
  * retried under `policy`, then the planner fails closed.
  */
final class LlmPlanner(llm: LlmClient, policy: RetryPolicy = RetryPolicy()) extends Planner:
  private val prompt = Prompts.Planner
  def plan(question: String): Either[String, PlannerResult] =
    Planner.checkQuestion(question).flatMap { q =>
      val text = Prompts.render(prompt, Map("QUESTION" -> Untrusted.block("QUESTION", q, 1000)))
      val out = Structured.run(llm, prompt.ref, text, 512, policy)(QueryPlan.fromJson)
      out.value
        .map(p => PlannerResult(p, "llm", Some(prompt.ref), out.model, out.attempts, out.tokens))
    }

/** Deterministic rule-based planner (`rule-planner.v2`) for tests and benchmarks. It only fills
  * typed slots; the slots then pass the same [[QueryPlan.validate]] as model output.
  */
object RuleBasedPlanner extends Planner:
  val Version: String = "rule-planner.v2"
  import PlanOperation.*

  private val Term =
    """(?=\s+(?:in|from|during|within|for|since|at|over|between|versus|vs)\b|[?.,;!]|$)"""
  private val InstTerm =
    """(?=\s+(?:in|from|during|within|since|over|between|versus|vs|and)\b|\s*"|[?.,;!]|$)"""
  private val Years =
    """(?i)(?:\b(?:from|between)\s+)?\b(\d{4})\s*(?:-|–|to|and|through)\s*(\d{4})\b""".r
  private val Quoted = "\"([^\"]{1,256})\"".r
  private val Between = ("""(?i)\bbetween\s+(.+?)\s+and\s+(.+?)""" + Term).r
  private val Of = ("""(?i)\b(?:co-?authors|collaborators|community|communities|component|""" +
    """team size|teams?|metrics|profile)\s+(?:of|for|containing)\s+(.+?)""" + Term).r
  private val Inst =
    ("""\bat\s+(?:the\s+)?([A-Z][\w&'.-]*(?:\s+(?:(?:of|for|the|and)\s+)?[A-Z][\w&'.-]*)*)""" + InstTerm).r
  private val Venue =
    ("""(?i)\b(?:published\s+in|appearing\s+in|venue)\s+(?:the\s+)?(.+?)""" + Term).r
  private val Topic = ("""(?i)\b(?:topic|working on|work on|research on|about)\s+(.+?)""" + Term).r
  private val TopK = """(?i)\btop\s+(\d{1,2})\b""".r
  private val Hops = """(?i)\bwithin\s+(\d{1,2})\s+hops?\b""".r
  private val Capitalized = """\b([A-Z][a-z'-]+(?:\s+[A-Z][a-z'-]+)+)\b""".r

  private def has(t: String, ws: String*) = ws.exists(t.contains)

  def plan(question: String): Either[String, PlannerResult] =
    Planner.checkQuestion(question).flatMap { q =>
      val windows =
        Years.findAllMatchIn(q).map(m => TimeWindow(m.group(1).toInt, m.group(2).toInt)).toList
      val noYears = Years.replaceAllIn(q, " ")
      val instMatch = Inst.findFirstMatchIn(noYears)
      val institution = instMatch.map(_.group(1).trim)
      // Text right before " at <institution>", used to bind the institution to one name only.
      val beforeInst =
        instMatch.fold("")(m => noYears.substring(0, m.start).replaceAll("[\"\\s]+$", ""))
      val noInstOnly = Inst.replaceAllIn(noYears, " ")
      val venue = Venue.findFirstMatchIn(noInstOnly).map(_.group(1).trim)
      val noInst = Venue.replaceAllIn(noInstOnly, " ")
      val topic =
        Topic.findFirstMatchIn(noInst).map(_.group(1).trim.stripPrefix("\"").stripSuffix("\""))
      val t = noInst.toLowerCase(java.util.Locale.ROOT)
      val quoted = Quoted.findAllMatchIn(q).map(_.group(1).trim).toList
      def split(s: String) = s.split("\\s+and\\s+|,\\s*").toList.map(_.trim).filter(_.nonEmpty)
      val names =
        if quoted.nonEmpty then quoted
        else
          Between
            .findFirstMatchIn(noInst)
            .map(m => List(m.group(1).trim, m.group(2).trim))
            .orElse(Of.findFirstMatchIn(noInst).map(m => split(m.group(1))))
            .getOrElse(
              Capitalized.findAllMatchIn(noInst).map(_.group(1)).toList.flatMap(stripStop)
            )
      val bridge = has(t, "bridge", "broker", "connect different communities")
      val ranking: Option[RankingMetric] =
        if bridge then
          Some(
            if has(t, "cross-community", "cross community") then RankingMetric.BridgeCrossCommunity
            else RankingMetric.BridgeParticipation
          )
        else if has(t, "distinct coauthor", "most coauthors", "most collaborators", "broadest")
        then Some(RankingMetric.DistinctCoauthors)
        else if has(t, "strongest repeated", "most repeated", "strongest collaboration", "intens")
        then Some(RankingMetric.CollaborationIntensity)
        else if has(t, "average team") then Some(RankingMetric.AverageTeamSize)
        else if has(t, "largest team", "biggest team", "team size", "largest paper team") then
          Some(RankingMetric.MaxTeamSize)
        else if has(t, "most publications", "most papers", "most prolific") then
          Some(RankingMetric.PublicationCount)
        else if has(t, "highest degree", "most connected") then Some(RankingMetric.Degree)
        else if has(t, "coreness", "most central core") then Some(RankingMetric.Coreness)
        else None
      val temporal = windows.size >= 2 || has(t, "changed", "over time")
      val ops = List(
        Option.when(has(t, "shortest path", "path between", "path from", "connected to"))(
          ShortestPath
        ),
        Option.when(has(t, "coauthors of", "co-authors of", "collaborators of", "worked with"))(
          DirectCoauthors
        ),
        Option.when(t.contains("component"))(ComponentLookup),
        Option.when(t.contains("communit") && !bridge)(CommunityComparison),
        Option.when(bridge)(BridgeRanking),
        Option.when(
          ranking.exists(r => r == RankingMetric.MaxTeamSize || r == RankingMetric.AverageTeamSize)
        )(MaxTeamSize),
        Option.when(
          ranking.isDefined && !bridge && !ranking.exists(r =>
            r == RankingMetric.MaxTeamSize || r == RankingMetric.AverageTeamSize
          ) && names.isEmpty
        )(ResearcherRanking),
        Option.when(temporal && names.nonEmpty)(TemporalComparison),
        Option.when(topic.isDefined)(TopicFilter),
        Option.when(institution.isDefined)(InstitutionFilter),
        Option.when(has(t, "explain", "why", "describe", "what does", "what do", "summar"))(
          SemanticExplanation
        )
      ).flatten
      val namesUsed =
        if ops.exists(PlanAllowlist.names.contains) then names.take(QueryPlan.MaxNames) else Nil
      val opsFinal = if ops.isEmpty then Nil else ops
      val p = QueryPlan(
        operations = opsFinal,
        names = namesUsed,
        window = windows.headOption,
        compareWindow = windows.lift(1),
        topic = topic,
        venue = venue,
        institution = institution,
        rankingMetric = ranking,
        k = TopK
          .findFirstMatchIn(t)
          .map(_.group(1).toInt)
          .map(k => math.max(1, math.min(k, QueryPlan.MaxK))),
        maxDepth = Hops.findFirstMatchIn(t).map(_.group(1).toInt).map(GraphQueryLimits.depth),
        // Bound to the single name, or to the name the institution directly follows; else unbound.
        institutionOf = institution.flatMap(_ =>
          if namesUsed.size == 1 then namesUsed.headOption
          else namesUsed.find(n => beforeInst.endsWith(n))
        )
      )
      QueryPlan
        .validate(p)
        .left
        .map(e => if opsFinal.isEmpty then "no allowlisted operation matched the question" else e)
        .map(PlannerResult(_, Version, None, None, 1, TokenUsage.None0))
    }

  private val StopWords = Set("Who", "What", "Which", "How", "Show", "List", "Compare", "Explain")
  private def stripStop(s: String): Option[String] =
    val ws = s.split("\\s+").toList.dropWhile(StopWords.contains)
    Option.when(ws.size >= 2)(ws.mkString(" "))
