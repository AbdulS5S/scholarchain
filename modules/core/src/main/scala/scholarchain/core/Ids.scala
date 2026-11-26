package scholarchain.core

import scala.util.matching.Regex
import upickle.default.*

/** Stable identifiers (scheme version 1). Every derived ID is
  * `<prefix>:sc:v1:<StableHash.digest(domain, parts)>` (32 lowercase hex chars). Derivations are
  * frozen: a new derivation must use a new scheme version (`v2`) and keep `v1` parsing.
  */
private[core] object IdSupport:
  def hashed(prefix: String): Regex = ("^" + prefix + ":sc:v1:[0-9a-f]{32}$").r
  def codec[A](toS: A => String, parse: String => Either[String, A]): ReadWriter[A] =
    readwriter[String].bimap[A](toS, s => parse(s).fold(e => throw upickle.core.Abort(e), a => a))
  def check(kind: String, re: Regex, s: String): Either[String, String] =
    if re.matches(s) then Right(s) else Left(s"malformed $kind: '$s'")

/** `work:<namespace>:<authoritative source id>` (namespace `[a-z][a-z0-9-]*`, not `sc`; source id
  * without whitespace) or `work:sc:v1:<digest("work:v1", [norm(title), year|"", norm(venue)|""])>`
  * where `norm` is the frozen [[StableHash.normalizeTextV1]] (not the current `normalizeText`).
  */
opaque type WorkId = String
object WorkId:
  private val Derived = IdSupport.hashed("work")
  private val Sourced = "^work:([a-z][a-z0-9-]*):(\\S+)$".r
  def parse(s: String): Either[String, WorkId] =
    if Derived.matches(s) then Right(s)
    else
      s match
        case Sourced(ns, _) if ns != "sc" => Right(s)
        case _ => Left(s"malformed WorkId: '$s'")
  def fromSource(namespace: String, sourceId: String): Either[String, WorkId] =
    parse(s"work:$namespace:$sourceId")
  def derive(title: String, year: Option[Int], venue: Option[String]): WorkId =
    "work:sc:v1:" + StableHash.digest(
      "work:v1",
      Seq(
        StableHash.normalizeTextV1(title),
        year.fold("")(_.toString),
        venue.fold("")(StableHash.normalizeTextV1)
      )
    )

  /** Authoritative source ID when it forms a valid WorkId, else the derived hash ID. */
  def preferred(
      source: Option[(String, String)],
      title: String,
      year: Option[Int],
      venue: Option[String]
  ): WorkId =
    source.flatMap((ns, id) => fromSource(ns, id).toOption).getOrElse(derive(title, year, venue))
  extension (id: WorkId) def value: String = id
  given ReadWriter[WorkId] = IdSupport.codec[WorkId](a => a, parse)

/** `orcid:dddd-dddd-dddd-dddC` (ISO 7064 MOD 11-2 checksum validated) or
  * `researcher:sc:v1:<digest("researcher:v1", [anchorMentionId])>` where the anchor is chosen by
  * entity resolution (the lexicographically smallest member mention ID of the cluster).
  */
opaque type ResearcherId = String
object ResearcherId:
  private val Orcid = "^orcid:(\\d{4})-(\\d{4})-(\\d{4})-(\\d{3}[\\dX])$".r
  private val Derived = IdSupport.hashed("researcher")
  def orcidChecksumValid(digits16: String): Boolean =
    digits16.length == 16 && {
      val total = digits16.take(15).foldLeft(0)((t, c) => (t + c.asDigit) * 2)
      val result = (12 - total % 11) % 11
      val expected = if result == 10 then 'X' else ('0' + result).toChar
      digits16.last == expected
    }
  def parse(s: String): Either[String, ResearcherId] = s match
    case Orcid(a, b, c, d) =>
      if orcidChecksumValid(a + b + c + d) then Right(s)
      else Left(s"ORCID checksum invalid: '$s'")
    case _ if Derived.matches(s) => Right(s)
    case _ => Left(s"malformed ResearcherId: '$s'")

  /** Accepts `dddd-dddd-dddd-dddC` optionally prefixed by `https://orcid.org/`. */
  def fromOrcid(raw: String): Either[String, ResearcherId] =
    parse("orcid:" + raw.trim.stripPrefix("https://orcid.org/").toUpperCase(java.util.Locale.ROOT))
  def derive(anchorMentionId: String): ResearcherId =
    "researcher:sc:v1:" + StableHash.digest("researcher:v1", Seq(anchorMentionId))
  extension (id: ResearcherId) def value: String = id
  given ReadWriter[ResearcherId] = IdSupport.codec[ResearcherId](a => a, parse)
  given Ordering[ResearcherId] = Ordering.String

