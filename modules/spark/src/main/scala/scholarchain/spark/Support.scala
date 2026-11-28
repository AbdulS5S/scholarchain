package scholarchain.spark

import org.apache.spark.sql.{Column, DataFrame}
import org.apache.spark.sql.api.java.UDF5
import org.apache.spark.sql.expressions.UserDefinedFunction
import org.apache.spark.sql.functions.*
import org.apache.spark.sql.types.StringType
import scholarchain.core.{CanonicalPair, CoauthorEdgeId, ResearcherId, TimeWindow}

/** Shared helpers. Every stable identifier is derived through `scholarchain.core`; this module
  * never re-derives an identifier on its own.
  */
object Support:
  val StageName: String = "spark-graph"
  val StageVersion: String = "spark-graph-v1"

  /** Truncates lineage for iterative algorithms. Uses reliable checkpointing when a checkpoint
    * directory is configured (required on clusters), else local checkpointing (tests).
    */
  def checkpoint(df: DataFrame): DataFrame =
    // RDD-level checkpoint, then a fresh DataFrame over it. `Dataset.checkpoint` in Spark 3.5
    // re-derives statistics and constraints from the origin plan on every call
    // (`LogicalRDD.fromDataset`), which made planning time grow each LPA round (minutes per
    // round on the sample). A plain `createDataFrame(rdd, schema)` carries neither.
    val rdd = df.rdd
    if df.sparkSession.sparkContext.getCheckpointDir.isDefined then rdd.checkpoint()
    else
      val _ = rdd.localCheckpoint()
    val _ = rdd.count()
    df.sparkSession.createDataFrame(rdd, df.schema)

  /** `CoauthorEdgeId.derive` from core; null when the endpoints are invalid or identical. */
  val coauthorEdgeIdUdf: UserDefinedFunction = udf(
    new UDF5[String, String, Integer, Integer, String, String]:
      def call(a: String, b: String, start: Integer, end: Integer, policy: String): String =
        (for
          ra <- ResearcherId.parse(a)
          rb <- ResearcherId.parse(b)
          pair <- CanonicalPair.of(ra, rb)
        yield CoauthorEdgeId.derive(pair, TimeWindow(start, end), policy).value).toOption.orNull
    ,
    StringType
  )

  /** True when the string is a valid core `ResearcherId`. */
  def isResearcherId(c: Column): Column = c.rlike(ResearcherIdPattern)

  /** Mirrors the shapes accepted by `ResearcherId.parse` (ORCID checksums are checked by core at
    * edge-ID derivation; Coauthorship rejects such pairs as `invalid_edge_id`).
    */
  val ResearcherIdPattern: String =
    "^(orcid:\\d{4}-\\d{4}-\\d{4}-\\d{3}[\\dX]|researcher:sc:v1:[0-9a-f]{32})$"

  /** Both directions of an undirected edge list with columns `src`, `dst`. */
  def bothDirections(edges: DataFrame): DataFrame =
    edges
      .select(col("src"), col("dst"))
      .unionByName(edges.select(col("dst").as("src"), col("src").as("dst")))
      .distinct()

  /** Undirected canonical edges (`src < dst`) from a coauthor edge table. */
  def graphEdges(coauthorEdges: DataFrame): DataFrame =
    coauthorEdges.select(col("researcherA").as("src"), col("researcherB").as("dst"))

/** Core identifiers for Venue, Topic and Institution nodes. Each UDF returns null for a blank or
  * punctuation-only name (normalizes to empty), which would otherwise collide on one hash.
  */
object NodeIds:
  import scholarchain.core.{InstitutionId, StableHash, TopicId, VenueId}
  import org.apache.spark.sql.api.java.UDF1

  private def named(name: String): Option[String] =
    Option(name).filter(n => StableHash.normalizeTextV2(n).nonEmpty)

  val venueIdUdf: UserDefinedFunction = udf(
    new UDF1[String, String]:
      def call(name: String): String =
        named(name).map(n => VenueId.derive(None, n).value).orNull
    ,
    StringType
  )

  /** A topic string that already is a core `TopicId` is kept; otherwise its name is hashed. */
  val topicIdUdf: UserDefinedFunction = udf(
    new UDF1[String, String]:
      def call(name: String): String =
        named(name)
          .map(n => TopicId.parse(n.trim).fold(_ => TopicId.derive(None, n).value, _.value))
          .orNull
    ,
    StringType
  )

  val institutionIdUdf: UserDefinedFunction = udf(
    new UDF1[String, String]:
      def call(name: String): String =
        named(name).map(n => InstitutionId.derive(None, n).value).orNull
    ,
    StringType
  )

