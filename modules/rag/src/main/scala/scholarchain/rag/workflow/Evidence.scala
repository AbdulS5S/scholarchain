package scholarchain.rag.workflow

import scholarchain.core.{EvidenceFact, EvidenceId, ResearcherId, RunId, TimeWindow}
import scholarchain.rag.semantic.*

/** Evidence ids are core's [[scholarchain.core.EvidenceId]] (scheme v2, Phase 11 repair 04):
  * `evidence:sc:v2:graph:<32 hex>` for deterministic graph and metric evidence (from
  * `EvidenceId.deriveGraph`) and `evidence:sc:v2:semantic:<32 hex>` for semantic context (from
  * `EvidenceId.deriveSemantic`). The former rag-local `ev:g:` / `ev:s:` scheme is removed; core's
  * `parse` rejects it. Callers import `scholarchain.core.EvidenceId`; rag defines no id type of its
  * own.
  */

enum GraphEvidenceKind:
  case Identity, MetricRecord, MetricRank, CoauthorEdge, CoauthorList, PathHop, PathSummary,
    Component, Community, CommunityMembers, CrossCommunityEdge

/** Deterministic graph or metric evidence. `facts` are [[GraphFact]]s (built only from storage port
  * results); `key` is the evidence's own subject (edge id, path key, researcher id, ...);
  * `subjects` are every id the evidence is about.
  */
final case class GraphEvidence(
    id: EvidenceId,
    kind: GraphEvidenceKind,
    key: String,
    subjects: List[String],
    window: Option[TimeWindow],
    facts: List[GraphFact]
):
  def factsNamed(name: String): List[GraphFact] = facts.filter(_.name == name)

object GraphEvidence:
  def apply(
      kind: GraphEvidenceKind,
      key: String,
      subjects: List[String],
      window: Option[TimeWindow],
      facts: List[GraphFact]
  ): GraphEvidence =
    val id = EvidenceId.deriveGraph(
      kind.toString,
      key,
      window,
      subjects,
      facts.map(f => EvidenceFact(f.subjectId, f.name, f.value, f.runId))
    )
    GraphEvidence(id, kind, key, subjects.distinct.sorted, window, facts)

/** Semantic context: descriptive only. It is a separate type and never supports a number, an edge,
  * a path, a community, or a metric.
  */
final case class SemanticEvidence(id: EvidenceId, item: SemanticContextItem)
object SemanticEvidence:
  def of(item: SemanticContextItem): SemanticEvidence =
    SemanticEvidence(
      EvidenceId.deriveSemantic(item.index, item.vectorKey, item.textSha256, item.modelVersion),
      item
    )

/** Identity-resolution outcome for one user-supplied name, as recorded in the bundle. */
final case class ResolutionRecord(
    name: String,
    status: ResolutionStatus,
    chosen: Option[ResearcherId],
    candidates: List[scholarchain.storage.ResearcherCandidate],
    reason: String,
    basis: ResolutionBasis = ResolutionBasis.NotDistinguished,
    competing: List[ResearcherId] = Nil
)

/** How a name was decided. Context-based bases are always disclosed with the competing ids. */
enum ResolutionBasis:
  case NoCandidate, SingleCandidate, Institution, CoauthorContext, InstitutionAndCoauthor,
    NotDistinguished

enum ResolutionStatus:
  case Resolved, Ambiguous, Unresolved, LowConfidence

/** Bounded evidence bundle (`evidence-bundle.v1`). Graph evidence and semantic context are kept in
  * separate fields of separate types.
  */
final case class EvidenceBundle(
    graph: List[GraphEvidence],
    semantic: List[SemanticEvidence],
    semanticContext: SemanticContext,
    resolutions: List[ResolutionRecord],
    missing: List[String],
    omittedGraph: Int,
    runId: RunId,
    metricVersion: String,
    policyVersion: String
):
  private lazy val graphById = graph.map(e => e.id -> e).toMap
  private lazy val semById = semantic.map(e => e.id -> e).toMap
  def graphEvidence(id: EvidenceId): Option[GraphEvidence] = graphById.get(id)
  def semanticEvidence(id: EvidenceId): Option[SemanticEvidence] = semById.get(id)
  def exists(id: EvidenceId): Boolean = graphById.contains(id) || semById.contains(id)
  def ids: List[EvidenceId] = graph.map(_.id) ++ semantic.map(_.id)
  def resolvedIds: List[ResearcherId] = resolutions.flatMap(_.chosen)

  /** Graph facts for the synthesis prompt (`graph-facts-evidence.v1`): a begin marker with the
    * rendered and omitted counts, one line per fact that starts with its evidence id, an end
    * marker. Fields are flattened with the Phase 8 [[SynthesisContext.safe]] escaping, so no field
    * can forge a marker or a line. At most `maxFacts` lines and `maxFactChars` characters.
    */
  def renderGraphFacts(maxFacts: Int, maxFactChars: Int): String =
    import SynthesisContext.safe
    val lines = graph.flatMap(e =>
      e.facts.map(f =>
        s"- ${e.id.value} ${safe(f.subjectId)} ${safe(f.name)} = ${safe(f.value)} [" +
          e.window.fold("no window")(w => s"window ${w.startYear}-${w.endYear}") +
          s"; run ${safe(f.runId)}]"
      )
    )
    def block(kept: Vector[String]) =
      (List(
        s"<<GRAPH_FACTS version=${EvidenceBundle.FactsVersion} count=${kept.size} " +
          s"omitted=${lines.size - kept.size}>>"
      ) ++ kept ++ List(SynthesisContext.EndFactsMarker)).mkString("\n")
    @annotation.tailrec
    def fit(rest: List[String], kept: Vector[String]): Vector[String] = rest match
      case Nil => kept
      case _ if kept.size >= maxFacts => kept
      case x :: tail =>
        val next = kept :+ x
        if block(next).length <= maxFactChars then fit(tail, next) else kept
    block(fit(lines, Vector.empty))

object EvidenceBundle:
  val Version: String = "evidence-bundle.v1"
  val FactsVersion: String = "graph-facts-evidence.v1"
  val MaxGraphItems: Int = 200

/** Assembles a bounded bundle. Graph evidence is de-duplicated by id and capped at
  * [[EvidenceBundle.MaxGraphItems]] (the omitted count is recorded); semantic items come from the
  * already bounded [[SemanticContext]].
  */
object EvidenceBuilder:
  def build(
      graph: List[GraphEvidence],
      semantic: SemanticContext,
      resolutions: List[ResolutionRecord],
      missing: List[String],
      runId: RunId,
      metricVersion: String,
      policyVersion: String
  ): EvidenceBundle =
    val uniq = graph.distinctBy(_.id)
    val kept = uniq.take(EvidenceBundle.MaxGraphItems)
    EvidenceBundle(
      kept,
      semantic.items.map(SemanticEvidence.of).distinctBy(_.id),
      semantic,
      resolutions,
      missing.distinct,
      uniq.size - kept.size,
      runId,
      metricVersion,
      policyVersion
    )