/** `coedge:sc:v1:<digest("coauthor-edge:v1", [a, b, startYear, endYear, policyVersion])>` with
  * `a < b` from [[CanonicalPair]].
  */
opaque type CoauthorEdgeId = String
object CoauthorEdgeId:
  private val Re = IdSupport.hashed("coedge")
  def parse(s: String): Either[String, CoauthorEdgeId] = IdSupport.check("CoauthorEdgeId", Re, s)
  def derive(pair: CanonicalPair, window: TimeWindow, policyVersion: String): CoauthorEdgeId =
    "coedge:sc:v1:" + StableHash.digest(
      "coauthor-edge:v1",
      Seq(
        pair.a: String,
        pair.b: String,
        window.startYear.toString,
        window.endYear.toString,
        policyVersion
      )
    )
  extension (id: CoauthorEdgeId) def value: String = id
  given ReadWriter[CoauthorEdgeId] = IdSupport.codec[CoauthorEdgeId](a => a, parse)

private[core] def textDocParts(
    entityId: String,
    sourceVersion: String,
    documentType: String,
    ordinal: Option[Int],
    text: String
): Seq[String] =
  Seq(
    entityId,
    sourceVersion,
    documentType,
    ordinal.fold("")(_.toString),
    StableHash.sha256Hex(text)
  )

/** `chunk:sc:v1:<digest("chunk:v1", [entityId, sourceVersion, documentType, ordinal|"",
  * sha256Hex(text)])>`.
  */
opaque type ChunkId = String
object ChunkId:
  private val Re = IdSupport.hashed("chunk")
  def parse(s: String): Either[String, ChunkId] = IdSupport.check("ChunkId", Re, s)
  def derive(
      entityId: String,
      sourceVersion: String,
      documentType: String,
      ordinal: Option[Int],
      text: String
  ): ChunkId =
    "chunk:sc:v1:" + StableHash.digest(
      "chunk:v1",
      textDocParts(entityId, sourceVersion, documentType, ordinal, text)
    )
  extension (id: ChunkId) def value: String = id
  given ReadWriter[ChunkId] = IdSupport.codec[ChunkId](a => a, parse)

/** Same inputs as [[ChunkId]] under domain `profile:v1` and prefix `profile`. */
opaque type ProfileId = String
object ProfileId:
  private val Re = IdSupport.hashed("profile")
  def parse(s: String): Either[String, ProfileId] = IdSupport.check("ProfileId", Re, s)
  def derive(
      entityId: String,
      sourceVersion: String,
      documentType: String,
      ordinal: Option[Int],
      text: String
  ): ProfileId =
    "profile:sc:v1:" + StableHash.digest(
      "profile:v1",
      textDocParts(entityId, sourceVersion, documentType, ordinal, text)
    )
  extension (id: ProfileId) def value: String = id
  given ReadWriter[ProfileId] = IdSupport.codec[ProfileId](a => a, parse)

/** One graph or metric fact inside Graph-RAG runtime evidence (input of
  * [[EvidenceId.deriveGraph]]). `runId` is the run (or `+`-joined runs) that produced the fact.
  */
final case class EvidenceFact(subjectId: String, name: String, value: String, runId: String)
    derives ReadWriter
object EvidenceFact:
  given Ordering[EvidenceFact] = Ordering.by(f => (f.subjectId, f.name, f.value, f.runId))

