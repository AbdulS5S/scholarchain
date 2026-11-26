package scholarchain.services

import scholarchain.core.config.ConfigLoader
import scholarchain.rag.workflow.{EvidenceBundle, WorkflowAnswer}

import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.{AtomicLong, LongAdder}
import scala.jdk.CollectionConverters.*

// ---------------------------------------------------------------- jobs

enum JobState(val wire: String):
  case Queued extends JobState("QUEUED")
  case Running extends JobState("RUNNING")
  case Succeeded extends JobState("SUCCEEDED")
  case Failed extends JobState("FAILED")
  def terminal: Boolean = this == Succeeded || this == Failed

/** One asynchronous query job. `stage` is the coarse service-side stage (`queued`, `workflow`,
  * `completed`); the rag workflow does not report intermediate stages.
  */
final case class Job(
    jobId: String,
    queryId: String,
    owner: String,
    state: JobState,
    stage: String,
    createdAtMs: Long,
    startedAtMs: Option[Long],
    finishedAtMs: Option[Long],
    error: Option[ApiError]
)

trait JobStore:
  def put(job: Job): Unit
  def get(jobId: String): Option[Job]
  def update(jobId: String)(f: Job => Job): Option[Job]

/** Bounded in-memory job store: beyond `maxJobs` the oldest terminal jobs are evicted. */
final class InMemoryJobStore(maxJobs: Int) extends JobStore:
  private val jobs = scala.collection.mutable.LinkedHashMap.empty[String, Job]
  def put(job: Job): Unit = synchronized {
    jobs(job.jobId) = job
    if jobs.size > maxJobs then
      jobs.find(_._2.state.terminal).foreach((k, _) => jobs.remove(k).foreach(_ => ()))
  }
  def get(jobId: String): Option[Job] = synchronized(jobs.get(jobId))
  def update(jobId: String)(f: Job => Job): Option[Job] = synchronized {
    jobs.get(jobId).map { j =>
      val n = f(j)
      jobs(jobId) = n
      n
    }
  }

// ---------------------------------------------------------------- idempotency

final case class StoredResponse(status: Int, body: String)

enum IdempotencyBegin:
  case Started
  case Replay(response: StoredResponse)
  case Conflict
  case InProgress

/** Idempotency records keyed by (principal, `Idempotency-Key`) with the canonical request hash.
  * Same key and hash replays the stored response; same key with a different hash is a conflict.
  */
trait IdempotencyStore:
  def begin(key: String, requestHash: String): IdempotencyBegin
  def complete(key: String, requestHash: String, response: StoredResponse): Unit
  def abandon(key: String, requestHash: String): Unit

final class InMemoryIdempotencyStore(ttlMs: Long, maxEntries: Int, clock: () => Long)
    extends IdempotencyStore:
  private final case class Rec(hash: String, at: Long, response: Option[StoredResponse])
  private val recs = scala.collection.mutable.LinkedHashMap.empty[String, Rec]

  private def expire(now: Long): Unit =
    recs.filterInPlace((_, r) => now - r.at < ttlMs).foreach(_ => ())
    while recs.size > maxEntries do recs.remove(recs.head._1).foreach(_ => ())

  def begin(key: String, requestHash: String): IdempotencyBegin = synchronized {
    val now = clock()
    expire(now)
    recs.get(key) match
      case None =>
        recs(key) = Rec(requestHash, now, None)
        IdempotencyBegin.Started
      case Some(r) if r.hash != requestHash => IdempotencyBegin.Conflict
      case Some(Rec(_, _, Some(resp))) => IdempotencyBegin.Replay(resp)
      case Some(_) => IdempotencyBegin.InProgress
  }
  def complete(key: String, requestHash: String, response: StoredResponse): Unit = synchronized {
    recs
      .get(key)
      .filter(_.hash == requestHash)
      .foreach(r => recs(key) = r.copy(response = Some(response)))
  }
  def abandon(key: String, requestHash: String): Unit = synchronized {
    if recs.get(key).exists(r => r.hash == requestHash && r.response.isEmpty) then
      recs.remove(key).foreach(_ => ())
  }

// ---------------------------------------------------------------- query results

/** A finished query. `answer` is exactly what rag produced; nothing is rewritten. */
final case class QueryRecord(
    queryId: String,
    owner: String,
    answer: WorkflowAnswer,
    audit: ujson.Obj,
    createdAtMs: Long,
    finishedAtMs: Long
)

