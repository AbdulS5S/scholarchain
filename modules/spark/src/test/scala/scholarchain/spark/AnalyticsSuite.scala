package scholarchain.spark

import org.apache.spark.sql.functions.*
import org.apache.spark.sql.types.*

class AnalyticsSuite extends SparkSuite:
  private val triangles = edges(
    "a" -> "b",
    "b" -> "c",
    "a" -> "c",
    "d" -> "e",
    "e" -> "f",
    "d" -> "f",
    "c" -> "d",
    "g" -> "h"
  )
  private val allNodes = nodes("a", "b", "c", "d", "e", "f", "g", "h", "i")

  private def coauthorTable(e: org.apache.spark.sql.DataFrame) =
    e.select(
      least(col("src"), col("dst")).as("researcherA"),
      greatest(col("src"), col("dst")).as("researcherB")
    ).withColumn("edgeId", concat(lit("e-"), col("researcherA"), col("researcherB")))
      .withColumn("jointPublicationCount", lit(1L))
      .withColumn(
        "supportingWorkIds",
        array(concat(lit("w-"), col("researcherA"), col("researcherB")))
      )

  test("path hops carry the supporting edge ID and works for every hop") {
    val pairs = df(strings("sourceId", "targetId"), Seq(Seq("a", "f"), Seq("a", "h")))
    val paths = GraphAlgorithms.boundedShortestPaths(triangles, pairs, 4)
    val hops = Analytics
      .pathHops(paths, coauthorTable(triangles))
      .orderBy("hop")
      .collect()
      .map(r => (r.getAs[Int]("hop"), r.getAs[String]("edgeId"), r.getSeq[String](7).toList))
      .toList
    assertEquals(
      hops,
      List((0, "e-ac", List("w-ac")), (1, "e-cd", List("w-cd")), (2, "e-df", List("w-df")))
    )
  }

  test("sampled path length: exact on a 4-node path when every node is sampled") {
    val n = nodes("a", "b", "c", "d")
    val e = edges("a" -> "b", "b" -> "c", "c" -> "d")
    val cc = GraphAlgorithms.connectedComponents(n, e).membership
    val est =
      Analytics.pathLengthEstimates(cc, e, samplesPerComponent = 10, seed = 7L, maxDepth = 5)
    val r = est.head()
    assertEquals(r.getAs[Long]("sampledSources"), 4L)
    assertEquals(r.getAs[Long]("pairsMeasured"), 12L)
    // Distances: a 1,2,3; b 1,1,2; c 2,1,1; d 3,2,1 -> mean 20/12; p90 at rank 9.9 -> 2.9.
    assertEqualsDouble(r.getAs[Double]("avgPathLength"), 20.0 / 12.0, 1e-12)
    assertEqualsDouble(r.getAs[Double]("effectiveDiameter90"), 2.9, 1e-12)
    assertEquals(r.getAs[Boolean]("depthBoundReached"), false)
    assertEquals(r.getAs[Long]("seed"), 7L)
    val cut = Analytics.pathLengthEstimates(cc, e, 10, 7L, maxDepth = 3).head()
    assertEquals(cut.getAs[Boolean]("depthBoundReached"), true)
    // Sampling 2 of 4 sources is deterministic for a fixed seed.
    val s1 = Analytics.pathLengthEstimates(cc, e, 2, 7L, 5).head().getAs[Double]("avgPathLength")
    val s2 = Analytics.pathLengthEstimates(cc, e, 2, 7L, 5).head().getAs[Double]("avgPathLength")
    assertEquals(s1, s2)
  }

  test("community summary: sizes, internal and cross edges") {
    val comm = GraphAlgorithms.labelPropagation(allNodes, triangles).membership
    val s = Analytics
      .communitySummary(comm, triangles)
      .collect()
      .map(r => r.getString(0) -> (r.getLong(1), r.getLong(2), r.getLong(3)))
      .toMap
    assertEquals(
      s,
      Map("a" -> (3L, 3L, 1L), "d" -> (3L, 3L, 1L), "g" -> (2L, 1L, 0L), "i" -> (1L, 0L, 0L))
    )
  }

  test("temporal deltas between consecutive windows, with activity flags and limitation") {
    val schema = StructType(
      Seq(
        StructField("researcherId", StringType),
        StructField("windowStart", IntegerType),
        StructField("windowEnd", IntegerType),
        StructField("distinctCoauthorCount", LongType),
        StructField("averageCoauthorsPerPaper", DoubleType),
        StructField("maximumCoauthorsOnOnePaper", LongType),
        StructField("componentId", StringType),
        StructField("componentSize", LongType),
        StructField("communityId", StringType),
        StructField("communitySize", LongType),
        StructField("participationCoefficient", DoubleType),
        StructField("crossCommunityDegree", LongType)
      )
    )
    val snaps = df(
      schema,
      Seq(
        Seq("r1", 2020, 2020, 1L, 1.0, 1L, "r1", 2L, "r1", 2L, 0.0, 0L),
        Seq("r2", 2020, 2020, 1L, 1.0, 1L, "r1", 2L, "r1", 2L, 0.0, 0L),
        Seq("r1", 2021, 2021, 3L, 2.0, 3L, "r1", 4L, "r1", 4L, 0.5, 1L),
        Seq("r9", 2022, 2022, 0L, 0.0, 0L, "r9", 1L, "r9", 1L, 0.0, 0L)
      )
    )
    val d = Analytics.temporalDeltas(snaps, Seq((2021, 2021), (2020, 2020), (2022, 2022)))
    val first = d.filter(col("fromWindowStart") === 2020)
    val r1 = first.filter(col("researcherId") === "r1").head()
    assertEquals(r1.getAs[Double]("delta_distinctCoauthorCount"), 2.0)
    assertEquals(r1.getAs[Double]("delta_componentSize"), 2.0)
    assertEquals(r1.getAs[Double]("delta_participationCoefficient"), 0.5)
    val r2 = first.filter(col("researcherId") === "r2").head()
    assertEquals((r2.getAs[Boolean]("activeFrom"), r2.getAs[Boolean]("activeTo")), (true, false))
    assertEquals(r2.getAs[Double]("delta_distinctCoauthorCount"), -1.0)
    assertEquals(d.count(), 4L) // 2020->2021: r1, r2; 2021->2022: r1, r9
    assert(r1.getAs[String]("limitation").contains("different node sets"))
    assertEquals(Analytics.temporalDeltas(snaps, Seq((2020, 2020))).count(), 0L)
  }

  test("researcher_profile sourceIds cite only works inside the window") {
    // r1 authored w-in (2021, inside window 2021-2021) and w-out (2019, outside).
    val snapshot = df(
      StructType(
        Seq(
          StructField("researcherId", StringType),
          StructField("displayName", StringType),
          StructField("publicationCount", LongType),
          StructField("distinctCoauthorCount", LongType),
          StructField("totalCoauthorOccurrences", LongType),
          StructField("averageCoauthorsPerPaper", DoubleType),
          StructField("maximumCoauthorsOnOnePaper", LongType),
          StructField("weightedDegree", LongType),
          StructField("componentSize", LongType),
          StructField("communityId", StringType),
          StructField("communitySize", LongType),
          StructField("participationCoefficient", DoubleType)
        )
      ),
      Seq(Seq("r1", "R One", 1L, 0L, 0L, 0.0, 0L, 0L, 1L, "r1", 1L, 0.0))
    )
    val authored = df(strings("researcherId", "workId"), Seq(Seq("r1", "w-in"), Seq("r1", "w-out")))
    val works = df(
      StructType(
        Seq(
          StructField("workId", StringType),
          StructField("title", StringType),
          StructField("year", IntegerType),
          StructField("venueId", StringType),
          StructField("topicIds", ArrayType(StringType)),
          StructField("sourceDatasetId", StringType),
          StructField("sourceRecordId", StringType)
        )
      ),
      Seq(
        Seq("w-in", "Inside", 2021, null, Seq.empty[String], "ds", "rec-in"),
        Seq("w-out", "Outside", 2019, null, Seq.empty[String], "ds", "rec-out")
      )
    )
    val communitySummary = df(
      StructType(
        Seq(
          StructField("communityId", StringType),
          StructField("communitySize", LongType),
          StructField("internalEdges", LongType),
          StructField("crossEdges", LongType)
        )
      ),
      Seq(Seq("r1", 1L, 0L, 0L))
    )
    val members = df(strings("id", "communityId"), Seq(Seq("r1", "r1")))
    val hops = df(
      StructType(
        Seq(
          StructField("sourceId", StringType),
          StructField("targetId", StringType),
          StructField("hop", IntegerType),
          StructField("edgeId", StringType),
          StructField("supportingWorkIds", ArrayType(StringType))
        )
      ),
      Nil
    )
    val paths = df(
      StructType(
        Seq(
          StructField("sourceId", StringType),
          StructField("targetId", StringType),
          StructField("status", StringType),
          StructField("distance", IntegerType),
          StructField("path", ArrayType(StringType))
        )
      ),
      Nil
    )
    val s = Analytics.semanticSummaries(
      snapshot,
      authored,
      communitySummary,
      members,
      hops,
      paths,
      works,
      "test-v1",
      2021,
      2021
    )
    val profile = s.filter(col("documentType") === "researcher_profile").collect()
    assertEquals(profile.length, 1)
    val sources = profile.head.getSeq[String](profile.head.fieldIndex("sourceIds")).toList
    assert(sources.contains("w-in"), sources)
    assert(!sources.contains("w-out"), sources)
    assertEquals(sources, List("w-in"))
  }
