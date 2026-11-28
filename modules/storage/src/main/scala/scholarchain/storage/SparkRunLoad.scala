package scholarchain.storage

import scholarchain.core.*

import java.nio.ByteBuffer
import java.nio.charset.{CodingErrorAction, StandardCharsets}

/** Bounded byte access to Spark output files by URI (`s3://`, `s3a://` or `file://`). */
trait SparkFileReader:
  def read(uri: String, maxBytes: Long): Either[String, Array[Byte]]

object SparkUris:
  private val S3 = "^s3a?://([a-z0-9][a-z0-9.-]{1,61}[a-z0-9])/(.+)$".r

  /** `s3://bucket/key` (or `s3a://`) to (bucket, key). */
  def s3(uri: String): Either[String, (String, String)] = uri match
    case S3(b, k) => Right((b, k))
    case _ => Left(s"not an s3:// URI: '$uri'")

  /** The output prefix with exactly one trailing `/`; a trailing `_load-manifests` is removed, so
    * both the Spark `--out` URI and its manifest directory are accepted.
    */
  def outputPrefix(uri: String): Either[String, String] =
    val t = uri.trim.stripSuffix("/").stripSuffix("/_load-manifests").stripSuffix("/")
    if t.isEmpty || !(t.startsWith("s3://") || t.startsWith("s3a://") || t.startsWith("file:/"))
    then Left(s"unsupported Spark output prefix '$uri' (want s3://, s3a:// or file:/)")
    else if t.split('/').exists(s => s == ".." || s == ".") then
      Left(s"Spark output prefix '$uri' has a relative segment")
    else Right(t + "/")

  /** `uri` must be strictly below `prefix` (as returned by [[outputPrefix]]), with no `.`/`..`. */
  def within(prefix: String, uri: String): Either[String, String] =
    val rest = uri.stripPrefix(prefix)
    if !uri.startsWith(prefix) || rest.isEmpty then
      Left(s"'$uri' is not inside the Spark output prefix '$prefix'")
    else if rest.split('/').exists(s => s.isEmpty || s == ".." || s == ".") then
      Left(s"'$uri' has an empty or relative segment")
    else Right(uri)

  /** Strict UTF-8: malformed input is an error, never replaced. */
  def utf8(bytes: Array[Byte], what: String): Either[String, String] =
    scala.util
      .Try(
        StandardCharsets.UTF_8
          .newDecoder()
          .onMalformedInput(CodingErrorAction.REPORT)
          .onUnmappableCharacter(CodingErrorAction.REPORT)
          .decode(ByteBuffer.wrap(bytes))
          .toString
      )
      .toEither
      .left
      .map(_ => s"$what is not valid UTF-8")

/** Spark output in S3, read through the storage [[RawObjectReader]] (the curated bucket's
  * [[aws.S3ObjectStore]]). A URI naming another bucket is refused: the loader reads only the bucket
  * it was configured with.
  */
final class ObjectStoreSparkFiles(raw: RawObjectReader, bucket: String) extends SparkFileReader:
  def read(uri: String, maxBytes: Long): Either[String, Array[Byte]] =
    for
      bk <- SparkUris.s3(uri)
      (b, key) = bk
      _ <- EitherOps.cond(b == bucket, s"'$uri' is not in the configured bucket '$bucket'")
      got <- raw.readRaw(key, maxBytes)
      bytes <- got.toRight(s"NOT_FOUND $uri")
    yield bytes

/** Local `file:` URIs (tests and local sample runs). A URI containing `%`, `?` or `#` is refused:
  * [[SparkUris.within]] checks the literal segments, so a percent-encoded segment (`%2e%2e`) that
  * `Paths.get(URI)` would decode must never reach the file system.
  */
