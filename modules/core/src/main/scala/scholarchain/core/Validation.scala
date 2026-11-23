package scholarchain.core

import scala.util.Try
import upickle.default.*

/** Contract validation. Every validator collects all errors rather than stopping at the first.
  * Malformed stable IDs are rejected at decode time by the ID codecs (see [[Codec.decode]]).
  */
trait Validator[A]:
  def errors(a: A): List[String]

/** Puts every contract validator in implicit scope for callers. */
object Validator:
  export Validation.given

object Validation:
  type Errors = List[String]

  def validate[A](a: A)(using v: Validator[A]): Either[Errors, A] =
    v.errors(a) match
      case Nil => Right(a)
      case es => Left(es)

  def nonEmpty(field: String, s: String): Errors =
    if s.trim.isEmpty then List(s"$field must not be empty") else Nil

  def unitInterval(field: String, d: Double): Errors =
    if d.isNaN || d < 0.0 || d > 1.0 then List(s"$field must be within [0,1], got $d") else Nil

  def schemaVersion(kind: String, v: Int): Errors =
    if SchemaVersions.Supported.contains(v) then Nil
    else
      List(
        s"$kind: unsupported schemaVersion $v (supported: ${SchemaVersions.Supported.toList.sorted.mkString(",")})"
      )

  def window(field: String, w: TimeWindow): Errors =
    if w.startYear > w.endYear then List(s"$field: startYear ${w.startYear} > endYear ${w.endYear}")
    else Nil

  def orderedPair(a: ResearcherId, b: ResearcherId): Errors =
    val c = a.value.compareTo(b.value)
    if c == 0 then List(s"pair endpoints are identical: '${a.value}'")
    else if c > 0 then List(s"pair endpoints unordered: '${a.value}' must be < '${b.value}'")
    else Nil

  def provenance(field: String, p: Provenance): Errors =
    nonEmpty(s"$field.sourceDatasetId", p.sourceDatasetId) ++
      nonEmpty(s"$field.sourceRecordId", p.sourceRecordId) ++
      nonEmpty(s"$field.stage", p.stage) ++
      nonEmpty(s"$field.stageVersion", p.stageVersion)

  def provenanceLinks(field: String, ps: List[Provenance]): Errors =
    if ps.isEmpty then List(s"$field must contain at least one provenance link")
    else ps.zipWithIndex.flatMap((p, i) => provenance(s"$field[$i]", p))

  given Validator[WorkRecord] = r =>
    schemaVersion("WorkRecord", r.schemaVersion) ++ nonEmpty("title", r.title) ++
      provenance("provenance", r.provenance)

  given Validator[AuthorMention] = r =>
    schemaVersion("AuthorMention", r.schemaVersion) ++ nonEmpty("mentionId", r.mentionId) ++
      nonEmpty("rawName", r.rawName) ++ provenance("provenance", r.provenance)

  given Validator[CanonicalResearcher] = r =>
    schemaVersion("CanonicalResearcher", r.schemaVersion) ++
      nonEmpty("displayName", r.displayName) ++
      (if r.mentionIds.isEmpty then List("mentionIds must not be empty") else Nil) ++
      provenanceLinks("provenance", r.provenance)

  given Validator[AuthorshipRecord] = r =>
    schemaVersion("AuthorshipRecord", r.schemaVersion) ++ nonEmpty("mentionId", r.mentionId) ++
      provenance("provenance", r.provenance)

  given Validator[PublicationTeam] = r =>
    schemaVersion("PublicationTeam", r.schemaVersion) ++
      (if r.researcherIds.distinct.size != r.researcherIds.size then
         List("researcherIds must be distinct")
       else Nil) ++
      provenanceLinks("provenance", r.provenance)

  given Validator[CoauthorPairCandidate] = r =>
    schemaVersion("CoauthorPairCandidate", r.schemaVersion) ++
      orderedPair(r.researcherA, r.researcherB) ++ provenance("provenance", r.provenance)

  given Validator[CoauthorEdge] = r =>
    val pairErrors = orderedPair(r.researcherA, r.researcherB)
    val idErrors =
      if pairErrors.nonEmpty then Nil
      else
        CanonicalPair.of(r.researcherA, r.researcherB) match
          case Right(p) if CoauthorEdgeId.derive(p, r.window, r.policyVersion) != r.edgeId =>
            List("edgeId does not match its derivation from (pair, window, policyVersion)")
          case _ => Nil
    schemaVersion("CoauthorEdge", r.schemaVersion) ++ pairErrors ++ idErrors ++
      window("window", r.window) ++ nonEmpty("policyVersion", r.policyVersion) ++
      (if r.weight.isNaN || r.weight < 0.0 then List("weight must be >= 0") else Nil) ++
      provenanceLinks("provenance", r.provenance)

  given Validator[ResearcherMetrics] = r =>
    schemaVersion("ResearcherMetrics", r.schemaVersion) ++ window("window", r.window) ++
      provenanceLinks("provenance", r.provenance)

  given Validator[Venue] = r =>
    schemaVersion("Venue", r.schemaVersion) ++ nonEmpty("venueId", r.venueId) ++
      provenance("provenance", r.provenance)

  given Validator[Institution] = r =>
    schemaVersion("Institution", r.schemaVersion) ++ nonEmpty("institutionId", r.institutionId) ++
      provenance("provenance", r.provenance)

  given Validator[Topic] = r =>
    schemaVersion("Topic", r.schemaVersion) ++ nonEmpty("topicId", r.topicId) ++
      provenance("provenance", r.provenance)

  given Validator[MatchDecision] = r =>
    schemaVersion("MatchDecision", r.schemaVersion) ++ unitInterval("score", r.score) ++
      unitInterval("threshold", r.threshold) ++ nonEmpty("policyVersion", r.policyVersion) ++
      r.features.flatMap(f => nonEmpty("feature.name", f.name)) ++
      provenance("provenance", r.provenance)

  given Validator[GraphNode] = r =>
    schemaVersion("GraphNode", r.schemaVersion) ++ nonEmpty("nodeId", r.nodeId) ++
      provenanceLinks("provenance", r.provenance)

  given Validator[GraphEdge] = r =>
    schemaVersion("GraphEdge", r.schemaVersion) ++ nonEmpty("edgeType", r.edgeType) ++
      (if r.fromId == r.toId then List("graph edge endpoints are identical") else Nil) ++
      provenanceLinks("provenance", r.provenance)

  given Validator[EvidenceItem] = r =>
    schemaVersion("EvidenceItem", r.schemaVersion) ++ unitInterval("confidence", r.confidence) ++
      provenance("provenance", r.provenance)

  given Validator[EvidenceBundle] = r =>
    val ev = summon[Validator[EvidenceItem]]
    schemaVersion("EvidenceBundle", r.schemaVersion) ++ r.items.flatMap(ev.errors) ++
      provenanceLinks("provenance", r.provenance)

  given Validator[QueryPlan] = r =>
    schemaVersion("QueryPlan", r.schemaVersion) ++ nonEmpty("question", r.question) ++
      provenance("provenance", r.provenance)

  given Validator[AnswerClaim] = r =>
    schemaVersion("AnswerClaim", r.schemaVersion) ++ unitInterval("confidence", r.confidence) ++
      (if r.status == VerificationStatus.Verified && r.evidenceIds.isEmpty then
         List("verified claim must cite at least one evidenceId")
       else Nil) ++
      provenanceLinks("provenance", r.provenance)

  given Validator[AnswerResponse] = r =>
    val cv = summon[Validator[AnswerClaim]]
    val cited = r.bundle.items.map(_.evidenceId).toSet
    schemaVersion("AnswerResponse", r.schemaVersion) ++ r.claims.flatMap(cv.errors) ++
      summon[Validator[EvidenceBundle]].errors(r.bundle) ++
      r.claims
        .flatMap(_.evidenceIds.filterNot(cited))
        .map(e => s"claim cites evidence not in bundle: '${e.value}'") ++
      provenanceLinks("provenance", r.provenance)

  given Validator[RecordedRunManifest] = r =>
    schemaVersion("RunManifest", r.manifest.schemaVersion) ++
      (if r.manifest.runId != r.runId then List("runId does not match manifest derivation")
       else Nil)

object Codec:
  def encode[A: ReadWriter](a: A): String = write(a)

  /** Decode JSON then validate; decoding failures (including malformed IDs) become errors. */
  def decode[A: ReadWriter: Validator](json: String): Either[List[String], A] =
    Try(read[A](json)).toEither.left
      .map(e => List(s"decode failed: ${e.getMessage}"))
      .flatMap(a => Validation.validate(a))
