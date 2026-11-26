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
      yearlyWindows: Boolean = true
  ):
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
      (n, m.count(), m.schema.json, p)
    }
    val counts = written.map((n, c, _, _) => n -> c).toMap ++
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
        "pathPairs" -> cfg.pathPairs.getOrElse("")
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
    Fs.writeText(spark, s"$out/_run-manifest.json", ujson.write(json, indent = 2) + "\n")
    writeLoadManifests(spark, out, written, runId)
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
      written: Seq[(String, Long, String, Seq[String])],
      runId: String
  ): Unit =
    val byName = written.map((n, c, s, p) => n -> (c, s, p)).toMap
    def entry(n: String, extra: (String, ujson.Value)*) =
      val (c, s, p) = byName(n)
      ujson.Obj.from(
        Seq(
          "table" -> ujson.Str(n),
          "path" -> ujson.Str(s"$out/$n"),
          "format" -> ujson.Str("parquet"),
          "partitionBy" -> ujson.Arr.from(p.map(ujson.Str(_))),
          "rowCount" -> ujson.Num(c.toDouble),
          "schema" -> ujson.read(s)
        ) ++ extra
      )
    def manifest(target: String, entries: Seq[ujson.Obj], note: String) =
      ujson.Obj(
        "target" -> target,
        "runId" -> runId,
        "pipelineVersion" -> PipelineVersion,
        "note" -> note,
        "tables" -> ujson.Arr.from(entries)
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
      "Parquet staging; conversion to Neptune bulk-load openCypher CSV is done by the storage loader."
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
      "Key layout proposal for the storage loader."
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
    val s3 = manifest("s3", written.map((n, _, _, _) => entry(n)), "Every table as written.")
    Seq("neptune" -> neptune, "dynamodb" -> dynamo, "s3-vectors" -> vectors, "s3" -> s3).foreach(
      (n, j) => Fs.writeText(spark, s"$dir/$n.json", ujson.write(j, indent = 2) + "\n")
    )

  /** `--hadoop DIR --out DIR [--resolutions PATH] [--start Y] [--end Y] [--policy V]`. */
  def main(args: Array[String]): Unit =
    def opt(n: String) = args.sliding(2).collectFirst { case Array(`n`, v) => v }
    val cfg = Config(
      hadoopDir = opt("--hadoop").getOrElse(sys.error("--hadoop DIR is required")),
      resolutions = opt("--resolutions"),
      outDir = opt("--out").getOrElse(sys.error("--out DIR is required")),
      window = TimeWindow(
        opt("--start").map(_.toInt).getOrElse(1900),
        opt("--end").map(_.toInt).getOrElse(2100)
      ),
      policyVersion = opt("--policy").getOrElse("er-policy-v1"),
      pathSampleSize = opt("--path-sample").map(_.toInt).getOrElse(5),
      pathMaxDepth = opt("--path-depth").map(_.toInt).getOrElse(4),
      lpaMaxIter = 20,
      pathPairs = opt("--path-pairs"),
      pathLengthSamples = opt("--path-length-samples").map(_.toInt).getOrElse(16),
      seed = opt("--seed").map(_.toLong).getOrElse(42L)
    )
    val builder = SparkSession.builder().appName("scholarchain-collaboration")
    val local = args.contains("--local")
    // Local runs: no UI (its status store retains every plan) and few shuffle partitions.
    val spark = (if local then builder.master("local[*]").config("spark.ui.enabled", "false")
                 else builder)
      .config(
        "spark.sql.shuffle.partitions",
        opt("--shuffle-partitions").getOrElse(if local then "2" else "8")
      )
      .getOrCreate()
    opt("--checkpoint").foreach(spark.sparkContext.setCheckpointDir)
    try
      val o = run(spark, cfg)
      println(s"runId=${o.manifest.runId.value}")
      o.counts.toSeq.sortBy(_._1).foreach((k, v) => println(f"$k%-34s $v"))
    finally spark.stop()