/** Evidence identifier. Three schemes, all accepted by [[EvidenceId.parse]]:
  *
  *   - Scheme v1 (source evidence, frozen): `evidence:sc:v1:<digest("evidence:v1",
  *     [evidenceType.wire, refId, sourceDatasetId, sourceRecordId, sha256Hex(content)])>`.
  *   - Scheme v2 graph (Graph-RAG deterministic graph and metric evidence):
  *     `evidence:sc:v2:graph:<digest("evidence:v2:graph", [kind, key, window, nSubjects,
  *     subject_1..n, nFacts, (subjectId, name, value, runId)_1..m])>` where `window` is
  *     `"<startYear>-<endYear>"` or `""`, subjects are sorted and de-duplicated, and facts are
  *     de-duplicated and sorted by `(subjectId, name, value, runId)`, each fact contributing four
  *     length-prefixed elements.
  *   - Scheme v2 semantic (Graph-RAG semantic context):
  *     `evidence:sc:v2:semantic:<digest("evidence:v2:semantic", [index, vectorKey, textSha256,
  *     modelVersion])>`.
  *
  * Migration note (v1 -> v2, Phase 11 repair 03): v2 is additive. No v1 derivation changed and
  * every v1 id still parses. v2 replaces the rag-local `ev:g:` / `ev:s:` scheme (domains
  * `evidence-graph:v1` and `evidence-semantic:v1`); those ids are not core ids, are not accepted
  * here, and have different digests (v2 frames subject and fact counts explicitly), so persisted
  * rag ids must be re-derived from their content, not rewritten by prefix.
  */
opaque type EvidenceId = String
object EvidenceId:
  private val Re = IdSupport.hashed("evidence")
  private val GraphV2 = "^evidence:sc:v2:graph:[0-9a-f]{32}$".r
  private val SemanticV2 = "^evidence:sc:v2:semantic:[0-9a-f]{32}$".r
  val GraphV2Prefix: String = "evidence:sc:v2:graph:"
  val SemanticV2Prefix: String = "evidence:sc:v2:semantic:"
  def parse(s: String): Either[String, EvidenceId] =
    if Re.matches(s) || GraphV2.matches(s) || SemanticV2.matches(s) then Right(s)
    else Left(s"malformed EvidenceId: '$s'")

  /** Scheme v2 graph evidence id; see [[EvidenceId]]. `kind` is the evidence kind name. */
  def deriveGraph(
      kind: String,
      key: String,
      window: Option[TimeWindow],
      subjects: Seq[String],
      facts: Seq[EvidenceFact]
  ): EvidenceId =
    val subs = subjects.distinct.sorted
    val fs = facts.distinct.sorted
    GraphV2Prefix + StableHash.digest(
      "evidence:v2:graph",
      Seq(kind, key, window.fold("")(w => s"${w.startYear}-${w.endYear}"), subs.size.toString) ++
        subs ++ (fs.size.toString +: fs.flatMap(f => Seq(f.subjectId, f.name, f.value, f.runId)))
    )

  /** Scheme v2 semantic-context evidence id; see [[EvidenceId]]. */
  def deriveSemantic(
      index: String,
      vectorKey: String,
      textSha256: String,
      modelVersion: String
  ): EvidenceId =
    SemanticV2Prefix + StableHash.digest(
      "evidence:v2:semantic",
      Seq(index, vectorKey, textSha256, modelVersion)
    )
  def derive(
      evidenceType: EvidenceType,
      refId: String,
      sourceDatasetId: String,
      sourceRecordId: String,
      content: String
  ): EvidenceId =
    "evidence:sc:v1:" + StableHash.digest(
      "evidence:v1",
      Seq(evidenceType.wire, refId, sourceDatasetId, sourceRecordId, StableHash.sha256Hex(content))
    )
  extension (id: EvidenceId)
    def value: String = id

    /** True only for scheme v2 semantic context. */
    def isSemantic: Boolean = id.startsWith(SemanticV2Prefix)

    /** True only for scheme v2 graph and metric evidence. */
    def isGraph: Boolean = id.startsWith(GraphV2Prefix)

    /** True only for scheme v1 source evidence. */
    def isSource: Boolean = id.startsWith("evidence:sc:v1:")
  given ReadWriter[EvidenceId] = IdSupport.codec[EvidenceId](a => a, parse)
  given Ordering[EvidenceId] = Ordering.String

/** `gedge:sc:v1:<digest("graph-edge:v1", [edgeType, "d"|"u", from, to, policyVersion, n,
  * evidenceId_1..n])>`. Undirected edges sort endpoints lexicographically; evidence IDs are sorted
  * and de-duplicated.
  */
