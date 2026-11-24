package scholarchain.er.resolve

import scala.util.control.NonFatal
import scholarchain.core.*
import scholarchain.er.adjudication.*
import scholarchain.er.features.{FeatureValue, Features}
import scholarchain.er.model.{EntityRecord, Kinds, NormalizedIds, SourceRef}
import scholarchain.er.normalize.{Names, Text}
import scholarchain.er.policy.{Band, ScoringPolicy}
import upickle.default.*

/** How a decision was reached. */
enum MatchPath(val wire: String):
  case ExactId extends MatchPath("exact-id")
  case DeterministicBibliographic extends MatchPath("deterministic-bibliographic")
  case Probabilistic extends MatchPath("probabilistic")
  case LlmAdjudicated extends MatchPath("llm-adjudicated")

/** Output category. Every input yields exactly one resolution in exactly one category. */
enum Category(val wire: String, val outcome: MatchOutcome):
  case Accepted extends Category("accepted", MatchOutcome.Match)
  case Rejected extends Category("rejected", MatchOutcome.NonMatch)
  case Unresolved extends Category("unresolved", MatchOutcome.Review)
  // Never merged: a conflict maps to NonMatch and carries a ConflictRecordV1.
  case Conflict extends Category("conflict", MatchOutcome.NonMatch)

final case class IdConflict(scheme: String, leftValue: String, rightValue: String)
    derives ReadWriter

/** Authoritative-ID disagreement (module-local, schema version 1). */
final case class ConflictRecordV1(
    schemaVersion: Int,
    conflictId: String,
    candidateId: String,
    kind: String,
    leftId: String,
    rightId: String,
    conflicts: List[IdConflict],
    policyVersion: String,
    sources: List[SourceRef],
    provenance: Provenance
) derives ReadWriter

/** One resolution (module-local, format `er-resolution-v1`). `decision` is the core
  * [[MatchDecision]]; its `threshold` is `tReject` for rejections and `tAccept` otherwise; both
  * thresholds are also recorded here.
  */
final case class ResolutionV1(
    schemaVersion: Int,
    resolutionFormat: String,
    category: String,
    path: String,
    candidateId: String,
    kind: String,
    blockKeys: List[String],
    leftId: String,
    rightId: String,
    decision: MatchDecision,
    coverage: Double,
    tAccept: Double,
    tReject: Double,
    featureVersion: String,
    missingFeatures: List[String],
    upstreamFeatureVersion: String,
    upstreamFeatures: List[MatchFeature],
    reasonCodes: List[String],
    idIssues: List[String],
    conflict: Option[ConflictRecordV1],
    adjudication: Option[AdjudicationRecordV1],
    sources: List[SourceRef]
) derives ReadWriter

final case class ResolutionInput(
    candidate: MatchCandidateV1,
    left: EntityRecord,
    right: EntityRecord
)

final case class ResolveConfig(
    runId: RunId,
    researcherPolicy: ScoringPolicy,
    workPolicy: ScoringPolicy,
    adjudication: AdjudicationConfig
):
  def policyFor(kind: String): ScoringPolicy =
    if kind == Kinds.Researcher then researcherPolicy else workPolicy

  def validate: Either[List[String], ResolveConfig] =
    val errs = researcherPolicy.validate.left.toOption.toList.flatten.map("researcher: " + _) ++
      workPolicy.validate.left.toOption.toList.flatten.map("work: " + _) ++
      adjudication.validate.left.toOption.toList.flatten.map("adjudication: " + _) ++
      Option.when(researcherPolicy.kind != Kinds.Researcher)("researcherPolicy has wrong kind") ++
      Option.when(workPolicy.kind != Kinds.Work)("workPolicy has wrong kind")
    if errs.isEmpty then Right(this) else Left(errs)

final case class BatchResult(
    resolutions: List[ResolutionV1],
    cache: AdjudicationCache,
    adjudicatorCalls: Int
)