final class LocalSparkFiles extends SparkFileReader:
  def read(uri: String, maxBytes: Long): Either[String, Array[Byte]] =
    for
      _ <- EitherOps.cond(uri.startsWith("file:/"), s"not a file: URI: '$uri'")
      _ <- EitherOps.cond(
        !uri.exists(c => c == '%' || c == '?' || c == '#'),
        s"file URI '$uri' has a percent-encoding, query or fragment; refused"
      )
      path <- scala.util
        .Try(java.nio.file.Paths.get(java.net.URI.create(uri)))
        .toEither
        .left
        .map(_ => s"malformed file URI '$uri'")
      _ <- EitherOps.cond(java.nio.file.Files.isRegularFile(path), s"NOT_FOUND $uri")
      size = java.nio.file.Files.size(path)
      _ <- EitherOps.cond(size <= maxBytes, s"OBJECT_TOO_LARGE $uri: $size bytes > $maxBytes")
      bytes <- scala.util
        .Try(java.nio.file.Files.readAllBytes(path))
        .toEither
        .left
        .map(e => s"read $uri failed: ${e.getClass.getSimpleName}")
    yield bytes

/** Reads a manifest table from its JSON Lines copy (`jsonLinesPath`, written by `modules/spark`
  * `CollaborationJob`). Refuses, before reading, a table with no JSON Lines copy, a missing or
  * non-`jsonl` format, a `jsonLinesRowCount` that is missing or differs from `rowCount`, a count
  * above the row limit, or a path outside `outputPrefix`.
  */
final class JsonLinesSparkRowSource(
    files: SparkFileReader,
    outputPrefix: String,
    maxBytesPerFile: Long = SparkLoadLimits().maxBytesPerFile
) extends SparkRowSource:
  def rows(table: SparkLoadTable, maxRows: Int): Either[String, List[SparkRow]] =
    for
      path <- JsonLinesSparkRowSource.checked(table, outputPrefix, maxRows)
      bytes <- files.read(path, maxBytesPerFile)
      text <- SparkUris.utf8(bytes, path)
      rows <- SparkRows.parseJsonLines(text, maxRows).left.map(e => s"${table.name}: $e")
    yield rows

object JsonLinesSparkRowSource:
  /** The validated `jsonLinesPath` of `t`, or the reason it cannot be read. */
  def checked(t: SparkLoadTable, outputPrefix: String, maxRows: Int): Either[String, String] =
    for
      path <- t
        .hint("jsonLinesPath")
        .filter(_.nonEmpty)
        .toRight(s"NO_JSONL ${t.name}: the manifest has no JSON Lines copy (jsonLinesPath)")
      _ <- EitherOps.cond(
        t.hint("jsonLinesFormat").contains("jsonl"),
        s"NO_JSONL ${t.name}: jsonLinesFormat is missing or not 'jsonl'"
      )
      n <- t.hints
        .get("jsonLinesRowCount")
        .flatMap(_.numOpt)
        .filter(n => n >= 0 && n.isWhole)
        .map(_.toLong)
        .toRight(s"NO_JSONL ${t.name}: no integer jsonLinesRowCount")
      _ <- EitherOps.cond(
        n == t.rowCount,
        s"JSONL_COUNT_MISMATCH ${t.name}: jsonLinesRowCount $n != rowCount ${t.rowCount}"
      )
      _ <- EitherOps.cond(n <= maxRows, s"LOAD_LIMIT ${t.name}: $n rows > $maxRows")
      ok <- SparkUris.within(outputPrefix, path)
    yield ok

/** One evidence object copied from Spark output to its storage key. */
final case class EvidenceCopy(
    dataset: String,
    table: String,
    sourceUri: String,
    key: String,
    sha256: String,
    rows: Long,
    outcome: PutOutcome
)

/** Evidence objects of one run: data copies, then one `evidence-manifest.json` per dataset. */
final case class EvidenceCopyReport(
    runId: RunId,
    copies: List[EvidenceCopy],
    manifests: List[String]
)

/** A resolved evidence pointer: the objects and the number of rows that carry its fragment. */
final case class ResolvedEvidence(ref: String, keys: List[String], rows: Int)

