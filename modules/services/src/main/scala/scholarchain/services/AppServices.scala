package scholarchain.services

import scholarchain.core.{EvidenceId, ResearcherId, TimeWindow}
import scholarchain.rag.workflow.*
import scholarchain.storage.{
  AuditSink,
  CollaborationGraph,
  EdgeLabel,
  GraphQueryLimits,
  GraphQueryTemplate,
  GraphReader,
  GraphResearcherDirectory,
  MetricReader,
  ResearcherDirectory
}

import java.nio.charset.StandardCharsets
import java.time.Instant
import java.util.Base64
import java.util.concurrent.{
  ExecutionException,
  RejectedExecutionException,
  ThreadPoolExecutor,
  TimeUnit,
  TimeoutException
}
import scala.util.Try
import scala.util.control.NonFatal

/** Runtime ports handed to the composition root. Retrieval, planning, ranking, and verification are
  * the rag workflow's; services only decorates the store ports with resilience.
  */
final case class WorkflowPorts(
    planner: Planner,
    synthesizer: Synthesizer,
    graph: GraphReader,
    directory: Option[ResearcherDirectory],
    metrics: MetricReader,
    semantic: Option[SemanticContextStage],
    audit: AuditSink,
    config: WorkflowConfig
)

object Faults:
  /** HTTP error for faults seen on a request: an open breaker is 503, any timeout 504, else 502. */
  def toError(faults: List[(String, DownstreamFault)], queryId: Option[String]): ApiError =
    val d = ujson.Obj("downstreams" -> faults.map(_._1).distinct.sorted)
    queryId.foreach(q => d("queryId") = q)
    val fs = faults.map(_._2).toSet
    if fs.contains(DownstreamFault.CircuitOpen) then
      ApiError(ErrorCode.DownstreamUnavailable, "a downstream store is unavailable", d)
    else if fs.contains(DownstreamFault.TimedOut) then
      ApiError(ErrorCode.Timeout, "a downstream store timed out", d)
    else ApiError(ErrorCode.DownstreamFailure, "a downstream store failed", d)

  def fromString(faults: List[(String, DownstreamFault)]): ApiError = toError(faults, None)

object Iso:
  def at(ms: Long): String = Instant.ofEpochMilli(ms).toString

// ---------------------------------------------------------------- query and jobs

final case class ServiceResult(status: Int, body: ujson.Value, replayed: Boolean = false)

