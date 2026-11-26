package scholarchain.rag.workflow

import scholarchain.core.{ResearcherId, StableHash, TimeWindow}
import scholarchain.rag.semantic.SemanticContextFormat
import scholarchain.storage.{
  AuditOutcome,
  AuditRecord,
  AuditSink,
  CollaborationGraph,
  GraphReader,
  MetricReader,
  ResearcherDirectory,
  VectorIndex
}

enum AnswerStatus:
  case Answered, Abstained, Failed

final case class WorkflowAnswer(
    status: AnswerStatus,
    text: String,
    kept: List[VerifiedClaim],
    removed: List[VerifiedClaim],
    uncertainty: List[String],
    notes: List[String],
    abstainReasons: List[String],
    plan: Option[PlannerResult],
    bundle: Option[EvidenceBundle],
    draft: Option[AnswerDraft],
    answerSha256: String,
    audit: Either[String, AuditOutcome],
    latencyMs: Long
)

/** Versioned audit payload (`collab-audit.v3`). It never contains the raw question, retrieved text,
  * or raw model output; the question is recorded by hash.
  */
object Audit:
  val SchemaVersion: String = "collab-audit.v3"

  /** The plan with every user-derived string (names, topic, venue, institution) replaced by its
    * SHA-256, so the audit holds no raw user text.
    */
  def redactedPlan(p: QueryPlan): ujson.Value =
    val js = QueryPlan.toJson(p)
    js("names") = ujson.Arr.from(p.names.map(n => ujson.Str("sha256:" + StableHash.sha256Hex(n))))
    List(
      "topic" -> p.topic,
      "venue" -> p.venue,
      "institution" -> p.institution,
      "institutionOf" -> p.institutionOf
    )
      .foreach((k, v) =>
        js(k) = v.fold[ujson.Value](ujson.Null)(x => ujson.Str("sha256:" + StableHash.sha256Hex(x)))
      )
    js
  val Keys: List[String] = List(
    "schema",
    "sessionId",
    "turn",
    "status",
    "questionSha256",
    "plan",
    "planner",
    "resolutions",
    "resolvedIds",
    "evidenceIds",
    "metricVersion",
    "graphRunId",
    "policyVersion",
    "prompts",
    "schemas",
    "models",
    "tokens",
    "latencyMs",
    "verification",
    "claims",
    "abstainReasons",
    "answerSha256"
  )

  def payload(
      sessionId: String,
      turn: Int,
      question: String,
      cfg: WorkflowConfig,
      a: WorkflowAnswer
  ): ujson.Obj =
    def optS(o: Option[String]) = o.fold[ujson.Value](ujson.Null)(ujson.Str(_))
    def optI(o: Option[Int]) = o.fold[ujson.Value](ujson.Null)(ujson.Num(_))
    val tokens = a.plan.fold(TokenUsage.None0)(_.tokens) + a.draft.fold(TokenUsage.None0)(_.tokens)
    val all = a.kept ++ a.removed
    ujson.Obj(
      "schema" -> SchemaVersion,
      "sessionId" -> sessionId,
      "turn" -> turn,
      "status" -> a.status.toString,
      "questionSha256" -> StableHash.sha256Hex(question),
      "plan" -> a.plan.fold[ujson.Value](ujson.Null)(p => redactedPlan(p.plan)),
      "planner" -> a.plan.fold[ujson.Value](ujson.Null)(p =>
        ujson.Obj("name" -> p.planner, "attempts" -> p.attempts)
      ),
      "resolutions" -> ujson.Arr.from(
        a.bundle.toList
          .flatMap(_.resolutions)
          .map(r =>
            ujson.Obj(
              "nameSha256" -> ("sha256:" + StableHash.sha256Hex(r.name)),
              "status" -> r.status.toString,
              "chosen" -> optS(r.chosen.map(_.value)),
              "basis" -> r.basis.toString,
              "competing" -> ujson.Arr.from(r.competing.map(id => ujson.Str(id.value))),
              "candidates" -> ujson.Arr.from(r.candidates.map(c => ujson.Str(c.researcherId.value)))
            )
          )
      ),
      "resolvedIds" -> ujson.Arr.from(
        a.bundle.toList.flatMap(_.resolvedIds).map(id => ujson.Str(id.value))
      ),
      "evidenceIds" -> ujson.Arr.from(
        a.bundle.toList.flatMap(_.ids).map(id => ujson.Str(id.value))
      ),
      "metricVersion" -> cfg.metricVersion,
      "graphRunId" -> cfg.runId.value,
      "policyVersion" -> cfg.policyVersion,
      "prompts" -> ujson.Obj.from(
        (a.plan.flatMap(_.prompt).toList ++ a.draft.flatMap(_.prompt).toList).distinct.map(p =>
          p.id -> ujson.Obj(
            "version" -> p.version,
            "sha256" -> optS(Prompts.all.find(_.ref == p).map(_.sha256))
          )
        )
      ),
      "schemas" -> ujson.Obj(
        "queryPlan" -> QueryPlan.SchemaVersion,
        "answerClaims" -> AnswerClaims.SchemaVersion,
        "evidenceBundle" -> EvidenceBundle.Version,
        "stageOutput" -> StageOutput.Version,
        "semanticContext" -> SemanticContextFormat.Version,
        "verification" -> ClaimVerifier.Version,
        "resolverPolicy" -> ResearcherResolver.PolicyVersion,
        "audit" -> SchemaVersion
      ),
      "models" -> ujson.Obj(
        "planner" -> optS(a.plan.flatMap(_.model)),
        "synthesizer" -> optS(a.draft.flatMap(_.model)),
        "synthesizerName" -> optS(a.draft.map(_.synthesizer)),
        "synthesisFallback" -> optS(a.draft.flatMap(_.fallbackReason).map(_.take(200)))
      ),
      "tokens" -> ujson.Obj(
        "input" -> optI(tokens.input),
        "output" -> optI(tokens.output),
        "promptEstimate" -> optI(a.draft.flatMap(_.promptTokensEstimate))
      ),
      "latencyMs" -> a.latencyMs.toDouble,
      "verification" -> ujson.Obj.from(
        ClaimStatus.values.toList.map(s => s.wire -> ujson.Num(all.count(_.status == s).toDouble))
      ),
      "claims" -> ujson.Arr.from(
        all.map(v =>
          ujson.Obj(
            "id" -> v.claim.id,
            "kind" -> v.claim.kind.wire,
            "status" -> v.status.wire,
            "evidenceIds" -> ujson.Arr.from(v.claim.evidenceIds.map(s => ujson.Str(s.take(80))))
          )
        )
      ),
      "abstainReasons" -> ujson.Arr.from(a.abstainReasons.map(ujson.Str(_))),
      "answerSha256" -> a.answerSha256
    )