/** Side files through the Hadoop FileSystem API (works for `file:`, `hdfs:` and `s3:` URIs). */
object Fs:
  import org.apache.hadoop.fs.{FileSystem, Path => HPath}
  import org.apache.spark.sql.SparkSession
  import java.nio.charset.StandardCharsets.UTF_8

  private def fs(spark: SparkSession, p: HPath): FileSystem =
    p.getFileSystem(spark.sparkContext.hadoopConfiguration)

  def writeText(spark: SparkSession, path: String, text: String): Unit =
    val p = new HPath(path)
    val out = fs(spark, p).create(p, true)
    try out.write(text.getBytes(UTF_8))
    finally out.close()

  def readText(spark: SparkSession, path: String): Option[String] =
    val p = new HPath(path)
    val f = fs(spark, p)
    if !f.exists(p) || !f.getFileStatus(p).isFile then None
    else
      val in = f.open(p)
      try Some(new String(in.readAllBytes(), UTF_8))
      finally in.close()

  /** SHA-256 over every data file below `path` (relative name, NUL, raw bytes), sorted by relative
    * name. Files whose name starts with `_` or `.` (markers, checksums) are skipped.
    */
  def contentHash(spark: SparkSession, path: String): String =
    val root = new HPath(path)
    val f = fs(spark, root)
    val rootStr = f.makeQualified(root).toString.stripSuffix("/")
    val it = f.listFiles(root, true)
    val files = Iterator
      .continually(it)
      .takeWhile(_.hasNext)
      .map(_.next().getPath)
      .filterNot(p => p.getName.startsWith("_") || p.getName.startsWith("."))
      .toList
      .map(p => f.makeQualified(p).toString.stripPrefix(rootStr) -> p)
      .sortBy(_._1)
    val md = java.security.MessageDigest.getInstance("SHA-256")
    val buf = new Array[Byte](1 << 16)
    files.foreach { (rel, p) =>
      md.update(rel.getBytes(UTF_8))
      md.update(0.toByte)
      // Streamed: large part files on S3 are never held in driver memory.
      val in = f.open(p)
      try
        Iterator
          .continually(in.read(buf))
          .takeWhile(_ >= 0)
          .foreach(n => md.update(buf, 0, n))
      finally in.close()
    }
    md.digest().map(b => f"${b & 0xff}%02x").mkString

  /** Moves the single Spark `part-*` file below `dir` to the file `dest` (replacing it) and removes
    * `dir`. A write of an empty DataFrame may leave no part file; `dest` is then an empty file.
    * More than one part file is an error (callers write one partition).
    */
  def moveSinglePart(spark: SparkSession, dir: String, dest: String): Unit =
    val d = new HPath(dir)
    val to = new HPath(dest)
    val f = fs(spark, d)
    val parts = f.listStatus(d).map(_.getPath).filter(_.getName.startsWith("part-")).toList
    parts match
      case Nil => writeText(spark, dest, "")
      case p :: Nil =>
        val tf = fs(spark, to)
        if tf.exists(to) then
          val _ = tf.delete(to, false)
        val _ = tf.mkdirs(to.getParent)
        if !f.rename(p, to) then sys.error(s"rename $p -> $to failed")
      case ps => sys.error(s"expected one part file below $dir, found ${ps.size}")
    val _ = f.delete(d, true)

  /** Number of newline-terminated lines in a text file (a JSON Lines row count). */
  def lineCount(spark: SparkSession, path: String): Long =
    val p = new HPath(path)
    val in = fs(spark, p).open(p)
    try
      val buf = new Array[Byte](1 << 16)
      Iterator
        .continually(in.read(buf))
        .takeWhile(_ >= 0)
        .map(n => (0 until n).count(i => buf(i) == '\n'.toByte).toLong)
        .sum
    finally in.close()

  /** Recursively deletes `path` when it exists (only used for this job's own scratch). */
  def deleteScratch(spark: SparkSession, path: String): Unit =
    val p = new HPath(path)
    val f = fs(spark, p)
    if f.exists(p) then
      val _ = f.delete(p, true)