final class QueryService(
    ports: WorkflowPorts,
    ds: Downstreams,
    jobs: JobStore,
    queries: QueryStore,
    idem: IdempotencyStore,
    executor: ThreadPoolExecutor,
    ids: IdGenerator,
    clock: () => Long,
    syncTimeoutMs: Int,
    metrics: Metrics
):
  private val IdemKeyRe = "^[A-Za-z0-9._:-]{1,128}$".r

  /** Builds the rag workflow over request-scoped resilient ports and runs it. */
  private def run(queryId: String, owner: String, question: String, timeoutMs: Int) =
    val log = FaultLog()
    val graph = ds.graphReader(ports.graph, log)
    val dir = ports.directory.fold[ResearcherDirectory](GraphResearcherDirectory(graph))(d =>
      ds.directory(d, log)
    )
    val cfg = ports.config.copy(deadlineMs = math.min(ports.config.deadlineMs, timeoutMs.toLong))
    val wf = CollaborationWorkflow(
      ports.planner,
      dir,
      graph,
      ds.metricReader(ports.metrics, log),
      ports.semantic,
      ports.synthesizer,
      ds.auditSink(ports.audit, log),
      cfg,
      clock
    )
    val start = clock()
    val answer = wf.answer(queryId, 1, question)
    val audit = Audit.payload(queryId, 1, question, cfg, answer)
    queries.put(QueryRecord(queryId, owner, answer, audit, start, clock()))
    metrics.inc("scholarchain_queries_total", "status" -> answer.status.toString)
    (answer, log.all)

  private def outcome(queryId: String, a: WorkflowAnswer, faults: List[(String, DownstreamFault)]) =
    if a.status == AnswerStatus.Failed then
      if faults.nonEmpty then Left(Faults.toError(faults, Some(queryId)))
      else
        Left(
          ApiError(
            ErrorCode.DownstreamFailure,
            "the workflow failed; see the explain record",
            ujson.Obj("queryId" -> queryId, "reasons" -> a.abstainReasons)
          )
        )
    else Right(Wire.answer(queryId, a))

  def submit(
      p: Principal,
      req: QueryRequest,
      idempotencyKey: Option[String],
      requestHash: String
  ): Either[ApiError, ServiceResult] =
    idempotencyKey match
      case Some(k) if !IdemKeyRe.matches(k) =>
        Left(
          ApiError(ErrorCode.InvalidParameter, "Idempotency-Key must match [A-Za-z0-9._:-]{1,128}")
        )
      case None => execute(p, req)
      case Some(k) =>
        val scoped = p.keyId + "|" + k
        idem.begin(scoped, requestHash) match
          case IdempotencyBegin.Replay(r) =>
            Right(ServiceResult(r.status, ujson.read(r.body), replayed = true))
          case IdempotencyBegin.Conflict =>
            Left(
              ApiError(
                ErrorCode.IdempotencyConflict,
                "Idempotency-Key was already used with a different request body"
              )
            )
          case IdempotencyBegin.InProgress =>
            Left(
              ApiError(
                ErrorCode.IdempotencyInProgress,
                "a request with this Idempotency-Key is running"
              )
            )
          case IdempotencyBegin.Started =>
            val r =
              try execute(p, req)
              catch
                case NonFatal(e) =>
                  idem.abandon(scoped, requestHash)
                  throw e
            r match
              case Right(ok) =>
                idem.complete(scoped, requestHash, StoredResponse(ok.status, ujson.write(ok.body)))
              case Left(e) if e.code.status < 500 =>
                idem.complete(
                  scoped,
                  requestHash,
                  StoredResponse(e.code.status, ujson.write(Wire.errorBody(e)))
                )
              case Left(_) => idem.abandon(scoped, requestHash)
            r

  private def execute(p: Principal, req: QueryRequest): Either[ApiError, ServiceResult] =
    val queryId = ids.next("q")
    val timeout = req.timeoutMs.fold(syncTimeoutMs)(math.min(_, syncTimeoutMs))
    req.mode match
      case QueryMode.Sync =>
        try
          val fut = executor.submit(() => run(queryId, p.keyId, req.question, timeout))
          try
            val (a, faults) = fut.get(timeout.toLong, TimeUnit.MILLISECONDS)
            outcome(queryId, a, faults).map(ServiceResult(200, _))
          catch
            case _: TimeoutException =>
              val _ = fut.cancel(true)
              Left(
                ApiError(
                  ErrorCode.Timeout,
                  "the query did not finish within its timeout",
                  ujson.Obj("queryId" -> queryId, "timeoutMs" -> timeout)
                )
              )
            case _: ExecutionException =>
              Left(ApiError(ErrorCode.Internal, "the query failed unexpectedly"))
        catch case _: RejectedExecutionException => Left(overloaded)
      case QueryMode.Async =>
        val jobId = ids.next("job")
        val now = clock()
        val job = Job(jobId, queryId, p.keyId, JobState.Queued, "queued", now, None, None, None)
        jobs.put(job)
        try
          executor.execute(() => runJob(job, req.question, timeout))
          metrics.inc("scholarchain_jobs_total", "event" -> "accepted")
          Right(ServiceResult(202, Wire.jobAccepted(job)))
        catch
          case _: RejectedExecutionException =>
            val _ = jobs.update(jobId)(
              _.copy(
                state = JobState.Failed,
                stage = "rejected",
                finishedAtMs = Some(clock()),
                error = Some(overloaded)
              )
            )
            Left(overloaded)

  private def overloaded =
    ApiError(ErrorCode.Overloaded, "the query executor is at capacity; retry later")

  private def runJob(job: Job, question: String, timeoutMs: Int): Unit =
    val _ = jobs.update(job.jobId)(
      _.copy(state = JobState.Running, stage = "workflow", startedAtMs = Some(clock()))
    )
    val result =
      try
        val (a, faults) = run(job.queryId, job.owner, question, timeoutMs)
        outcome(job.queryId, a, faults).map(_ => ())
      catch case NonFatal(_) => Left(ApiError(ErrorCode.Internal, "the query failed unexpectedly"))
    val _ = jobs.update(job.jobId)(j =>
      result match
        case Right(_) =>
          j.copy(state = JobState.Succeeded, stage = "completed", finishedAtMs = Some(clock()))
        case Left(e) =>
          j.copy(
            state = JobState.Failed,
            stage = "completed",
            finishedAtMs = Some(clock()),
            error = Some(e)
          )
    )
    metrics.inc("scholarchain_jobs_total", "event" -> result.fold(_ => "failed", _ => "succeeded"))

  def job(p: Principal, jobId: String): Either[ApiError, ujson.Value] =
    ownedJob(p, jobId).map(Wire.job)

  def jobResult(p: Principal, jobId: String): Either[ApiError, ServiceResult] =
    ownedJob(p, jobId).flatMap { j =>
      j.state match
        case JobState.Succeeded =>
          queries
            .get(j.queryId)
            .map(r => ServiceResult(200, Wire.answer(r.queryId, r.answer)))
            .toRight(ApiError(ErrorCode.NotFound, "the job result is no longer retained"))
        case JobState.Failed =>
          Left(j.error.getOrElse(ApiError(ErrorCode.Internal, "the job failed")))
        case s =>
          Left(
            ApiError(
              ErrorCode.JobNotReady,
              "the job has not finished",
              ujson.Obj("state" -> s.wire, "job" -> s"/v1/jobs/${j.jobId}")
            )
          )
    }

  private def ownedJob(p: Principal, jobId: String): Either[ApiError, Job] =
    jobs
      .get(jobId)
      .filter(_.owner == p.keyId)
      .toRight(ApiError(ErrorCode.NotFound, "job not found"))

  def queueRemaining: Int = executor.getQueue.remainingCapacity()