/** Orchestrates the ten stages: plan, resolve, metrics, paths, communities, semantic context,
  * evidence, synthesis, verification, audit. Every store access goes through the storage ports
  * listed in [[PlanAllowlist]]; no stage builds query text.
  */
final class CollaborationWorkflow(
    planner: Planner,
    directory: ResearcherDirectory,
    graphReader: GraphReader,
    metricReader: MetricReader,
    semantic: Option[SemanticContextStage],
    synthesizer: Synthesizer,
    auditSink: AuditSink,
    cfg: WorkflowConfig,
    clock: () => Long
):
  private val graph = CollaborationGraph(graphReader)
  private val metrics = CollaborationMetrics(metricReader, cfg)
  private val paths = PathFinder(graph, cfg)
  private val communities = CommunityAnalyst(graph, cfg)
  import PlanOperation.*

  private def windowOf(p: QueryPlan): TimeWindow = p.window.getOrElse(cfg.defaultWindow)

  /** Graph and metric retrieval for a fully resolved plan. */
  private def retrieve(
      p: QueryPlan,
      ids: List[ResearcherId],
      deadline: Long
  ): Either[String, StageOutput] =
    val w = windowOf(p)
    val k = p.k.getOrElse(cfg.defaultK)
    val filtered = p.has(TopicFilter) || (p.has(InstitutionFilter) && p.names.isEmpty)
    steps(p, ids, w, k, filtered).foldLeft[Either[String, StageOutput]](Right(StageOutput.empty)) {
      case (acc, (reads, step)) =>
        acc.flatMap(o =>
          if clock() > deadline then
            Right(o ++ StageOutput.missing("workflow deadline reached; later retrieval skipped"))
          else AccessGuard.check(p, reads).flatMap(_ => step()).map(o ++ _)
        )
    }

  private type Step = (List[DataAccess], () => Either[String, StageOutput])

  /** Every retrieval step with the reads it performs; each is checked against the plan's
    * allowlisted accesses before it runs ([[AccessGuard]]).
    */
  private def steps(
      p: QueryPlan,
      ids: List[ResearcherId],
      w: TimeWindow,
      k: Int,
      filtered: Boolean
  ): List[Step] =
    import scholarchain.storage.CypherTexts.Kind
    def ranking(m: RankingMetric): Either[String, StageOutput] =
      if filtered then
        Right(
          StageOutput.missing(
            "the graph ports hold no topic or institution membership, so a filtered ranking cannot be verified; only descriptive context is given"
          )
        )
      else metrics.ranking(m, w, k)
    val get = DataAccess.MetricGet
    val top = DataAccess.MetricTopK
    p.operations.flatMap {
      case ResearcherRanking =>
        List(
          List(top) -> (() => ranking(p.rankingMetric.getOrElse(RankingMetric.DistinctCoauthors)))
        )
      case MaxTeamSize =>
        if ids.isEmpty then
          List(List(top) -> (() => ranking(p.rankingMetric.getOrElse(RankingMetric.MaxTeamSize))))
        else ids.map(id => List(get) -> (() => metrics.record(id, w)))
      case DirectCoauthors =>
        ids.flatMap(id =>
          List(
            List(DataAccess.Graph(Kind.CoauthorsOf)) -> (() => paths.coauthors(id, w)),
            List(get) -> (() => metrics.record(id, w))
          )
        )
      case ShortestPath =>
        List(
          List(DataAccess.Graph(Kind.ShortestPath)) -> (() =>
            paths.shortestPath(ids(0), ids(1), w, p.maxDepth.getOrElse(cfg.defaultMaxDepth))
          )
        )
      case ComponentLookup =>
        ids.map(id => List(DataAccess.Graph(Kind.ComponentOf)) -> (() => paths.component(id)))
      case CommunityComparison =>
        ids.flatMap(id =>
          List(
            List(
              DataAccess.Graph(Kind.CommunityOf),
              DataAccess.Graph(Kind.CommunityMembers),
              DataAccess.Graph(Kind.CrossCommunityEdges)
            ) -> (() => communities.community(id).map(_._2)),
            List(get) -> (() => metrics.record(id, w))
          )
        )
      case BridgeRanking =>
        val m = p.rankingMetric
          .filter(RankingMetric.bridge.contains)
          .getOrElse(RankingMetric.BridgeParticipation)
        List(
          List(top, get) -> (() =>
            ranking(m).flatMap { out =>
              val topIds =
                out.evidence
                  .flatMap(_.subjects)
                  .distinct
                  .flatMap(s => ResearcherId.parse(s).toOption)
              QueryPlan
                .traverse(topIds)(id => metrics.record(id, w))
                .map(rs => out ++ rs.foldLeft(StageOutput.empty)(_ ++ _))
            }
          )
        )
      case TemporalComparison =>
        ids.flatMap(id =>
          List(List(get) -> (() => metrics.record(id, w))) ++ p.compareWindow.map(cw =>
            List(get) -> (() => metrics.record(id, cw))
          )
        )
      case TopicFilter | InstitutionFilter | SemanticExplanation => Nil
    }

  /** The reads [[retrieve]] would perform for a plan (for tests: always within the allowlist). */
  private[workflow] def declaredReads(p: QueryPlan, ids: List[ResearcherId]): List[DataAccess] =
    steps(p, ids, windowOf(p), p.k.getOrElse(cfg.defaultK), filtered = false).flatMap(_._1).distinct

  /** Vector query text: the topic and venue slots when given (venue is a query term only; the
    * vector metadata has no venue filter), else the question.
    */
  private def semanticQuery(p: QueryPlan, question: String): String =
    (p.topic.toList ++ p.venue.toList) match
      case Nil => question
      case ts => ts.mkString(" ")

  private def semanticIndexes(p: QueryPlan): List[VectorIndex] =
    p.accesses.collect { case DataAccess.Vector(i) => i }

  def answer(sessionId: String, turn: Int, question: String): WorkflowAnswer =
    val start = clock()
    val deadline = start + cfg.deadlineMs
    def finish(a: WorkflowAnswer): WorkflowAnswer =
      val lat = math.max(0L, clock() - start)
      val withHash = a.copy(answerSha256 = StableHash.sha256Hex(a.text), latencyMs = lat)
      val payload = ujson.write(Audit.payload(sessionId, turn, question, cfg, withHash))
      auditSink.put(AuditRecord(sessionId, turn, Audit.SchemaVersion, payload)) match
        case ok @ Right(_) => withHash.copy(audit = ok)
        case Left(_) =>
          // Fail closed: an answer that cannot be audited is withheld.
          withHash.copy(
            status = AnswerStatus.Failed,
            text = "The answer is withheld because its audit record could not be written.",
            kept = Nil,
            removed = Nil,
            audit = Left("audit_write_failed")
          )
    def base(status: AnswerStatus, text: String, reasons: List[String]) =
      WorkflowAnswer(
        status,
        text,
        Nil,
        Nil,
        Nil,
        Nil,
        reasons,
        None,
        None,
        None,
        "",
        Left("not written"),
        0L
      )

    planner.plan(question) match
      case Left(err) =>
        finish(
          base(
            AnswerStatus.Abstained,
            "I cannot answer this question: the query could not be planned into allowlisted operations.",
            List("plan: " + err)
          )
        )
      case Right(pr) =>
        val p = pr.plan
        val result = for
          resolutions <-
            if p.names.isEmpty then Right(Nil)
            else
              AccessGuard
                .check(p, List(DataAccess.Directory))
                .flatMap(_ =>
                  ResearcherResolver.resolve(
                    directory,
                    p.names,
                    p.institution,
                    p.institutionOf,
                    coauthorContext = !(p.has(ShortestPath) || p.has(DirectCoauthors))
                  )
                )
          ids = resolutions.flatMap(_.chosen)
          unresolved = resolutions.filter(_.chosen.isEmpty)
          graphOut <-
            if unresolved.nonEmpty then Right(StageOutput.empty)
            else retrieve(p, ids, deadline)
        yield (resolutions, unresolved, graphOut)
        result match
          case Left(_) =>
            finish(
              base(
                AnswerStatus.Failed,
                "The analysis failed while reading the stores; no answer is given.",
                List("store_read_failed")
              ).copy(plan = Some(pr))
            )
          case Right((resolutions, unresolved, graphOut)) =>
            val (semResults, semMissing) =
              if unresolved.nonEmpty then (Nil, Nil)
              else
                semantic.fold((Nil, Nil))(
                  _.retrieve(semanticIndexes(p), semanticQuery(p, question))
                )
            val semCtx = SemanticContextFormat.build(semResults, cfg.semanticLimits)
            val identity = resolutions.flatMap(IdentityEvidence.of(_, cfg.runId))
            val bundle = EvidenceBuilder.build(
              identity ++ graphOut.evidence,
              semCtx,
              resolutions,
              graphOut.missing ++ semMissing,
              cfg.runId,
              cfg.metricVersion,
              cfg.policyVersion
            )
            if unresolved.nonEmpty then
              val reasons = unresolved.map(r => s"identity ${r.status}: ${r.reason}")
              finish(
                base(AnswerStatus.Abstained, Compose.abstainIdentity(unresolved), reasons)
                  .copy(plan = Some(pr), bundle = Some(bundle))
              )
            else
              val draft = synthesizer.synthesize(p, bundle, cfg.budget)
              val verified = ClaimVerifier.verifyAll(draft.claims, bundle)
              val (kept, removed) =
                verified.partition(v =>
                  v.status == ClaimStatus.Verified || v.status == ClaimStatus.PartiallySupported
                )
              // DESCRIPTIVE and TITLE (semantic context) are never material for a graph question.
              val material = kept.filter(v =>
                v.claim.kind != ClaimKind.Descriptive && v.claim.kind != ClaimKind.Title
              )
              val identityOnly = material.forall(_.claim.kind == ClaimKind.Identity)
              val needsGraph = p.operations.exists(o =>
                !Set(TopicFilter, InstitutionFilter, SemanticExplanation).contains(o)
              )
              val insufficient = (needsGraph && identityOnly) || kept.isEmpty
              val notes = MethodNotes.forPlan(p)
              val uncertainty = (draft.uncertainty ++ draft.fallbackReason.map(_ =>
                "model synthesis output was not usable; the deterministic template was used"
              )).distinct
              val status = if insufficient then AnswerStatus.Abstained else AnswerStatus.Answered
              val reasons = if insufficient then
                List("insufficient evidence for the requested operations")
              else Nil
              finish(
                WorkflowAnswer(
                  status,
                  Compose.text(status, kept, removed, uncertainty, notes, resolutions),
                  kept,
                  removed,
                  uncertainty,
                  notes,
                  reasons,
                  Some(pr),
                  Some(bundle),
                  Some(draft),
                  "",
                  Left("not written"),
                  0L
                )
              )

