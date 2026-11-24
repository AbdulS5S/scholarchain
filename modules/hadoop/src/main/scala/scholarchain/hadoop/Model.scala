package scholarchain.hadoop

import scholarchain.core.*
import upickle.default.*

/** Hadoop stage identity. Every record a stage writes carries `Provenance(stage = name,
  * stageVersion = version)`.
  */
final case class Stage(name: String, version: String)

object Stages:
  val DblpExtract: Stage = Stage("hadoop.dblp-extract", "1")
  val ExternalNormalize: Stage = Stage("hadoop.external-normalize", "1")
  val Identifiers: Stage = Stage("hadoop.identifiers", "1")
  val Teams: Stage = Stage("hadoop.teams", "1")
  val Blocking: Stage = Stage("hadoop.blocking", "1")
  val Candidates: Stage = Stage("hadoop.candidates", "1")
  val Export: Stage = Stage("hadoop.graph-export", "1")
  val all: List[Stage] =
    List(DblpExtract, ExternalNormalize, Identifiers, Teams, Blocking, Candidates, Export)

/** Hadoop-stage wire formats (schema version 1). These records are not in `core`: promoting any of
  * them into `core` is a domain-engineer follow-up. Core records are reused wherever they fit.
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

/** Map-output payload of the candidates job: one co-blocked pair seen in one block. */
final case class CoBlockedV1(blockKey: String, left: BlockMemberV1, right: BlockMemberV1)
    derives ReadWriter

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

object Prov:
  def of(dataset: String, recordId: String, stage: Stage, runId: RunId): Provenance =
    Provenance(dataset, recordId, stage.name, stage.version, runId)
  def restage(p: Provenance, stage: Stage, runId: RunId): Provenance =
    p.copy(stage = stage.name, stageVersion = stage.version, runId = runId)

object Rejects:
  val MaxExcerpt: Int = 512
  def of(
      reason: String,
      detail: String,
      dataset: String,
      recordId: String,
      raw: String,
      stage: Stage,
      runId: RunId
  ): RejectRecordV1 =
    RejectRecordV1(
      HadoopFormats.V1,
      HadoopFormats.RejectFormat,
      reason,
      detail,
      dataset,
      recordId,
      raw.take(MaxExcerpt),
      Prov.of(dataset, recordId, stage, runId)
    )

/** Reason codes written to `rejects/`. */
object Reasons:
  val MalformedXml = "malformed_xml"
  val MalformedJson = "malformed_json"
  val UnknownEntity = "unknown_xml_entity"
  val UnsupportedType = "unsupported_record_type"
  val MissingKey = "missing_key"
  val MissingTitle = "missing_title"
  val MissingAuthorName = "missing_author_name"
  val SchemaFailure = "schema_failure"
  val InvalidIdentifier = "invalid_identifier"
  val ConflictingDuplicate = "conflicting_duplicate_key"
  val MissingWork = "missing_work"
  val DuplicatePosition = "duplicate_author_position"
  val BlockOverflow = "block_overflow"
  val TruncatedRecord = "truncated_record"
