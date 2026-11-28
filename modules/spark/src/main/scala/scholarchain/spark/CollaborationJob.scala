package scholarchain.spark

import org.apache.spark.sql.{DataFrame, SparkSession}
import org.apache.spark.sql.execution.ExplainMode
import org.apache.spark.sql.functions.*
import org.apache.spark.sql.types.*
import scholarchain.core.{RecordedRunManifest, RunManifest, StableHash, TimeWindow}
import scholarchain.er.model.Kinds
import scala.jdk.CollectionConverters.*
import upickle.default.*

/** Spark collaboration job: Hadoop + entity-resolution outputs in, partitioned Parquet out.
  *
  * Inputs (JSON lines in core / entity-resolution contract formats):
  *   - `<hadoop>/graph-export-v1/mentions`: core `AuthorMention`;
  *   - `<hadoop>/graph-export-v1/works`: core `WorkRecord`;
  *   - `<hadoop>/graph-export-v1/pairs`: core `PairCandidateV1`;
  *   - `<hadoop>/teams-v1/authorships`: core `AuthorshipRecord` (Hadoop's per-mention researcher
  *     ID: ORCID or `ResearcherId.derive(mentionId)`);
  *   - optional `--resolutions FILE|DIR`: entity-resolution `ResolutionV1` (`er-resolution-v1`).
  *
  * Mention -> canonical researcher mapping: start from the Hadoop authorship researcher ID of each
  * mention. Accepted researcher resolutions (`kind = researcher`, `decision.outcome = match`) link
  * two mention IDs; the linked mentions form clusters (connected components over those links) and
  * every mention in a cluster takes the smallest Hadoop researcher ID of the cluster (String order,
  * so an ORCID ID wins over a derived one). Each mention keeps the IDs of the decisions behind it
  * (`hadoop-teams` when no ER decision applies). Mentions without an authorship record stay
  * unresolved. Non-match resolutions are never merged.
  *
  * Outputs under `<out>`: `nodes` (by `label`), `authored`, `coauthor_edges`, `metrics`,
  * `components`, `communities`, `bridges`, `path_evidence` (all by `windowStart`, `windowEnd`),
  * `rejected` (by `stage`, `reasonCode`), and `_run-manifest.json` with row counts. Rows are sorted
  * by their key before writing (deterministic files).
  */