/** Runtime check that a read is one of the plan's allowlisted accesses ([[PlanAllowlist]]). */
object AccessGuard:
  def check(p: QueryPlan, reads: List[DataAccess]): Either[String, Unit] =
    val allowed = p.accesses.toSet
    reads.find(r => !allowed.contains(r)) match
      case Some(r) => Left(s"read outside the plan allowlist: $r")
      case None => Right(())

object Compose:
  /** User-supplied names are echoed only when short and not instruction-like. */
  def shown(name: String): String =
    val c = Untrusted.clean(name, 80)
    if Untrusted.looksLikeInstruction(name) || c.length < name.trim.length then "you supplied"
    else s"'$c'"

  def abstainIdentity(rs: List[ResolutionRecord]): String =
    val lines = rs.flatMap { r =>
      s"I cannot answer reliably: the name ${shown(r.name)} is ${r.status.toString.toLowerCase} (${r.reason})." ::
        r.candidates.map(c =>
          s"  candidate ${c.researcherId.value}: ${Untrusted.clean(c.displayName, 80)}; affiliations " +
            s"${c.affiliations.map(Untrusted.clean(_, 120)).mkString(";")}; sources " +
            s"${c.sourceIds.map(Untrusted.clean(_, 120)).mkString(";")}; coauthor context " +
            s"${c.topCoauthorIds.take(3).map(_.value).mkString(";")}; match confidence " +
            c.matchConfidence.fold("not stored")(_.toString)
        )
    }
    (lines :+ "Please name the institution or a coauthor to identify the researcher.").mkString(
      "\n"
    )

  def text(
      status: AnswerStatus,
      kept: List[VerifiedClaim],
      removed: List[VerifiedClaim],
      uncertainty: List[String],
      notes: List[String],
      resolutions: List[ResolutionRecord] = Nil
  ): String =
    val head =
      if status == AnswerStatus.Abstained then
        List(
          "I cannot answer this reliably: the evidence is insufficient for the requested analysis."
        )
      else Nil
    // Semantic-sourced claims (DESCRIPTIVE and TITLE) go only in the labelled section.
    val (descriptive, typed) =
      kept.partition(v => v.claim.kind == ClaimKind.Descriptive || v.claim.kind == ClaimKind.Title)
    // Only parsed ids that exist in the bundle are printed; missing ones are a count.
    def ev(v: VerifiedClaim) =
      v.shownIds.mkString(", ") +
        (if v.missingIds > 0 then s"; ${v.missingIds} cited ids not found" else "")
    val claims = typed.map { v =>
      if v.status == ClaimStatus.Verified then s"- ${v.rendered} [evidence: ${ev(v)}]"
      else s"- (partially supported: ${v.reason}) ${v.rendered} [evidence: ${ev(v)}]"
    }
    val context =
      if descriptive.isEmpty then Nil
      else
        "Descriptive context (not verified against the graph):" ::
          descriptive.map(v => s"- ${v.rendered} [evidence: ${ev(v)}]")
    val contextOnly =
      if status == AnswerStatus.Answered && typed.forall(_.claim.kind == ClaimKind.Identity) then
        List("This answer is descriptive context only, no verified graph claims.")
      else Nil
    val rem =
      if removed.isEmpty then Nil
      else
        List(
          s"${removed.count(_.status == ClaimStatus.Unsupported)} unsupported and " +
            s"${removed.count(_.status == ClaimStatus.Conflicting)} conflicting claims were removed."
        )
    val unc = uncertainty.map(u => s"Missing or uncertain: $u")
    (head ++ disclosures(resolutions) ++ contextOnly ++ claims ++ context ++ rem ++ unc ++ notes
      .map("Note: " + _))
      .mkString("\n")

  private def basisText(b: ResolutionBasis): String = b match
    case ResolutionBasis.Institution => "affiliation with the institution named next to it"
    case ResolutionBasis.CoauthorContext => "coauthor context with another named researcher"
    case ResolutionBasis.InstitutionAndCoauthor =>
      "affiliation with the named institution and coauthor context"
    case other => other.toString

  /** A name decided by context is never presented silently: state the basis and the competitors. */
  def disclosures(rs: List[ResolutionRecord]): List[String] =
    rs.filter(r => r.chosen.isDefined && r.competing.nonEmpty)
      .map(r =>
        s"Identity note: the name ${shown(r.name)} matches ${r.candidates.size} researchers; " +
          s"${r.chosen.get.value} was chosen by ${basisText(r.basis)}. Other candidates: " +
          r.competing.map(_.value).mkString(", ") + "."
      )
