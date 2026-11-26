package scholarchain.core

import upickle.default.*

/** Enums are serialized as their stable lower-snake `wire` string. Wire strings never change; a
  * renamed case keeps its old wire string.
  */
private[core] object WireEnum:
  def rw[E](values: Array[E], wire: E => String, kind: String): ReadWriter[E] =
    readwriter[String].bimap[E](
      wire,
      s => values.find(v => wire(v) == s).getOrElse(throw upickle.core.Abort(s"unknown $kind '$s'"))
    )

enum SourceType(val wire: String):
  case OpenAlex extends SourceType("openalex")
  case Crossref extends SourceType("crossref")
  case Dblp extends SourceType("dblp")
  case Orcid extends SourceType("orcid")
  case Synthetic extends SourceType("synthetic")
object SourceType:
  given ReadWriter[SourceType] = WireEnum.rw(values, _.wire, "SourceType")

enum MatchOutcome(val wire: String):
  case Match extends MatchOutcome("match")
  case NonMatch extends MatchOutcome("non_match")
  case Review extends MatchOutcome("review")
object MatchOutcome:
  given ReadWriter[MatchOutcome] = WireEnum.rw(values, _.wire, "MatchOutcome")

enum EvidenceType(val wire: String):
  case GraphNode extends EvidenceType("graph_node")
  case GraphEdge extends EvidenceType("graph_edge")
  case SourceRecord extends EvidenceType("source_record")
  case TextChunk extends EvidenceType("text_chunk")

  /** Graph-RAG deterministic graph or metric evidence (ids from `EvidenceId.deriveGraph`). */
  case GraphFact extends EvidenceType("graph_fact")

  /** Graph-RAG semantic context (ids from `EvidenceId.deriveSemantic`); descriptive only. */
  case SemanticContext extends EvidenceType("semantic_context")

  /** Semantic context never supports a number, an edge, a path, a community, or a metric. */
  def isSemantic: Boolean = this == SemanticContext

/** Wire values are additive: `graph_fact` and `semantic_context` were added in Phase 11 repair 03;
  * every earlier value decodes unchanged. Readers built before that change reject the two new
  * values.
  */
object EvidenceType:
  given ReadWriter[EvidenceType] = WireEnum.rw(values, _.wire, "EvidenceType")

enum CollaborationMetric(val wire: String):
  case CoauthoredWorks extends CollaborationMetric("coauthored_works")
  case Degree extends CollaborationMetric("degree")
  case Betweenness extends CollaborationMetric("betweenness")
  case BridgeScore extends CollaborationMetric("bridge_score")
  case ClusteringCoefficient extends CollaborationMetric("clustering_coefficient")
object CollaborationMetric:
  given ReadWriter[CollaborationMetric] = WireEnum.rw(values, _.wire, "CollaborationMetric")

enum QueryOperation(val wire: String):
  case EntityLookup extends QueryOperation("entity_lookup")
  case NeighborExpansion extends QueryOperation("neighbor_expansion")
  case PathSearch extends QueryOperation("path_search")
  case VectorSearch extends QueryOperation("vector_search")
  case MetricLookup extends QueryOperation("metric_lookup")
  case Aggregate extends QueryOperation("aggregate")
object QueryOperation:
  given ReadWriter[QueryOperation] = WireEnum.rw(values, _.wire, "QueryOperation")

enum VerificationStatus(val wire: String):
  case Verified extends VerificationStatus("verified")
  case Unverified extends VerificationStatus("unverified")
  case Contradicted extends VerificationStatus("contradicted")
object VerificationStatus:
  given ReadWriter[VerificationStatus] = WireEnum.rw(values, _.wire, "VerificationStatus")
