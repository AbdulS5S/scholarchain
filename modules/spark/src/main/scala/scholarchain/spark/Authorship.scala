package scholarchain.spark

import org.apache.spark.sql.DataFrame
import org.apache.spark.sql.functions.*

/** Canonical AUTHORED edges.
  *
  * Inputs (DataFrames whose columns follow core records):
  *   - `mentions`: `mentionId, workId, position, sourceDatasetId, sourceRecordId` (core
  *     `AuthorMention` / Hadoop author-paper output).
  *   - `links`: `mentionId, researcherId, decisionId, outcome` (entity-resolution decisions; only
  *     `outcome = "match"`, the core `MatchOutcome.Match` wire string, is accepted).
  *   - `researchers`: `researcherId` (canonical researcher nodes).
  *   - `works`: `workId, year` (canonical work nodes).
  *
  * Shuffle boundaries: one join on `mentionId`, one aggregation on `(researcherId, workId)`, and
  * two semi/anti joins for endpoint validation.
  */
object Authorship:
  final case class Result(authored: DataFrame, unresolved: DataFrame, violations: DataFrame)

  def build(
      mentions: DataFrame,
      links: DataFrame,
      researchers: DataFrame,
      works: DataFrame
  ): Result =
    val accepted = links
      .filter(col("outcome") === "match")
      .select("mentionId", "researcherId", "decisionId")
    val joined = mentions.join(accepted, Seq("mentionId"), "left")

    // Unresolved mentions are preserved, never force-merged.
    val unresolved = joined
      .filter(col("researcherId").isNull)
      .select(
        col("mentionId"),
        col("workId"),
        col("position"),
        col("sourceDatasetId"),
        col("sourceRecordId"),
        lit("unresolved_mention").as("reasonCode")
      )

    val resolved = joined.filter(col("researcherId").isNotNull)
    val malformed = resolved
      .filter(!Support.isResearcherId(col("researcherId")))
      .select(
        col("mentionId"),
        col("workId"),
        col("researcherId"),
        lit("malformed_researcher_id").as("reasonCode")
      )
    val wellFormed = resolved.filter(Support.isResearcherId(col("researcherId")))

    // One AUTHORED edge per (researcher, work); all supporting mentions and decisions are kept.
    val aggregated = wellFormed
      .groupBy("researcherId", "workId")
      .agg(
        min("position").as("position"),
        sort_array(collect_set("mentionId")).as("mentionIds"),
        sort_array(collect_set("decisionId")).as("decisionIds"),
        sort_array(collect_set(concat_ws("/", col("sourceDatasetId"), col("sourceRecordId"))))
          .as("sourceRecords")
      )

    val rIds = researchers.select("researcherId").distinct()
    val wIds = works.select("workId").distinct()
    val danglingResearcher = aggregated
      .join(rIds, Seq("researcherId"), "left_anti")
      .select(
        explode(col("mentionIds")).as("mentionId"),
        col("workId"),
        col("researcherId"),
        lit("dangling_researcher").as("reasonCode")
      )
    val danglingWork = aggregated
      .join(wIds, Seq("workId"), "left_anti")
      .select(
        explode(col("mentionIds")).as("mentionId"),
        col("workId"),
        col("researcherId"),
        lit("dangling_work").as("reasonCode")
      )
    val authored = aggregated
      .join(rIds, Seq("researcherId"), "left_semi")
      .join(wIds, Seq("workId"), "left_semi")
      .select("researcherId", "workId", "position", "mentionIds", "decisionIds", "sourceRecords")

    Result(
      authored,
      unresolved,
      malformed.unionByName(danglingResearcher).unionByName(danglingWork)
    )

  /** `mentionId -> researcherId` for every mention behind an AUTHORED edge. */
  def mentionMap(authored: DataFrame): DataFrame =
    authored.select(explode(col("mentionIds")).as("mentionId"), col("researcherId"))
