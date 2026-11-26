package scholarchain.rag.workflow

import scholarchain.core.{EvidenceId, TimeWindow}
import scholarchain.rag.semantic.Fmt

enum ClaimKind(val wire: String):
  case Identity extends ClaimKind("IDENTITY")
  case Count extends ClaimKind("COUNT")
  case TeamSize extends ClaimKind("TEAM_SIZE")
  case PathHop extends ClaimKind("PATH_HOP")
  case Community extends ClaimKind("COMMUNITY")
  case Bridge extends ClaimKind("BRIDGE")
  case TimeWindowClaim extends ClaimKind("TIME_WINDOW")
  case Title extends ClaimKind("TITLE")
  case Descriptive extends ClaimKind("DESCRIPTIVE")
object ClaimKind:
  def fromWire(s: String): Option[ClaimKind] = values.find(_.wire == s)

/** Typed answer claim (`answer-claims.v5`). `evidenceIds` are kept as raw strings so that a
  * malformed or invented id from a model is visible to verification instead of being dropped.
  */
final case class AnswerClaim(
    id: String,
    kind: ClaimKind,
    text: String,
    subjects: List[String],
    attribute: Option[String],
    value: Option[String],
    window: Option[TimeWindow],
    evidenceIds: List[String]
)

final case class AnswerDraft(
    claims: List[AnswerClaim],
    uncertainty: List[String],
    synthesizer: String,
    prompt: Option[PromptRef],
    model: Option[String],
    attempts: Int,
    tokens: TokenUsage,
    promptTokensEstimate: Option[Int],
    contextTruncated: Boolean,
    fallbackReason: Option[String]
)

trait Synthesizer:
  def synthesize(plan: QueryPlan, bundle: EvidenceBundle, budget: TokenBudget): AnswerDraft

/** Closed set of uncertainty reasons a model may state (`answer-claims.v5`). Only the fixed
  * sentence reaches the answer, never model text.
  */
enum UncertaintyCode(val wire: String, val sentence: String):
  case MissingEvidence
      extends UncertaintyCode("MISSING_EVIDENCE", "some requested evidence is not in the bundle")
  case AmbiguousIdentity
      extends UncertaintyCode("AMBIGUOUS_IDENTITY", "a researcher identity is not certain")
  case TruncatedResults
      extends UncertaintyCode("TRUNCATED_RESULTS", "a result list was truncated at its limit")
  case NotWindowScoped
      extends UncertaintyCode("NOT_WINDOW_SCOPED", "some evidence is not scoped to the time window")
  case SemanticOnly
      extends UncertaintyCode("SEMANTIC_ONLY", "some statements rest on descriptive context only")
  case LowConfidence extends UncertaintyCode("LOW_CONFIDENCE", "a stored match confidence is low")
object UncertaintyCode:
  def fromWire(s: String): Option[UncertaintyCode] = values.find(_.wire == s)

