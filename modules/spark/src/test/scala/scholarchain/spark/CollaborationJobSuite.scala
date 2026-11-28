package scholarchain.spark

import java.nio.file.{Files, Path}
import scholarchain.core.*

import JobFixture.*

/** End-to-end job on [[JobFixture]] (laid out like the Hadoop output tree). */
class CollaborationJobSuite extends SparkSuite:

  test("job reads contract inputs and writes every Parquet table with expected counts") {
    val (root, er) = fixture()
    val out = root.resolve("out")
    val cfg = CollaborationJob.Config(
      root.resolve("hadoop").toString,
      Some(er.toString),
      out.toUri.toString, // a file: URI, written through the Hadoop FileSystem API
      TimeWindow(2020, 2021),
      "pol",
      pathSampleSize = 5,
      pathMaxDepth = 3,
      lpaMaxIter = 20,
      pathPairs = Some(root.resolve("pairs.csv").toString)
    )
    val o = CollaborationJob.run(spark, cfg)
    val expected = Map(
      "nodes" -> 7L, // 3 researchers, 2 works, 1 venue, 1 topic
      "work_edges" -> 2L,
      "affiliations" -> 3L,
      "institutions" -> 1L, // "Uni X"; " -- " is dropped
      "affiliated_with" -> 2L, // Alice and Bob -> Uni X
      "window_filter_counts" -> 5L, // 2020: outside+unresolved; 2021: same; full: unresolved
      "windows" -> 3L, // 2020, 2021, 2020-2021
      "authored" -> 4L,
      "coauthor_edges" -> 4L, // 2020: A-B; 2021: A-C; full: both
      "metrics" -> 7L,
      "components" -> 7L,
      "communities" -> 7L,
      "community_summary" -> 3L,
      "bridges" -> 7L,
      "path_evidence" -> 2L,
      "path_hops" -> 3L,
      "path_length_estimates" -> 1L,
      "temporal_deltas" -> 3L,
      "semantic_summaries" -> 8L,
      "rejected" -> 3L // unresolved mention + 2 unresolved endpoints, once
    )
    expected.foreach { (t, n) =>
      assert(Files.isDirectory(out.resolve(t)), t)
      assertEquals(spark.read.parquet(out.resolve(t).toString).count(), n, t)
      assertEquals(o.counts(t), n, t)
    }
    assert(Files.isDirectory(out.resolve("coauthor_edges/windowStart=2020/windowEnd=2021")))
    assert(
      Files.isDirectory(
        out.resolve("rejected/rejectStage=coauthorship/reasonCode=unresolved_endpoint")
      )
    )
    // Merged researcher takes the smaller Hadoop researcher ID and keeps the ER decision ID.
    val alice = Seq(rid(w1, 0).value, rid(w2, 0).value).min
    val a = spark.read.parquet(out.resolve("authored").toString).filter(s"researcherId = '$alice'")
    assertEquals(a.count(), 2L)
    assert(a.head().getSeq[String](a.columns.indexOf("decisionIds")).head.startsWith("erdec:v1:"))
    val manifestText = Files.readString(out.resolve("_run-manifest.json"))
    assert(manifestText.contains(o.manifest.runId.value))
    assertEquals(o.counts("input.resolutions"), 2L)
    // Star B-A-C: distances 1,1,1,1,2,2 -> mean 4/3, p90 2.0.
    val est = spark.read.parquet(out.resolve("path_length_estimates").toString).head()
    assertEqualsDouble(est.getAs[Double]("avgPathLength"), 4.0 / 3.0, 1e-12)
    assertEqualsDouble(est.getAs[Double]("effectiveDiameter90"), 2.0, 1e-12)
    val sums = spark.read.parquet(out.resolve("semantic_summaries").toString)
    assertEquals(
      sums.filter("summaryId like 'profile:sc:v1:%' and size(sourceIds) > 0").count(),
      8L
    )
    Seq(
      "_stage-metrics.json",
      "_plans/coauthor_edges.txt",
      "_load-manifests/neptune.json",
      "_load-manifests/dynamodb.json",
      "_load-manifests/s3-vectors.json",
      "_load-manifests/s3.json"
    )
      .foreach(f => assert(Files.isRegularFile(out.resolve(f)), f))
    assert(Files.readString(out.resolve("_stage-metrics.json")).contains("shuffleWriteBytes"))
    assert(Files.readString(out.resolve("_run-manifest.json")).contains("inclusionRule"))
    val ac = Seq(alice, rid(w2, 1).value).sorted
    val delta = spark.read.parquet(out.resolve("temporal_deltas").toString)
    assertEquals(
      delta.filter(s"researcherId = '${ac.head}' or researcherId = '${ac.last}'").count(),
      2L
    )
    // Determinism: a second run yields the same run ID and counts.
    // Provenance columns on every table.
    expected.keys.foreach { t =>
      val d = spark.read.parquet(out.resolve(t).toString)
      if d.count() > 0 then
        assertEquals(
          d.select("runId", "stage", "stageVersion").distinct().collect().map(_.toSeq).toList,
          List(Seq(o.manifest.runId.value, Support.StageName, Support.StageVersion)),
          t
        )
    }
    // Core node IDs for Venue, Topic and Institution.
    val ids = spark.read.parquet(out.resolve("nodes").toString)
    assertEquals(
      ids.filter("label = 'Venue'").head().getAs[String]("id"),
      VenueId.derive(None, "conf/fx").value
    )
    assertEquals(
      ids.filter("label = 'Topic'").head().getAs[String]("id"),
      TopicId.derive(None, "topic:fx").value
    )
    val inst = spark.read.parquet(out.resolve("institutions").toString).head()
    assertEquals(inst.getAs[String]("id"), InstitutionId.derive(None, "Uni X").value)
    assertEquals(
      inst.getSeq[String](inst.fieldIndex("sourceMentionIds")).toList,
      List(m(w1, 0), m(w1, 1))
    )
    assertEquals(o.counts("invariant.notConverged.2020-2021"), 0L)
    assertEquals(o.counts("converged.labelPropagation.2020-2021"), 1L)
    // Determinism: a second run yields the same run ID and identical table content.
    val out2 = root.resolve("out2")
    val o2 = CollaborationJob.run(spark, cfg.copy(outDir = out2.toUri.toString))
    assertEquals(o2.manifest.runId, o.manifest.runId)
    assertEquals(o2.counts, o.counts)
    def content(dir: Path, t: String) =
      spark.read.parquet(dir.resolve(t).toString).collect().map(_.toString).sorted.toList
    expected.keys.foreach(t => assertEquals(content(out2, t), content(out, t), t))
    // Different Hadoop input content gives a different run ID (same config).
    val (root3, er3) = fixture(title = "Other")
    val o3 = CollaborationJob.run(
      spark,
      cfg.copy(
        hadoopDir = root3.resolve("hadoop").toString,
        resolutions = Some(er3.toString),
        outDir = root3.resolve("out").toUri.toString,
        pathPairs = Some(root3.resolve("pairs.csv").toString)
      )
    )
    assertNotEquals(o3.manifest.runId, o.manifest.runId)
  }
