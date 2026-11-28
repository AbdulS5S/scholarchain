package scholarchain.storage

import scholarchain.core.*

import scala.collection.mutable

/** One Spark output row: column name to JSON value (Spark `null` is `ujson.Null` or an absent key;
  * arrays are `ujson.Arr`). Format-neutral so any reader (Parquet, JSON Lines) can feed the loader.
  */
type SparkRow = Map[String, ujson.Value]

/** One `tables[]` entry of a Spark load manifest (`_load-manifests/<target>.json`, written by
  * `modules/spark` `CollaborationJob.writeLoadManifests`). `hints` holds the target-specific keys
  * (`role`, `edgeLabel`, `idColumn`, `partitionKey`, `keyColumn`, ...); `schema` is dropped.
  */
final case class SparkLoadTable(
    name: String,
    path: String,
    format: String,
    partitionBy: List[String],
    rowCount: Long,
    hints: Map[String, ujson.Value]
):
  def hint(k: String): Option[String] = hints.get(k).flatMap(_.strOpt)

final case class SparkLoadManifest(
    target: String,
    runId: RunId,
    pipelineVersion: String,
    tables: List[SparkLoadTable]
):
  def table(name: String): Option[SparkLoadTable] = tables.find(_.name == name)

object SparkLoadManifest:
  val Targets: List[String] = List("neptune", "dynamodb", "s3-vectors", "s3")
  private val TableName = "^[a-z0-9][a-z0-9_]*$".r

  def parse(text: String): Either[String, SparkLoadManifest] =
    def str(o: Map[String, ujson.Value], k: String): Either[String, String] =
      o.get(k).flatMap(_.strOpt).filter(_.nonEmpty).toRight(s"manifest: missing string '$k'")
    def table(v: ujson.Value): Either[String, SparkLoadTable] =
      for
        o <- v.objOpt.map(_.toMap).toRight("manifest: table entry is not an object")
        name <- str(o, "table").filterOrElse(TableName.matches, "manifest: invalid table name")
        path <- str(o, "path")
        format <- str(o, "format")
        parts <- o.get("partitionBy") match
          case None => Right(Nil)
          case Some(a) =>
            a.arrOpt
              .filter(_.forall(_.strOpt.isDefined))
              .map(_.toList.flatMap(_.strOpt))
              .toRight(s"manifest: $name partitionBy is not a string array")
        count <- o
          .get("rowCount")
          .flatMap(_.numOpt)
          .filter(n => n >= 0 && n.isWhole && n <= Long.MaxValue.toDouble)
          .map(_.toLong)
          .toRight(s"manifest: $name rowCount is not a non-negative integer")
      yield SparkLoadTable(
        name,
        path,
        format,
        parts,
        count,
        (o -- Seq("table", "path", "format", "partitionBy", "rowCount", "schema"))
      )
    for
      js <- scala.util.Try(ujson.read(text)).toEither.left.map(_ => "manifest: not JSON")
      o <- js.objOpt.map(_.toMap).toRight("manifest: not a JSON object")
      target <- str(o, "target").filterOrElse(Targets.contains, "manifest: unknown target")
      run <- str(o, "runId").flatMap(RunId.parse)
      pv <- str(o, "pipelineVersion")
      arr <- o.get("tables").flatMap(_.arrOpt).toRight("manifest: missing 'tables' array")
      tables <- EitherOps.traverse(arr.toList)(table)
      _ <- EitherOps.cond(
        tables.map(_.name).distinct.size == tables.size,
        "manifest: duplicate table names"
      )
    yield SparkLoadManifest(target, run, pv, tables)

/** Reads the rows of one manifest table, in a deterministic order, at most `maxRows`. Storage reads
  * Spark's JSON Lines copies ([[JsonLinesSparkRowSource]]); no Parquet library is on the storage
  * classpath.
  */
trait SparkRowSource:
  def rows(table: SparkLoadTable, maxRows: Int): Either[String, List[SparkRow]]