object AnswerClaims:
  val SchemaVersion: String = "answer-claims.v5"

  /** `answer-claims.v5`: a cited id is a core scheme-v2 graph or semantic evidence id. v1 source
    * ids and the removed rag-local `ev:g:` / `ev:s:` ids are rejected.
    */
  def wellFormedId(s: String): Boolean =
    EvidenceId.parse(s).toOption.exists(id => id.isGraph || id.isSemantic)
  val MaxEvidenceIds: Int = 12
  val MaxClaims: Int = 60
  val MaxClaimChars: Int = 600
  private val ClaimKeys =
    Set("kind", "text", "subjects", "attribute", "value", "window", "evidenceIds")

  /** Strict parse of model output against `answer-claims.v5`. Unknown keys (for example a reasoning
    * field) are rejected, so no chain-of-thought can enter the answer or the audit.
    */
  def fromJson(text: String): Either[String, (List[AnswerClaim], List[String])] =
    def strs(v: ujson.Value, what: String) =
      v.arrOpt
        .toRight(s"$what is not an array")
        .flatMap(a => QueryPlan.traverse(a.toList)(_.strOpt.toRight(s"$what has a non-string")))
    def optStr(v: ujson.Value) =
      if v.isNull then Right(None) else v.strOpt.map(Some(_)).toRight("not a string")
    def win(v: ujson.Value): Either[String, Option[TimeWindow]] =
      if v.isNull then Right(None)
      else
        v.objOpt
          .filter(_.keySet == Set("start", "end"))
          .flatMap(o =>
            for
              s <- o("start").numOpt.filter(_.isWhole)
              e <- o("end").numOpt.filter(_.isWhole)
            yield TimeWindow(s.toInt, e.toInt)
          )
          .map(Some(_))
          .toRight("window must be {start, end}")
    for
      js <- scala.util.Try(ujson.read(text)).toEither.left.map(_ => "answer is not JSON")
      obj <- js.objOpt.toRight("answer is not a JSON object")
      _ <- Either.cond(
        obj.keySet == Set("schema", "claims", "uncertainty"),
        (),
        "answer keys must be schema, claims, uncertainty"
      )
      _ <- Either.cond(obj("schema").strOpt.contains(SchemaVersion), (), "wrong answer schema")
      arr <- obj("claims").arrOpt.toRight("claims is not an array")
      _ <- Either.cond(arr.size <= MaxClaims, (), s"more than $MaxClaims claims")
      uncRaw <- strs(obj("uncertainty"), "uncertainty")
      unc <- QueryPlan.traverse(uncRaw)(u =>
        UncertaintyCode.fromWire(u).toRight("uncertainty must use the closed reason codes")
      )
      claims <- QueryPlan.traverse(arr.toList.zipWithIndex) { (c, i) =>
        for
          o <- c.objOpt.toRight("claim is not an object")
          _ <- Either.cond(o.keySet == ClaimKeys, (), "claim keys do not match the schema")
          kind <- o("kind").strOpt.flatMap(ClaimKind.fromWire).toRight("unknown claim kind")
          // v4: no claim text is used; rag renders every displayed string.
          t <-
            if o("text").isNull || o("text").strOpt.isDefined then Right("")
            else Left("claim text must be a string or null")
          subj <- strs(o("subjects"), "subjects")
          attr <- optStr(o("attribute"))
          value <- optStr(o("value"))
          w <- win(o("window"))
          ev <- strs(o("evidenceIds"), "evidenceIds")
          _ <- Either.cond(
            ev.nonEmpty && ev.size <= MaxEvidenceIds && ev.forall(AnswerClaims.wellFormedId),
            (),
            s"evidenceIds must be 1..$MaxEvidenceIds well-formed evidence ids"
          )
        yield AnswerClaim(
          s"c${i + 1}",
          kind,
          t,
          subj,
          attr,
          value,
          w,
          ev
        )
      }
    yield (claims, unc.distinct.map(_.sentence))

/** Metric-name families used for claim kinds and for kind/attribute checks in verification. */
object MetricFamilies:
  val Team: Set[String] = Set("maximumCoauthorsOnOnePaper", "averageCoauthorsPerPaper")
  val Bridge: Set[String] =
    Set("participationCoefficient", "crossCommunityDegree", "adjacentForeignCommunities")
  val Count: Set[String] = Set(
    "distinctCoauthorCount",
    "publicationCount",
    "totalCoauthorOccurrences",
    "weightedDegree",
    "degree",
    "coreness",
    "componentSize",
    "communitySize",
    "returned_coauthor_count",
    "returned_member_count",
    "path_length_hops",
    "shared_works",
    "component_size",
    "community_size"
  )
  val Edge: Set[String] = Set(
    "edge_weight",
    "shared_works",
    "supporting_work_ids",
    "from_id",
    "to_id",
    "coauthor_id",
    "edge_id",
    "first_year",
    "last_year",
    "hop_index"
  )
  val Group: Set[String] = Set(
    "community_id",
    "community_size",
    "component_id",
    "component_size",
    "coreness",
    "other_community_id",
    "member_id",
    "returned_member_count"
  )
  val Identity: Set[String] =
    Set("display_name", "researcher_id", "source_ids", "affiliations", "match_confidence")
  def base(attr: String): String = attr.stripSuffix("_rank")
  def kindOf(metric: String): ClaimKind =
    if Team.contains(metric) then ClaimKind.TeamSize
    else if Bridge.contains(metric) then ClaimKind.Bridge
    else ClaimKind.Count