/** Copies the Spark output that metric and coauthor `evidenceRef`s point to into the storage key
  * layout, so every pointer resolves:
  *
  *   - `graph/metrics/v1/run=<hash>/<table>.jsonl` for each [[SparkOutputLoader.MetricTables]]
  *     table of the `dynamodb` manifest (the tables a [[ResearcherMetricRecord]] is merged from);
  *   - `graph/coauthor_edges/v1/run=<hash>/coauthor_edges.jsonl` from the `neptune` manifest;
  *   - `evidence-manifest.json` per dataset, written last: run, pipeline version, and per object
  *     the table, row count, SHA-256 and the column a `#<fragment>` matches.
  *
  * Bytes are copied verbatim after checking that the row count equals the manifest and every row
  * carries the manifest run ID. Writes are put-if-absent: a rerun is `Unchanged`, different bytes
  * under an existing key are refused and nothing is overwritten.
  */
object SparkEvidence:
  val ManifestName: String = "evidence-manifest.json"

  private def metricPrefix(run: RunId) =
    ObjectKeys.datasetPrefix(
      Zone.Graph,
      MetricArtifacts.Dataset,
      MetricArtifacts.SchemaVersion,
      run
    )
  private def coauthorPrefix(run: RunId) =
    ObjectKeys.datasetPrefix(
      Zone.Graph,
      CoauthorEvidence.Dataset,
      CoauthorEvidence.SchemaVersion,
      run
    )

  /** (dataset, table, fragment column) of every evidence table present in the manifests. */
  def plan(
      dynamo: SparkLoadManifest,
      neptune: SparkLoadManifest
  ): List[(String, SparkLoadTable, String)] =
    val metric = dynamo.tables
      .filter(t => SparkOutputLoader.MetricTables.contains(t.name))
      .map(t =>
        (
          MetricArtifacts.Dataset,
          t,
          t.hint("partitionKey")
            .filter(!_.contains('#'))
            .getOrElse(SparkOutputLoader.MetricTables(t.name))
        )
      )
    val coauthor =
      neptune.table("coauthor_edges").toList.map(t => (CoauthorEvidence.Dataset, t, "edgeId"))
    metric ++ coauthor

  private def put(
      objects: ObjectStore,
      run: RunId,
      key: String,
      bytes: Array[Byte]
  ): Either[String, (String, PutOutcome)] =
    val sha = ContentHash.of(bytes)
    objects.putIfAbsent(ObjectMeta(key, sha, run, Nil), bytes).flatMap {
      case PutOutcome.Conflict(old) =>
        Left(s"EVIDENCE_CONFLICT $key exists with sha256 $old, new $sha; not overwritten")
      case o => Right((sha, o))
    }

  def copy(
      dynamo: SparkLoadManifest,
      neptune: SparkLoadManifest,
      outputPrefix: String,
      files: SparkFileReader,
      objects: ObjectStore,
      limits: SparkLoadLimits = SparkLoadLimits()
  ): Either[String, EvidenceCopyReport] =
    val run = dynamo.runId
    def one(dataset: String, t: SparkLoadTable): Either[String, EvidenceCopy] =
      for
        _ <- EitherOps.cond(
          t.rowCount <= limits.maxRowsPerTable,
          s"LOAD_LIMIT ${t.name}: rowCount ${t.rowCount} > ${limits.maxRowsPerTable}"
        )
        src <- JsonLinesSparkRowSource.checked(t, outputPrefix, limits.maxRowsPerTable)
        bytes <- files.read(src, limits.maxBytesPerFile)
        text <- SparkUris.utf8(bytes, src)
        rows <- SparkRows.parseJsonLines(text, limits.maxRowsPerTable)
        _ <- EitherOps.cond(
          rows.size.toLong == t.rowCount,
          s"ROW_COUNT_MISMATCH ${t.name}: read ${rows.size}, manifest ${t.rowCount}"
        )
        _ <- EitherOps.cond(
          rows.forall(r => SparkRows.str(r, "runId").contains(run.value)),
          s"RUN_MISMATCH ${t.name}: a row does not carry the manifest runId; evidence not copied"
        )
        key <- ObjectKeys.versioned(Zone.Graph, dataset, 1, run, s"${t.name}.jsonl")
        put <- put(objects, run, key, bytes)
      yield EvidenceCopy(dataset, t.name, src, key, put._1, t.rowCount, put._2)

    def sidecar(
        dataset: String,
        prefix: String,
        cs: List[(EvidenceCopy, String)]
    ): Either[String, String] =
      val doc = ujson.Obj(
        "schemaVersion" -> 1,
        "dataset" -> dataset,
        "runId" -> run.value,
        "pipelineVersion" -> dynamo.pipelineVersion,
        "objects" -> ujson.Arr.from(
          cs.map((c, col) =>
            ujson.Obj(
              "key" -> c.key,
              "table" -> c.table,
              "rowCount" -> ujson.Num(c.rows.toDouble),
              "sha256" -> c.sha256,
              "fragmentColumn" -> col
            )
          )
        )
      )
      val key = prefix + ManifestName
      put(objects, run, key, ujson.write(doc, indent = 2).getBytes(StandardCharsets.UTF_8))
        .map(_ => key)

    for
      _ <- EitherOps.cond(
        dynamo.target == "dynamodb" && neptune.target == "neptune",
        "evidence copy needs the dynamodb and neptune manifests"
      )
      _ <- EitherOps.cond(
        dynamo.runId == neptune.runId,
        "the dynamodb and neptune manifests name different runIds"
      )
      _ <- EitherOps.cond(dynamo.table("metrics").isDefined, "dynamodb manifest has no 'metrics'")
      planned = plan(dynamo, neptune)
      copies <- EitherOps.traverseInOrder(planned)((ds, t, col) => one(ds, t).map(_ -> col))
      mp <- metricPrefix(run)
      cp <- coauthorPrefix(run)
      sidecars <- EitherOps.traverseInOrder(
        List(MetricArtifacts.Dataset -> mp, CoauthorEvidence.Dataset -> cp)
      ) { (ds, p) =>
        val mine = copies.filter(_._1.dataset == ds)
        if mine.isEmpty then Right(None) else sidecar(ds, p, mine).map(Some(_))
      }
    yield EvidenceCopyReport(run, copies.map(_._1), sidecars.flatten)

  /** Resolves a metric (`#<researcherId>`, `#rank:<metric>`) or coauthor (`#<edgeId>`) evidence
    * pointer against the copied objects: through the dataset's `evidence-manifest.json`, at least
    * one row must carry the fragment (in its fragment column; for `rank:<metric>`, a non-null
    * `<metric>` column). Anything else is `UNRESOLVED`.
    */
  def resolve(
      objects: ObjectStore,
      ref: String,
      maxRows: Int = SparkLoadLimits().maxRowsPerTable
  ): Either[String, ResolvedEvidence] =
    def unresolved(why: String) = Left(s"UNRESOLVED $ref: $why")
    ref.split("#", 2) match
      case Array(prefix, frag) if frag.nonEmpty && prefix.endsWith("/") =>
        for
          side <- objects
            .get(prefix + ManifestName)
            .toRight(s"UNRESOLVED $ref: no $ManifestName under $prefix")
          doc <- scala.util
            .Try(ujson.read(side._2))
            .toEither
            .left
            .map(_ => s"UNRESOLVED $ref: $ManifestName is not JSON")
          objs = doc.objOpt.flatMap(_.get("objects")).flatMap(_.arrOpt).toList.flatten
          entries = objs.flatMap(o =>
            for
              k <- o.obj.get("key").flatMap(_.strOpt)
              c <- o.obj.get("fragmentColumn").flatMap(_.strOpt)
            yield (k, c)
          )
          _ <- if entries.isEmpty then unresolved("no objects") else Right(())
          hits <- EitherOps.traverse(entries) { (k, col) =>
            for
              got <- objects.get(k).toRight(s"UNRESOLVED $ref: $k is missing")
              text <- SparkUris.utf8(got._2, k)
              rows <- SparkRows.parseJsonLines(text, maxRows)
            yield
              val n =
                if frag.startsWith("rank:") then
                  val m = frag.stripPrefix("rank:")
                  if MetricNames.Numeric.contains(m) then
                    rows.count(r => r.get(m).exists(v => !v.isNull))
                  else 0
                else rows.count(r => r.get(col).flatMap(_.strOpt).contains(frag))
              (k, n)
          }
          found = hits.filter(_._2 > 0)
          out <-
            if found.isEmpty then unresolved("no row carries the fragment")
            else Right(ResolvedEvidence(ref, found.map(_._1), found.map(_._2).sum))
        yield out
      case _ => unresolved("want <prefix>/#<fragment>")