// ---------------------------------------------------------------- evidence

/** Evidence is owner-scoped (Phase 11 D4): it is readable only by a principal whose own retained
  * query produced it. Evidence produced only by other principals' queries is the same 404 as an
  * unknown id, and the response carries only the caller's own query id.
  */
final class EvidenceService(queries: QueryStore):
  def get(p: Principal, raw: String): Either[ApiError, ujson.Value] =
    EvidenceId.parse(raw) match
      case Left(_) =>
        Left(
          ApiError(
            ErrorCode.InvalidParameter,
            "evidence id must match evidence:sc:v2:(graph|semantic):<32 hex> or evidence:sc:v1:<32 hex>"
          )
        )
      case Right(id) =>
        queries
          .evidence(id.value, p.keyId)
          .flatMap(e => Wire.evidence(id, e))
          .toRight(ApiError(ErrorCode.NotFound, "evidence not found"))

// ---------------------------------------------------------------- graph exploration

final case class NeighborQuery(
    node: ResearcherId,
    depth: Int,
    edgeTypes: List[EdgeLabel],
    limit: Int,
    timeoutMs: Int,
    window: TimeWindow,
    cursor: Option[Int]
)

/** Bounded neighborhood reads through the storage graph templates. Depth, edge types (allowlist),
  * page size, total neighborhood size, and time are all capped.
  */
