package scholarchain.core

import upickle.default.*

/** Serialization contract versions. Every record type below is at wire schema version 1. A breaking
  * change adds a new version here, keeps the old decoder, and documents a migration.
  */
object SchemaVersions:
  val V1: Int = 1
  val Current: Int = V1
  val Supported: Set[Int] = Set(V1)

final case class Provenance(
    sourceDatasetId: String,
    sourceRecordId: String,
    stage: String,
    stageVersion: String,
    runId: RunId
) derives ReadWriter

/** Inclusive year window. Valid only when `startYear <= endYear` (see [[Validation]]). */
final case class TimeWindow(startYear: Int, endYear: Int) derives ReadWriter

/** Two distinct researcher IDs ordered so that `a < b` (String.compareTo on the ID text). */
final case class CanonicalPair private (a: ResearcherId, b: ResearcherId)
object CanonicalPair:
  def of(x: ResearcherId, y: ResearcherId): Either[String, CanonicalPair] =
    val c = x.value.compareTo(y.value)
    if c == 0 then Left(s"pair endpoints are identical: '${x.value}'")
    else if c < 0 then Right(new CanonicalPair(x, y))
    else Right(new CanonicalPair(y, x))

/** Immutable run manifest; the run ID is derived from it and stored with it. */
final case class RunManifest(
    schemaVersion: Int,
    pipelineVersion: String,
    configHash: String,
    inputSnapshotIds: List[String],
    seed: Long
) derives ReadWriter:
  def runId: RunId = RunId.derive(this)

final case class RecordedRunManifest(manifest: RunManifest, runId: RunId) derives ReadWriter
object RecordedRunManifest:
  def of(manifest: RunManifest): RecordedRunManifest = RecordedRunManifest(manifest, manifest.runId)

final case class WorkRecord(
    schemaVersion: Int,
    workId: WorkId,
    title: String,
    year: Option[Int],
    venueId: Option[String],
    doi: Option[String],
    sourceType: SourceType,
    topicIds: List[String],
    provenance: Provenance
) derives ReadWriter

final case class AuthorMention(
    schemaVersion: Int,
    mentionId: String,
    workId: WorkId,
    position: Int,
    rawName: String,
    orcid: Option[String],
    affiliationRaw: Option[String],
    provenance: Provenance
) derives ReadWriter

final case class CanonicalResearcher(
    schemaVersion: Int,
    researcherId: ResearcherId,
    displayName: String,
    mentionIds: List[String],
    institutionIds: List[String],
    provenance: List[Provenance]
) derives ReadWriter

final case class AuthorshipRecord(
    schemaVersion: Int,
    workId: WorkId,
    researcherId: ResearcherId,
    mentionId: String,
    position: Int,
    provenance: Provenance
) derives ReadWriter

final case class PublicationTeam(
    schemaVersion: Int,
    workId: WorkId,
    researcherIds: List[ResearcherId],
    year: Option[Int],
    provenance: List[Provenance]
) derives ReadWriter

final case class CoauthorPairCandidate(
    schemaVersion: Int,
    researcherA: ResearcherId,
    researcherB: ResearcherId,
    workId: WorkId,
    year: Option[Int],
    provenance: Provenance
) derives ReadWriter

final case class CoauthorEdge(
    schemaVersion: Int,
    edgeId: CoauthorEdgeId,
    researcherA: ResearcherId,
    researcherB: ResearcherId,
    window: TimeWindow,
    policyVersion: String,
    workIds: List[WorkId],
    weight: Double,
    provenance: List[Provenance]
) derives ReadWriter

final case class MetricValue(metric: CollaborationMetric, value: Double) derives ReadWriter

final case class ResearcherMetrics(
    schemaVersion: Int,
    researcherId: ResearcherId,
    window: TimeWindow,
    metrics: List[MetricValue],
    provenance: List[Provenance]
) derives ReadWriter

final case class Venue(
    schemaVersion: Int,
    venueId: String,
    name: String,
    issn: Option[String],
    provenance: Provenance
) derives ReadWriter

final case class Institution(
    schemaVersion: Int,
    institutionId: String,
    name: String,
    countryCode: Option[String],
    provenance: Provenance
) derives ReadWriter

final case class Topic(
    schemaVersion: Int,
    topicId: String,
    label: String,
    provenance: Provenance
) derives ReadWriter

final case class MatchFeature(name: String, value: Double) derives ReadWriter

final case class MatchDecision(
    schemaVersion: Int,
    decisionId: String,
    leftId: String,
    rightId: String,
    features: List[MatchFeature],
    score: Double,
    threshold: Double,
    policyVersion: String,
    outcome: MatchOutcome,
    provenance: Provenance
) derives ReadWriter

final case class GraphNode(
    schemaVersion: Int,
    nodeId: String,
    label: String,
    properties: Map[String, String],
    provenance: List[Provenance]
) derives ReadWriter

final case class GraphEdge(
    schemaVersion: Int,
    edgeId: GraphEdgeId,
    edgeType: String,
    fromId: String,
    toId: String,
    directed: Boolean,
    policyVersion: String,
    evidenceIds: List[EvidenceId],
    provenance: List[Provenance]
) derives ReadWriter

final case class EvidenceItem(
    schemaVersion: Int,
    evidenceId: EvidenceId,
    evidenceType: EvidenceType,
    refId: String,
    excerpt: Option[String],
    confidence: Double,
    provenance: Provenance
) derives ReadWriter

final case class EvidencePath(
    nodeIds: List[String],
    edgeIds: List[GraphEdgeId],
    evidenceIds: List[EvidenceId]
) derives ReadWriter

final case class EvidenceBundle(
    schemaVersion: Int,
    bundleId: String,
    queryPlanId: String,
    items: List[EvidenceItem],
    paths: List[EvidencePath],
    provenance: List[Provenance]
) derives ReadWriter

final case class QueryStep(
    operation: QueryOperation,
    target: String,
    parameters: Map[String, String]
) derives ReadWriter

final case class QueryPlan(
    schemaVersion: Int,
    planId: String,
    question: String,
    steps: List[QueryStep],
    provenance: Provenance
) derives ReadWriter

final case class AnswerClaim(
    schemaVersion: Int,
    claimId: String,
    text: String,
    status: VerificationStatus,
    confidence: Double,
    evidenceIds: List[EvidenceId],
    provenance: List[Provenance]
) derives ReadWriter

final case class AnswerResponse(
    schemaVersion: Int,
    answerId: String,
    question: String,
    claims: List[AnswerClaim],
    bundle: EvidenceBundle,
    provenance: List[Provenance]
) derives ReadWriter