object CollaborationJob:
  val PipelineVersion: String = "scholarchain-spark/1"

  final case class Config(
      hadoopDir: String,
      resolutions: Option[String],
      outDir: String,
      window: TimeWindow,
      policyVersion: String,
      pathSampleSize: Int,
      pathMaxDepth: Int,
      lpaMaxIter: Int,
      pathPairs: Option[String] = None,
      pathLengthSamples: Int = 16,
      seed: Long = 42L,
      yearlyWindows: Boolean = true,
      runLabel: Option[String] = None
  ):
    /** Config hash input. `runLabel` is excluded: it names an execution (recorded in the manifests)
      * and never changes the core `RunId` or any row, so identical input gives identical rows.
      */
    def canonical: String =
      s"window=${window.startYear}-${window.endYear};policy=$policyVersion;" +
        s"pathSample=$pathSampleSize;pathDepth=$pathMaxDepth;lpaMaxIter=$lpaMaxIter;" +
        s"pathLengthSamples=$pathLengthSamples;seed=$seed;yearlyWindows=$yearlyWindows"

  final case class Output(manifest: RecordedRunManifest, counts: Map[String, Long])

  private val prov = StructType(
    Seq(StructField("sourceDatasetId", StringType), StructField("sourceRecordId", StringType))
  )
  private val mentionSchema = StructType(
    Seq(
      StructField("mentionId", StringType),
      StructField("workId", StringType),
      StructField("position", IntegerType),
      StructField("rawName", StringType),
      StructField("affiliationRaw", StringType),
      StructField("provenance", prov)
    )
  )
  private val workSchema = StructType(
    Seq(
      StructField("workId", StringType),
      StructField("title", StringType),
      StructField("year", IntegerType),
      StructField("venueId", StringType),
      StructField("doi", StringType),
      StructField("sourceType", StringType),
      StructField("topicIds", ArrayType(StringType)),
      StructField("provenance", prov)
    )
  )
  private val authorshipSchema = StructType(
    Seq(StructField("mentionId", StringType), StructField("researcherId", StringType))
  )
  private val pairSchema = StructType(
    Seq(
      StructField(
        "candidate",
        StructType(
          Seq(
            StructField("workId", StringType),
            StructField("year", IntegerType),
            StructField("provenance", prov)
          )
        )
      ),
      StructField("mentionA", StringType),
      StructField("mentionB", StringType)
    )
  )
  private val resolutionSchema = StructType(
    Seq(
      StructField("kind", StringType),
      StructField("leftId", StringType),
      StructField("rightId", StringType),
      StructField(
        "decision",
        StructType(Seq(StructField("decisionId", StringType), StructField("outcome", StringType)))
      )
    )
  )

  private def readJson(spark: SparkSession, path: String, schema: StructType): DataFrame =
    spark.read.schema(schema).option("mode", "FAILFAST").json(path)

  /** Canonical mention links (`mentionId, researcherId, decisionId, outcome`). */
  def mentionLinks(authorships: DataFrame, resolutions: Option[DataFrame]): DataFrame =
    val base = authorships.select("mentionId", "researcherId").distinct()
    val accepted = resolutions
      .map(
        _.filter(col("kind") === Kinds.Researcher && col("decision.outcome") === "match")
          .select(
            col("leftId").as("src"),
            col("rightId").as("dst"),
            col("decision.decisionId").as("decisionId")
          )
      )
      .getOrElse(
        base.sparkSession.createDataFrame(
          java.util.List.of(),
          StructType(Seq("src", "dst", "decisionId").map(StructField(_, StringType)))
        )
      )
    val linked = accepted
      .select(col("src").as("id"))
      .unionByName(accepted.select(col("dst").as("id")))
      .distinct()
      .join(base.select(col("mentionId").as("id")), Seq("id"), "left_semi")
    val cc = GraphAlgorithms.connectedComponents(linked, accepted.select("src", "dst")).membership
    val clusterId = cc
      .join(base.withColumnRenamed("mentionId", "id"), Seq("id"))
      .groupBy("componentId")
      .agg(min("researcherId").as("clusterResearcherId"))
    val decisions = accepted
      .select(col("src").as("mentionId"), col("decisionId"))
      .unionByName(accepted.select(col("dst").as("mentionId"), col("decisionId")))
      .groupBy("mentionId")
      .agg(concat_ws(";", sort_array(collect_set("decisionId"))).as("erDecisions"))
    base
      .join(cc.select(col("id").as("mentionId"), col("componentId")), Seq("mentionId"), "left")
      .join(clusterId, Seq("componentId"), "left")
      .join(decisions, Seq("mentionId"), "left")
      .select(
        col("mentionId"),
        coalesce(col("clusterResearcherId"), col("researcherId")).as("researcherId"),
        coalesce(col("erDecisions"), lit("hadoop-teams")).as("decisionId"),
        lit("match").as("outcome")
      )

  private def write(df: DataFrame, path: String, partitions: Seq[String], sortBy: Seq[String]) =
    (if partitions.isEmpty then df.coalesce(1) else df.repartition(partitions.map(col)*))
      .sortWithinPartitions(sortBy.map(col)*)
      .write
      .mode("overwrite")
      .partitionBy(partitions*)
      .parquet(path)

  /** Tables named in the `neptune` load manifest, in manifest order. */
  val NeptuneTables: Seq[String] =
    Seq("nodes", "authored", "coauthor_edges", "work_edges", "institutions", "affiliated_with")

  /** Tables named in the `dynamodb` load manifest, in manifest order. */
  val DynamoTables: Seq[String] = Seq("metrics", "communities", "bridges", "path_evidence")

  /** Tables that also get a JSON Lines copy (read by the storage loader without Parquet). */
  val JsonLinesTables: Set[String] = (NeptuneTables ++ DynamoTables).toSet
  val JsonLinesFormat: String = "jsonl"

  /** `<out>/jsonl/<table>.jsonl`: one file per table. */
  def jsonLinesPath(out: String, table: String): String =
    s"${out.stripSuffix("/")}/jsonl/$table.jsonl"

  private def jsonLinesStaging(out: String): String = s"${out.stripSuffix("/")}/_jsonl-staging"

  /** One written table: Parquet row count, schema, partition columns, optional JSON Lines copy. */
  final case class Written(
      name: String,
      rows: Long,
      schemaJson: String,
      partitionBy: Seq[String],
      jsonLines: Option[JsonLinesCopy]
  )
  final case class JsonLinesCopy(path: String, rows: Long, order: Seq[String])

  /** Writes `df` (already materialized) as one uncompressed JSON Lines file at [[jsonLinesPath]],
    * with the same rows and columns (partition columns included as fields; null fields omitted,
    * which the storage reader treats as null). Rows are in one partition sorted by `order` and then
    * by the whole row as JSON, so the file is byte-identical for identical input. Returns the
    * number of lines written, read back through the Hadoop FileSystem API.
    */
  private def writeJsonLines(
      spark: SparkSession,
      df: DataFrame,
      out: String,
      table: String,
      order: Seq[String]
  ): Long =
    val staging = s"${jsonLinesStaging(out)}/$table"
    val dest = jsonLinesPath(out, table)
    val whole = to_json(struct(df.columns.toSeq.map(col)*))
    df.repartition(1)
      .sortWithinPartitions((order.map(col) :+ whole)*)
      .write
      .mode("overwrite")
      .option("compression", "none")
      .json(staging)
    Fs.moveSinglePart(spark, staging, dest)
    Fs.lineCount(spark, dest)

  /** Per-window graph results. */
  final case class WindowResult(
      window: TimeWindow,
      edges: DataFrame,
      rejectedPairs: DataFrame,
      stats: DataFrame,
      components: GraphAlgorithms.Components,
      communities: GraphAlgorithms.Communities,
      coreness: DataFrame,
      bridges: DataFrame,
      communitySummary: DataFrame,
      snapshot: DataFrame
  )

  /** Inclusion rule shared by every window (recorded per window in `windows`). */
  def inclusionRule(w: TimeWindow): String =
    s"works and pair candidates with year in [${w.startYear},${w.endYear}]; researcher nodes = " +
      "canonical researchers with >= 1 AUTHORED work in the window; works without year excluded"

  def analyzeWindow(
      cfg: Config,
      w: TimeWindow,
      pairs: DataFrame,
      authored: DataFrame,
      works: DataFrame,
      researchers: DataFrame
  ): WindowResult =
    val co = Coauthorship.build(pairs, Authorship.mentionMap(authored), w, cfg.policyVersion)
    val edges = Support.checkpoint(co.edges)
    val stats = Support.checkpoint(ResearcherStats.compute(authored, works, edges, w))
    val nodeIds = stats.select(col("researcherId").as("id"))
    val gEdges = Support.graphEdges(edges)
    val weighted = edges.select(
      col("researcherA").as("src"),
      col("researcherB").as("dst"),
      col("jointPublicationCount").as("weight")
    )
    val cc = GraphAlgorithms.connectedComponents(nodeIds, gEdges)
    val lpa = GraphAlgorithms.labelPropagation(nodeIds, weighted, cfg.lpaMaxIter)
    val core = GraphAlgorithms.kCore(nodeIds, gEdges)
    val bridges = GraphAlgorithms.bridgeMeasures(nodeIds, gEdges, lpa.membership)
    val summary = Analytics.communitySummary(lpa.membership, gEdges)
    val snapshot = stats
      .join(researchers.select("researcherId", "displayName"), Seq("researcherId"), "left")
      .join(cc.membership.withColumnRenamed("id", "researcherId"), Seq("researcherId"), "left")
      .join(lpa.membership.withColumnRenamed("id", "researcherId"), Seq("researcherId"), "left")
      .join(
        bridges
          .select("id", "participationCoefficient", "crossCommunityDegree")
          .withColumnRenamed("id", "researcherId"),
        Seq("researcherId"),
        "left"
      )
    WindowResult(
      w,
      edges,
      co.rejected,
      stats,
      cc,
      lpa,
      core,
      bridges,
      summary,
      Support.checkpoint(snapshot)
    )

  def run(spark: SparkSession, cfg: Config): Output =
    // Iterative algorithms checkpoint every round, and Spark 3.5 carries the origin plan's
    // constraints into each checkpointed relation, so inferred constraints grow every iteration
    // and planning time explodes (observed: minutes per LPA round on the sample). Constraint
    // propagation only feeds filter inference, so turning it off does not change results.
    spark.conf.set("spark.sql.constraintPropagation.enabled", "false")
    val listener = new StageMetricsListener
    spark.sparkContext.addSparkListener(listener)
    try runWith(spark, cfg, listener)
    finally spark.sparkContext.removeSparkListener(listener)

  private def runWith(spark: SparkSession, cfg: Config, listener: StageMetricsListener): Output =
    val h = cfg.hadoopDir.stripSuffix("/")
    val mentionsRaw = readJson(spark, s"$h/graph-export-v1/mentions", mentionSchema)
    val worksRaw = readJson(spark, s"$h/graph-export-v1/works", workSchema)
    val authorships = readJson(spark, s"$h/teams-v1/authorships", authorshipSchema)
    val pairsRaw = readJson(spark, s"$h/graph-export-v1/pairs", pairSchema)
    val resolutions = cfg.resolutions.map(readJson(spark, _, resolutionSchema))

    val mentions = mentionsRaw.select(
      col("mentionId"),
      col("workId"),
      col("position"),
      col("rawName"),
      col("affiliationRaw"),
      col("provenance.sourceDatasetId").as("sourceDatasetId"),
      col("provenance.sourceRecordId").as("sourceRecordId")
    )
    val works = Support.checkpoint(
      worksRaw.select(
        col("workId"),
        col("title"),
        col("year"),
        col("venueId"),
        col("doi"),
        col("sourceType"),
        col("topicIds"),
        col("provenance.sourceDatasetId").as("sourceDatasetId"),
        col("provenance.sourceRecordId").as("sourceRecordId")
      )
    )
    val pairs = pairsRaw.select(
      col("mentionA"),
      col("mentionB"),
      col("candidate.workId").as("workId"),
      col("candidate.year").as("year"),
      col("candidate.provenance.sourceDatasetId").as("sourceDatasetId"),
      col("candidate.provenance.sourceRecordId").as("sourceRecordId")
    )
    val links = Support.checkpoint(mentionLinks(authorships, resolutions))
    val researchers = Support.checkpoint(
      links
        .join(mentions.select("mentionId", "rawName"), Seq("mentionId"), "left")
        .groupBy("researcherId")
        .agg(min("rawName").as("displayName"), count(lit(1)).as("mentionCount"))
    )
    val auth = Authorship.build(mentions, links, researchers, works)
    val authored = Support.checkpoint(auth.authored)

    // Windows: one per year present (bounded by the number of distinct years, a small scalar
    // list on the driver) plus the full configured window.
    val years = works
      .filter(col("year").between(cfg.window.startYear, cfg.window.endYear))
      .select("year")
      .distinct()
      .orderBy("year")
      .collect()
      .map(_.getInt(0))
      .toSeq
    val yearly = if cfg.yearlyWindows then years.map(y => TimeWindow(y, y)) else Nil
    val windows = (yearly :+ cfg.window).distinct
    val results = windows.map(w => analyzeWindow(cfg, w, pairs, authored, works, researchers))
    val full = results.last
    def unionAll(f: WindowResult => DataFrame): DataFrame =
      results
        .map(r =>
          f(r)
            .withColumn("windowStart", lit(r.window.startYear))
            .withColumn("windowEnd", lit(r.window.endYear))
        )
        .reduce(_.unionByName(_))

    // Paths (full window only).
    val gEdges = Support.graphEdges(full.edges)
    val selected = cfg.pathPairs match
      case Some(file) =>
        // Benchmark query pairs: CSV with header `sourceId,targetId`.
        spark.read
          .option("header", "true")
          .csv(file)
          .select(col("sourceId"), col("targetId"))
          .distinct()
      case None =>
        // Documented fallback without a benchmark file: all pairs among the first
        // `pathSampleSize` researcher IDs of the full window.
        val sample =
          full.stats.select(col("researcherId").as("id")).orderBy("id").limit(cfg.pathSampleSize)
        sample
          .select(col("id").as("sourceId"))
          .crossJoin(sample.select(col("id").as("targetId")))
          .filter(col("sourceId") < col("targetId"))
    val paths =
      Support.checkpoint(GraphAlgorithms.boundedShortestPaths(gEdges, selected, cfg.pathMaxDepth))
    val hops = Support.checkpoint(Analytics.pathHops(paths, full.edges))
    val pathLengths = Analytics.pathLengthEstimates(
      full.components.membership,
      gEdges,
      cfg.pathLengthSamples,
      cfg.seed,
      cfg.pathMaxDepth
    )
    val deltas = Analytics.temporalDeltas(
      unionAll(_.snapshot.drop("windowStart", "windowEnd")),
      (if yearly.nonEmpty then yearly else Seq(full.window)).map(w => (w.startYear, w.endYear))
    )
    val summaries = Analytics.semanticSummaries(
      full.snapshot,
      authored,
      full.communitySummary,
      full.communities.membership,
      hops,
      paths,
      works,
      PipelineVersion,
      full.window.startYear,
      full.window.endYear
    )

    // Nodes: Researcher, Work, Venue, Topic. Venue and Topic IDs are core `VenueId` / `TopicId`
    // derived from the WorkRecord text (blank names are dropped). Institutions are a separate
    // node table keyed by core `InstitutionId`.
    val srcRec = concat_ws("/", col("sourceDatasetId"), col("sourceRecordId"))
    val venueOf = works
      .select(
        col("workId"),
        NodeIds.venueIdUdf(col("venueId")).as("id"),
        col("venueId").as("name"),
        srcRec.as("sourceRecord")
      )
      .filter(col("id").isNotNull)
    val topicOf = works
      .select(col("workId"), explode(col("topicIds")).as("name"), srcRec.as("sourceRecord"))
      .withColumn("id", NodeIds.topicIdUdf(col("name")))
      .filter(col("id").isNotNull)
    val nodes = researchers
      .select(
        col("researcherId").as("id"),
        lit("Researcher").as("label"),
        col("displayName").as("name"),
        lit(null).cast(IntegerType).as("year"),
        col("mentionCount"),
        lit(null).cast(StringType).as("doi"),
        lit(null).cast(StringType).as("sourceRecord")
      )
      .unionByName(
        works.select(
          col("workId").as("id"),
          lit("Work").as("label"),
          col("title").as("name"),
          col("year"),
          lit(null).cast(LongType).as("mentionCount"),
          col("doi"),
          concat_ws("/", col("sourceDatasetId"), col("sourceRecordId")).as("sourceRecord")
        )
      )
      .unionByName(
        venueOf
          .groupBy("id")
          .agg(min("name").as("name"), min("sourceRecord").as("sourceRecord"))
          .select(
            col("id"),
            lit("Venue").as("label"),
            col("name"),
            lit(null).cast(IntegerType).as("year"),
            lit(null).cast(LongType).as("mentionCount"),
            lit(null).cast(StringType).as("doi"),
            col("sourceRecord")
          )
      )
      .unionByName(
        topicOf
          .groupBy("id")
          .agg(min("name").as("name"), min("sourceRecord").as("sourceRecord"))
          .select(
            col("id"),
            lit("Topic").as("label"),
            col("name"),
            lit(null).cast(IntegerType).as("year"),
            lit(null).cast(LongType).as("mentionCount"),
            lit(null).cast(StringType).as("doi"),
            col("sourceRecord")
          )
      )
    val workEdges = venueOf
      .select(
        lit("PUBLISHED_IN").as("edgeType"),
        col("workId").as("fromId"),
        col("id").as("toId"),
        col("sourceRecord")
      )
      .unionByName(
        topicOf.select(
          lit("HAS_TOPIC").as("edgeType"),
          col("workId").as("fromId"),
          col("id").as("toId"),
          col("sourceRecord")
        )
      )
      .distinct()
    // Institutions from mention affiliations (core `InstitutionId`, no ROR in the samples), and
    // AFFILIATED_WITH researcher -> institution edges with their source mention IDs.
    val mentionInst = mentions
      .select(
        col("mentionId"),
        col("workId"),
        col("affiliationRaw"),
        NodeIds.institutionIdUdf(col("affiliationRaw")).as("institutionId")
      )
      .filter(col("institutionId").isNotNull)
      .join(links.select("mentionId", "researcherId"), Seq("mentionId"))
    val institutions = mentionInst
      .groupBy(col("institutionId").as("id"))
      .agg(
        min("affiliationRaw").as("name"),
        sort_array(collect_set("mentionId")).as("sourceMentionIds")
      )
      .withColumn("label", lit("Institution"))
      .select("id", "label", "name", "sourceMentionIds")
    val affiliatedWith = mentionInst
      .groupBy("researcherId", "institutionId")
      .agg(
        sort_array(collect_set("mentionId")).as("sourceMentionIds"),
        sort_array(collect_set("workId")).as("workIds")
      )
      .withColumn("edgeType", lit("AFFILIATED_WITH"))
    val affiliations = mentions
      .filter(col("affiliationRaw").isNotNull)
      .join(links.select("mentionId", "researcherId"), Seq("mentionId"), "left")
      .select(
        "mentionId",
        "researcherId",
        "workId",
        "affiliationRaw",
        "sourceDatasetId",
        "sourceRecordId"
      )
    val windowsTable = spark.createDataFrame(
      windows
        .map(w =>
          org.apache.spark.sql.Row(
            w.startYear,
            w.endYear,
            if w == cfg.window then "full" else "yearly",
            inclusionRule(w)
          )
        )
        .asJava,
      StructType(
        Seq(
          StructField("windowStart", IntegerType),
          StructField("windowEnd", IntegerType),
          StructField("kind", StringType),
          StructField("inclusionRule", StringType)
        )
      )
    )

    val rejected = auth.unresolved
      .select(
        lit("authorship").as("rejectStage"),
        col("reasonCode"),
        col("mentionId").as("recordRef"),
        col("workId"),
        to_json(struct(col("sourceDatasetId"), col("sourceRecordId"))).as("detail")
      )
      .unionByName(
        auth.violations.select(
          lit("authorship").as("rejectStage"),
          col("reasonCode"),
          col("mentionId").as("recordRef"),
          col("workId"),
          to_json(
            struct(col("researcherId"), col("candidateResearcherIds"), col("decisionIds"))
          ).as("detail")
        )
      )
      .unionByName(
        // Integrity violations are taken once, from the full window (reason priority puts
        // unresolved, self-pair and invalid-ID before window filtering). Window filtering is not a
        // violation; it is summarized per window in `window_filter_counts`.
        full.rejectedPairs
          .filter(col("reasonCode") =!= "outside_window_or_missing_year")
          .select(
            lit("coauthorship").as("rejectStage"),
            col("reasonCode"),
            concat_ws("|", col("mentionA"), col("mentionB")).as("recordRef"),
            col("workId"),
            to_json(
              struct(
                col("year"),
                col("windowStart"),
                col("windowEnd"),
                col("sourceDatasetId"),
                col("sourceRecordId")
              )
            ).as("detail")
          )
      )

    val windowFilterCounts = results
      .map(r =>
        r.rejectedPairs
          .groupBy("windowStart", "windowEnd", "reasonCode")
          .agg(count(lit(1)).as("pairs"))
      )
      .reduce(_.unionByName(_))

    val out = cfg.outDir.stripSuffix("/")
    val w = Seq("windowStart", "windowEnd")
    def fullWin(df: DataFrame) =
      df.withColumn("windowStart", lit(full.window.startYear))
        .withColumn("windowEnd", lit(full.window.endYear))
    val tables: Seq[(String, DataFrame, Seq[String], Seq[String])] = Seq(
      ("nodes", nodes, Seq("label"), Seq("id")),
      ("work_edges", workEdges, Seq("edgeType"), Seq("fromId", "toId")),
      ("affiliations", affiliations, Nil, Seq("mentionId")),
      ("institutions", institutions, Nil, Seq("id")),
      ("affiliated_with", affiliatedWith, Nil, Seq("researcherId", "institutionId")),
      (
        "window_filter_counts",
        windowFilterCounts,
        Nil,
        Seq("windowStart", "windowEnd", "reasonCode")
      ),
      ("windows", windowsTable, Nil, w),
      ("authored", fullWin(authored), w, Seq("researcherId", "workId")),
      (
        "coauthor_edges",
        results.map(_.edges).reduce(_.unionByName(_)),
        w,
        Seq("researcherA", "researcherB")
      ),
      ("metrics", results.map(_.stats).reduce(_.unionByName(_)), w, Seq("researcherId")),
      ("components", unionAll(_.components.membership), w, Seq("id")),
      (
        "communities",
        unionAll(r => r.communities.membership.join(r.coreness, Seq("id"), "left")),
        w,
        Seq("id")
      ),
      ("community_summary", unionAll(_.communitySummary), w, Seq("communityId")),
      ("bridges", unionAll(_.bridges), w, Seq("id")),
      ("path_evidence", fullWin(paths), w, Seq("sourceId", "targetId")),
      ("path_hops", fullWin(hops), w, Seq("sourceId", "targetId", "hop")),
      ("path_length_estimates", fullWin(pathLengths), w, Seq("componentId")),
      ("temporal_deltas", deltas, Seq("fromWindowStart", "toWindowStart"), Seq("researcherId")),
      ("semantic_summaries", summaries, Seq("documentType"), Seq("entityId")),
      ("rejected", rejected, Seq("rejectStage", "reasonCode"), Seq("recordRef", "workId"))
    )
    // Run identity first, so every row can carry it. Inputs are content-hashed through the Hadoop
    // FileSystem API (local, HDFS or S3), so different inputs always give different run IDs.
    val hadoopRun = Fs
      .readText(spark, s"$h/_run-manifest.json")
      .flatMap(s => scala.util.Try(read[RecordedRunManifest](s).runId.value).toOption)
      .getOrElse("none")
    val hadoopHash = Seq("graph-export-v1", "teams-v1")
      .map(d => Fs.contentHash(spark, s"$h/$d"))
      .mkString(":")
    val snapshots = List(
      s"hadoop:$hadoopRun",
      "hadoop-content:sha256:" + StableHash.sha256Hex(hadoopHash),
      cfg.resolutions.fold("er:none")(p => "er:sha256:" + Fs.contentHash(spark, p)),
      cfg.pathPairs.fold("path-pairs:none")(p => "path-pairs:sha256:" + Fs.contentHash(spark, p))
    )
    val manifest = RecordedRunManifest.of(
      RunManifest(1, PipelineVersion, StableHash.sha256Hex(cfg.canonical), snapshots, cfg.seed)
    )
    val runId = manifest.runId.value

    // Each table: provenance columns (runId, stage, stageVersion) added; physical plan to
    // `_plans/<table>.txt`; materialized once (checkpoint), written, and counted from the same
    // data. Empty tables have no Parquet files, so the schema is also written as
    // `<table>/_schema.json`. Side files go through the Hadoop FileSystem API.
    val written = tables.map { (n, df, p, s) =>
      val stamped = df
        .withColumn("runId", lit(runId))
        .withColumn("stage", lit(Support.StageName))
        .withColumn("stageVersion", lit(Support.StageVersion))
      val plan = stamped.queryExecution.explainString(ExplainMode.fromString("formatted"))
      Fs.writeText(spark, s"$out/_plans/$n.txt", plan)
      val m = Support.checkpoint(stamped)
      write(m, s"$out/$n", p, s)
      Fs.writeText(spark, s"$out/$n/_schema.json", m.schema.json)
      val c = m.count()
      val jsonl = Option.when(JsonLinesTables.contains(n)) {
        val path = jsonLinesPath(out, n)
        val lines = writeJsonLines(spark, m, out, n, p ++ s)
        if lines != c then
          throw new IllegalStateException(
            s"JSON Lines copy of $n has $lines rows, Parquet has $c (invariant violated)"
          )
        JsonLinesCopy(path, lines, p ++ s)
      }
      Written(n, c, m.schema.json, p, jsonl)
    }
    val counts = written.map(t => t.name -> t.rows).toMap ++
      written.flatMap(t => t.jsonLines.map(j => s"jsonl.${t.name}" -> j.rows)).toMap ++
      Map(
        "input.mentions" -> mentions.count(),
        "input.works" -> works.count(),
        "input.authorships" -> authorships.count(),
        "input.pairs" -> pairs.count(),
        "input.resolutions" -> resolutions.fold(0L)(_.count())
      ) ++ results.flatMap { r =>
        val k = s"${r.window.startYear}-${r.window.endYear}"
        val ids = r.stats.select(col("researcherId").as("id"))
        Seq(
          s"iterations.connectedComponents.$k" -> r.components.iterations.toLong,
          s"iterations.labelPropagation.$k" -> r.communities.iterations.toLong,
          s"converged.connectedComponents.$k" -> (if r.components.converged then 1L else 0L),
          s"converged.labelPropagation.$k" -> (if r.communities.converged then 1L else 0L),
          s"invariant.notConverged.$k" ->
            Seq(r.components.converged, r.communities.converged).count(!_).toLong,
          s"invariant.danglingEdgeEndpoints.$k" -> (
            r.edges.join(ids, r.edges("researcherA") === ids("id"), "left_anti").count() +
              r.edges.join(ids, r.edges("researcherB") === ids("id"), "left_anti").count()
          ),
          s"invariant.nullEdgeIds.$k" -> r.edges.filter(col("edgeId").isNull).count(),
          s"invariant.duplicateEdges.$k" ->
            r.edges.groupBy("researcherA", "researcherB").count().filter("count > 1").count()
        )
      }

    val json = ujson.Obj(
      "recorded" -> writeJs(manifest),
      "config" -> cfg.canonical,
      "inputs" -> ujson.Obj(
        "hadoopDir" -> h,
        "resolutions" -> cfg.resolutions.getOrElse(""),
        "pathPairs" -> cfg.pathPairs.getOrElse(""),
        "runLabel" -> cfg.runLabel.getOrElse("")
      ),
      "provenanceColumns" -> ujson.Obj(
        "runId" -> runId,
        "stage" -> Support.StageName,
        "stageVersion" -> Support.StageVersion
      ),
      "windows" -> ujson.Arr.from(
        windows.map(x =>
          ujson.Obj(
            "windowStart" -> x.startYear,
            "windowEnd" -> x.endYear,
            "inclusionRule" -> inclusionRule(x)
          )
        )
      ),
      "temporalLimitation" -> Analytics.ComparabilityLimitation,
      "algorithms" -> ujson.Obj(
        "connectedComponents" -> "min-label propagation, maxIter 100",
        "labelPropagation" -> ujson.Obj(
          "method" -> "synchronous weighted LPA, self-vote weighted by heaviest incident edge, tie -> smallest label",
          "maxIter" -> cfg.lpaMaxIter,
          "weight" -> "jointPublicationCount"
        ),
        "kCore" -> "iterative peeling",
        "bridges" -> "crossCommunityDegree, adjacentForeignCommunities, participationCoefficient",
        "paths" -> ujson.Obj(
          "method" -> "bounded multi-source BFS, lexicographically smallest shortest path",
          "selection" -> cfg.pathPairs.fold(
            s"fallback: all pairs among the first ${cfg.pathSampleSize} researcher IDs"
          )(p => s"benchmark pairs from $p"),
          "maxDepth" -> cfg.pathMaxDepth
        ),
        "pathLengthEstimate" -> ujson.Obj(
          "method" -> "per-component sources by smallest xxhash64(id, seed); exact percentile 0.9",
          "samplesPerComponent" -> cfg.pathLengthSamples,
          "seed" -> ujson.Num(cfg.seed.toDouble),
          "maxDepth" -> cfg.pathMaxDepth
        )
      ),
      "counts" -> ujson.Obj.from(
        counts.toSeq.sortBy(_._1).map((k, v) => k -> ujson.Num(v.toDouble))
      )
    )
    Fs.deleteScratch(spark, jsonLinesStaging(out))
    Fs.writeText(spark, s"$out/_run-manifest.json", ujson.write(json, indent = 2) + "\n")
    writeLoadManifests(spark, out, written, runId, cfg.runLabel)
    Fs.writeText(
      spark,
      s"$out/_stage-metrics.json",
      ujson.write(listener.snapshot(), indent = 2) + "\n"
    )
    Output(manifest, counts)

  /** Load manifests for the storage loaders (storage-engineer converts and loads; nothing here
    * talks to AWS).
    */
  private def writeLoadManifests(
      spark: SparkSession,
      out: String,
      written: Seq[Written],
      runId: String,
      runLabel: Option[String]
  ): Unit =
    val byName = written.map(t => t.name -> t).toMap
    def entry(n: String, extra: (String, ujson.Value)*) =
      val t = byName(n)
      val jsonl = t.jsonLines.toSeq.flatMap(j =>
        Seq(
          "jsonLinesPath" -> ujson.Str(j.path),
          "jsonLinesFormat" -> ujson.Str(JsonLinesFormat),
          "jsonLinesRowCount" -> ujson.Num(j.rows.toDouble),
          "jsonLinesOrder" -> ujson.Arr.from(j.order.map(ujson.Str(_)))
        )
      )
      ujson.Obj.from(
        Seq(
          "table" -> ujson.Str(n),
          "path" -> ujson.Str(s"$out/$n"),
          "format" -> ujson.Str("parquet"),
          "partitionBy" -> ujson.Arr.from(t.partitionBy.map(ujson.Str(_))),
          "rowCount" -> ujson.Num(t.rows.toDouble),
          "schema" -> ujson.read(t.schemaJson)
        ) ++ jsonl ++ extra
      )
    def manifest(target: String, entries: Seq[ujson.Obj], note: String) =
      ujson.Obj.from(
        Seq[(String, ujson.Value)](
          "target" -> target,
          "runId" -> runId,
          "pipelineVersion" -> PipelineVersion
        ) ++ runLabel.map(l => "runLabel" -> ujson.Str(l)) ++ Seq[(String, ujson.Value)](
          "note" -> note,
          "tables" -> ujson.Arr.from(entries)
        )
      )
    val dir = s"$out/_load-manifests"
    val neptune = manifest(
      "neptune",
      Seq(
        entry("nodes", "role" -> "vertices", "idColumn" -> "id", "labelColumn" -> "label"),
        entry(
          "authored",
          "role" -> "edges",
          "edgeLabel" -> "AUTHORED",
          "from" -> "researcherId",
          "to" -> "workId"
        ),
        entry(
          "coauthor_edges",
          "role" -> "edges",
          "edgeLabel" -> "COAUTHORED",
          "idColumn" -> "edgeId",
          "from" -> "researcherA",
          "to" -> "researcherB"
        ),
        entry(
          "work_edges",
          "role" -> "edges",
          "labelColumn" -> "edgeType",
          "from" -> "fromId",
          "to" -> "toId"
        ),
        entry("institutions", "role" -> "vertices", "idColumn" -> "id", "labelColumn" -> "label"),
        entry(
          "affiliated_with",
          "role" -> "edges",
          "edgeLabel" -> "AFFILIATED_WITH",
          "from" -> "researcherId",
          "to" -> "institutionId"
        )
      ),
      "Parquet staging plus a JSON Lines copy per table (jsonLinesPath, same rows and columns, " +
        "one file sorted by jsonLinesOrder); conversion to Neptune bulk-load openCypher CSV is " +
        "done by the storage loader."
    )
    val dynamo = manifest(
      "dynamodb",
      Seq(
        entry("metrics", "partitionKey" -> "researcherId", "sortKey" -> "windowStart#windowEnd"),
        entry("communities", "partitionKey" -> "id", "sortKey" -> "windowStart#windowEnd"),
        entry("bridges", "partitionKey" -> "id", "sortKey" -> "windowStart#windowEnd"),
        entry(
          "path_evidence",
          "partitionKey" -> "sourceId#targetId",
          "sortKey" -> "windowStart#windowEnd"
        )
      ),
      "Key layout proposal for the storage loader; each table also has a JSON Lines copy " +
        "(jsonLinesPath)."
    )
    val vectors = manifest(
      "s3-vectors",
      Seq(
        entry(
          "semantic_summaries",
          "keyColumn" -> "summaryId",
          "textColumn" -> "text",
          "metadataColumns" -> ujson
            .Arr("documentType", "entityId", "windowStart", "windowEnd", "sourceIds")
        )
      ),
      "Text to embed; embeddings are produced downstream."
    )
    val s3 = manifest("s3", written.map(t => entry(t.name)), "Every table as written.")
    Seq("neptune" -> neptune, "dynamodb" -> dynamo, "s3-vectors" -> vectors, "s3" -> s3).foreach(
      (n, j) => Fs.writeText(spark, s"$dir/$n.json", ujson.write(j, indent = 2) + "\n")
    )

  /** Parsed command line. `checkpoint` is the explicit `--checkpoint` directory, if any. */
  final case class Cli(
      cfg: Config,
      local: Boolean,
      shufflePartitions: Int,
      checkpoint: Option[String]
  ):
    /** Checkpoint directory to use. A cluster run (no `--local`) without `--checkpoint` uses
      * [[DefaultClusterCheckpointDir]] on the cluster default file system (HDFS on EMR), because
      * local checkpoints live on executors and are lost with them. Local runs keep local
      * checkpointing.
      */
    def checkpointDir: Option[String] =
      checkpoint.orElse(Option.when(!local)(DefaultClusterCheckpointDir))

  /** Resolved against `fs.defaultFS` (HDFS on EMR). Each run uses its own subdirectory below it. */
  val DefaultClusterCheckpointDir: String = "/tmp/scholarchain/spark-checkpoints"

  /** Same rule as the Hadoop EMR entrypoint's `--run-label` (run-pipeline.sh `<label>-<sha12>`). */
  val RunLabelPattern: scala.util.matching.Regex = "^[a-z0-9][a-z0-9-]{0,63}$".r

  val Usage: String =
    "usage: CollaborationJob --hadoop <URI> --out <URI> [--run-label <label>] " +
      "[--resolutions <URI>] [--path-pairs <URI>] [--start Y] [--end Y] [--policy V] " +
      "[--path-sample N] [--path-depth N] [--path-length-samples N] [--seed N] " +
      "[--shuffle-partitions N] [--checkpoint <URI>] [--local]\n" +
      "  --hadoop is the Hadoop EMR entrypoint --out (flat layout: _run-manifest.json, " +
      "graph-export-v1/, teams-v1/). URIs may be s3://, s3a://, hdfs:// or file:// (or plain " +
      "local paths with --local)."

  private val ValueFlags: Set[String] = Set(
    "--hadoop",
    "--out",
    "--run-label",
    "--resolutions",
    "--path-pairs",
    "--start",
    "--end",
    "--policy",
    "--path-sample",
    "--path-depth",
    "--path-length-samples",
    "--seed",
    "--shuffle-partitions",
    "--checkpoint"
  )

  /** Strict parse: every flag at most once, every value flag has a value, unknown arguments are
    * refused (a typo must not silently fall back to a default on a cluster).
    */
  def parseArgs(args: Seq[String]): Either[String, Cli] =
    @annotation.tailrec
    def go(
        rest: List[String],
        acc: Map[String, String],
        local: Boolean
    ): Either[String, (Map[String, String], Boolean)] = rest match
      case Nil => Right((acc, local))
      case "--local" :: t =>
        if local then Left("duplicate flag --local") else go(t, acc, true)
      case f :: t if ValueFlags(f) =>
        t match
          case v :: t2 if v.nonEmpty && !v.startsWith("--") =>
            if acc.contains(f) then Left(s"duplicate flag $f") else go(t2, acc + (f -> v), local)
          case _ => Left(s"flag $f needs a value")
      case a :: _ => Left(s"unknown argument '$a'")
    def int(m: Map[String, String], f: String, d: Int, min: Int): Either[String, Int] =
      m.get(f) match
        case None => Right(d)
        case Some(v) => v.toIntOption.filter(_ >= min).toRight(s"$f must be an integer >= $min")
    def norm(u: String) = u.stripSuffix("/")
    for
      parsed <- go(args.toList, Map.empty, false)
      (m, local) = parsed
      hadoop <- m.get("--hadoop").map(norm).filter(_.nonEmpty).toRight("--hadoop URI is required")
      out <- m.get("--out").map(norm).filter(_.nonEmpty).toRight("--out URI is required")
      _ <- Either.cond(
        hadoop != out && !out.startsWith(hadoop + "/") && !hadoop.startsWith(out + "/"),
        (),
        "--hadoop and --out must not be equal or contain each other"
      )
      label <- m.get("--run-label") match
        case None => Right(None)
        case Some(l) =>
          Either.cond(
            RunLabelPattern.matches(l),
            Some(l),
            s"--run-label must match $RunLabelPattern"
          )
      start <- int(m, "--start", 1900, Int.MinValue)
      end <- int(m, "--end", 2100, Int.MinValue)
      _ <- Either.cond(start <= end, (), "--start must be <= --end")
      sample <- int(m, "--path-sample", 5, 1)
      depth <- int(m, "--path-depth", 4, 1)
      lengthSamples <- int(m, "--path-length-samples", 16, 1)
      seed <- m.get("--seed") match
        case None => Right(42L)
        case Some(v) => v.toLongOption.toRight("--seed must be an integer")
      shuffle <- int(m, "--shuffle-partitions", if local then 2 else 8, 1)
    yield Cli(
      Config(
        hadoopDir = hadoop,
        resolutions = m.get("--resolutions"),
        outDir = out,
        window = TimeWindow(start, end),
        policyVersion = m.getOrElse("--policy", "er-policy-v1"),
        pathSampleSize = sample,
        pathMaxDepth = depth,
        lpaMaxIter = 20,
        pathPairs = m.get("--path-pairs"),
        pathLengthSamples = lengthSamples,
        seed = seed,
        runLabel = label
      ),
      local,
      shuffle,
      m.get("--checkpoint")
    )

  /** Entry point for `spark-submit` (cluster or client mode) and local runs (`--local`). The master
    * is never hard-coded except for `--local`; on EMR it comes from `spark-submit`. Bad arguments
    * throw `IllegalArgumentException`, so the driver and the EMR step fail.
    */
  def main(args: Array[String]): Unit =
    val cli =
      parseArgs(args.toSeq).fold(e => throw new IllegalArgumentException(s"$e\n$Usage"), identity)
    val builder = SparkSession.builder().appName("scholarchain-collaboration")
    // Local runs: no UI (its status store retains every plan) and few shuffle partitions.
    val spark = (if cli.local then builder.master("local[*]").config("spark.ui.enabled", "false")
                 else builder)
      .config("spark.sql.shuffle.partitions", cli.shufflePartitions.toString)
      .getOrCreate()
    cli.checkpointDir.foreach(spark.sparkContext.setCheckpointDir)
    try
      val o = run(spark, cli.cfg)
      println(s"runId=${o.manifest.runId.value}")
      cli.cfg.runLabel.foreach(l => println(s"runLabel=$l"))
      o.counts.toSeq.sortBy(_._1).foreach((k, v) => println(f"$k%-34s $v"))
      // Remove this run's own checkpoint subdirectory when the default location was used.
      if cli.checkpoint.isEmpty then
        spark.sparkContext.getCheckpointDir.foreach(Fs.deleteScratch(spark, _))
    finally spark.stop()
