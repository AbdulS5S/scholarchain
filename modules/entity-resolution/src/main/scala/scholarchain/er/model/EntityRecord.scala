package scholarchain.er.model

import scholarchain.core.{BlockMemberV1, Provenance}
import scholarchain.er.normalize.{IdScheme, Identifiers}
import upickle.default.*

object Kinds:
  val Researcher: String = "researcher"
  val Work: String = "work"
  val All: Set[String] = Set(Researcher, Work)

/** Source traceability of one side of a candidate pair. */
final case class SourceRef(side: String, sourceDatasetId: String, sourceRecordId: String)
    derives ReadWriter

/** Module-local resolvable view of one entity (schema `er-entity-v1`). Built from core
  * [[BlockMemberV1]] plus optional enrichments that the block member has no slot for.
  *
  *   - researcher: `entityId` is the mention ID, `name` the raw author name, `coauthors` the other
  *     author names on the same work, `position`/`teamSize` the 0-based author position.
  *   - work: `entityId` is the work ID, `name` the title, `coauthors` the full author list.
  *
  * `externalIds` maps an [[IdScheme]] wire name to the raw (unnormalized) value. `references` is
  * the optional citation neighborhood (raw referenced-work identifiers); `None` means unknown.
  */
final case class EntityRecord(
    kind: String,
    entityId: String,
    workId: String,
    name: String,
    year: Option[Int],
    venue: Option[String],
    affiliation: Option[String],
    position: Option[Int],
    teamSize: Option[Int],
    coauthors: List[String],
    externalIds: Map[String, String],
    references: Option[List[String]],
    provenance: Provenance
) derives ReadWriter:
  def sourceRef(side: String): SourceRef =
    SourceRef(side, provenance.sourceDatasetId, provenance.sourceRecordId)

/** Normalized identifiers of one record plus the reason codes of values that failed to normalize
  * (kept, never silently dropped).
  */
final case class NormalizedIds(values: Map[IdScheme, String], issues: List[String])

object EntityRecord:
  val SchemaVersion: String = "er-entity-v1"

  def fromBlockMember(
      m: BlockMemberV1,
      extraIds: Map[String, String] = Map.empty,
      position: Option[Int] = None,
      teamSize: Option[Int] = None,
      references: Option[List[String]] = None
  ): EntityRecord =
    val idScheme = if m.kind == Kinds.Researcher then IdScheme.Orcid else IdScheme.Doi
    val own = (if m.kind == Kinds.Researcher then m.orcid else m.doi).map(idScheme.wire -> _)
    EntityRecord(
      kind = m.kind,
      entityId = m.memberId,
      workId = m.workId,
      name = m.name,
      year = m.year,
      venue = m.venue,
      affiliation = m.affiliation,
      position = position,
      teamSize = teamSize,
      coauthors = m.coauthors,
      externalIds = own.toMap ++ extraIds,
      references = references,
      provenance = m.provenance
    )

  /** Normalizes every external ID; unknown schemes and invalid values become issues. */
  def normalizedIds(r: EntityRecord): NormalizedIds =
    val results = r.externalIds.toList.sortBy(_._1).map { (scheme, raw) =>
      IdScheme.fromWire(scheme) match
        case None => Left(s"$scheme:unknown-scheme")
        case Some(s) => Identifiers.normalize(s, raw).map(s -> _).left.map(e => s"$scheme:$e")
    }
    NormalizedIds(
      results.collect { case Right(kv) => kv }.toMap,
      results.collect { case Left(e) => e }
    )
