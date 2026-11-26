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
  * Conflict rule (shared with [[Coauthorship]]): a mention with accepted `match` links to more than
  * one distinct researcher is a conflicting resolution. It is withheld from AUTHORED and recorded
  * once in `violations` with reason `conflicting_resolution`, keeping every candidate researcher
  * and every decision ID so the conflict is explainable. Nothing is chosen silently.
  *
  * `violations` columns: `mentionId, workId, researcherId` (null for conflicts),
  * `candidateResearcherIds` and `decisionIds` (sorted arrays), `reasonCode`. Each violating mention
  * appears exactly once, so `authored mentions + unresolved + violations = mentions`.
  *
  * Shuffle boundaries: one aggregation on `mentionId` (conflict detection), one join on
  * `mentionId`, one aggregation on `(researcherId, workId)`, and two semi/anti joins for endpoint
  * validation.
  */
object Authorship:

  /** Reason code for a mention resolved to more than one researcher (see the conflict rule). */
  val ConflictingResolution: String = "conflicting_resolution"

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
    val perMention = accepted
      .groupBy("mentionId")
      .agg(
        countDistinct("researcherId").as("candidateCount"),
        sort_array(collect_set("researcherId")).as("candidateResearcherIds"),
        sort_array(collect_set("decisionId")).as("decisionIds")
      )
    val conflictIds = perMention.filter(col("candidateCount") > 1).select("mentionId")
    val conflicting = mentions
      .join(perMention.filter(col("candidateCount") > 1), Seq("mentionId"), "inner")
      .select(
        col("mentionId"),
        col("workId"),
        lit(null).cast("string").as("researcherId"),
        col("candidateResearcherIds"),
        col("decisionIds"),
        lit(Authorship.ConflictingResolution).as("reasonCode")
      )
    val joined = mentions
      .join(conflictIds, Seq("mentionId"), "left_anti")
      .join(accepted, Seq("mentionId"), "left")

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
        array(col("researcherId")).as("candidateResearcherIds"),
        array(col("decisionId")).as("decisionIds"),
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
        array(col("researcherId")).as("candidateResearcherIds"),
        col("decisionIds"),
        lit("dangling_researcher").as("reasonCode")
      )
    val danglingWork = aggregated
      .join(wIds, Seq("workId"), "left_anti")
      .select(
        explode(col("mentionIds")).as("mentionId"),
        col("workId"),
        col("researcherId"),
        array(col("researcherId")).as("candidateResearcherIds"),
        col("decisionIds"),
        lit("dangling_work").as("reasonCode")
      )
    val authored = aggregated
      .join(rIds, Seq("researcherId"), "left_semi")
      .join(wIds, Seq("workId"), "left_semi")
      .select("researcherId", "workId", "position", "mentionIds", "decisionIds", "sourceRecords")

    Result(
      authored,
      unresolved,
      conflicting
        .unionByName(malformed)
        .unionByName(danglingResearcher)
        .unionByName(danglingWork)
    )

  /** `mentionId -> researcherId` for every mention behind an AUTHORED edge. */
  def mentionMap(authored: DataFrame): DataFrame =
    authored.select(explode(col("mentionIds")).as("mentionId"), col("researcherId"))
