package scholarchain.rag.workflow

import scholarchain.core.{ResearcherId, RunId, TimeWindow}
import scholarchain.rag.semantic.{
  GraphFact,
  RetrievalResult,
  SemanticContextFormat,
  SemanticRetriever
}
import scholarchain.storage.{
  CollaborationGraph,
  Embedder,
  GraphQueryLimits,
  GraphQueryTemplate,
  MetricReader,
  VectorIndex
}

/** Runtime configuration for one graph run. `services` builds it from validated configuration. */
final case class WorkflowConfig(
    runId: RunId,
    metricVersion: String,
    policyVersion: String,
    defaultWindow: TimeWindow,
    defaultK: Int = 5,
    coauthorLimit: Int = 25,
    memberLimit: Int = 25,
    crossEdgeLimit: Int = 25,
    defaultMaxDepth: Int = GraphQueryLimits.MaxDepth,
    queryTimeoutMs: Int = GraphQueryLimits.DefaultTimeoutMs,
    semanticTopK: Int = 3,
    semanticLimits: SemanticContextFormat.Limits = SemanticContextFormat.Limits(),
    budget: TokenBudget = TokenBudget(),
    deadlineMs: Long = 20000L
)

/** Context and token budgets. Tokens are estimated as ceil(chars / 4) when the model reports none.
  */
final case class TokenBudget(maxPromptTokens: Int = 6000, maxOutputTokens: Int = 1024):
  require(maxPromptTokens >= 512 && maxOutputTokens >= 64, "budget too small")
object TokenBudget:
  def estimate(text: String): Int = (text.length + 3) / 4

/** Output of every retrieval stage (`stage-output.v1`): graph evidence plus missing-evidence notes.
  */
final case class StageOutput(evidence: List[GraphEvidence], missing: List[String]):
  def ++(o: StageOutput): StageOutput = StageOutput(evidence ++ o.evidence, missing ++ o.missing)
object StageOutput:
  val Version: String = "stage-output.v1"
  val empty: StageOutput = StageOutput(Nil, Nil)
  def missing(m: String): StageOutput = StageOutput(Nil, List(m))

/** Identity evidence for resolved researchers. */
object IdentityEvidence:
  def of(r: ResolutionRecord, run: RunId): List[GraphEvidence] =
    r.chosen.toList.flatMap(id =>
      r.candidates
        .find(_.researcherId == id)
        .map(c =>
          GraphEvidence(
            GraphEvidenceKind.Identity,
            id.value,
            List(id.value),
            None,
            GraphFact.fromCandidate(c, run)
          )
        )
    )

/** Spark-computed metrics, exact as stored, with metric version and run id. */
final class CollaborationMetrics(reader: MetricReader, cfg: WorkflowConfig):
  def record(rid: ResearcherId, window: TimeWindow): Either[String, StageOutput] =
    reader.get(rid, cfg.runId, window, cfg.metricVersion).flatMap {
      case None =>
        Right(
          StageOutput
            .missing(s"no stored metrics for ${rid.value} in ${window.startYear}-${window.endYear}")
        )
      case Some(r) =>
        GraphFact
          .fromMetricRecord(r)
          .map(fs =>
            StageOutput(
              List(
                GraphEvidence(
                  GraphEvidenceKind.MetricRecord,
                  rid.value,
                  List(rid.value),
                  Some(window),
                  fs
                )
              ),
              Nil
            )
          )
    }

  def ranking(metric: RankingMetric, window: TimeWindow, k: Int): Either[String, StageOutput] =
    reader.topK(metric.metric, cfg.runId, window, cfg.metricVersion, k) match
      case Left(_) =>
        Right(StageOutput.missing(s"no stored ranking for ${metric.metric} in this run"))
      case Right(m) if m.entries.isEmpty =>
        Right(StageOutput.missing(s"no stored ranking for ${metric.metric}"))
      case Right(m) =>
        QueryPlan
          .traverse(m.entries)(e =>
            GraphFact
              .fromRankedMetric(m, e)
              .map(fs =>
                GraphEvidence(
                  GraphEvidenceKind.MetricRank,
                  s"${metric.metric}:${e.researcherId.value}",
                  List(e.researcherId.value),
                  Some(window),
                  fs
                )
              )
          )
          .map(StageOutput(_, Nil))

/** Bounded, parameterized graph templates for coauthors, shortest paths and components. Depth,
  * result count and timeout are clamped by the templates themselves.
  */