/** Fixed methodology notes (definitions, not claims about data). */
object MethodNotes:
  val Breadth =
    "Collaboration breadth is C_r (distinctCoauthorCount): how many different people a researcher has coauthored with."
  val Intensity =
    "Collaboration intensity is W_r (weightedDegree): collaboration volume, joint publications summed over all of a researcher's coauthor edges, not the single strongest pair; for one pair it is the edge's jointPublicationCount."
  val Team =
    "Team size counts coauthors on one paper: maximumCoauthorsOnOnePaper (largest team) and averageCoauthorsPerPaper (mean team)."
  val Connectivity =
    "Connectivity is direct degree (number of coauthor edges) and connected-component membership."
  val Bridge =
    "Bridge importance is structural: participationCoefficient (how evenly a researcher's edges spread across communities) or crossCommunityDegree (edges into other communities). A high direct degree inside one community does not make a researcher a bridge."
  val Semantic =
    "Descriptive context comes from vector retrieval; similarity is not evidence of collaboration, counts, or paths."

  def forPlan(p: QueryPlan): List[String] =
    import PlanOperation.*
    val rm = p.rankingMetric
    List(
      Option.when(rm.contains(RankingMetric.DistinctCoauthors) || p.has(DirectCoauthors))(Breadth),
      Option.when(rm.contains(RankingMetric.CollaborationIntensity) || p.has(TemporalComparison))(
        Intensity
      ),
      Option.when(p.has(MaxTeamSize))(Team),
      Option.when(
        p.has(ComponentLookup) || p.has(ShortestPath) || rm.contains(RankingMetric.Degree)
      )(Connectivity),
      Option.when(p.has(BridgeRanking) || p.has(CommunityComparison))(Bridge),
      Option.when(p.has(SemanticExplanation) || p.has(TopicFilter) || p.has(InstitutionFilter))(
        Semantic
      )
    ).flatten

/** Deterministic, template-based synthesis (`template-synthesizer.v3`). Claims are built only from
  * graph evidence facts; semantic items yield a fixed descriptive pointer claim and their text is
  * never copied into a claim.
  */