/** Outcome of [[SparkRunLoader.load]]. `metrics` is `None` when the graph load reported an error
  * (metrics are not loaded on top of a failed graph load); `error` is the first error.
  */
final case class SparkRunLoadReport(
    outputPrefix: String,
    runId: RunId,
    evidence: EvidenceCopyReport,
    graph: SparkLoadReport,
    metrics: Option[SparkLoadReport],
    error: Option[String]
)

/** The loader entrypoint over one Spark run's output: reads `_load-manifests/neptune.json` and
  * `_load-manifests/dynamodb.json` under `outputPrefix`, copies the evidence objects
  * ([[SparkEvidence.copy]]) first so every pointer written afterwards resolves, then loads the
  * graph ([[SparkOutputLoader.loadGraph]]) and the metrics ([[SparkOutputLoader.loadMetrics]]) from
  * the JSON Lines copies. Every step is keyed and idempotent, so a rerun resumes. `graphLoader`
  * receives the manifest run ID (for example `AwsLoaderPorts.graphLoader`).
  */
object SparkRunLoader:
  val ManifestDir: String = "_load-manifests/"

  def manifest(
      prefix: String,
      target: String,
      files: SparkFileReader,
      limits: SparkLoadLimits
  ): Either[String, SparkLoadManifest] =
    val uri = s"$prefix$ManifestDir$target.json"
    for
      bytes <- files.read(uri, limits.maxBytesPerFile).left.map(e => s"manifest $target: $e")
      text <- SparkUris.utf8(bytes, uri)
      m <- SparkLoadManifest.parse(text)
      _ <- EitherOps.cond(m.target == target, s"$uri has target '${m.target}', want '$target'")
    yield m

  def load(
      outputPrefix: String,
      files: SparkFileReader,
      graphLoader: RunId => Either[String, GraphLoader],
      keyValue: KeyValueStore,
      objects: ObjectStore,
      metricVersion: String,
      limits: SparkLoadLimits = SparkLoadLimits()
  ): Either[String, SparkRunLoadReport] =
    for
      prefix <- SparkUris.outputPrefix(outputPrefix)
      neptune <- manifest(prefix, "neptune", files, limits)
      dynamo <- manifest(prefix, "dynamodb", files, limits)
      _ <- EitherOps.cond(
        neptune.runId == dynamo.runId,
        "the neptune and dynamodb manifests name different runIds"
      )
      evidence <- SparkEvidence.copy(dynamo, neptune, prefix, files, objects, limits)
      src = JsonLinesSparkRowSource(files, prefix, limits.maxBytesPerFile)
      loader <- graphLoader(neptune.runId)
      graph <- SparkOutputLoader.loadGraph(neptune, src, loader, limits)
      metrics <-
        if graph.error.isDefined then Right(None)
        else
          SparkOutputLoader.loadMetrics(dynamo, src, keyValue, metricVersion, limits).map(Some(_))
    yield SparkRunLoadReport(
      prefix,
      neptune.runId,
      evidence,
      graph,
      metrics,
      graph.error.orElse(metrics.flatMap(_.error))
    )