/** Entity resolution, stage `er.resolve` version `er-resolve-v1`.
  *
  * Order per candidate (inputs processed sorted by candidate ID, so budgets are deterministic):
  *   1. input check (kind and IDs must match the candidate) else unresolved `input-mismatch`;
  *   2. authoritative-ID conflict (DOI, ORCID, OpenAlex, S2 present on both sides and different) ->
  *      conflict, never merged;
  *   3. any normalized-ID agreement -> accepted, path exact-id;
  *   4. deterministic bibliographic rule -> accepted;
  *   5. probabilistic banding; unresolved scores inside the policy's adjudication band go to the
  *      [[Adjudicator]] while the call budget lasts (cache hits are free). Accept/reject from a
  *      valid response decides; abstain or an invalid response stays unresolved.
  */
object Resolver:
  val Stage: String = "er.resolve"
  val StageVersion: String = "er-resolve-v1"
  val Format: String = "er-resolution-v1"

  object Reasons:
    val InputMismatch = "input-mismatch"
    val AuthoritativeIdConflict = "authoritative-id-conflict"
    val ExactIdAgreement = "exact-id-agreement"
    val DeterministicRule = "deterministic-bibliographic-rule"
    val InsufficientCoverage = "insufficient-coverage"
    val ScoreAccept = "score-ge-accept"
    val ScoreReject = "score-le-reject"
    val ScoreUnresolved = "score-in-unresolved-band"
    val OutsideAdjudicationBand = "outside-adjudication-band"

  def decisionId(candidateId: String, policyVersion: String, runId: RunId): String =
    "erdec:v1:" + StableHash.digest("er-decision:v1", Seq(candidateId, policyVersion, runId.value))

  def resolveAll(
      inputs: List[ResolutionInput],
      config: ResolveConfig,
      adjudicator: Option[Adjudicator],
      cache: AdjudicationCache
  ): Either[List[String], BatchResult] =
    config.validate.map { cfg =>
      val sorted = inputs.sortBy(i => (i.candidate.candidateId, i.left.entityId, i.right.entityId))
      val (out, finalCache, calls) =
        sorted.foldLeft((Vector.empty[ResolutionV1], cache, 0)) { case ((acc, c, n), in) =>
          val (r, c2, n2) = resolveOne(in, cfg, adjudicator, c, n)
          (acc :+ r, c2, n2)
        }
      BatchResult(out.toList, finalCache, calls)
    }

  private def ctx(r: EntityRecord, p: ScoringPolicy): (Features.Ctx, NormalizedIds) =
    val ids = EntityRecord.normalizedIds(r)
    (Features.Ctx(r, ids, p.reliabilityOf(r.provenance.sourceDatasetId)), ids)

  private def resolveOne(
      in: ResolutionInput,
      cfg: ResolveConfig,
      adjudicator: Option[Adjudicator],
      cache: AdjudicationCache,
      calls: Int
  ): (ResolutionV1, AdjudicationCache, Int) =
    val cand = in.candidate
    val kind = if Kinds.All.contains(cand.kind) then cand.kind else in.left.kind
    val policy = cfg.policyFor(kind)
    val (lc, lIds) = ctx(in.left, policy)
    val (rc, rIds) = ctx(in.right, policy)
    val values = Features.compute(kind, lc, rc)
    val (score, coverage) = policy.score(values)
    val sources = List(in.left.sourceRef("left"), in.right.sourceRef("right"))
    val prov = Provenance(
      in.left.provenance.sourceDatasetId,
      cand.candidateId,
      Stage,
      StageVersion,
      cfg.runId
    )
    val idIssues = lIds.issues.map("left:" + _) ++ rIds.issues.map("right:" + _)

    def build(
        category: Category,
        path: MatchPath,
        reasons: List[String],
        conflict: Option[ConflictRecordV1] = None,
        adj: Option[AdjudicationRecordV1] = None
    ): ResolutionV1 =
      val threshold = if category == Category.Rejected then policy.tReject else policy.tAccept
      ResolutionV1(
        schemaVersion = SchemaVersions.V1,
        resolutionFormat = Format,
        category = category.wire,
        path = path.wire,
        candidateId = cand.candidateId,
        kind = kind,
        blockKeys = cand.blockKeys,
        leftId = cand.leftId,
        rightId = cand.rightId,
        decision = MatchDecision(
          SchemaVersions.V1,
          decisionId(cand.candidateId, policy.version, cfg.runId),
          cand.leftId,
          cand.rightId,
          Features.present(values),
          score,
          threshold,
          policy.version,
          category.outcome,
          prov
        ),
        coverage = coverage,
        tAccept = policy.tAccept,
        tReject = policy.tReject,
        featureVersion = Features.Version,
        missingFeatures = Features.missing(values),
        upstreamFeatureVersion = cand.featureVersion,
        upstreamFeatures = cand.features,
        reasonCodes = reasons,
        idIssues = idIssues,
        conflict = conflict,
        adjudication = adj,
        sources = sources
      )

    val mismatch = cand.leftId != in.left.entityId || cand.rightId != in.right.entityId ||
      !Kinds.All.contains(cand.kind) || in.left.kind != cand.kind || in.right.kind != cand.kind
    if mismatch then
      (
        build(Category.Unresolved, MatchPath.Probabilistic, List(Reasons.InputMismatch)),
        cache,
        calls
      )
    else
      val shared = (lIds.values.keySet & rIds.values.keySet).toList.sortBy(_.wire)
      val conflicts = shared
        .filter(s => s.authoritative && lIds.values(s) != rIds.values(s))
        .map(s => IdConflict(s.wire, lIds.values(s), rIds.values(s)))
      val agreements = shared.filter(s => lIds.values(s) == rIds.values(s))
      if conflicts.nonEmpty then
        val rec = ConflictRecordV1(
          SchemaVersions.V1,
          "erconflict:v1:" + StableHash.digest(
            "er-conflict:v1",
            Seq(cand.candidateId, policy.version, cfg.runId.value)
          ),
          cand.candidateId,
          kind,
          cand.leftId,
          cand.rightId,
          conflicts,
          policy.version,
          sources,
          prov
        )
        (
          build(
            Category.Conflict,
            MatchPath.ExactId,
            List(Reasons.AuthoritativeIdConflict),
            Some(rec)
          ),
          cache,
          calls
        )
      else if agreements.nonEmpty then
        val reasons = agreements.map(s => s"${Reasons.ExactIdAgreement}:${s.wire}")
        (build(Category.Accepted, MatchPath.ExactId, reasons), cache, calls)
      else if deterministicMatch(kind, in.left, in.right, values) then
        (
          build(
            Category.Accepted,
            MatchPath.DeterministicBibliographic,
            List(Reasons.DeterministicRule)
          ),
          cache,
          calls
        )
      else
        val band = policy.band(score)
        if coverage < policy.minCoverage then
          (
            build(Category.Unresolved, MatchPath.Probabilistic, List(Reasons.InsufficientCoverage)),
            cache,
            calls
          )
        else
          band match
            case Band.Accept =>
              (
                build(Category.Accepted, MatchPath.Probabilistic, List(Reasons.ScoreAccept)),
                cache,
                calls
              )
            case Band.Reject =>
              (
                build(Category.Rejected, MatchPath.Probabilistic, List(Reasons.ScoreReject)),
                cache,
                calls
              )
            case Band.Unresolved =>
              val base = List(Reasons.ScoreUnresolved)
              if !policy.inAdjudicationBand(score) then
                (
                  build(
                    Category.Unresolved,
                    MatchPath.Probabilistic,
                    base :+ Reasons.OutsideAdjudicationBand
                  ),
                  cache,
                  calls
                )
              else
                adjudicate(in, kind, policy, values, score, cfg, adjudicator, cache, calls) match
                  case Left(reason) =>
                    (
                      build(Category.Unresolved, MatchPath.Probabilistic, base :+ reason),
                      cache,
                      calls
                    )
                  case Right((rec, c2, n2)) =>
                    val cat = rec.decision match
                      case "accept" => Category.Accepted
                      case "reject" => Category.Rejected
                      case _ => Category.Unresolved
                    val reasons = base ++ rec.reasonCode.toList
                    (build(cat, MatchPath.LlmAdjudicated, reasons, adj = Some(rec)), c2, n2)

  /** Deterministic bibliographic rules.
    *   - work: equal non-empty title keys of at least 3 tokens, equal years, and author overlap >=
    *     0.5;
    *   - researcher: equal full names (full first given name, not initials) and coauthor overlap >=
    *     0.5.
    */
  def deterministicMatch(
      kind: String,
      l: EntityRecord,
      r: EntityRecord,
      values: List[FeatureValue]
  ): Boolean =
    def v(n: String) = values.find(_.name == n).flatMap(_.value)
    if kind == Kinds.Work then
      val (a, b) = (Text.titleKey(l.name), Text.titleKey(r.name))
      a.nonEmpty && a == b && a.split(' ').length >= 3 && l.year.isDefined && l.year == r.year &&
      v("author_overlap").exists(_ >= 0.5)
    else
      val (a, b) = (Names.parse(l.name), Names.parse(r.name))
      a.hasFullGiven && b.hasFullGiven && a.full == b.full && v("coauthor_overlap").exists(_ >= 0.5)

  def view(r: EntityRecord): RecordView =
    val ids = EntityRecord.normalizedIds(r).values.toList.map((s, v) => s"${s.wire}:$v").sorted
    RecordView(
      r.entityId,
      r.provenance.sourceDatasetId,
      r.provenance.sourceRecordId,
      r.name,
      r.year,
      r.venue,
      r.affiliation,
      r.coauthors,
      ids
    )

  def request(
      in: ResolutionInput,
      kind: String,
      policy: ScoringPolicy,
      values: List[FeatureValue],
      score: Double
  ): AdjudicationRequest =
    val (lv, rv) = (view(in.left), view(in.right))
    AdjudicationRequest(
      in.candidate.candidateId,
      kind,
      policy.version,
      lv,
      rv,
      Features.present(values),
      score,
      AdjudicationRequest.allowedIds(in.candidate.candidateId, lv, rv)
    )

  /** Left(reason) when the adjudicator is not consulted; Right(record) otherwise. */
  private def adjudicate(
      in: ResolutionInput,
      kind: String,
      policy: ScoringPolicy,
      values: List[FeatureValue],
      score: Double,
      cfg: ResolveConfig,
      adjudicator: Option[Adjudicator],
      cache: AdjudicationCache,
      calls: Int
  ): Either[String, (AdjudicationRecordV1, AdjudicationCache, Int)] =
    import AdjudicationResponse.Reasons as R
    adjudicator match
      case None => Left(R.Disabled)
      case Some(_) if !cfg.adjudication.enabled => Left(R.Disabled)
      case Some(adj) =>
        val req = request(in, kind, policy, values, score)
        val hash = req.inputHash
        val ac = cfg.adjudication
        val key = AdjudicationCache.key(hash, ac.promptVersion, ac.modelVersion, policy.version)
        cache.get(key) match
          case Some(hit) => Right((hit.copy(fromCache = true), cache, calls))
          case None if calls >= ac.maxCalls => Left(R.BudgetExhausted)
          case None =>
            val prompt = Prompt.load(ac.promptVersion).map(Prompt.render(_, req))
            val parsed: Either[String, ParsedResponse] = prompt match
              case Left(_) => Left(R.Error)
              case Right(p) =>
                try AdjudicationResponse.parse(adj.adjudicate(p, req), req.allowedEvidenceIds.toSet)
                catch case NonFatal(_) => Left(R.Error)
            val rec = AdjudicationRecordV1(
              schemaVersion = SchemaVersions.V1,
              cacheKey = key,
              inputHash = hash,
              modelVersion = ac.modelVersion,
              promptVersion = ac.promptVersion,
              policyVersion = policy.version,
              decision = parsed.fold(_ => "abstain", _.decision),
              rationale = parsed.fold(_ => "", _.rationale),
              evidenceIds = parsed.fold(_ => Nil, _.evidenceIds),
              reasonCode = parsed.fold(
                e => Some(e),
                p => Option.when(p.decision == "abstain")(R.Abstain)
              ),
              fromCache = false
            )
            Right((rec, cache.put(rec), calls + 1))