/** Rows held in memory by table name (tests, small local runs). */
final class InMemorySparkRowSource(byTable: Map[String, List[SparkRow]]) extends SparkRowSource:
  def rows(table: SparkLoadTable, maxRows: Int): Either[String, List[SparkRow]] =
    val rs = byTable.getOrElse(table.name, Nil)
    if rs.size > maxRows then Left(s"LOAD_LIMIT ${table.name}: ${rs.size} rows > $maxRows")
    else Right(rs)

/** Bounds of one load call. Tables larger than `maxRowsPerTable` are refused before reading; a file
  * (manifest or JSON Lines copy) larger than `maxBytesPerFile` is refused before its body is read.
  */
final case class SparkLoadLimits(
    maxRowsPerTable: Int = 2000000,
    metricBatchSize: Int = 25,
    maxBytesPerFile: Long = 1L << 30
):
  require(maxRowsPerTable >= 1, "maxRowsPerTable >= 1")
  require(metricBatchSize >= 1 && metricBatchSize <= 1000, "metricBatchSize 1..1000")
  require(
    maxBytesPerFile >= 1 && maxBytesPerFile <= Int.MaxValue - 8,
    "maxBytesPerFile 1..Int.MaxValue-8"
  )

/** Outcome of one Spark-output load. `rowsRead` is per table; `written` counts records now in the
  * target (new or already committed by an earlier run of the same load); every row that is not
  * written is in `rejected` with a reason code; `skippedTables` names manifest tables this loader
  * does not load (so nothing is silently ignored); `checkpoints` are the ledger reports by stage.
  */
final case class SparkLoadReport(
    target: String,
    runId: RunId,
    rowsRead: Map[String, Long],
    written: Int,
    rejected: List[RejectedRecord],
    skippedTables: List[String],
    checkpoints: List[(String, CheckpointReport)],
    error: Option[String]
)

/** Column readers for [[SparkRow]]. `null` and an absent column are the same. */
object SparkRows:
  def parseJsonLines(text: String, maxRows: Int): Either[String, List[SparkRow]] =
    val lines = text.linesIterator.filter(_.trim.nonEmpty).toList
    if lines.size > maxRows then Left(s"LOAD_LIMIT ${lines.size} rows > $maxRows")
    else
      EitherOps.traverse(lines.zipWithIndex) { (l, i) =>
        scala.util
          .Try(ujson.read(l))
          .toOption
          .flatMap(_.objOpt)
          .map(_.toMap)
          .toRight(s"line ${i + 1}: not a JSON object")
      }

  private def present(r: SparkRow, k: String): Option[ujson.Value] =
    r.get(k).filterNot(_.isNull)

  def str(r: SparkRow, k: String): Either[String, String] =
    present(r, k).flatMap(_.strOpt).filter(_.nonEmpty).toRight(s"missing string column '$k'")

  def optStr(r: SparkRow, k: String): Either[String, Option[String]] = present(r, k) match
    case None => Right(None)
    case Some(v) => v.strOpt.map(Some(_)).toRight(s"column '$k' is not a string")

  def optLong(r: SparkRow, k: String): Either[String, Option[Long]] = present(r, k) match
    case None => Right(None)
    case Some(v) =>
      v.numOpt
        .filter(n => n.isWhole && math.abs(n) <= 9.007199254740991e15)
        .map(n => Some(n.toLong))
        .toRight(s"column '$k' is not an integer")

  def optInt(r: SparkRow, k: String): Either[String, Option[Int]] =
    optLong(r, k).flatMap {
      case Some(n) if n < Int.MinValue || n > Int.MaxValue => Left(s"column '$k' out of Int range")
      case o => Right(o.map(_.toInt))
    }

  def long(r: SparkRow, k: String): Either[String, Long] =
    optLong(r, k).flatMap(_.toRight(s"missing integer column '$k'"))

  def int(r: SparkRow, k: String): Either[String, Int] =
    optInt(r, k).flatMap(_.toRight(s"missing integer column '$k'"))

  def strList(r: SparkRow, k: String): Either[String, List[String]] = present(r, k) match
    case None => Right(Nil)
    case Some(v) =>
      v.arrOpt
        .filter(_.forall(_.strOpt.isDefined))
        .map(_.toList.flatMap(_.strOpt))
        .toRight(s"column '$k' is not a string array")

  def optNumber(r: SparkRow, k: String): Either[String, Option[Double]] = present(r, k) match
    case None => Right(None)
    case Some(v) => v.numOpt.map(Some(_)).toRight(s"column '$k' is not a number")

