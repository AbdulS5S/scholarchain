package scholarchain.spark

import org.apache.spark.sql.DataFrame
import org.apache.spark.sql.functions.*
import scholarchain.core.TimeWindow

/** Temporal weighted coauthorship edges.
  *
  * Input `pairs` follows Hadoop `PairCandidateV1`, flattened: `mentionA, mentionB, workId, year,
  * sourceDatasetId, sourceRecordId`. Mentions are mapped onto canonical researcher IDs through the
  * AUTHORED mention map; pairs are then filtered to the inclusive window `[startYear, endYear]`,
  * self-pairs created by identity resolution are rejected, pairs whose endpoints fail core
  * `ResearcherId.parse` (for example an ORCID checksum error) are rejected as `invalid_edge_id`,
  * endpoints are ordered (`a < b`, the core `CanonicalPair` rule), and duplicates are aggregated by
  * `(researcherA, researcherB)`.
  *
  * Conflict rule (shared with [[Authorship]]): a mention mapped to more than one distinct
  * researcher is a conflicting resolution. The map is collapsed to one row per mention before the
  * joins, so each pair row is accounted for exactly once; a pair row with a conflicting endpoint is
  * rejected as `conflicting_resolution` rather than fanned out.
  *
  * Shuffle boundaries: one aggregation on `mentionId`, two joins on `mentionId`, one aggregation on
  * the canonical pair.
  */
object Coauthorship:
  final case class Result(edges: DataFrame, rejected: DataFrame)

  def build(
      pairs: DataFrame,
      mentionMap: DataFrame,
      window: TimeWindow,
      policyVersion: String
  ): Result =
    val oneRowPerMention = mentionMap
      .groupBy("mentionId")
      .agg(min("researcherId").as("rMin"), max("researcherId").as("rMax"))
      .select(
        col("mentionId"),
        when(col("rMin") === col("rMax"), col("rMin")).as("researcherId"),
        (col("rMin") =!= col("rMax")).as("conflict")
      )
    val mA = oneRowPerMention.select(
      col("mentionId").as("mentionA"),
      col("researcherId").as("rA"),
      col("conflict").as("conflictA")
    )
    val mB = oneRowPerMention.select(
      col("mentionId").as("mentionB"),
      col("researcherId").as("rB"),
      col("conflict").as("conflictB")
    )
    val mapped = pairs.join(mA, Seq("mentionA"), "left").join(mB, Seq("mentionB"), "left")
    val inWindow =
      col("year").isNotNull && col("year").between(window.startYear, window.endYear)

    val reason =
      when(
        coalesce(col("conflictA"), lit(false)) || coalesce(col("conflictB"), lit(false)),
        lit(Authorship.ConflictingResolution)
      )
        .when(col("rA").isNull || col("rB").isNull, lit("unresolved_endpoint"))
        .when(col("rA") === col("rB"), lit("self_pair_after_resolution"))
        .when(
          Support
            .coauthorEdgeIdUdf(
              col("rA"),
              col("rB"),
              lit(window.startYear),
              lit(window.endYear),
              lit(policyVersion)
            )
            .isNull,
          lit("invalid_edge_id")
        )
        .when(!inWindow, lit("outside_window_or_missing_year"))
    val classified = mapped.withColumn("reasonCode", reason)
    val rejected = classified
      .filter(col("reasonCode").isNotNull)
      .select(
        "mentionA",
        "mentionB",
        "workId",
        "year",
        "sourceDatasetId",
        "sourceRecordId",
        "reasonCode"
      )
      .withColumn("windowStart", lit(window.startYear))
      .withColumn("windowEnd", lit(window.endYear))

    val edges = classified
      .filter(col("reasonCode").isNull)
      .select(
        least(col("rA"), col("rB")).as("researcherA"),
        greatest(col("rA"), col("rB")).as("researcherB"),
        col("workId"),
        col("year"),
        concat_ws("/", col("sourceDatasetId"), col("sourceRecordId")).as("sourceRecord")
      )
      .groupBy("researcherA", "researcherB")
      .agg(
        countDistinct("workId").as("jointPublicationCount"),
        min("year").as("firstCollaborationYear"),
        max("year").as("lastCollaborationYear"),
        sort_array(collect_set("workId")).as("supportingWorkIds"),
        sort_array(collect_set("sourceRecord")).as("sourceRecords")
      )
      .withColumn("windowStart", lit(window.startYear))
      .withColumn("windowEnd", lit(window.endYear))
      .withColumn("policyVersion", lit(policyVersion))
      .withColumn(
        "edgeId",
        Support.coauthorEdgeIdUdf(
          col("researcherA"),
          col("researcherB"),
          col("windowStart"),
          col("windowEnd"),
          col("policyVersion")
        )
      )
    Result(edges, rejected)
