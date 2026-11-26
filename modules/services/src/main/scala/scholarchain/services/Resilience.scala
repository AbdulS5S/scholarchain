package scholarchain.services

import scholarchain.storage.{
  AuditOutcome,
  AuditRecord,
  AuditSink,
  CypherQuery,
  GraphReader,
  MetricRanking,
  MetricReader,
  ResearcherCandidate,
  ResearcherDirectory,
  ResearcherMetricRecord
}
import scholarchain.core.{ResearcherId, RunId, TimeWindow}

import java.util.concurrent.{
  ExecutorService,
  RejectedExecutionException,
  TimeUnit,
  TimeoutException
}
import scala.util.control.NonFatal

/** Per-downstream call policy: per-call timeout, attempts (retries apply to idempotent reads only),
  * fixed backoff between attempts.
  */
final case class CallPolicy(timeoutMs: Int, maxAttempts: Int, backoffMs: Long)

enum BreakerState(val wire: String):
  case Closed extends BreakerState("closed")
  case Open extends BreakerState("open")
  case HalfOpen extends BreakerState("half_open")

/** Consecutive-failure circuit breaker. `failureThreshold` consecutive failures open it; after
  * `openMs` one trial call is let through (half-open); its outcome closes or re-opens it.
  */
final class CircuitBreaker(
    val name: String,
    failureThreshold: Int,
    openMs: Long,
    clock: () => Long
):
  private var failures = 0
  private var openedAt = 0L
  private var st: BreakerState = BreakerState.Closed

  def state: BreakerState = synchronized {
    if st == BreakerState.Open && clock() - openedAt >= openMs then BreakerState.HalfOpen else st
  }

  def allow(): Boolean = synchronized {
    st match
      case BreakerState.Closed | BreakerState.HalfOpen => true
      case BreakerState.Open =>
        if clock() - openedAt >= openMs then
          st = BreakerState.HalfOpen
          true
        else false
  }

  def onSuccess(): Unit = synchronized {
    failures = 0
    st = BreakerState.Closed
  }

  def onFailure(): Unit = synchronized {
    failures += 1
    if st == BreakerState.HalfOpen || failures >= failureThreshold then
      st = BreakerState.Open
      openedAt = clock()
  }

enum DownstreamFault(val wire: String):
  case TimedOut extends DownstreamFault("timeout")
  case Failed extends DownstreamFault("failed")
  case CircuitOpen extends DownstreamFault("circuit_open")

/** Faults seen while serving one request (the workflow reports a failed read only as text). */
final class FaultLog:
  private val buf = scala.collection.mutable.ListBuffer.empty[(String, DownstreamFault)]
  def add(name: String, f: DownstreamFault): Unit = synchronized { buf += (name -> f); () }
  def all: List[(String, DownstreamFault)] = synchronized(buf.toList)

/** One named downstream: a breaker, a policy, and a bounded executor that enforces the per-call
  * timeout. Error text is fixed and never carries downstream messages.
  */
final class Downstream(
    val name: String,
    policy: CallPolicy,
    val breaker: CircuitBreaker,
    executor: ExecutorService,
    metrics: Metrics,
    sleep: Long => Unit
):
  private def once[A](f: () => Either[String, A]): Either[DownstreamFault, A] =
    if !breaker.allow() then Left(DownstreamFault.CircuitOpen)
    else
      val r: Either[DownstreamFault, A] =
        try
          val fut = executor.submit(() => f())
          try
            fut.get(policy.timeoutMs.toLong, TimeUnit.MILLISECONDS) match
              case Right(a) => Right(a)
              case Left(_) => Left(DownstreamFault.Failed)
          catch
            case _: TimeoutException =>
              val _ = fut.cancel(true)
              Left(DownstreamFault.TimedOut)
        catch
          case _: RejectedExecutionException => Left(DownstreamFault.Failed)
          case _: InterruptedException =>
            Thread.currentThread().interrupt()
            Left(DownstreamFault.TimedOut)
          case NonFatal(_) => Left(DownstreamFault.Failed)
      r match
        case Right(_) => breaker.onSuccess()
        case Left(DownstreamFault.CircuitOpen) => ()
        case Left(_) => breaker.onFailure()
      metrics.inc(
        "scholarchain_downstream_calls_total",
        "downstream" -> name,
        "outcome" -> r.fold(_.wire, _ => "ok")
      )
      r

  /** Idempotent read: retried up to `maxAttempts` on timeout or failure, never when open. */
  def read[A](log: FaultLog)(f: () => Either[String, A]): Either[String, A] =
    @annotation.tailrec
    def loop(n: Int): Either[DownstreamFault, A] =
      once(f) match
        case Left(DownstreamFault.CircuitOpen) => Left(DownstreamFault.CircuitOpen)
        case Left(_) if n < policy.maxAttempts && !Thread.currentThread().isInterrupted =>
          sleep(policy.backoffMs)
          loop(n + 1)
        case other => other
    loop(1).left.map { fault =>
      log.add(name, fault)
      s"$name ${fault.wire}"
    }

  /** Non-idempotent or append-only write: one attempt, no retry. */
  def write[A](log: FaultLog)(f: () => Either[String, A]): Either[String, A] =
    once(f).left.map { fault =>
      log.add(name, fault)
      s"$name ${fault.wire}"
    }

/** Shared downstreams for the runtime ports, plus per-request decorated ports. */
final class Downstreams(val graph: Downstream, val metrics: Downstream, val audit: Downstream):
  def all: List[Downstream] = List(graph, metrics, audit)

  def graphReader(inner: GraphReader, log: FaultLog): GraphReader =
    new GraphReader:
      def query(q: CypherQuery): Either[String, List[Map[String, String]]] =
        graph.read(log)(() => inner.query(q))

  def directory(inner: ResearcherDirectory, log: FaultLog): ResearcherDirectory =
    new ResearcherDirectory:
      def candidates(n: String, limit: Int): Either[String, List[ResearcherCandidate]] =
        graph.read(log)(() => inner.candidates(n, limit))

  def metricReader(inner: MetricReader, log: FaultLog): MetricReader =
    new MetricReader:
      def get(
          r: ResearcherId,
          run: RunId,
          w: TimeWindow,
          mv: String
      ): Either[String, Option[ResearcherMetricRecord]] =
        metrics.read(log)(() => inner.get(r, run, w, mv))
      def topK(
          metric: String,
          run: RunId,
          w: TimeWindow,
          mv: String,
          k: Int
      ): Either[String, MetricRanking] =
        metrics.read(log)(() => inner.topK(metric, run, w, mv, k))

  def auditSink(inner: AuditSink, log: FaultLog): AuditSink =
    new AuditSink:
      def put(r: AuditRecord): Either[String, AuditOutcome] = audit.write(log)(() => inner.put(r))