opaque type GraphEdgeId = String
object GraphEdgeId:
  private val Re = IdSupport.hashed("gedge")
  def parse(s: String): Either[String, GraphEdgeId] = IdSupport.check("GraphEdgeId", Re, s)
  def derive(
      edgeType: String,
      from: String,
      to: String,
      directed: Boolean,
      policyVersion: String,
      evidenceIds: Seq[EvidenceId]
  ): GraphEdgeId =
    val (x, y) = if directed || from <= to then (from, to) else (to, from)
    val ev = evidenceIds.map(e => e: String).distinct.sorted
    "gedge:sc:v1:" + StableHash.digest(
      "graph-edge:v1",
      Seq(edgeType, if directed then "d" else "u", x, y, policyVersion, ev.size.toString) ++ ev
    )
  extension (id: GraphEdgeId) def value: String = id
  given ReadWriter[GraphEdgeId] = IdSupport.codec[GraphEdgeId](a => a, parse)

/** Timestamp-independent: `run:sc:v1:<digest("run:v1", [pipelineVersion, configHash, seed, n,
  * snapshotId_1..n])>` over the sorted, de-duplicated input snapshot IDs of a [[RunManifest]].
  */
opaque type RunId = String
object RunId:
  private val Re = IdSupport.hashed("run")
  def parse(s: String): Either[String, RunId] = IdSupport.check("RunId", Re, s)
  def derive(m: RunManifest): RunId =
    val snaps = m.inputSnapshotIds.distinct.sorted
    "run:sc:v1:" + StableHash.digest(
      "run:v1",
      Seq(m.pipelineVersion, m.configHash, m.seed.toString, snaps.size.toString) ++ snaps
    )
  extension (id: RunId) def value: String = id
  given ReadWriter[RunId] = IdSupport.codec[RunId](a => a, parse)

/** Author-mention ID convention: `mention:<workId>#<position>`, where `position` is the author's
  * position on the work. Frozen; returns a plain `String` so the wire format of mention-bearing
  * records is unchanged.
  */
object MentionId:
  def derive(workId: WorkId, position: Int): String = s"mention:${workId.value}#$position"

/** Match-candidate ID (frozen, the Phase 4 Hadoop derivation moved into core):
  * `cand:hd:v1:<digest("match-candidate:v1", [kind, left, right])>` where `left < right` (String
  * ordering). The pair is canonicalized here: arguments are swapped when `left > right`, so the ID
  * of an unordered pair does not depend on caller order. Hadoop always passes members sorted by
  * member ID (distinct), so its Phase 4 `MatchCandidateV1.candidateId` values are unchanged.
  * Returns a plain `String` so the `MatchCandidateV1` wire format is unchanged.
  */
object CandidateId:
  def derive(kind: String, left: String, right: String): String =
    val (a, b) = if left <= right then (left, right) else (right, left)
    "cand:hd:v1:" + StableHash.digest("match-candidate:v1", Seq(kind, a, b))

/** Institution ID (scheme v1). Authoritative: `institution:ror:<ror>` where `<ror>` is the 9-char
  * lowercase ROR identifier (`0` + 6 Crockford base32 chars + 2 digits), accepted with or without
  * the `https://ror.org/` prefix. Otherwise
  * `institution:sc:v1:<digest("institution:v1", [normalizeTextV2(name)])>`. The name normalization
  * is pinned to [[StableHash.normalizeTextV2]] and never changes for scheme v1. Callers should
  * reject blank names before deriving.
  */
opaque type InstitutionId = String
object InstitutionId:
  private val Derived = IdSupport.hashed("institution")
  private val Ror = "^institution:ror:0[0-9a-hjkmnp-tv-z]{6}[0-9]{2}$".r
  def parse(s: String): Either[String, InstitutionId] =
    if Derived.matches(s) || Ror.matches(s) then Right(s)
    else Left(s"malformed InstitutionId: '$s'")
  def fromRor(raw: String): Either[String, InstitutionId] =
    val r = raw.trim.toLowerCase(java.util.Locale.ROOT)
    parse("institution:ror:" + r.stripPrefix("https://ror.org/").stripPrefix("http://ror.org/"))
  def fromName(name: String): InstitutionId =
    "institution:sc:v1:" + StableHash.digest(
      "institution:v1",
      Seq(StableHash.normalizeTextV2(name))
    )

  /** Valid ROR when present, else the normalized-name hash. */
  def derive(ror: Option[String], name: String): InstitutionId =
    ror.flatMap(r => fromRor(r).toOption).getOrElse(fromName(name))
  extension (id: InstitutionId) def value: String = id
  given ReadWriter[InstitutionId] = IdSupport.codec[InstitutionId](a => a, parse)
  given Ordering[InstitutionId] = Ordering.String

