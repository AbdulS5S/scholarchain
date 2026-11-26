package scholarchain.storage.aws

import scholarchain.core.RunId
import scholarchain.storage.*
import software.amazon.awssdk.core.document.Document
import software.amazon.awssdk.services.neptunedata.NeptunedataClient
import software.amazon.awssdk.services.neptunedata.model.*

import scala.jdk.CollectionConverters.*

object DocumentText:
  /** Flattens a result cell to a string: lists are `;`-joined, null is empty. */
  def flat(d: Document): String =
    if d == null || d.isNull then ""
    else if d.isString then d.asString
    else if d.isNumber then d.asNumber.toString
    else if d.isBoolean then d.asBoolean.toString
    else if d.isList then d.asList.asScala.map(flat).mkString(";")
    else d.asMap.asScala.toList.sortBy(_._1).map((k, v) => s"$k=${flat(v)}").mkString(",")

  def field(d: Document, path: String*): Option[Document] =
    path.foldLeft(Option(d))((acc, k) =>
      acc.filter(x => x != null && x.isMap).flatMap(x => Option(x.asMap.get(k)))
    )

/** Read-only openCypher over the Neptune data API. Query text must be an exact
  * [[CypherTexts.catalogue]] entry and is also checked against mutating clauses; values travel only
  * in the `parameters` JSON.
  */
final class NeptuneGraphReader(
    client: NeptunedataClient,
    retry: RetryPolicy = RetryPolicy.Default,
    sleep: Long => Unit = AwsCall.realSleep
) extends GraphReader:
  def query(q: CypherQuery): Either[String, List[Map[String, String]]] =
    for
      _ <- NeptuneGraphReader.inCatalogue(q.text)
      _ <- NeptuneGraphReader.readOnly(q.text)
      req = ExecuteOpenCypherQueryRequest
        .builder()
        .openCypherQuery(NeptuneGraphReader.withTimeoutHint(q))
        .parameters(NeptuneGraphReader.parametersJson(q))
        .build()
      resp <- AwsCall.run(retry, sleep)(client.executeOpenCypherQuery(req))
      rows <- NeptuneGraphReader.rows(resp.results)
    yield rows

object NeptuneGraphReader:
  private val Mutating =
    "(?i)\\b(CREATE|MERGE|DELETE|DETACH|SET|REMOVE|DROP|LOAD\\s+CSV|CALL|FOREACH)\\b".r

  /** Fixed refusal; the offending text is never echoed. */
  val NotInCatalogue: String = "query text is not in the storage Cypher catalogue; refused"

  /** Only [[CypherTexts.catalogue]] texts reach Neptune (exact match), so caller text never runs.
    */
  def inCatalogue(text: String): Either[String, Unit] =
    if CypherTexts.identify(text).isDefined then Right(()) else Left(NotInCatalogue)

  def readOnly(text: String): Either[String, Unit] =
    Mutating.findFirstIn(text).fold(Right(()))(k => Left(s"mutating clause refused: $k"))

  /** Neptune openCypher query hint (UNVERIFIED this run: no docs lookup was available):
    * `USING QUERY:TIMEOUTMILLISECONDS <n>` before the fixed text, `n` clamped by
    * [[GraphQueryLimits.timeout]]. The prefix is built from an Int, never from user text.
    */
  def withTimeoutHint(q: CypherQuery): String =
    s"USING QUERY:TIMEOUTMILLISECONDS ${GraphQueryLimits.timeout(q.timeoutMs)} ${q.text}"

  def parametersJson(q: CypherQuery): String =
    val obj = ujson.Obj()
    q.params.toList.sortBy(_._1).foreach((k, v) => obj(k) = ujson.Str(v))
    q.intParams.toList.sortBy(_._1).foreach((k, v) => obj(k) = ujson.Num(v.toDouble))
    ujson.write(obj)

  /** The response `results` is the row list (or an object wrapping `results`). */
  def rows(results: Document): Either[String, List[Map[String, String]]] =
    val list =
      if results != null && results.isList then Some(results)
      else DocumentText.field(results, "results").filter(_.isList)
    list
      .toRight("unexpected openCypher result shape")
      .flatMap(l =>
        val rs = l.asList.asScala.toList
        if rs.forall(r => r != null && r.isMap) then
          Right(rs.map(_.asMap.asScala.toMap.map((k, v) => k -> DocumentText.flat(v))))
        else Left("openCypher row is not a map")
      )

/** Terminal and pending Neptune loader statuses. */
object LoaderStatus:
  val Completed = "LOAD_COMPLETED"
  val Pending: Set[String] = Set("LOAD_NOT_STARTED", "LOAD_IN_QUEUE", "LOAD_IN_PROGRESS")

/** Neptune bulk loader (Gremlin CSV from S3). Starts one job per file, each queued behind the
  * previous one (`dependencies`), so node files load before edge files. Waiting is bounded by
  * `maxPolls * pollIntervalMs`. `updateSingleCardinalityProperties=true` with `(single)` headers
  * makes a reload of the same `~id` replace properties rather than append.
  */
