package scholarchain.spark

import org.apache.spark.sql.DataFrame
import org.apache.spark.sql.expressions.Window
import org.apache.spark.sql.functions.*

/** Iterative graph algorithms on DataFrames (spark-sql only; no GraphFrames). Inputs are `nodes`
  * (column `id`) and undirected `edges` (columns `src`, `dst`, one row per logical edge). Each
  * iteration is a join plus an aggregation (two shuffle boundaries) followed by a checkpoint that
  * truncates lineage. Only per-iteration change counts reach the driver; no node or edge table is
  * collected. All algorithms are deterministic (no randomness, so no seed is needed).
  */
object GraphAlgorithms:

  final case class Components(membership: DataFrame, iterations: Int, converged: Boolean)

  /** Connected components by min-label propagation. Output: `id, componentId, componentSize`, where
    * `componentId` is the smallest node ID in the component.
    */
  def connectedComponents(nodes: DataFrame, edges: DataFrame, maxIter: Int = 100): Components =
    val directed = Support.checkpoint(Support.bothDirections(edges))
    var labels = Support.checkpoint(nodes.select(col("id"), col("id").as("label")).distinct())
    var changed = 1L
    var iter = 0
    while changed > 0 && iter < maxIter do
      val msgs = directed
        .join(labels, directed("src") === labels("id"))
        .select(directed("dst").as("id"), labels("label").as("msg"))
      val next = Support.checkpoint(
        labels
          .join(msgs.groupBy("id").agg(min("msg").as("msg")), Seq("id"), "left")
          .select(
            col("id"),
            least(col("label"), coalesce(col("msg"), col("label"))).as("next"),
            col("label").as("old")
          )
      )
      // Change count on the checkpointed rows (no second join).
      changed = next.filter(col("next") =!= col("old")).count()
      labels = next.select(col("id"), col("next").as("label"))
      iter += 1
    val sized = labels
      .withColumn("componentSize", count(lit(1)).over(Window.partitionBy("label")))
      .select(col("id"), col("label").as("componentId"), col("componentSize"))
    Components(sized, iter, changed == 0)

  /** Summary scalars (aggregations only): node count, component count, largest component size and
    * fraction, singleton count.
    */
  def componentSummary(membership: DataFrame): Map[String, Double] =
    val comps = membership.select("componentId", "componentSize").distinct()
    val row = comps
      .agg(
        count(lit(1)).as("components"),
        coalesce(max("componentSize"), lit(0L)).as("largest"),
        coalesce(sum("componentSize"), lit(0L)).as("nodes"),
        sum(when(col("componentSize") === 1, 1).otherwise(0)).as("singletons")
      )
      .head()
    val nodes = row.getLong(2).toDouble
    Map(
      "nodes" -> nodes,
      "components" -> row.getLong(0).toDouble,
      "largestComponentSize" -> row.getLong(1).toDouble,
      "largestComponentFraction" -> (if nodes == 0 then 0.0 else row.getLong(1) / nodes),
      "singletons" -> Option(row.get(3)).fold(0.0)(_.toString.toDouble)
    )

  final case class Communities(membership: DataFrame, iterations: Int, converged: Boolean)

  /** Synchronous label propagation. Every node starts with its own ID; each round a node adopts the
    * label with the largest total incident edge weight among its neighbours (column `weight` on
    * `edges`, default 1) plus a self-vote for its current label weighted by its heaviest incident
    * edge (1 for isolated nodes; this removes the two-node oscillation of plain synchronous LPA),
    * ties broken by the smallest label. Isolated nodes keep their own label. Stops when no label
    * changes or after `maxIter` rounds (synchronous LPA can oscillate on bipartite structures, so
    * the cap is part of the recorded parameters). Output: `id, communityId, communitySize`.
    */
  def labelPropagation(nodes: DataFrame, edges: DataFrame, maxIter: Int = 20): Communities =
    val weighted =
      if edges.columns.contains("weight") then
        edges.select(col("src"), col("dst"), col("weight").cast("double").as("weight"))
      else edges.select(col("src"), col("dst"), lit(1.0).as("weight"))
    val directed = Support.checkpoint(
      weighted.unionByName(
        weighted.select(col("dst").as("src"), col("src").as("dst"), col("weight"))
      )
    )
    // Self-vote weight = the node's heaviest incident edge weight, so a node never abandons its
    // label for a single equally weighted neighbour (prevents two-node oscillation).
    val selfWeight = Support.checkpoint(
      directed.groupBy(col("dst").as("id")).agg(max("weight").as("sw"))
    )
    var labels = Support.checkpoint(nodes.select(col("id"), col("id").as("label")).distinct())
    var changed = 1L
    var iter = 0
    while changed > 0 && iter < maxIter do
      val scores = directed
        .join(labels, directed("src") === labels("id"))
        .select(directed("dst").as("id"), labels("label").as("cand"), directed("weight"))
        .unionByName(
          labels
            .join(selfWeight, Seq("id"), "left")
            .select(col("id"), col("label").as("cand"), coalesce(col("sw"), lit(1.0)).as("weight"))
        )
        .groupBy("id", "cand")
        .agg(sum("weight").as("score"))
      val best = scores
        .withColumn(
          "rk",
          row_number().over(Window.partitionBy("id").orderBy(col("score").desc, col("cand").asc))
        )
        .filter(col("rk") === 1)
        .select(col("id"), col("cand"))
      val next = Support.checkpoint(
        labels
          .join(best, Seq("id"), "left")
          .select(
            col("id"),
            coalesce(col("cand"), col("label")).as("next"),
            col("label").as("old")
          )
      )
      changed = next.filter(col("next") =!= col("old")).count()
      labels = next.select(col("id"), col("next").as("label"))
      iter += 1
    val sized = labels
      .withColumn("communitySize", count(lit(1)).over(Window.partitionBy("label")))
      .select(col("id"), col("label").as("communityId"), col("communitySize"))
    Communities(sized, iter, changed == 0)

  /** Edges whose endpoints lie in different communities: `src, dst, srcCommunity, dstCommunity`. */
  def crossCommunityEdges(edges: DataFrame, communities: DataFrame): DataFrame =
    val c1 = communities.select(col("id").as("src"), col("communityId").as("srcCommunity"))
    val c2 = communities.select(col("id").as("dst"), col("communityId").as("dstCommunity"))
    edges
      .select("src", "dst")
      .join(c1, Seq("src"))
      .join(c2, Seq("dst"))
      .filter(col("srcCommunity") =!= col("dstCommunity"))
      .select("src", "dst", "srcCommunity", "dstCommunity")

  /** Bridge measures from a community assignment (unweighted degree):
    *   - `degree` k_i;
    *   - `crossCommunityDegree`: neighbours outside the node's own community;
    *   - `adjacentForeignCommunities`: distinct communities other than its own among neighbours;
    *   - `participationCoefficient` P_i = 1 - sum_s (k_is / k_i)^2 (Guimera and Amaral 2005), 0 for
    *     isolated nodes.
    *
    * Limitations: these are local measures that depend entirely on the community assignment (LPA
    * output); they are not betweenness centrality and do not measure how many shortest paths a node
    * carries. A node with many low-weight foreign ties scores high even if the ties are weak.
    */
  def bridgeMeasures(nodes: DataFrame, edges: DataFrame, communities: DataFrame): DataFrame =
    val directed = Support.bothDirections(edges)
    val comm = communities.select(col("id"), col("communityId"))
    val withComm = directed
      .join(comm.select(col("id").as("src"), col("communityId").as("own")), Seq("src"))
      .join(comm.select(col("id").as("dst"), col("communityId").as("nbr")), Seq("dst"))
    val perComm = withComm.groupBy("src", "own", "nbr").agg(count(lit(1)).as("kis"))
    val perNode = perComm
      .groupBy("src")
      .agg(
        sum("kis").as("degree"),
        sum(when(col("nbr") =!= col("own"), col("kis")).otherwise(0L)).as("crossCommunityDegree"),
        sum(when(col("nbr") =!= col("own"), 1).otherwise(0)).as("adjacentForeignCommunities"),
        sum(col("kis") * col("kis")).as("sumSq")
      )
    nodes
      .select("id")
      .join(perNode.withColumnRenamed("src", "id"), Seq("id"), "left")
      .select(
        col("id"),
        coalesce(col("degree"), lit(0L)).as("degree"),
        coalesce(col("crossCommunityDegree"), lit(0L)).as("crossCommunityDegree"),
        coalesce(col("adjacentForeignCommunities"), lit(0L)).as("adjacentForeignCommunities"),
        when(col("degree").isNull, lit(0.0))
          .otherwise(lit(1.0) - col("sumSq") / (col("degree") * col("degree")))
          .as("participationCoefficient")
      )

  /** Coreness by iterative peeling: for k = 1, 2, ..., repeatedly remove nodes whose degree in the
    * remaining graph is below k; a node removed in round k has coreness k - 1. Output: `id,
    * coreness`.
    */
  def kCore(nodes: DataFrame, edges: DataFrame, maxIter: Int = 10000): DataFrame =
    var remaining = Support.checkpoint(nodes.select("id").distinct())
    var live = Support.checkpoint(Support.bothDirections(edges))
    var assigned: Option[DataFrame] = None
    var k = 1
    var steps = 0
    var left = remaining.count()
    while left > 0 && steps < maxIter do
      var peeling = true
      while peeling && steps < maxIter do
        steps += 1
        val deg = live.groupBy(col("src").as("id")).agg(count(lit(1)).as("deg"))
        val low = Support.checkpoint(
          remaining
            .join(deg, Seq("id"), "left")
            .filter(coalesce(col("deg"), lit(0L)) < k)
            .select(col("id"), lit(k - 1).as("coreness"))
        )
        val removed = low.count()
        if removed == 0 then peeling = false
        else
          assigned = Some(assigned.fold(low)(_.unionByName(low)))
          remaining = Support.checkpoint(remaining.join(low, Seq("id"), "left_anti"))
          live = Support.checkpoint(
            live
              .join(low.select(col("id").as("src")), Seq("src"), "left_anti")
              .join(low.select(col("id").as("dst")), Seq("dst"), "left_anti")
          )
          left -= removed
      k += 1
    assigned.fold(nodes.select(col("id"), lit(0).as("coreness")).limit(0))(Support.checkpoint)

  /** Bounded BFS for selected pairs (`sourceId, targetId`). Expands from the distinct selected
    * sources only, at most `maxDepth` hops, so cost is bounded by the sources' `maxDepth`
    * neighbourhoods; never all-pairs. Among equal-length paths the lexicographically smallest node
    * sequence is kept (deterministic). Output: `sourceId, targetId, status, distance, path` with
    * status `found` or `not_found_within_bound` (`distance` and `path` null then).
    */
  def boundedShortestPaths(edges: DataFrame, pairs: DataFrame, maxDepth: Int): DataFrame =
    val found = bfs(edges, pairs.select(col("sourceId")).distinct(), maxDepth)
      .select(col("sourceId"), col("node").as("targetId"), col("path"))
    pairs
      .select("sourceId", "targetId")
      .join(found, Seq("sourceId", "targetId"), "left")
      .select(
        col("sourceId"),
        col("targetId"),
        when(col("path").isNull, lit("not_found_within_bound"))
          .otherwise(lit("found"))
          .as("status"),
        when(col("path").isNull, lit(null)).otherwise(size(col("path")) - 1).as("distance"),
        col("path")
      )
      .withColumn("maxDepth", lit(maxDepth))

  /** Multi-source bounded BFS from `sources` (column `sourceId`): every node within `maxDepth` hops
    * with `distance` and the lexicographically smallest shortest `path` (including the source
    * itself at distance 0). Per-depth frontier joins; checkpointed every level.
    */
  def bfs(edges: DataFrame, sources: DataFrame, maxDepth: Int): DataFrame =
    val directed = Support.checkpoint(Support.bothDirections(edges))
    var frontier = Support.checkpoint(
      sources.select(col("sourceId"), col("sourceId").as("node"), array(col("sourceId")).as("path"))
    )
    var visited = frontier
    var depth = 0
    var frontierSize = frontier.count()
    while depth < maxDepth && frontierSize > 0 do
      val expanded = frontier
        .join(directed, frontier("node") === directed("src"))
        .select(
          frontier("sourceId"),
          directed("dst").as("node"),
          concat(frontier("path"), array(directed("dst"))).as("path")
        )
        .join(visited.select("sourceId", "node"), Seq("sourceId", "node"), "left_anti")
        .groupBy("sourceId", "node")
        .agg(min("path").as("path"))
      frontier = Support.checkpoint(expanded)
      visited = Support.checkpoint(visited.unionByName(frontier))
      frontierSize = frontier.count()
      depth += 1
    visited.withColumn("distance", size(col("path")) - 1)