/** Decoders from Spark rows to the [[SparkGraphRows]] input records. Column names are those written
  * by `modules/spark` (see [[SparkGraphRows]]).
  */
object SparkRowDecode:
  import SparkGraphRows.*
  import SparkRows.*

  def node(r: SparkRow): Either[String, SparkNode] =
    for
      id <- str(r, "id")
      label <- str(r, "label")
      name <- optStr(r, "name")
      year <- optInt(r, "year")
      mc <- optLong(r, "mentionCount")
      doi <- optStr(r, "doi")
      src <- optStr(r, "sourceRecord")
      run <- str(r, "runId")
    yield SparkNode(id, label, name, year, mc, doi, src, run)

  def institution(r: SparkRow): Either[String, SparkInstitution] =
    for
      id <- str(r, "id")
      label <- str(r, "label")
      name <- optStr(r, "name")
      ms <- strList(r, "sourceMentionIds")
      run <- str(r, "runId")
    yield SparkInstitution(id, label, name, ms, run)

  def authored(r: SparkRow): Either[String, SparkAuthored] =
    for
      rid <- str(r, "researcherId")
      wid <- str(r, "workId")
      pos <- optInt(r, "position")
      ms <- strList(r, "mentionIds")
      ds <- strList(r, "decisionIds")
      src <- strList(r, "sourceRecords")
      ws <- int(r, "windowStart")
      we <- int(r, "windowEnd")
      run <- str(r, "runId")
    yield SparkAuthored(rid, wid, pos, ms, ds, src, ws, we, run)

  def workEdge(r: SparkRow): Either[String, SparkWorkEdge] =
    for
      t <- str(r, "edgeType")
      f <- str(r, "fromId")
      to <- str(r, "toId")
      src <- optStr(r, "sourceRecord")
      run <- str(r, "runId")
    yield SparkWorkEdge(t, f, to, src, run)

  def affiliatedWith(r: SparkRow): Either[String, SparkAffiliatedWith] =
    for
      rid <- str(r, "researcherId")
      iid <- str(r, "institutionId")
      ms <- strList(r, "sourceMentionIds")
      ws <- strList(r, "workIds")
      t <- str(r, "edgeType")
      run <- str(r, "runId")
    yield SparkAffiliatedWith(rid, iid, ms, ws, t, run)

  def coauthorEdge(r: SparkRow): Either[String, SparkCoauthorEdge] =
    for
      a <- str(r, "researcherA")
      b <- str(r, "researcherB")
      n <- long(r, "jointPublicationCount")
      fy <- int(r, "firstCollaborationYear")
      ly <- int(r, "lastCollaborationYear")
      ws <- strList(r, "supportingWorkIds")
      src <- strList(r, "sourceRecords")
      s <- int(r, "windowStart")
      e <- int(r, "windowEnd")
      pv <- str(r, "policyVersion")
      id <- str(r, "edgeId")
      run <- str(r, "runId")
      ev <- strList(r, "evidenceIds")
    yield SparkCoauthorEdge(a, b, n, fy, ly, ws, src, s, e, pv, id, run, ev)

/** Loads one Spark run's output (described by its load manifests) into the storage ports. Every row
  * is checked against the manifest run ID (`RUN_MISMATCH`), decoded (`MALFORMED_ROW`), and mapped
  * through [[SparkGraphRows]] or [[MetricArtifacts]]; rejected rows are returned with a reason
  * code, never dropped. Each table's row count must equal the manifest `rowCount`, so a partial
  * read fails the load instead of loading a subset. Writes are keyed and checkpointed, so a rerun
  * with the same input resumes and does not duplicate.
  */