final class NeptuneBulkLoader(
    client: NeptunedataClient,
    iamRoleArn: String,
    s3BucketRegion: String,
    maxPolls: Int = 120,
    pollIntervalMs: Long = 5000,
    retry: RetryPolicy = RetryPolicy.Default,
    sleep: Long => Unit = AwsCall.realSleep
) extends BulkFileLoader:
  require(maxPolls >= 1 && pollIntervalMs >= 0)
  private var previous: Option[String] = None

  /** At most 64 load jobs may be queued (Neptune loader limit; UNVERIFIED this run). */
  val MaxQueuedJobs: Int = 64

  def start(
      sourceUri: String,
      format: String = "csv",
      parallelism: String = "MEDIUM",
      failOnError: Boolean = true
  ): Either[String, String] =
    if !sourceUri.startsWith("s3://") then Left(s"loader source must be s3://, got '$sourceUri'")
    else
      val b = StartLoaderJobRequest
        .builder()
        .source(sourceUri)
        .format(format)
        .s3BucketRegion(s3BucketRegion)
        .iamRoleArn(iamRoleArn)
        .mode(Mode.AUTO)
        .failOnError(failOnError)
        .parallelism(parallelism)
        .updateSingleCardinalityProperties(true)
        .queueRequest(true)
      previous.foreach(p => b.dependencies(p))
      AwsCall
        .run(retry, sleep, AwsCall.throttledOnly)(client.startLoaderJob(b.build()))
        .flatMap(r =>
          Option(r.payload).flatMap(p => Option(p.get("loadId"))).toRight("no loadId in response")
        )
        .map { id => previous = Some(id); id }

  def status(loadId: String): Either[String, String] =
    AwsCall
      .run(retry, sleep)(
        client.getLoaderJobStatus(GetLoaderJobStatusRequest.builder().loadId(loadId).build())
      )
      .flatMap(r =>
        DocumentText
          .field(r.payload, "overallStatus", "status")
          .filter(_.isString)
          .map(_.asString)
          .toRight(s"no overallStatus for $loadId")
      )

  def await(loadId: String): Either[String, String] =
    @annotation.tailrec
    def loop(n: Int): Either[String, String] = status(loadId) match
      case Right(LoaderStatus.Completed) => Right(LoaderStatus.Completed)
      case Right(s) if LoaderStatus.Pending(s) && n < maxPolls => sleep(pollIntervalMs); loop(n + 1)
      case Right(s) if LoaderStatus.Pending(s) =>
        Left(s"load $loadId still $s after $maxPolls polls")
      case Right(s) => Left(s"load $loadId ended $s")
      case l @ Left(_) => l
    loop(1)

  def loadManifest(m: BulkLoadManifest, bucket: String): Either[String, List[String]] =
    val files = m.nodeFiles ++ m.edgeFiles
    if files.size > MaxQueuedJobs then Left(s"${files.size} files > $MaxQueuedJobs queued jobs")
    else
      files.foldLeft[Either[String, List[String]]](Right(Nil))((acc, f) =>
        acc.flatMap(ids =>
          start(s"s3://$bucket/$f", m.format, m.parallelism, m.failOnError).map(ids :+ _)
        )
      )

  def loadAndAwait(sourceUri: String): Either[String, String] =
    start(sourceUri).flatMap(id => await(id).map(_ => id))

/** AWS [[GraphLoader]]: validates rows and rejects dangling endpoints ([[GraphLoadPlan]]), renders
  * deterministic Gremlin CSV ([[NeptuneCsv]]), writes it to S3 through [[ObjectStore]] under
  * `graph/neptune-csv/v1/run=<hash>/<loadName>-{nodes,edges}-<sha16>.csv` (never overwritten), then
  * bulk-loads node file before edge file with content-fingerprinted checkpoints in the run ledger
  * (stage `neptune-<loadName>`). Records of a file that failed to load are returned as
  * `WRITE_FAILED` (a failed node file fails its edges too). Creates no AWS resources.
  */
final class NeptuneGraphLoader(
    objects: ObjectStore,
    bucket: String,
    loader: BulkFileLoader,
    kv: KeyValueStore,
    runId: RunId,
    loadName: String
) extends GraphLoader:
  require(loadName.matches("^[a-z0-9][a-z0-9-]*$"), s"loadName '$loadName'")

  private def put(kind: String, csv: String): Either[String, GraphFile] =
    val bytes = csv.getBytes("UTF-8")
    val sha = ContentHash.of(bytes)
    for
      key <- ObjectKeys.versioned(
        Zone.Graph,
        "neptune-csv",
        1,
        runId,
        s"$loadName-$kind-${sha.take(16)}.csv"
      )
      out <- objects.putIfAbsent(ObjectMeta(key, sha, runId, Nil), bytes)
      _ <- out match
        case PutOutcome.Conflict(_) => Left(s"S3 conflict on $key")
        case _ => Right(())
    yield GraphFile(s"s3://$bucket/$key", sha)

  def upsert(nodes: Seq[GraphNodeRow], edges: Seq[GraphEdgeRow]): List[RejectedRecord] =
    val (okN, okE, rejected) = GraphLoadPlan.plan(nodes, edges)
    def failed(ids: List[String], e: String) = ids.map(RejectedRecord(_, "WRITE_FAILED", e))
    val nIds = okN.map(_.id)
    val eIds = okE.map(_.id)
    val files =
      for
        nCsv <- NeptuneCsv.nodes(okN)
        eCsv <- NeptuneCsv.edges(okE)
        nf <- if okN.isEmpty then Right(None) else put("nodes", nCsv).map(Some(_))
        ef <- if okE.isEmpty then Right(None) else put("edges", eCsv).map(Some(_))
      yield (nf, ef)
    files match
      case Left(e) => rejected ++ failed(nIds ++ eIds, e)
      case Right((nf, ef)) =>
        val list = nf.toList ++ ef.toList
        val r = ResumableLoads.graphFiles(loader, kv, runId, s"neptune-$loadName", list)
        val err = r.error.getOrElse("not attempted")
        r.failedAt match
          case None => rejected
          case Some(0) if nf.nonEmpty => rejected ++ failed(nIds ++ eIds, err)
          case Some(_) => rejected ++ failed(eIds, err)