final class PathFinder(graph: CollaborationGraph, cfg: WorkflowConfig):
  import GraphQueryTemplate.*

  def coauthors(rid: ResearcherId, window: TimeWindow): Either[String, StageOutput] =
    graph
      .coauthorsOf(
        CoauthorsOf(
          rid,
          window,
          cfg.policyVersion,
          Some(cfg.runId),
          cfg.coauthorLimit,
          cfg.queryTimeoutMs
        )
      )
      .map { hits =>
        val run = cfg.runId.value
        val edges = hits.map(h =>
          GraphEvidence(
            GraphEvidenceKind.CoauthorEdge,
            h.edgeId,
            List(rid.value, h.researcherId.value),
            Some(window),
            GraphFact.fromCoauthorHit(h.edgeId, h, run)
          )
        )
        val key = s"coauthors:${rid.value}"
        val limitReached = hits.size >= GraphQueryLimits.limit(cfg.coauthorLimit)
        val list = GraphEvidence(
          GraphEvidenceKind.CoauthorList,
          key,
          List(rid.value),
          Some(window),
          GraphFact.fromCoauthorList(key, hits.size, limitReached, run, hits.map(_.evidenceRef))
        )
        StageOutput(
          list :: edges,
          (if hits.isEmpty then List(s"no coauthor edges for ${rid.value} in this window")
           else Nil) ++
            (if limitReached then List(s"coauthor list truncated at the limit of ${hits.size}")
             else Nil)
        )
      }

  def shortestPath(
      a: ResearcherId,
      b: ResearcherId,
      window: TimeWindow,
      depth: Int
  ): Either[String, StageOutput] =
    val d = GraphQueryLimits.depth(depth)
    graph
      .shortestCoauthorPath(
        ShortestCoauthorPath(a, b, window, cfg.policyVersion, cfg.runId, d, cfg.queryTimeoutMs)
      )
      .map {
        case Nil =>
          StageOutput.missing(
            s"no coauthorship path within $d hops in this window (a longer path may exist beyond the cap)"
          )
        case hops =>
          val key = s"path:${a.value}->${b.value}"
          val hopEv = hops.map(h =>
            GraphEvidence(
              GraphEvidenceKind.PathHop,
              h.edgeId,
              List(h.fromId.value, h.toId.value),
              Some(window),
              GraphFact.fromPathHop(h, cfg.runId)
            )
          )
          val summary = GraphEvidence(
            GraphEvidenceKind.PathSummary,
            key,
            List(a.value, b.value),
            Some(window),
            GraphFact.fromPathSummary(key, hops, cfg.runId)
          )
          StageOutput(summary :: hopEv, Nil)
      }

  def component(rid: ResearcherId): Either[String, StageOutput] =
    graph.componentOf(ComponentOf(rid, cfg.runId, cfg.queryTimeoutMs)).map {
      case None => StageOutput.missing(s"no component membership stored for ${rid.value}")
      case Some(m) =>
        StageOutput(
          List(
            GraphEvidence(
              GraphEvidenceKind.Component,
              rid.value,
              List(rid.value),
              None,
              GraphFact.fromMembership(m, "component", cfg.runId)
            )
          ),
          Nil
        )
    }

/** Community membership, size, members, cross-community edges; bridge metrics come from
  * [[CollaborationMetrics]] so direct degree and structural bridge importance stay separate facts.
  */
final class CommunityAnalyst(graph: CollaborationGraph, cfg: WorkflowConfig):
  import GraphQueryTemplate.*

  def community(rid: ResearcherId): Either[String, (Option[String], StageOutput)] =
    graph.communityOf(CommunityOf(rid, cfg.runId, cfg.queryTimeoutMs)).flatMap {
      case None =>
        Right((None, StageOutput.missing(s"no community membership stored for ${rid.value}")))
      case Some(m) =>
        val mem = GraphEvidence(
          GraphEvidenceKind.Community,
          rid.value,
          List(rid.value),
          None,
          GraphFact.fromMembership(m, "community", cfg.runId)
        )
        for
          members <- graph.communityMembers(
            CommunityMembers(m.groupId, cfg.runId, cfg.memberLimit, cfg.queryTimeoutMs)
          )
          cross <- graph.crossCommunityEdges(
            CrossCommunityEdges(m.groupId, cfg.runId, cfg.crossEdgeLimit, cfg.queryTimeoutMs)
          )
        yield
          val memEv = GraphEvidence(
            GraphEvidenceKind.CommunityMembers,
            m.groupId,
            m.groupId :: members.map(_.researcherId.value),
            None,
            GraphFact.fromCommunityMembers(m.groupId, members, cfg.runId)
          )
          val crossEv = cross.map(e =>
            GraphEvidence(
              GraphEvidenceKind.CrossCommunityEdge,
              e.edgeId,
              List(e.fromId.value, e.toId.value, e.otherCommunityId),
              Some(e.window),
              GraphFact.fromCrossCommunityEdge(e, cfg.runId)
            )
          )
          (Some(m.groupId), StageOutput(mem :: memEv :: crossEv, Nil))
    }

/** Vector retrieval over the plan's allowlisted indexes. Results are descriptive context only. */
final class SemanticContextStage(
    retriever: SemanticRetriever,
    embedder: Embedder,
    cfg: WorkflowConfig
):
  def retrieve(indexes: List[VectorIndex], query: String): (List[RetrievalResult], List[String]) =
    val rs = indexes.map(i => i -> retriever.search(i, query, embedder, cfg.semanticTopK))
    (
      rs.collect { case (_, Right(r)) => r },
      rs.collect { case (i, Left(_)) => s"semantic retrieval unavailable for ${i.indexName}" }
    )