/** One query that produced an evidence id. Evidence ids are content-addressed, so the same id can
  * be produced by several queries (and principals); each producing query is tracked separately.
  */
final case class EvidenceEntry(
    evidenceId: String,
    queryId: String,
    owner: String,
    bundle: EvidenceBundle
)

trait QueryStore:
  def put(r: QueryRecord): Unit
  def get(queryId: String): Option[QueryRecord]

  /** The most recent retained query owned by `owner` that produced `evidenceId`, if any. Queries of
    * other principals are never returned.
    */
  def evidence(evidenceId: String, owner: String): Option[EvidenceEntry]

/** Bounded in-memory store of finished queries and an owner-scoped evidence-id index over their
  * bundles: evidence id -> producing query id -> entry (insertion ordered, never last-writer-wins).
  */
final class InMemoryQueryStore(maxQueries: Int) extends QueryStore:
  private val qs = scala.collection.mutable.LinkedHashMap.empty[String, QueryRecord]
  private val ev = scala.collection.mutable.HashMap
    .empty[String, scala.collection.mutable.LinkedHashMap[String, EvidenceEntry]]
  def put(r: QueryRecord): Unit = synchronized {
    qs(r.queryId) = r
    r.answer.bundle.foreach(b =>
      b.ids.foreach { id =>
        val byQuery = ev.getOrElseUpdate(id.value, scala.collection.mutable.LinkedHashMap.empty)
        byQuery.remove(r.queryId).foreach(_ => ())
        byQuery(r.queryId) = EvidenceEntry(id.value, r.queryId, r.owner, b)
      }
    )
    while qs.size > maxQueries do
      val (k, _) = qs.head
      qs.remove(k).foreach(_ => ())
      ev.foreach((_, byQuery) => byQuery.remove(k).foreach(_ => ()))
      ev.filterInPlace((_, byQuery) => byQuery.nonEmpty).foreach(_ => ())
  }
  def get(queryId: String): Option[QueryRecord] = synchronized(qs.get(queryId))
  def evidence(evidenceId: String, owner: String): Option[EvidenceEntry] = synchronized(
    ev.get(evidenceId).flatMap(_.values.filter(_.owner == owner).lastOption)
  )

// ---------------------------------------------------------------- secrets

/** Secret port. Production values come from AWS Secrets Manager through a storage adapter; the only
  * local value is the approved placeholder. Values are never logged.
  */
trait SecretSource:
  def fetch(name: String): Either[String, String]

object LocalSecretSource extends SecretSource:
  def fetch(name: String): Either[String, String] =
    if name == ConfigLoader.LocalPlaceholder then Right(ConfigLoader.LocalPlaceholder)
    else Left("no Secrets Manager adapter is wired; only the local placeholder is available")

// ---------------------------------------------------------------- ids and metrics

trait IdGenerator:
  def next(prefix: String): String

object RandomIds extends IdGenerator:
  def next(prefix: String): String = prefix + "-" + RequestContext.hex(16)

final class SequentialIds extends IdGenerator:
  private val n = new AtomicLong(0)
  def next(prefix: String): String = f"$prefix-${n.incrementAndGet()}%08d"

/** Prometheus counters. Label values are fixed route templates, codes, and downstream names. */
final class Metrics:
  private val counters = new ConcurrentHashMap[(String, List[(String, String)]), LongAdder]()
  def inc(name: String, labels: (String, String)*): Unit =
    counters.computeIfAbsent((name, labels.toList.sorted), _ => new LongAdder).increment()
  def value(name: String, labels: (String, String)*): Long =
    Option(counters.get((name, labels.toList.sorted))).fold(0L)(_.sum)
  def render(gauges: List[(String, List[(String, String)], Double)]): String =
    def lbl(ls: List[(String, String)]) =
      if ls.isEmpty then "" else ls.map((k, v) => s"""$k="$v"""").mkString("{", ",", "}")
    val cs = counters.asScala.toList
      .map { case ((n, ls), v) => (n, ls, v.sum.toDouble) }
    val all = (cs ++ gauges).sortBy((n, ls, _) => (n, ls.mkString))
    all
      .groupBy(_._1)
      .toList
      .sortBy(_._1)
      .flatMap { (n, rows) =>
        val kind = if n.endsWith("_total") then "counter" else "gauge"
        s"# TYPE $n $kind" :: rows
          .sortBy(_._2.mkString)
          .map((_, ls, v) => s"$n${lbl(ls)} ${if v.isWhole then v.toLong.toString else v.toString}")
      }
      .mkString("", "\n", "\n")