object TemplateSynthesizer extends Synthesizer:
  val Version: String = "template-synthesizer.v3"

  private def w(o: Option[TimeWindow]) = o.fold("")(x => s" in ${x.startYear}-${x.endYear}")
  private def volume(metric: String) =
    if metric == "weightedDegree" then " (collaboration volume W_r, not the single strongest pair)"
    else ""
  private def fact(e: GraphEvidence, n: String) = e.factsNamed(n).headOption.map(_.value)

  def claimsFor(plan: QueryPlan, b: EvidenceBundle): List[AnswerClaim] =
    import GraphEvidenceKind as K
    val relevantMetrics: Set[String] =
      val ops = plan.operations.toSet
      import PlanOperation.*
      (if ops.contains(DirectCoauthors) then Set("distinctCoauthorCount") else Set.empty[String]) ++
        (if ops.contains(MaxTeamSize) then MetricFamilies.Team else Set.empty) ++
        (if ops.contains(BridgeRanking) || ops.contains(CommunityComparison) then
           Set("participationCoefficient", "crossCommunityDegree", "degree")
         else Set.empty) ++
        (if ops.contains(TemporalComparison) then
           Set("publicationCount", "distinctCoauthorCount", "weightedDegree")
         else Set.empty)
    val raw: List[
      (
          ClaimKind,
          String,
          List[String],
          Option[String],
          Option[String],
          Option[TimeWindow],
          EvidenceId
      )
    ] =
      b.graph.flatMap { e =>
        e.kind match
          case K.Identity =>
            fact(e, "display_name").toList.map(n =>
              (
                ClaimKind.Identity,
                s"Resolved researcher ${e.key} is $n.",
                List(e.key),
                Some("display_name"),
                Some(n),
                None,
                e.id
              )
            )
          case K.MetricRank =>
            e.facts.filterNot(_.name.endsWith("_rank")).map { f =>
              val rank = fact(e, f.name + "_rank").getOrElse("?")
              (
                MetricFamilies.kindOf(f.name),
                s"Rank $rank by ${f.name}${volume(f.name)}${w(e.window)}: ${f.subjectId} with ${f.name} = ${f.value}.",
                List(f.subjectId),
                Some(f.name),
                Some(f.value),
                e.window,
                e.id
              )
            }
          case K.MetricRecord =>
            e.facts.filter(f => relevantMetrics.contains(f.name)).map { f =>
              val kind =
                if plan.has(PlanOperation.TemporalComparison) then ClaimKind.TimeWindowClaim
                else MetricFamilies.kindOf(f.name)
              (
                kind,
                s"${f.subjectId} has ${f.name} = ${f.value}${w(e.window)}.",
                List(f.subjectId),
                Some(f.name),
                Some(f.value),
                e.window,
                e.id
              )
            }
          case K.CoauthorEdge =>
            val other = fact(e, "coauthor_id").getOrElse("")
            val n = fact(e, "shared_works").getOrElse("")
            val owner = e.subjects.filterNot(_ == other).headOption.getOrElse("")
            List(
              (
                ClaimKind.PathHop,
                s"$owner coauthored with $other on $n shared works${w(e.window)}.",
                List(owner, other),
                Some("shared_works"),
                Some(n),
                e.window,
                e.id
              )
            )
          case K.CoauthorList =>
            fact(e, "returned_coauthor_count").toList.map(n =>
              (
                ClaimKind.Count,
                s"$n direct coauthor edges were returned for ${e.subjects.mkString}${w(e.window)}.",
                e.subjects,
                Some("returned_coauthor_count"),
                Some(n),
                e.window,
                e.id
              )
            )
          case K.PathHop =>
            val from = fact(e, "from_id").getOrElse("")
            val to = fact(e, "to_id").getOrElse("")
            val wt = fact(e, "edge_weight").getOrElse("")
            List(
              (
                ClaimKind.PathHop,
                s"Path hop: $from to $to, joint publications $wt (edge ${e.key})${w(e.window)}.",
                List(from, to),
                Some("edge_weight"),
                Some(wt),
                e.window,
                e.id
              )
            )
          case K.PathSummary =>
            fact(e, "path_length_hops").toList.map(n =>
              (
                ClaimKind.Count,
                s"The shortest coauthorship path has $n hops${w(e.window)}.",
                e.subjects,
                Some("path_length_hops"),
                Some(n),
                e.window,
                e.id
              )
            )
          case K.Component =>
            fact(e, "component_id").toList.map(c =>
              (
                ClaimKind.Community,
                s"${e.key} is in connected component $c" + fact(e, "component_size").fold(".")(s =>
                  s" of size $s."
                ),
                List(e.key),
                Some("component_id"),
                Some(c),
                None,
                e.id
              )
            )
          case K.Community =>
            fact(e, "community_id").toList.map(c =>
              (
                ClaimKind.Community,
                s"${e.key} is in community $c" + fact(e, "community_size").fold(".")(s =>
                  s" of size $s."
                ),
                List(e.key),
                Some("community_id"),
                Some(c),
                None,
                e.id
              )
            )
          case K.CommunityMembers =>
            fact(e, "returned_member_count").toList.map(n =>
              (
                ClaimKind.Count,
                s"$n members of community ${e.key} were returned.",
                List(e.key),
                Some("returned_member_count"),
                Some(n),
                None,
                e.id
              )
            )
          case K.CrossCommunityEdge =>
            val from = fact(e, "from_id").getOrElse("")
            val to = fact(e, "to_id").getOrElse("")
            val oc = fact(e, "other_community_id").getOrElse("")
            List(
              (
                ClaimKind.Community,
                s"Cross-community edge: $from to $to in community $oc${w(e.window)}.",
                List(from, to),
                Some("other_community_id"),
                Some(oc),
                e.window,
                e.id
              )
            )
      }
    val semantic = b.semantic.map(s =>
      (
        ClaimKind.Descriptive,
        "Descriptive context was retrieved for this question; it is context only.",
        s.item.entityIds,
        None,
        None,
        None,
        s.id
      )
    )
    (raw ++ semantic).zipWithIndex.map { case ((k, t, s, a, v, win, ev), i) =>
      AnswerClaim(s"c${i + 1}", k, t, s, a, v, win, List(ev.value))
    }

  def synthesize(plan: QueryPlan, bundle: EvidenceBundle, budget: TokenBudget): AnswerDraft =
    AnswerDraft(
      // v3: claims carry no text; the verifier renders every displayed string.
      claimsFor(plan, bundle).map(_.copy(text = "")),
      bundle.missing,
      Version,
      None,
      None,
      1,
      TokenUsage.None0,
      None,
      contextTruncated = false,
      None
    )

