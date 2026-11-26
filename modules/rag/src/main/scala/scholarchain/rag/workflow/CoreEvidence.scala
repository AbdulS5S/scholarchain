package scholarchain.rag.workflow

import scholarchain.core
import scholarchain.core.EvidenceId

/** Mapping from rag's runtime evidence types to core's serialized evidence contract
  * (`core-evidence-mapping.v2`).
  *
  * Why rag's [[EvidenceBundle]] stays internal: it carries typed [[GraphEvidence]] facts (fact
  * source, source refs, window, kind) and [[SemanticEvidence]] items with their store fields, plus
  * identity-resolution records, omitted counts and metric and policy versions. Claim verification
  * needs those typed fields to judge structured claims; core's `EvidenceItem` holds only an excerpt
  * and a confidence. Ids are shared: every rag evidence id is a core [[core.EvidenceId]] (scheme
  * v2), so the mapping below is lossless for ids and loses only the verification-only detail.
  *
  * Rules:
  *   - graph evidence -> `EvidenceItem(evidenceType = GraphFact, refId = key, excerpt = None,
  *     confidence = 1.0)` and one `EvidencePath(nodeIds = subjects, edgeIds = Nil, evidenceIds =
  *     List(id))`. Coauthor edge ids are `CoauthorEdgeId`, not `GraphEdgeId`, so they appear in
  *     `nodeIds` only through the evidence `key`, never in `edgeIds`.
  *   - semantic evidence -> `EvidenceItem(evidenceType = SemanticContext, refId = vectorKey,
  *     excerpt = Some(excerpt), confidence = 0.0)`: semantic context never supports a claim, so it
  *     carries no confidence. It gets no path.
  *   - claims: `Verified -> Verified` (confidence 1.0), `PartiallySupported` and `Unsupported` ->
  *     `Unverified` (0.5 and 0.0), `Conflicting -> Contradicted` (0.0). `text` is the rag-rendered
  *     text, and `evidenceIds` are only the cited ids that exist in the bundle (`shownIds`), so a
  *     core claim is never more confident than its evidence.
  *   - provenance (v2): one core `Provenance` per (source ref, run) of each fact, never the fact
  *     source name, the index name, a joined ref list, or the bundle run. A `<dataset>/<record>`
  *     ref (core provenance rendered by [[scholarchain.storage.SourceRef]]) gives its own dataset
  *     and record. Where no real id exists it is marked, never invented: an opaque graph object ref
  *     (contains `#`, for example a coauthor evidence ref) is `(Unresolved, ref)`; a fact with no
  *     source ref (for example a component or community membership) is `(Unresolved, Unresolved)`;
  *     a semantic item is `(Unresolved, s3Ref)` because the vector store does not carry the source
  *     dataset. The run is each fact's (or item's) own run id; when it is absent or malformed the
  *     bundle run is used and the stage is [[UnresolvedRunStage]]. (`core-evidence-mapping.v1` used
  *     fact source names, `+`-joined refs and the bundle run.)
  */
