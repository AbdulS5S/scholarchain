package scholarchain.er.policy

import scholarchain.er.features.{FeatureValue, Features}
import scholarchain.er.model.Kinds

/** Score band of a probabilistic score under a policy. */
enum Band(val wire: String):
  case Accept extends Band("accept")
  case Unresolved extends Band("unresolved")
  case Reject extends Band("reject")

/** A versioned scoring policy for one entity kind.
  *
  * score = sum(w_i * v_i) / sum(w_i) over present features only (missing features do not count as
  * zero). `coverage` = sum of present weights / sum of all weights; when coverage is below
  * `minCoverage`, the decision cannot leave the unresolved band.
  *
  * Bands: accept when score >= `tAccept`; reject when score <= `tReject`; unresolved otherwise. LLM
  * adjudication may be requested only for unresolved scores in `[adjudicateLow, adjudicateHigh]`,
  * which must lie strictly inside `(tReject, tAccept)`.
  *
  * Any change to a weight, threshold, band, or reliability value requires a new `version`.
  */
final case class ScoringPolicy(
    version: String,
    kind: String,
    weights: List[(String, Double)],
    tAccept: Double,
    tReject: Double,
    adjudicateLow: Double,
    adjudicateHigh: Double,
    minCoverage: Double,
    sourceReliability: Map[String, Double],
    defaultReliability: Double
):
  def reliabilityOf(datasetId: String): Double =
    sourceReliability.getOrElse(datasetId, defaultReliability)

  def validate: Either[List[String], ScoringPolicy] =
    val known = Features.forKind(kind).map(_.name).toSet
    val errs = List(
      Option.when(!Kinds.All.contains(kind))(s"unknown kind '$kind'"),
      Option.when(version.trim.isEmpty)("empty policy version"),
      Option.when(weights.isEmpty)("no weights"),
      Option.when(weights.exists(_._2 <= 0.0))("weights must be > 0"),
      Option.when(weights.map(_._1).distinct.size != weights.size)("duplicate weight names"),
      Option.when(!weights.map(_._1).forall(known.contains))(
        s"weights name unknown features: ${weights.map(_._1).filterNot(known.contains).mkString(",")}"
      ),
      Option.when(!(0.0 <= tReject && tReject < tAccept && tAccept <= 1.0))(
        s"require 0 <= tReject < tAccept <= 1 (got $tReject, $tAccept)"
      ),
      Option.when(
        !(tReject < adjudicateLow && adjudicateLow <= adjudicateHigh && adjudicateHigh < tAccept)
      )(
        s"adjudication band [$adjudicateLow, $adjudicateHigh] must lie strictly inside ($tReject, $tAccept)"
      ),
      Option.when(!(0.0 <= minCoverage && minCoverage <= 1.0))("minCoverage outside [0,1]"),
      Option.when(
        (sourceReliability.values.toList :+ defaultReliability).exists(v => v < 0 || v > 1)
      )(
        "reliability outside [0,1]"
      )
    ).flatten
    if errs.isEmpty then Right(this) else Left(errs)

  private val totalWeight: Double = weights.map(_._2).sum

  /** (score, coverage), both rounded to 6 decimals. Score is 0 when no weighted feature is present.
    */
  def score(values: List[FeatureValue]): (Double, Double) =
    val byName = values.collect { case FeatureValue(n, Some(v)) => n -> v }.toMap
    val present = weights.flatMap((n, w) => byName.get(n).map(v => (w, v)))
    val pw = present.map(_._1).sum
    val s = if pw == 0.0 then 0.0 else present.map((w, v) => w * v).sum / pw
    (Features.round6(s), Features.round6(if totalWeight == 0.0 then 0.0 else pw / totalWeight))

  def band(score: Double): Band =
    if score >= tAccept then Band.Accept
    else if score <= tReject then Band.Reject
    else Band.Unresolved

  def inAdjudicationBand(score: Double): Boolean =
    band(score) == Band.Unresolved && score >= adjudicateLow && score <= adjudicateHigh

object Policies:
  /** Shared per-dataset reliabilities (dataset IDs from `datasets/dataset-manifest.yaml`). */
  val ReliabilityV1: Map[String, Double] =
    Map("crossref" -> 0.95, "orcid" -> 0.95, "openalex" -> 0.9, "dblp" -> 0.9)

  /** Researcher policy v1. Initial expert prior, NOT calibrated: no labeled calibration split
    * exists yet.
    */
  val ResearcherV1: ScoringPolicy = ScoringPolicy(
    version = "er-researcher-policy-v1",
    kind = Kinds.Researcher,
    weights = List(
      "researcher_name_similarity" -> 0.30,
      "initials_compatibility" -> 0.10,
      "author_order" -> 0.05,
      "coauthor_overlap" -> 0.20,
      "affiliation_compatibility" -> 0.10,
      "external_id_agreement" -> 0.20,
      "source_reliability" -> 0.05
    ),
    tAccept = 0.85,
    tReject = 0.45,
    adjudicateLow = 0.60,
    adjudicateHigh = 0.80,
    minCoverage = 0.50,
    sourceReliability = ReliabilityV1,
    defaultReliability = 0.5
  )

  /** Work policy v1. Initial expert prior, NOT calibrated. */
  val WorkV1: ScoringPolicy = ScoringPolicy(
    version = "er-work-policy-v1",
    kind = Kinds.Work,
    weights = List(
      "title_similarity" -> 0.40,
      "year_distance" -> 0.10,
      "venue_compatibility" -> 0.10,
      "author_overlap" -> 0.20,
      "external_id_agreement" -> 0.10,
      "citation_neighborhood_overlap" -> 0.05,
      "source_reliability" -> 0.05
    ),
    tAccept = 0.90,
    tReject = 0.50,
    adjudicateLow = 0.65,
    adjudicateHigh = 0.85,
    minCoverage = 0.50,
    sourceReliability = ReliabilityV1,
    defaultReliability = 0.5
  )

  def forKind(kind: String): ScoringPolicy =
    if kind == Kinds.Researcher then ResearcherV1 else WorkV1
