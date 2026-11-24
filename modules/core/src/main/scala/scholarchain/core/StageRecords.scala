package scholarchain.core

import upickle.default.*

/** Hadoop-stage wire formats (schema version 1), shared with downstream stages. Promoted from
  * `modules/hadoop` verbatim: the JSON wire format is unchanged. Core records are reused wherever
  * they fit.
  */
object HadoopFormats:
  val V1: Int = 1
  val RejectFormat: String = "hadoop-reject-v1"
  val FeatureVersion: String = "hadoop-features-v1"

/** A rejected input (or an overflow / conflict loser), never silently dropped. */
final case class RejectRecordV1(
    schemaVersion: Int,
    rejectFormat: String,
    reasonCode: String,
    detail: String,
    sourceDatasetId: String,
    sourceRecordId: String,
    excerpt: String,
    provenance: Provenance
) derives ReadWriter

/** A raw external identifier observed on an entity, before normalization. */
final case class ExternalIdV1(
    schemaVersion: Int,
    entityType: String,
    entityId: String,
    scheme: String,
    rawValue: String,
    provenance: Provenance
) derives ReadWriter

final case class IdentifierRef(entityType: String, entityId: String, provenance: Provenance)
    derives ReadWriter

/** One normalized identifier key (`scheme:value`) with every entity that carries it. */
final case class IdentifierKeyV1(
    schemaVersion: Int,
    key: String,
    scheme: String,
    value: String,
    refs: List[IdentifierRef],
    distinctEntities: Int,
    crossSource: Boolean,
    conflict: Boolean,
    provenance: List[Provenance]
) derives ReadWriter

/** A person record: dblp `www` homepage records and ORCID records. */
final case class PersonProfileV1(
    schemaVersion: Int,
    profileId: String,
    sourceType: SourceType,
    names: List[String],
    orcid: Option[String],
    urls: List[String],
    claimedWorkIds: List[WorkId],
    provenance: Provenance
) derives ReadWriter

/** Work fields that `WorkRecord` has no slot for: record type, URLs (dblp `ee`/`url`), abstract. */
final case class WorkDetailV1(
    schemaVersion: Int,
    workId: WorkId,
    recordType: String,
    urls: List[String],
    abstractText: Option[String],
    provenance: Provenance
) derives ReadWriter

/** Per-mention context for researcher blocking (built by the teams job). */
final case class MentionContextV1(
    schemaVersion: Int,
    mentionId: String,
    workId: WorkId,
    researcherId: ResearcherId,
    position: Int,
    rawName: String,
    coauthorNames: List[String],
    year: Option[Int],
    venue: Option[String],
    affiliation: Option[String],
    orcid: Option[String],
    provenance: Provenance
) derives ReadWriter

/** An unordered coauthor pair from one paper, with both positions and mentions. */
final case class PairCandidateV1(
    schemaVersion: Int,
    candidate: CoauthorPairCandidate,
    mentionA: String,
    mentionB: String,
    positionA: Int,
    positionB: Int
) derives ReadWriter

final case class GiantTeamV1(
    schemaVersion: Int,
    workId: WorkId,
    teamSize: Int,
    threshold: Int,
    potentialPairs: Long,
    pairsEmitted: Boolean,
    provenance: Provenance
) derives ReadWriter

/** Blocking member. `kind` is `researcher` (memberId = mention ID) or `work` (memberId = work ID).
  */
final case class BlockMemberV1(
    schemaVersion: Int,
    kind: String,
    memberId: String,
    workId: String,
    name: String,
    year: Option[Int],
    venue: Option[String],
    affiliation: Option[String],
    orcid: Option[String],
    doi: Option[String],
    coauthors: List[String],
    provenance: Provenance
) derives ReadWriter

final case class BlockV1(
    schemaVersion: Int,
    blockKey: String,
    kind: String,
    members: List[BlockMemberV1],
    observedSize: Int,
    overflowCount: Int,
    cap: Int,
    provenance: List[Provenance]
) derives ReadWriter

/** A blocked pair with deterministic features; entity resolution scores it. */
final case class MatchCandidateV1(
    schemaVersion: Int,
    candidateId: String,
    kind: String,
    leftId: String,
    rightId: String,
    blockKeys: List[String],
    features: List[MatchFeature],
    featureVersion: String,
    provenance: List[Provenance]
) derives ReadWriter
