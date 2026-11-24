package scholarchain.spark

import org.apache.spark.sql.DataFrame
import org.apache.spark.sql.api.java.UDF4
import org.apache.spark.sql.expressions.{UserDefinedFunction, Window}
import org.apache.spark.sql.functions.*
import org.apache.spark.sql.types.StringType
import scholarchain.core.ProfileId

/** Derived analytics on top of the graph tables: path evidence per hop, sampled path-length
  * estimates, community summaries, temporal deltas, and semantic summaries.
  */
object Analytics:

  /** One row per hop of each found path, joined to the coauthor edge that supports it: `sourceId,
    * targetId, hop, fromId, toId, edgeId, jointPublicationCount, supportingWorkIds`.
    */
  def pathHops(paths: DataFrame, coauthorEdges: DataFrame): DataFrame =
    val hops = paths
      .filter(col("path").isNotNull && size(col("path")) >= 2)
      .select(
        col("sourceId"),
        col("targetId"),
        explode(
          expr(
            "transform(sequence(0, size(path) - 2), i -> " +
              "named_struct('hop', i, 'fromId', path[i], 'toId', path[i + 1]))"
          )
        ).as("h")
      )
      .select(col("sourceId"), col("targetId"), col("h.hop"), col("h.fromId"), col("h.toId"))
    val e = coauthorEdges.select(
      col("researcherA"),
      col("researcherB"),
      col("edgeId"),
      col("jointPublicationCount"),
      col("supportingWorkIds")
    )
    hops
      .join(
        e,
        least(col("fromId"), col("toId")) === col("researcherA") &&
          greatest(col("fromId"), col("toId")) === col("researcherB"),
        "left"
      )
      .select(
        "sourceId",
        "targetId",
        "hop",
        "fromId",
        "toId",
        "edgeId",
        "jointPublicationCount",
        "supportingWorkIds"
      )

  /** Sampled average shortest-path length and effective diameter per connected component.
    *
    * Method: per component, the `samplesPerComponent` nodes with the smallest `xxhash64(id, seed)`
    * are BFS sources (bounded by `maxDepth`). Over all (source, reachable node != source) pairs:
    * `avgPathLength` is the mean distance and `effectiveDiameter90` the exact 90th percentile
    * (Spark `percentile`, linear interpolation). With all nodes sampled and no truncation the
    * values are exact. `depthBoundReached` is true when some distance equals `maxDepth`, meaning
    * longer paths may have been cut off (the estimate is then a lower bound). Singletons get null.
    */
  def pathLengthEstimates(
      components: DataFrame,
      edges: DataFrame,
      samplesPerComponent: Int,
      seed: Long,
      maxDepth: Int
  ): DataFrame =
    val sources = components
      .withColumn("h", xxhash64(col("id"), lit(seed)))
      .withColumn(
        "rk",
        row_number().over(Window.partitionBy("componentId").orderBy(col("h"), col("id")))
      )
      .filter(col("rk") <= samplesPerComponent)
      .select(col("id").as("sourceId"), col("componentId"))
    val dist = GraphAlgorithms
      .bfs(edges, sources.select("sourceId"), maxDepth)
      .filter(col("distance") > 0)
      .join(sources, Seq("sourceId"))
    val agg = dist
      .groupBy("componentId")
      .agg(
        countDistinct("sourceId").as("sampledSources"),
        count(lit(1)).as("pairsMeasured"),
        avg("distance").as("avgPathLength"),
        expr("percentile(distance, 0.9)").as("effectiveDiameter90"),
        max("distance").as("maxObservedDistance")
      )
    components
      .select("componentId", "componentSize")
      .distinct()
      .join(agg, Seq("componentId"), "left")
      .withColumn("samplesPerComponent", lit(samplesPerComponent))
      .withColumn("seed", lit(seed))
      .withColumn("maxDepth", lit(maxDepth))
      .withColumn("depthBoundReached", coalesce(col("maxObservedDistance") >= maxDepth, lit(false)))

  /** `communityId, communitySize, internalEdges, crossEdges` (edges with exactly one endpoint in
    * the community count once for each side).
    */
  def communitySummary(communities: DataFrame, edges: DataFrame): DataFrame =
    val c = communities.select("id", "communityId")
    val tagged = edges
      .select("src", "dst")
      .join(c.select(col("id").as("src"), col("communityId").as("cs")), Seq("src"))
      .join(c.select(col("id").as("dst"), col("communityId").as("cd")), Seq("dst"))
    val internal =
      tagged.filter(col("cs") === col("cd")).groupBy(col("cs").as("communityId")).count()
    val crossSides = tagged
      .filter(col("cs") =!= col("cd"))
      .select(col("cs").as("communityId"))
      .unionByName(tagged.filter(col("cs") =!= col("cd")).select(col("cd").as("communityId")))
      .groupBy("communityId")
      .count()
    communities
      .select("communityId", "communitySize")
      .distinct()
      .join(internal.withColumnRenamed("count", "internalEdges"), Seq("communityId"), "left")
      .join(crossSides.withColumnRenamed("count", "crossEdges"), Seq("communityId"), "left")
      .select(
        col("communityId"),
        col("communitySize"),
        coalesce(col("internalEdges"), lit(0L)).as("internalEdges"),
        coalesce(col("crossEdges"), lit(0L)).as("crossEdges")
      )

  val ComparabilityLimitation: String =
    "Windows share one inclusion rule (works and pairs with year in [start,end]; researchers " +
      "with >= 1 authored work in the window) but different node sets; component and community " +
      "labels are recomputed per window (min-ID / LPA labels), so label equality across windows " +
      "means the same anchor node, not the same membership. Works without a year are excluded " +
      "from every window."

  /** Changes between consecutive windows per researcher. `snapshots` has one row per researcher and
    * window: `researcherId, windowStart, windowEnd, distinctCoauthorCount,
    * averageCoauthorsPerPaper, maximumCoauthorsOnOnePaper, componentId, componentSize, communityId,
    * communitySize, participationCoefficient, crossCommunityDegree`.
    */
  def temporalDeltas(snapshots: DataFrame, windows: Seq[(Int, Int)]): DataFrame =
    val metricCols = Seq(
      "distinctCoauthorCount",
      "averageCoauthorsPerPaper",
      "maximumCoauthorsOnOnePaper",
      "componentSize",
      "communitySize",
      "participationCoefficient",
      "crossCommunityDegree"
    )
    def side(w: (Int, Int), suffix: String) =
      snapshots
        .filter(col("windowStart") === w._1 && col("windowEnd") === w._2)
        .select(
          (col("researcherId") +: (metricCols ++ Seq("componentId", "communityId"))
            .map(c => col(c).as(c + suffix)))*
        )
    val sorted = windows.distinct.sorted
    val consecutive = sorted.sliding(2).collect { case Seq(a, b) => (a, b) }.toSeq
    // Fewer than two windows: keep the schema with zero rows.
    val pairs = if consecutive.nonEmpty then consecutive else sorted.take(1).map(w => (w, w))
    val parts = pairs.map { (a, b) =>
      val joined = side(a, "_from").join(side(b, "_to"), Seq("researcherId"), "full_outer")
      val deltas = metricCols.map(c =>
        (coalesce(col(c + "_to").cast("double"), lit(0.0)) -
          coalesce(col(c + "_from").cast("double"), lit(0.0))).as("delta_" + c)
      )
      joined.select(
        (Seq(
          col("researcherId"),
          lit(a._1).as("fromWindowStart"),
          lit(a._2).as("fromWindowEnd"),
          lit(b._1).as("toWindowStart"),
          lit(b._2).as("toWindowEnd"),
          col("distinctCoauthorCount_from").isNotNull.as("activeFrom"),
          col("distinctCoauthorCount_to").isNotNull.as("activeTo"),
          col("componentId_from"),
          col("componentId_to"),
          col("communityId_from"),
          col("communityId_to")
        ) ++ deltas :+ lit(ComparabilityLimitation).as("limitation"))*
      )
    }
    val all = parts.reduce(_.unionByName(_))
    if consecutive.nonEmpty then all else all.limit(0)

  /** Core `ProfileId.derive(entityId, sourceVersion, documentType, None, text)`. */
  val profileIdUdf: UserDefinedFunction = udf(
    new UDF4[String, String, String, String, String]:
      def call(entityId: String, sourceVersion: String, docType: String, text: String): String =
        ProfileId.derive(entityId, sourceVersion, docType, None, text).value
    ,
    StringType
  )

  /** Semantic summaries built only from computed columns and source records. Output: `summaryId,
    * documentType, entityId, windowStart, windowEnd, text, sourceIds`.
    */
  def semanticSummaries(
      researcherSnapshot: DataFrame,
      authored: DataFrame,
      communitySummary: DataFrame,
      communityMembers: DataFrame,
      pathHops: DataFrame,
      paths: DataFrame,
      works: DataFrame,
      sourceVersion: String,
      windowStart: Int,
      windowEnd: Int
  ): DataFrame =
    val r = researcherSnapshot
      .join(
        authored
          .join(
            works.filter(col("year").between(windowStart, windowEnd)).select("workId"),
            Seq("workId"),
            "left_semi"
          )
          .groupBy("researcherId")
          .agg(sort_array(collect_set("workId")).as("sourceIds")),
        Seq("researcherId")
      )
      .select(
        lit("researcher_profile").as("documentType"),
        col("researcherId").as("entityId"),
        format_string(
          "Researcher %s: %d publications in %d-%d; %d distinct coauthors; %d total coauthor " +
            "occurrences; %.3f average and %d maximum coauthors per paper; weighted degree %d; " +
            "component size %d; community %s (size %d); participation coefficient %.3f.",
          coalesce(col("displayName"), col("researcherId")),
          col("publicationCount"),
          lit(windowStart),
          lit(windowEnd),
          col("distinctCoauthorCount"),
          col("totalCoauthorOccurrences"),
          col("averageCoauthorsPerPaper"),
          col("maximumCoauthorsOnOnePaper"),
          col("weightedDegree"),
          col("componentSize"),
          col("communityId"),
          col("communitySize"),
          col("participationCoefficient")
        ).as("text"),
        col("sourceIds")
      )
    val c = communitySummary
      .join(
        communityMembers.groupBy("communityId").agg(sort_array(collect_list("id")).as("sourceIds")),
        Seq("communityId")
      )
      .select(
        lit("community_summary").as("documentType"),
        col("communityId").as("entityId"),
        format_string(
          "Community %s in %d-%d: %d researchers, %d internal and %d cross-community " +
            "coauthor edges.",
          col("communityId"),
          lit(windowStart),
          lit(windowEnd),
          col("communitySize"),
          col("internalEdges"),
          col("crossEdges")
        ).as("text"),
        col("sourceIds")
      )
    val hopsAgg = pathHops
      .groupBy("sourceId", "targetId")
      .agg(
        sort_array(collect_list(struct(col("hop"), col("edgeId")))).as("hs"),
        array_sort(flatten(collect_list(col("supportingWorkIds")))).as("works")
      )
    val p = paths
      .filter(col("status") === "found" && col("distance") > 0)
      .join(hopsAgg, Seq("sourceId", "targetId"))
      .select(
        lit("collaboration_path").as("documentType"),
        concat_ws("->", col("sourceId"), col("targetId")).as("entityId"),
        format_string(
          "Shortest coauthor path from %s to %s in %d-%d has %d hops: %s; supported by works %s.",
          col("sourceId"),
          col("targetId"),
          lit(windowStart),
          lit(windowEnd),
          col("distance"),
          concat_ws(" -> ", col("path")),
          concat_ws(", ", array_distinct(col("works")))
        ).as("text"),
        array_distinct(concat(expr("transform(hs, x -> x.edgeId)"), col("works"))).as("sourceIds")
      )
    val authorsPerWork = authored.groupBy("workId").agg(count(lit(1)).as("canonicalAuthors"))
    val w = works
      .filter(col("year").between(windowStart, windowEnd))
      .join(authorsPerWork, Seq("workId"), "left")
      .select(
        lit("work_summary").as("documentType"),
        col("workId").as("entityId"),
        format_string(
          "Work '%s' (%s), venue %s, topics [%s], %d canonical authors.",
          col("title"),
          coalesce(col("year").cast("string"), lit("year unknown")),
          coalesce(col("venueId"), lit("unknown")),
          concat_ws(", ", coalesce(col("topicIds"), array().cast("array<string>"))),
          coalesce(col("canonicalAuthors"), lit(0L))
        ).as("text"),
        array(concat_ws("/", col("sourceDatasetId"), col("sourceRecordId"))).as("sourceIds")
      )
    r.unionByName(c)
      .unionByName(p)
      .unionByName(w)
      .withColumn("windowStart", lit(windowStart))
      .withColumn("windowEnd", lit(windowEnd))
      .withColumn(
        "summaryId",
        profileIdUdf(col("entityId"), lit(sourceVersion), col("documentType"), col("text"))
      )
      .select(
        "summaryId",
        "documentType",
        "entityId",
        "windowStart",
        "windowEnd",
        "text",
        "sourceIds"
      )
