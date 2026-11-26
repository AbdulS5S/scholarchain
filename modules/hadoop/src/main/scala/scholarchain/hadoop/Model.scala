package scholarchain.hadoop

import scholarchain.core.*
import upickle.default.*

/** Hadoop stage identity. Every record a stage writes carries `Provenance(stage = name,
  * stageVersion = version)`.
  */
final case class Stage(name: String, version: String)

object Stages:

  /** Core text-normalization version behind the blocking and candidate keys and features
    * (`StableHash.normalizeText`, currently [[StableHash.normalizeTextV3]]). Version history of the
    * key-dependent stages: `hadoop.blocking` and `hadoop.candidates` v1 used normalizeTextV2; v2
    * (Phase 11 repair 08) uses normalizeTextV3, which also strips format characters (`\p{Cf}`, e.g.
    * soft hyphen U+00AD). Bump both stages whenever this value changes.
    */
  val KeyNormalizationVersion: Int = 3

  val DblpExtract: Stage = Stage("hadoop.dblp-extract", "1")
  val ExternalNormalize: Stage = Stage("hadoop.external-normalize", "1")
  val Identifiers: Stage = Stage("hadoop.identifiers", "1")
  val Teams: Stage = Stage("hadoop.teams", "1")
  val Blocking: Stage = Stage("hadoop.blocking", "2")
  val Candidates: Stage = Stage("hadoop.candidates", "2")
  val Export: Stage = Stage("hadoop.graph-export", "1")
  val all: List[Stage] =
    List(DblpExtract, ExternalNormalize, Identifiers, Teams, Blocking, Candidates, Export)

/** Map-output payload of the candidates job: one co-blocked pair seen in one block. Stage wire
  * formats (`RejectRecordV1`, `BlockMemberV1`, `MatchCandidateV1`, ...) are defined in `core`.
  */
final case class CoBlockedV1(blockKey: String, left: BlockMemberV1, right: BlockMemberV1)
    derives ReadWriter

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