object SparkOutputLoader:
  import SparkGraphRows.*

  val GraphTables: List[String] =
    List("nodes", "institutions", "authored", "work_edges", "affiliated_with", "coauthor_edges")

  /** Tables whose columns feed [[ResearcherMetricRecord]] (by researcher and window). */
  val MetricTables: Map[String, String] = Map(
    "metrics" -> "researcherId",
    "communities" -> "id",
    "bridges" -> "id",
    "components" -> "id"
  )

  private def read(
      t: SparkLoadTable,
      src: SparkRowSource,
      limits: SparkLoadLimits
  ): Either[String, List[SparkRow]] =
    if t.rowCount > limits.maxRowsPerTable then
      Left(s"LOAD_LIMIT ${t.name}: rowCount ${t.rowCount} > ${limits.maxRowsPerTable}")
    else
      src
        .rows(t, limits.maxRowsPerTable)
        .left
        .map(e => s"read ${t.name} failed: $e")
        .flatMap(rs =>
          if rs.size.toLong == t.rowCount then Right(rs)
          else Left(s"ROW_COUNT_MISMATCH ${t.name}: read ${rs.size}, manifest ${t.rowCount}")
        )

  private def rowKey(t: String, i: Int, r: SparkRow, cols: String*): String =
    val parts = cols.flatMap(c => r.get(c).flatMap(_.strOpt))
    if parts.nonEmpty then s"$t:${parts.mkString("|")}" else s"$t#$i"

  private def runCheck(m: SparkLoadManifest, run: String): Either[String, Unit] =
    EitherOps.cond(run == m.runId.value, "row runId differs from the manifest runId")

  /** Researcher nodes get `normalizedName` (core `normalizeTextV2` of `name`), the property the
    * [[GraphResearcherDirectory]] query matches on.
    */
  def withNormalizedName(n: GraphNodeRow): GraphNodeRow =
    if n.label != NodeLabel.Researcher || n.props.contains("normalizedName") then n
    else
      n.props.get("name") match
        case Some(Prop.S(name)) =>
          val norm = ResearcherDirectory.normalize(name)
          if norm.isEmpty then n else n.copy(props = n.props + ("normalizedName" -> Prop.S(norm)))
        case _ => n

  /** Decoded and mapped graph rows of a `neptune` manifest, plus rejections and rows read. */
  def graphRows(
      m: SparkLoadManifest,
      src: SparkRowSource,
      limits: SparkLoadLimits = SparkLoadLimits()
  ): Either[
    String,
    (List[GraphNodeRow], List[GraphEdgeRow], List[RejectedRecord], Map[String, Long])
  ] =
    def decodeAll[A, B](
        t: String,
        rows: List[SparkRow],
        keyCols: Seq[String],
        dec: SparkRow => Either[String, A],
        run: A => String,
        map: A => Either[RejectedRecord, B]
    ): (List[B], List[RejectedRecord]) =
      val out = rows.zipWithIndex.map { (r, i) =>
        val key = rowKey(t, i, r, keyCols*)
        dec(r) match
          case Left(e) => Left(RejectedRecord(key, "MALFORMED_ROW", e))
          case Right(a) =>
            runCheck(m, run(a)) match
              case Left(e) => Left(RejectedRecord(key, "RUN_MISMATCH", e))
              case Right(()) => map(a)
      }
      (out.collect { case Right(b) => b }, out.collect { case Left(r) => r })

    for
      _ <- EitherOps.cond(
        m.target == "neptune",
        s"graph load needs a neptune manifest, got ${m.target}"
      )
      _ <- EitherOps.cond(m.table("nodes").isDefined, "neptune manifest has no 'nodes' table")
      present = GraphTables.flatMap(m.table)
      read <- EitherOps.traverseInOrder(present)(t => this.read(t, src, limits).map(t.name -> _))
    yield
      val byName = read.toMap
      def rows(n: String) = byName.getOrElse(n, Nil)
      val (n1, r1) =
        decodeAll("nodes", rows("nodes"), Seq("id"), SparkRowDecode.node, _.runId, node)
      val (n2, r2) = decodeAll(
        "institutions",
        rows("institutions"),
        Seq("id"),
        SparkRowDecode.institution,
        _.runId,
        institution
      )
      val (e1, r3) = decodeAll(
        "authored",
        rows("authored"),
        Seq("researcherId", "workId"),
        SparkRowDecode.authored,
        _.runId,
        authored
      )
      val (e2, r4) = decodeAll(
        "work_edges",
        rows("work_edges"),
        Seq("edgeType", "fromId", "toId"),
        SparkRowDecode.workEdge,
        _.runId,
        workEdge
      )
      val (e3, r5) = decodeAll(
        "affiliated_with",
        rows("affiliated_with"),
        Seq("researcherId", "institutionId"),
        SparkRowDecode.affiliatedWith,
        _.runId,
        affiliatedWith
      )
      val (e4, r6) = decodeAll(
        "coauthor_edges",
        rows("coauthor_edges"),
        Seq("edgeId"),
        SparkRowDecode.coauthorEdge,
        _.runId,
        coauthorEdge
      )
      (
        (n1 ++ n2).map(withNormalizedName),
        e1 ++ e2 ++ e3 ++ e4,
        r1 ++ r2 ++ r3 ++ r4 ++ r5 ++ r6,
        read.map((n, rs) => n -> rs.size.toLong).toMap
      )

  /** Loads a `neptune` manifest through `loader` (one `upsert` of every node and edge, so dangling
    * endpoints are checked across all tables). `written` counts rows the loader did not reject.
    */
  def loadGraph(
      m: SparkLoadManifest,
      src: SparkRowSource,
      loader: GraphLoader,
      limits: SparkLoadLimits = SparkLoadLimits()
  ): Either[String, SparkLoadReport] =
    graphRows(m, src, limits).map { (nodes, edges, rejected, read) =>
      val loaderRejected = loader.upsert(nodes, edges)
      val bad = loaderRejected.map(_.key).toSet
      val written = nodes.count(n => !bad(n.id)) + edges.count(e => !bad(e.id))
      SparkLoadReport(
        m.target,
        m.runId,
        read,
        written,
        rejected ++ loaderRejected,
        m.tables.map(_.name).filterNot(GraphTables.contains),
        Nil,
        loaderRejected.find(_.reasonCode == "WRITE_FAILED").map(_.detail)
      )
    }

  /** Metric records of a `dynamodb` manifest: columns named in [[MetricNames]] from the
    * [[MetricTables]] present, merged by (researcher, window). A researcher whose tables disagree
    * on a value is rejected `METRIC_CONFLICT` rather than loaded with either value.
    */
  def metricRecords(
      m: SparkLoadManifest,
      src: SparkRowSource,
      metricVersion: String,
      limits: SparkLoadLimits = SparkLoadLimits()
  ): Either[String, (List[ResearcherMetricRecord], List[RejectedRecord], Map[String, Long])] =
    type K = (ResearcherId, Int, Int)
    val values = mutable.LinkedHashMap.empty[K, Map[String, Double]]
    val labels = mutable.LinkedHashMap.empty[K, Map[String, String]]
    val conflicts = mutable.LinkedHashMap.empty[K, String]
    def merge[V](into: mutable.LinkedHashMap[K, Map[String, V]], k: K, add: Map[String, V]) =
      val cur = into.getOrElse(k, Map.empty)
      add.foreach((n, v) =>
        cur.get(n) match
          case Some(old) if old != v => conflicts.getOrElseUpdate(k, s"tables disagree on $n")
          case _ => ""
      )
      into.update(k, cur ++ add)
    def one(t: String, keyCol: String, r: SparkRow, i: Int): Option[RejectedRecord] =
      val key = rowKey(t, i, r, keyCol, "windowStart")
      val parsed = for
        id <- SparkRows.str(r, keyCol).flatMap(ResearcherId.parse)
        ws <- SparkRows.int(r, "windowStart")
        we <- SparkRows.int(r, "windowEnd")
        run <- SparkRows.str(r, "runId")
        vs <- EitherOps.traverse(MetricNames.Numeric)(c =>
          SparkRows.optNumber(r, c).map(_.map(c -> _))
        )
        ls <- EitherOps.traverse(MetricNames.Labels)(c =>
          r.get(c).filterNot(_.isNull) match
            case None => Right(None)
            case Some(ujson.Str(s)) => Right(Some(c -> s))
            case Some(ujson.Num(n)) if n.isWhole => Right(Some(c -> n.toLong.toString))
            case Some(_) => Left(s"column '$c' is not a string or integer")
        )
      yield (id, ws, we, run, vs.flatten.toMap, ls.flatten.toMap)
      parsed match
        case Left(e) => Some(RejectedRecord(key, "MALFORMED_ROW", e))
        case Right((_, _, _, run, _, _)) if run != m.runId.value =>
          Some(RejectedRecord(key, "RUN_MISMATCH", "row runId differs from the manifest runId"))
        case Right((id, ws, we, _, vs, ls)) =>
          val k = (id, ws, we)
          if vs.values.exists(v => v.isNaN || v.isInfinite) then
            Some(RejectedRecord(key, "MALFORMED_ROW", "non-finite metric value"))
          else
            merge(values, k, vs)
            merge(labels, k, ls)
            None
    for
      _ <- EitherOps.cond(
        m.target == "dynamodb",
        s"metric load needs a dynamodb manifest, got ${m.target}"
      )
      _ <- EitherOps.cond(m.table("metrics").isDefined, "dynamodb manifest has no 'metrics' table")
      present = m.tables.filter(t => MetricTables.contains(t.name))
      read <- EitherOps.traverseInOrder(present)(t => this.read(t, src, limits).map(t -> _))
      got <- {
        val rowRejects = read.flatMap { (t, rs) =>
          val keyCol =
            t.hint("partitionKey").filter(!_.contains('#')).getOrElse(MetricTables(t.name))
          rs.zipWithIndex.flatMap((r, i) => one(t.name, keyCol, r, i))
        }
        val keys = (values.keySet ++ labels.keySet).toList.sortBy((r, s, e) => (s, e, r.value))
        EitherOps
          .traverse(keys.filterNot(conflicts.contains)) { k =>
            val (rid, ws, we) = k
            MetricArtifacts
              .evidenceRef(m.runId, rid.value)
              .map(ev =>
                ResearcherMetricRecord(
                  rid,
                  m.runId,
                  TimeWindow(ws, we),
                  metricVersion,
                  values.getOrElse(k, Map.empty),
                  labels.getOrElse(k, Map.empty),
                  ev
                )
              )
          }
          .map(_ -> rowRejects)
      }
      (records, rowRejects) = got
    yield
      val conflictRejects = conflicts.toList.map { case ((rid, ws, we), why) =>
        RejectedRecord(s"metrics:${rid.value}|$ws-$we", "METRIC_CONFLICT", why)
      }
      (
        records,
        rowRejects ++ conflictRejects,
        read.map((t, rs) => t.name -> rs.size.toLong).toMap
      )

  /** Keyed put-if-absent of one item; an existing item with identical attributes is success
    * (idempotent rerun), a different one is a conflict and is never overwritten.
    */
  private def putOnce(kv: KeyValueStore, table: Table, it: Item): Either[String, Unit] =
    kv.put(table, it, Condition.NotExists) match
      case Right(()) => Right(())
      case Left(err) =>
        scala.util.Try(kv.get(table, it.pk, it.sk)).toEither match
          case Right(Some(cur)) if cur.attrs == it.attrs => Right(())
          case Right(Some(_)) =>
            Left(s"${it.pk}/${it.sk} exists with different content; not overwritten")
          case Right(None) => Left(s"put ${it.pk}/${it.sk} failed: $err")
          case Left(_) => Left(s"put ${it.pk}/${it.sk} failed and the existing item is unreadable")

  private def checkpointed(
      kv: KeyValueStore,
      runId: RunId,
      stage: String,
      items: List[(String, Item)],
      batchSize: Int
  ): (Int, List[RejectedRecord], CheckpointReport) =
    val batches = items.grouped(batchSize).toList
    val report = BatchCheckpoint.run(
      kv,
      runId,
      stage,
      batches,
      b =>
        StableHash.sha256Hex(
          b.map((_, it) => s"${it.sk}\n${it.attrs.toList.sorted.mkString("\n")}").mkString("\n\n")
        )
    )(b =>
      EitherOps.traverseInOrder(b)((_, it) => putOnce(kv, Table.ArtifactRegistry, it)).map(_ => ())
    )
    val done = report.failedAt.getOrElse(batches.size)
    val unwritten = batches
      .drop(done)
      .flatten
      .map((k, _) => RejectedRecord(k, "WRITE_FAILED", report.error.getOrElse("not attempted")))
    (batches.take(done).map(_.size).sum, unwritten, report)

  /** Loads a `dynamodb` manifest into the ArtifactRegistry table: one record item per (researcher,
    * window), then one ranking item per (window, metric) present, in deterministic order with batch
    * checkpoints in the RunLedger (stages `metrics-<metricVersion>` and
    * `metric-rank-<metricVersion>`). Rankings are written only after every record batch committed.
    * Tables other than [[MetricTables]] (for example `path_evidence`) are listed in
    * `skippedTables`: no storage port reads them from DynamoDB (paths are served from the graph).
    */
  def loadMetrics(
      m: SparkLoadManifest,
      src: SparkRowSource,
      kv: KeyValueStore,
      metricVersion: String,
      limits: SparkLoadLimits = SparkLoadLimits()
  ): Either[String, SparkLoadReport] =
    for
      got <- metricRecords(m, src, metricVersion, limits)
      (records, rejected, read) = got
      items <- EitherOps.traverse(records)(r =>
        MetricArtifacts
          .recordItem(r)
          .map(it =>
            s"metrics:${r.researcherId.value}|${r.window.startYear}-${r.window.endYear}" -> it
          )
      )
    yield
      val skipped = m.tables.map(_.name).filterNot(MetricTables.contains)
      val (w1, u1, c1) =
        checkpointed(kv, m.runId, s"metrics-$metricVersion", items, limits.metricBatchSize)
      val windows = records.map(_.window).distinct.sortBy(w => (w.startYear, w.endYear))
      val rankItems =
        if c1.failedAt.isDefined then Right(Nil)
        else
          EitherOps.traverse(for
            w <- windows
            inW = records.filter(_.window == w)
            metric <- MetricNames.Numeric if inW.exists(_.values.contains(metric))
          yield (metric, w, inW)) { (metric, w, inW) =>
            MetricArtifacts
              .rankingItem(metric, m.runId, w, metricVersion, inW)
              .map(it => s"metric-rank:$metric|${w.startYear}-${w.endYear}" -> it)
          }
      rankItems match
        case Left(e) =>
          SparkLoadReport(
            m.target,
            m.runId,
            read,
            w1,
            rejected ++ u1,
            skipped,
            List(s"metrics-$metricVersion" -> c1),
            Some(e)
          )
        case Right(ri) =>
          val (w2, u2, c2) =
            if ri.isEmpty then (0, Nil, CheckpointReport(0, 0, None, None))
            else
              checkpointed(kv, m.runId, s"metric-rank-$metricVersion", ri, limits.metricBatchSize)
          SparkLoadReport(
            m.target,
            m.runId,
            read,
            w1 + w2,
            rejected ++ u1 ++ u2,
            skipped,
            List(s"metrics-$metricVersion" -> c1) ++
              (if ri.isEmpty then Nil else List(s"metric-rank-$metricVersion" -> c2)),
            c1.error.orElse(c2.error)
          )
