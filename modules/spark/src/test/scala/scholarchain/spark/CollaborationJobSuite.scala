package scholarchain.spark

import java.nio.charset.StandardCharsets
import java.nio.file.{Files, Path}
import scholarchain.core.*
import scholarchain.er.model.Kinds
import scholarchain.er.resolve.{ResolutionV1, Resolver}
import upickle.default.*

/** End-to-end job on a fixture laid out like the Hadoop output tree, written with the real core and
  * entity-resolution codecs.
  *
  * W1 (2020): alice#0, bob#1. W2 (2021): alice2#0, carol#1, unresolved#2 (no authorship record).
  * ER: alice#0 ~ alice2#0 match (merged); bob ~ carol non_match (not merged).
  */
class CollaborationJobSuite extends SparkSuite:
  private val runId = RunManifest(1, "fixture", "h", List("s"), 0L).runId
  private def p(rec: String) = Provenance("fixture", rec, "hadoop.teams", "1", runId)
  private val w1 = WorkId.fromSource("dblp", "fx/w1").toOption.get
  private val w2 = WorkId.fromSource("dblp", "fx/w2").toOption.get
  private def m(w: WorkId, i: Int) = MentionId.derive(w, i)
  private def rid(w: WorkId, i: Int) = ResearcherId.derive(m(w, i))

  private def writeLines(dir: Path, lines: Seq[String]): Unit =
    Files.createDirectories(dir)
    val _ = Files.writeString(
      dir.resolve("part-r-00000"),
      lines.mkString("", "\n", "\n"),
      StandardCharsets.UTF_8
    )

  private val aliceId = Seq(rid(w1, 0).value, rid(w2, 0).value).min
  private val affiliation =
    Map((w1, 0) -> "Uni X", (w1, 1) -> "Uni X", (w2, 1) -> " -- ") // " -- " is blank: no ID

  private def fixture(title: String = "Title"): (Path, Path) =
    val root = Files.createTempDirectory("sc-spark-job")
    val h = root.resolve("hadoop")
    val names = Map(
      (w1, 0) -> "Alice",
      (w1, 1) -> "Bob",
      (w2, 0) -> "A. Alice",
      (w2, 1) -> "Carol",
      (w2, 2) -> "Dan"
    )
    writeLines(
      h.resolve("graph-export-v1/works"),
      Seq(w1 -> 2020, w2 -> 2021).map((w, y) =>
        write(
          WorkRecord(
            1,
            w,
            s"$title ${w.value}",
            Some(y),
            Option.when(w == w1)("conf/fx"),
            None,
            SourceType.Dblp,
            if w == w1 then List("topic:fx") else Nil,
            p(w.value)
          )
        )
      )
    )
    writeLines(
      h.resolve("graph-export-v1/mentions"),
      names.toSeq.sortBy(_._2).map { case ((w, i), n) =>
        write(
          AuthorMention(
            1,
            m(w, i),
            w,
            i,
            n,
            None,
            affiliation.get((w, i)),
            p(w.value)
          )
        )
      }
    )
    writeLines(
      h.resolve("teams-v1/authorships"),
      names.keys.toSeq
        .filterNot(_ == (w2, 2))
        .sortBy(_._2)
        .map((w, i) => write(AuthorshipRecord(1, w, rid(w, i), m(w, i), i, p(w.value))))
    )
    val pairs = Seq((w1, 2020, 0, 1), (w2, 2021, 0, 1), (w2, 2021, 0, 2), (w2, 2021, 1, 2))
    writeLines(
      h.resolve("graph-export-v1/pairs"),
      pairs.map((w, y, a, b) =>
        write(
          PairCandidateV1(
            1,
            CoauthorPairCandidate(1, rid(w, a), rid(w, b), w, Some(y), p(w.value)),
            m(w, a),
            m(w, b),
            a,
            b
          )
        )
      )
    )
    def resolution(l: String, r: String, outcome: MatchOutcome) =
      val cand = CandidateId.derive(Kinds.Researcher, l, r)
      ResolutionV1(
        1,
        Resolver.Format,
        "fixture",
        "exact-id",
        cand,
        Kinds.Researcher,
        Nil,
        l,
        r,
        MatchDecision(
          1,
          Resolver.decisionId(cand, "pol", runId),
          l,
          r,
          Nil,
          1.0,
          0.9,
          "pol",
          outcome,
          p(cand)
        ),
        1.0,
        0.9,
        0.1,
        "fv",
        Nil,
        "ufv",
        Nil,
        Nil,
        Nil,
        None,
        None,
        Nil
      )
    val er = root.resolve("er")
    writeLines(
      er,
      Seq(
        write(resolution(m(w1, 0), m(w2, 0), MatchOutcome.Match)),
        write(resolution(m(w1, 1), m(w2, 1), MatchOutcome.NonMatch))
      )
    )
    // Benchmark path pairs: Alice-Bob (1 hop) and Bob-Carol (2 hops via Alice).
    val _ = Files.writeString(
      root.resolve("pairs.csv"),
      s"sourceId,targetId\n$aliceId,${rid(w1, 1).value}\n${rid(w1, 1).value},${rid(w2, 1).value}\n",
      StandardCharsets.UTF_8
    )
    (root, er)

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