/** Model-backed synthesis with the `collab-synthesis` prompt. The context is rendered with the
  * Phase 8 [[scholarchain.rag.semantic.SynthesisContext]] (graph facts and untrusted semantic
  * context in delimited blocks), shrunk until the estimated prompt fits the budget. Malformed
  * output is retried under `policy`; after that the deterministic [[TemplateSynthesizer]] is used
  * and the fallback is recorded.
  */
final class LlmSynthesizer(llm: LlmClient, policy: RetryPolicy = RetryPolicy()) extends Synthesizer:
  private val prompt = Prompts.Synthesis

  private def evidenceIndex(b: EvidenceBundle): String =
    val g = b.graph.map(e =>
      s"${e.id.value} ${e.kind} key=${Untrusted.clean(e.key, 120)} facts=" +
        e.facts.map(f => s"${Untrusted.clean(f.subjectId, 120)}.${f.name}").mkString(",")
    )
    val s = b.semantic.map(e =>
      s"${e.id.value} SEMANTIC ${e.item.index} ${Untrusted.clean(e.item.vectorKey, 120)}"
    )
    (List("<<EVIDENCE_IDS>>") ++ g ++ s ++ List("<<END_EVIDENCE_IDS>>")).mkString("\n")

  def render(b: EvidenceBundle, maxFacts: Int, maxFactChars: Int): String =
    Prompts.render(
      prompt,
      Map(
        "EVIDENCE_IDS" -> evidenceIndex(b),
        "CONTEXT" -> (b.renderGraphFacts(maxFacts, maxFactChars) + "\n" + b.semanticContext.render)
      )
    )

  def synthesize(plan: QueryPlan, bundle: EvidenceBundle, budget: TokenBudget): AnswerDraft =
    val attempts = List((64, 8000), (32, 4000), (16, 2000), (8, 1000))
    val rendered = attempts.map((f, c) => render(bundle, f, c))
    val fitting = rendered.find(t => TokenBudget.estimate(t) <= budget.maxPromptTokens)
    fitting match
      case None =>
        TemplateSynthesizer
          .synthesize(plan, bundle, budget)
          .copy(
            fallbackReason = Some("context does not fit the prompt token budget"),
            contextTruncated = true
          )
      case Some(text) =>
        val out = Structured.run(llm, prompt.ref, text, budget.maxOutputTokens, policy)(
          AnswerClaims.fromJson
        )
        out.value match
          case Right((claims, unc)) =>
            AnswerDraft(
              claims,
              (bundle.missing ++ unc).distinct,
              "llm",
              Some(prompt.ref),
              out.model,
              out.attempts,
              out.tokens,
              Some(TokenBudget.estimate(text)),
              text != rendered.head,
              None
            )
          case Left(err) =>
            TemplateSynthesizer
              .synthesize(plan, bundle, budget)
              .copy(
                prompt = Some(prompt.ref),
                model = out.model,
                attempts = out.attempts,
                tokens = out.tokens,
                fallbackReason = Some(err)
              )

private[workflow] object Num:
  def parse(s: String): Option[BigDecimal] = scala.util.Try(BigDecimal(s.trim)).toOption
  def same(a: String, b: String): Boolean = (parse(a), parse(b)) match
    case (Some(x), Some(y)) => (x - y).abs <= BigDecimal("0.00005").max(y.abs * BigDecimal("1e-9"))
    case _ => a.trim == b.trim
  def render(d: Double): String = Fmt.num(d).getOrElse(d.toString)