/** Venue ID (scheme v1). Authoritative: `venue:issn:NNNN-NNNC` (ISSN mod-11 checksum validated,
  * check character `X` upper case), accepted as `NNNNNNNC` or `NNNN-NNNC`, optionally prefixed by
  * `issn:`. Otherwise `venue:sc:v1:<digest("venue:v1", [normalizeTextV2(name)])>`.
  */
opaque type VenueId = String
object VenueId:
  private val Derived = IdSupport.hashed("venue")
  private val Issn = "^venue:issn:(\\d{4})-(\\d{3}[\\dX])$".r
  def issnChecksumValid(digits8: String): Boolean =
    digits8.length == 8 && digits8.take(7).forall(_.isDigit) && {
      val sum = digits8.take(7).zipWithIndex.map((c, i) => c.asDigit * (8 - i)).sum
      val r = (11 - sum % 11) % 11
      digits8.last == (if r == 10 then 'X' else ('0' + r).toChar)
    }
  def parse(s: String): Either[String, VenueId] = s match
    case Issn(a, b) =>
      if issnChecksumValid(a + b) then Right(s) else Left(s"ISSN checksum invalid: '$s'")
    case _ if Derived.matches(s) => Right(s)
    case _ => Left(s"malformed VenueId: '$s'")
  def fromIssn(raw: String): Either[String, VenueId] =
    val d = raw.trim.toUpperCase(java.util.Locale.ROOT).stripPrefix("ISSN:").trim.replace("-", "")
    if d.length == 8 then parse(s"venue:issn:${d.take(4)}-${d.drop(4)}")
    else Left(s"malformed ISSN: '$raw'")
  def fromName(name: String): VenueId =
    "venue:sc:v1:" + StableHash.digest("venue:v1", Seq(StableHash.normalizeTextV2(name)))

  /** Valid ISSN when present, else the normalized-name hash. */
  def derive(issn: Option[String], name: String): VenueId =
    issn.flatMap(i => fromIssn(i).toOption).getOrElse(fromName(name))
  extension (id: VenueId) def value: String = id
  given ReadWriter[VenueId] = IdSupport.codec[VenueId](a => a, parse)
  given Ordering[VenueId] = Ordering.String

/** Topic ID (scheme v1). Authoritative: `topic:<namespace>:<external id>` (namespace
  * `[a-z][a-z0-9-]*`, not `sc`; external id without whitespace, case preserved). Otherwise
  * `topic:sc:v1:<digest("topic:v1", [normalizeTextV2(name)])>`.
  */
opaque type TopicId = String
object TopicId:
  private val Derived = IdSupport.hashed("topic")
  private val Sourced = "^topic:([a-z][a-z0-9-]*):(\\S+)$".r
  def parse(s: String): Either[String, TopicId] =
    if Derived.matches(s) then Right(s)
    else
      s match
        case Sourced(ns, _) if ns != "sc" => Right(s)
        case _ => Left(s"malformed TopicId: '$s'")
  def fromSource(namespace: String, externalId: String): Either[String, TopicId] =
    parse(s"topic:$namespace:${externalId.trim}")
  def fromName(name: String): TopicId =
    "topic:sc:v1:" + StableHash.digest("topic:v1", Seq(StableHash.normalizeTextV2(name)))

  /** Valid external `(namespace, id)` when present, else the normalized-name hash. */
  def derive(external: Option[(String, String)], name: String): TopicId =
    external.flatMap((ns, id) => fromSource(ns, id).toOption).getOrElse(fromName(name))
  extension (id: TopicId) def value: String = id
  given ReadWriter[TopicId] = IdSupport.codec[TopicId](a => a, parse)
  given Ordering[TopicId] = Ordering.String