object CoreEvidence:
  val Version: String = "core-evidence-mapping.v2"
  val SchemaVersion: Int = 1
  val Stage: String = "rag-evidence"

  /** Explicit marker for a provenance field with no real source id. */
  val Unresolved: String = "unresolved"

  /** Stage used when the fact's own run id is absent or malformed (bundle run substituted). */
  val UnresolvedRunStage: String = "rag-evidence:run-unresolved"

  private def runs(b: EvidenceBundle, run: String): List[(String, core.RunId)] =
    val parsed = run.split('+').toList.filter(_.nonEmpty).map(core.RunId.parse)
    if parsed.nonEmpty && parsed.forall(_.isRight) then
      parsed.collect { case Right(r) => (Stage, r) }.distinct
    else List((UnresolvedRunStage, b.runId))

  private def ref(r: String): (String, String) =
    if r.contains('#') then (Unresolved, r)
    else
      scholarchain.storage.SourceRef
        .parse(r)
        .fold(_ => (Unresolved, r), s => (s.sourceDatasetId, s.sourceRecordId))

  private def provs(b: EvidenceBundle, refs: List[String], run: String): List[core.Provenance] =
    val dr = if refs.isEmpty then List((Unresolved, Unresolved)) else refs.map(ref)
    for
      (d, r) <- dr.distinct
      (stage, rid) <- runs(b, run)
    yield core.Provenance(d, r, stage, EvidenceBundle.Version, rid)

  /** Every provenance of a graph evidence item, one per (source ref, run) of each fact. */
  def provenance(b: EvidenceBundle, e: GraphEvidence): List[core.Provenance] =
    val ps = e.facts.flatMap(f => provs(b, f.sourceRefs.distinct.sorted, f.runId)).distinct
    if ps.isEmpty then List(first(b, Nil)) else ps

  /** The vector store carries no source dataset id, so the dataset is always [[Unresolved]]; the
    * record is the item's `s3Ref` (or [[Unresolved]] when empty).
    */
  def provenance(b: EvidenceBundle, e: SemanticEvidence): List[core.Provenance] =
    val rec = if e.item.s3Ref.isEmpty then Unresolved else e.item.s3Ref
    runs(b, e.item.runId).map((stage, rid) =>
      core.Provenance(Unresolved, rec, stage, EvidenceBundle.Version, rid)
    )

  private def first(b: EvidenceBundle, ps: List[core.Provenance]): core.Provenance =
    ps.headOption.getOrElse(
      core.Provenance(Unresolved, Unresolved, UnresolvedRunStage, EvidenceBundle.Version, b.runId)
    )

  def item(b: EvidenceBundle, e: GraphEvidence): core.EvidenceItem =
    core.EvidenceItem(
      SchemaVersion,
      e.id,
      core.EvidenceType.GraphFact,
      e.key,
      None,
      1.0,
      first(b, provenance(b, e))
    )

  def item(b: EvidenceBundle, e: SemanticEvidence): core.EvidenceItem =
    core.EvidenceItem(
      SchemaVersion,
      e.id,
      core.EvidenceType.SemanticContext,
      e.item.vectorKey,
      Some(e.item.excerpt),
      0.0,
      first(b, provenance(b, e))
    )

  def items(b: EvidenceBundle): List[core.EvidenceItem] =
    b.graph.map(item(b, _)) ++ b.semantic.map(item(b, _))

  def paths(b: EvidenceBundle): List[core.EvidencePath] =
    b.graph.map(e => core.EvidencePath(e.subjects, Nil, List(e.id)))

  /** Stable bundle id over the plan id and the sorted evidence ids. */
  def bundleId(b: EvidenceBundle, queryPlanId: String): String =
    "bundle:" + core.StableHash.digest(Version, queryPlanId +: b.ids.map(_.value).sorted)

  def bundle(b: EvidenceBundle, queryPlanId: String): core.EvidenceBundle =
    val is = items(b)
    core.EvidenceBundle(
      SchemaVersion,
      bundleId(b, queryPlanId),
      queryPlanId,
      is,
      paths(b),
      (b.graph.flatMap(provenance(b, _)) ++ b.semantic.flatMap(provenance(b, _))).distinct
    )

  def status(s: ClaimStatus): (core.VerificationStatus, Double) = s match
    case ClaimStatus.Verified => (core.VerificationStatus.Verified, 1.0)
    case ClaimStatus.PartiallySupported => (core.VerificationStatus.Unverified, 0.5)
    case ClaimStatus.Unsupported => (core.VerificationStatus.Unverified, 0.0)
    case ClaimStatus.Conflicting => (core.VerificationStatus.Contradicted, 0.0)

  def claim(v: VerifiedClaim, b: EvidenceBundle): core.AnswerClaim =
    val (st, conf) = status(v.status)
    val ids: List[EvidenceId] =
      v.shownIds.flatMap(s => EvidenceId.parse(s).toOption.toList).filter(b.exists).distinct
    val byId: Map[EvidenceId, List[core.Provenance]] =
      (b.graph.map(e => e.id -> provenance(b, e)) ++ b.semantic.map(e =>
        e.id -> provenance(b, e)
      )).toMap
    core.AnswerClaim(
      SchemaVersion,
      v.claim.id,
      v.rendered,
      st,
      conf,
      ids,
      ids.flatMap(i => byId.getOrElse(i, Nil)).distinct
    )