final class GraphExplorationService(
    graph: GraphReader,
    ds: Downstreams,
    wcfg: WorkflowConfig,
    maxDepth: Int,
    defaultLimit: Int,
    defaultTimeoutMs: Int,
    maxTimeoutMs: Int,
    clock: () => Long
):
  val AllowedEdgeTypes: List[EdgeLabel] = List(EdgeLabel.COAUTHORED_WITH)
  val MaxNeighborhood: Int = 500
  private val Params =
    Set("depth", "edgeTypes", "limit", "timeoutMs", "windowStart", "windowEnd", "cursor")

  private def badParam(name: String, msg: String) =
    Left(ApiError(ErrorCode.InvalidParameter, msg, ujson.Obj("parameter" -> name)))

  private def parseNode(raw: String): Either[ApiError, ResearcherId] =
    ResearcherId
      .parse(raw)
      .left
      .map(_ =>
        ApiError(
          ErrorCode.InvalidParameter,
          "node id is not a researcher id",
          ujson.Obj("parameter" -> "nodeId")
        )
      )

  private def intParam(q: Map[String, String], k: String, dflt: Int, lo: Int, hi: Int) =
    q.get(k) match
      case None => Right(dflt)
      case Some(v) =>
        v.toIntOption
          .filter(x => x >= lo && x <= hi)
          .toRight(
            ApiError(
              ErrorCode.InvalidParameter,
              s"$k must be an integer in $lo..$hi",
              ujson.Obj("parameter" -> k)
            )
          )

  private def fingerprint(n: NeighborQuery): String =
    scholarchain.core.StableHash
      .sha256Hex(
        List(
          n.node.value,
          n.depth,
          n.edgeTypes.mkString(","),
          n.window.startYear,
          n.window.endYear,
          wcfg.runId.value
        )
          .mkString("|")
      )
      .take(16)

  private def encodeCursor(n: NeighborQuery, offset: Int): String =
    Base64.getUrlEncoder.withoutPadding.encodeToString(
      ujson
        .write(ujson.Obj("v" -> 1, "f" -> fingerprint(n), "o" -> offset))
        .getBytes(StandardCharsets.UTF_8)
    )

  private def decodeCursor(raw: String): Option[(String, Int)] =
    Try {
      val js = ujson.read(new String(Base64.getUrlDecoder.decode(raw), StandardCharsets.UTF_8))
      (js("v").num.toInt, js("f").str, js("o").num.toInt)
    }.toOption.collect { case (1, f, o) if o > 0 && o <= MaxNeighborhood => (f, o) }

  def parse(
      nodeId: String,
      q: Map[String, String]
  ): Either[ApiError, (NeighborQuery, Option[String])] =
    for
      _ <- q.keySet.toList.sorted.find(k => !Params.contains(k)) match
        case Some(k) => badParam(Json.safeKey(k), "unknown query parameter")
        case None => Right(())
      node <- parseNode(nodeId)
      depth <- q.get("depth") match
        case Some(v) if v.toIntOption.exists(d => d > maxDepth && d <= 10) =>
          Left(
            ApiError(
              ErrorCode.UnsupportedConstraint,
              s"depth above $maxDepth is not supported",
              ujson.Obj("parameter" -> "depth", "maxDepth" -> maxDepth)
            )
          )
        case _ => intParam(q, "depth", 1, 1, maxDepth)
      types <- q.get("edgeTypes").fold[Either[ApiError, List[EdgeLabel]]](Right(AllowedEdgeTypes)) {
        v =>
          val parts = v.split(",").toList.map(_.trim)
          parts.foldLeft[Either[ApiError, List[EdgeLabel]]](Right(Nil)) { (acc, s) =>
            acc.flatMap { ls =>
              EdgeLabel.values.find(_.toString == s) match
                case None => badParam("edgeTypes", "unknown edge type")
                case Some(l) if !AllowedEdgeTypes.contains(l) =>
                  Left(
                    ApiError(
                      ErrorCode.UnsupportedConstraint,
                      "edge type is not supported for neighborhood exploration",
                      ujson.Obj(
                        "parameter" -> "edgeTypes",
                        "supported" -> AllowedEdgeTypes.map(_.toString)
                      )
                    )
                  )
                case Some(l) => Right((ls :+ l).distinct)
            }
          }
      }
      limit <- intParam(q, "limit", defaultLimit, 1, GraphQueryLimits.MaxLimit)
      timeout <- intParam(
        q,
        "timeoutMs",
        defaultTimeoutMs,
        GraphQueryLimits.MinTimeoutMs,
        maxTimeoutMs
      )
      ws <- intParam(q, "windowStart", wcfg.defaultWindow.startYear, 1000, 3000)
      we <- intParam(q, "windowEnd", wcfg.defaultWindow.endYear, 1000, 3000)
      _ <-
        if ws <= we then Right(()) else badParam("windowStart", "windowStart must be <= windowEnd")
    yield (
      NeighborQuery(node, depth, types, limit, timeout, TimeWindow(ws, we), None),
      q.get("cursor")
    )

  def node(nodeId: String): Either[ApiError, ujson.Value] =
    parseNode(nodeId).flatMap { id =>
      val log = FaultLog()
      val g = CollaborationGraph(ds.graphReader(graph, log))
      val t = GraphQueryLimits.timeout(defaultTimeoutMs)
      val r = for
        comp <- g.componentOf(GraphQueryTemplate.ComponentOf(id, wcfg.runId, t))
        comm <- g.communityOf(GraphQueryTemplate.CommunityOf(id, wcfg.runId, t))
      yield (comp, comm)
      r match
        case Left(_) => Left(Faults.fromString(log.all))
        case Right((None, None)) => Left(ApiError(ErrorCode.NotFound, "node not found"))
        case Right((comp, comm)) =>
          Right(
            ujson.Obj(
              "schema" -> "graph-node.v1",
              "nodeId" -> id.value,
              "label" -> "Researcher",
              "runId" -> wcfg.runId.value,
              "component" -> comp.fold[ujson.Value](ujson.Null)(m =>
                ujson.Obj(
                  "id" -> m.groupId,
                  "size" -> m.groupSize.fold[ujson.Value](ujson.Null)(x => ujson.Num(x.toDouble))
                )
              ),
              "community" -> comm.fold[ujson.Value](ujson.Null)(m =>
                ujson.Obj(
                  "id" -> m.groupId,
                  "size" -> m.groupSize.fold[ujson.Value](ujson.Null)(x => ujson.Num(x.toDouble)),
                  "coreness" -> m.coreness.fold[ujson.Value](ujson.Null)(x => ujson.Num(x.toDouble))
                )
              ),
              "links" -> ujson.Obj("neighbors" -> s"/v1/graph/nodes/${id.value}/neighbors")
            )
          )
    }

  def neighbors(nodeId: String, q: Map[String, String]): Either[ApiError, ujson.Value] =
    for
      parsed <- parse(nodeId, q)
      (nq0, rawCursor) = parsed
      offset <- rawCursor match
        case None => Right(0)
        case Some(c) =>
          decodeCursor(c)
            .filter(_._1 == fingerprint(nq0))
            .map(_._2)
            .toRight(
              ApiError(
                ErrorCode.InvalidCursor,
                "cursor is malformed or belongs to a different query"
              )
            )
      nq = nq0.copy(cursor = Some(offset))
      all <- expand(nq)
    yield
      val (items, truncated) = all
      val page = items.slice(offset, offset + nq.limit)
      val next = Option.when(offset + nq.limit < items.size)(encodeCursor(nq, offset + nq.limit))
      ujson.Obj(
        "schema" -> "graph-neighbors.v1",
        "nodeId" -> nq.node.value,
        "depth" -> nq.depth,
        "edgeTypes" -> nq.edgeTypes.map(_.toString),
        "window" -> ujson.Obj("startYear" -> nq.window.startYear, "endYear" -> nq.window.endYear),
        "runId" -> wcfg.runId.value,
        "policyVersion" -> wcfg.policyVersion,
        "limit" -> nq.limit,
        "items" -> page.map((hop, via, h) =>
          ujson.Obj(
            "nodeId" -> h.researcherId.value,
            "hop" -> hop,
            "viaNodeId" -> via.value,
            "edgeType" -> EdgeLabel.COAUTHORED_WITH.toString,
            "edgeId" -> h.edgeId,
            "supportingWorkIds" -> h.supportingWorkIds,
            "evidenceRef" -> h.evidenceRef
          )
        ),
        "truncated" -> truncated,
        "nextCursor" -> Json.opt(next)
      )

  /** Breadth-first expansion over the COAUTHORED_WITH template, ordered by (hop, node id). */
  private def expand(
      nq: NeighborQuery
  ): Either[ApiError, (Vector[(Int, ResearcherId, scholarchain.storage.CoauthorHit)], Boolean)] =
    val log = FaultLog()
    val g = CollaborationGraph(ds.graphReader(graph, log))
    val deadline = clock() + nq.timeoutMs
    var seen = Set(nq.node.value)
    var frontier = List(nq.node)
    var out = Vector.empty[(Int, ResearcherId, scholarchain.storage.CoauthorHit)]
    var truncated = false
    var err: Option[ApiError] = None
    var hop = 1
    while err.isEmpty && hop <= nq.depth && frontier.nonEmpty do
      var next = List.empty[ResearcherId]
      val it = frontier.sortBy(_.value).iterator
      while err.isEmpty && it.hasNext do
        val f = it.next()
        val remaining = deadline - clock()
        if remaining <= 0 then
          err = Some(
            ApiError(
              ErrorCode.Timeout,
              "the neighborhood read exceeded its timeout",
              ujson.Obj("timeoutMs" -> nq.timeoutMs)
            )
          )
        else
          g.coauthorsOf(
            GraphQueryTemplate.CoauthorsOf(
              f,
              nq.window,
              wcfg.policyVersion,
              Some(wcfg.runId),
              GraphQueryLimits.MaxLimit,
              GraphQueryLimits.timeout(remaining.toInt)
            )
          ) match
            case Left(_) => err = Some(Faults.fromString(log.all))
            case Right(hits) =>
              if hits.size >= GraphQueryLimits.MaxLimit then truncated = true
              hits.sortBy(_.researcherId.value).foreach { h =>
                if !seen.contains(h.researcherId.value) then
                  if out.size >= MaxNeighborhood then truncated = true
                  else
                    seen += h.researcherId.value
                    out = out :+ (hop, f, h)
                    next = h.researcherId :: next
              }
      frontier = next
      hop += 1
    err.toLeft((out, truncated))

// ---------------------------------------------------------------- explain

final class ExplainService(queries: QueryStore):
  def explain(p: Principal, queryId: String): Either[ApiError, ujson.Value] =
    queries
      .get(queryId)
      .filter(_.owner == p.keyId)
      .map(Wire.explain)
      .toRight(ApiError(ErrorCode.NotFound, "query not found"))
