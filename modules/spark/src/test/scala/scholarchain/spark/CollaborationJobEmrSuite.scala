package scholarchain.spark

import java.nio.file.{Files, Path}
import scholarchain.core.*

import JobFixture.*

/** EMR cluster-mode entry: strict arguments as the state machine passes them (`s3://` URIs), the
  * Hadoop EMR flat layout as input, `file://` URIs end to end, the run label, and the JSON Lines
  * copies recorded in the `neptune` and `dynamodb` load manifests.
  */
class CollaborationJobEmrSuite extends SparkSuite:
  private val smHadoop = "s3://curated-bkt/curated/hadoop/v1/run=sample-0123456789ab/"
  private val smOut = "s3://curated-bkt/graph/spark/v1/run=sample-0123456789ab/"

  test("parseArgs accepts the state-machine command line with s3 URIs") {
    val cli = CollaborationJob.parseArgs(Seq("--hadoop", smHadoop, "--out", smOut)).toOption.get
    assertEquals(cli.cfg.hadoopDir, smHadoop.stripSuffix("/"))
    assertEquals(cli.cfg.outDir, smOut.stripSuffix("/"))
    assertEquals(cli.cfg.runLabel, None)
    assert(!cli.local)
    assertEquals(cli.shufflePartitions, 8)
    // Cluster run without --checkpoint: reliable checkpoints on the cluster file system.
    assertEquals(cli.checkpointDir, Some(CollaborationJob.DefaultClusterCheckpointDir))
    val labelled = CollaborationJob
      .parseArgs(Seq("--run-label", "sample-0123456789ab", "--hadoop", smHadoop, "--out", smOut))
      .toOption
      .get
    assertEquals(labelled.cfg.runLabel, Some("sample-0123456789ab"))
    // The label never enters the config hash (so never the core RunId).
    assertEquals(labelled.cfg.canonical, cli.cfg.canonical)
    val local = CollaborationJob
      .parseArgs(Seq("--local", "--hadoop", "h", "--out", "o", "--checkpoint", "c", "--seed", "7"))
      .toOption
      .get
    assert(local.local)
    assertEquals(local.shufflePartitions, 2)
    assertEquals(local.checkpointDir, Some("c"))
    assertEquals(local.cfg.seed, 7L)
    assertEquals(
      CollaborationJob
        .parseArgs(Seq("--local", "--hadoop", "h", "--out", "o"))
        .map(_.checkpointDir),
      Right(None)
    )
  }

  test("parseArgs refuses malformed command lines with a reason") {
    val ok = Seq("--hadoop", smHadoop, "--out", smOut)
    val bad: Seq[(Seq[String], String)] = Seq(
      Seq("--out", smOut) -> "--hadoop URI is required",
      Seq("--hadoop", smHadoop) -> "--out URI is required",
      (ok :+ "--outt") -> "unknown argument",
      (ok ++ Seq("--out", smOut)) -> "duplicate flag --out",
      Seq("--hadoop", smHadoop, "--out", "--local") -> "flag --out needs a value",
      (ok ++ Seq("--run-label", "Bad_Label")) -> "--run-label must match",
      (ok ++ Seq("--start", "2021", "--end", "2020")) -> "--start must be <= --end",
      (ok ++ Seq("--path-sample", "0")) -> "--path-sample must be an integer >= 1",
      (ok ++ Seq("--seed", "x")) -> "--seed must be an integer",
      Seq("--hadoop", smHadoop, "--out", smHadoop + "spark") -> "must not be equal or contain",
      Seq("--hadoop", smHadoop, "--out", smHadoop) -> "must not be equal or contain"
    )
    bad.foreach { (args, why) =>
      val r = CollaborationJob.parseArgs(args)
      assert(r.left.exists(_.contains(why)), s"$args -> $r")
    }
    val e = intercept[IllegalArgumentException](CollaborationJob.main(Array("--hadoop", smHadoop)))
    assert(e.getMessage.contains("--out URI is required") && e.getMessage.contains("usage:"))
  }

  private def readJson(p: Path): ujson.Value = ujson.read(Files.readString(p))

  test("EMR flat layout over file:// URIs: provenance, run label and JSON Lines copies") {
    val (root, er) = fixture()
    val hadoopRun = addEmrLayout(root)
    val out = root.resolve("out")
    val cfg = CollaborationJob.Config(
      root.resolve("hadoop").toUri.toString, // file:///.../hadoop/
      Some(er.toUri.toString),
      out.toUri.toString,
      TimeWindow(2020, 2021),
      "pol",
      pathSampleSize = 5,
      pathMaxDepth = 3,
      lpaMaxIter = 20,
      pathPairs = Some(root.resolve("pairs.csv").toUri.toString),
      runLabel = Some("fx-0123456789ab")
    )
    val o = CollaborationJob.run(spark, cfg)
    // The Hadoop run identity is read from the flat layout's _run-manifest.json.
    assert(o.manifest.manifest.inputSnapshotIds.contains(s"hadoop:${hadoopRun.value}"))
    val runManifest = readJson(out.resolve("_run-manifest.json"))
    assertEquals(runManifest("inputs")("runLabel").str, "fx-0123456789ab")
    assert(!Files.exists(out.resolve("_jsonl-staging")))

    val runId = o.manifest.runId.value
    def manifest(target: String) = readJson(out.resolve(s"_load-manifests/$target.json"))
    Seq(
      "neptune" -> CollaborationJob.NeptuneTables,
      "dynamodb" -> CollaborationJob.DynamoTables
    ).foreach { (target, tables) =>
      val m = manifest(target)
      assertEquals(m("runId").str, runId)
      assertEquals(m("runLabel").str, "fx-0123456789ab")
      assertEquals(m("tables").arr.map(_("table").str).toSeq, tables, target)
      m("tables").arr.foreach { t =>
        val name = t("table").str
        val rowCount = t("rowCount").num.toLong
        assertEquals(t("jsonLinesFormat").str, "jsonl", name)
        assertEquals(t("jsonLinesRowCount").num.toLong, rowCount, name)
        assertEquals(o.counts(s"jsonl.$name"), rowCount, name)
        val path = t("jsonLinesPath").str
        assertEquals(path, CollaborationJob.jsonLinesPath(out.toUri.toString, name))
        val file = Path.of(java.net.URI.create(path))
        val lines = Files.readString(file).linesIterator.filter(_.nonEmpty).toList
        assertEquals(lines.size.toLong, rowCount, name)
        // Every line is a JSON object (what storage SparkRows.parseJsonLines accepts) carrying the
        // manifest run ID and the provenance columns.
        lines.foreach { l =>
          val row = ujson.read(l).obj
          assertEquals(row("runId").str, runId, name)
          assertEquals(row("stage").str, Support.StageName, name)
        }
        // Same rows and columns as the Parquet table (partition columns included as fields).
        val pq = spark.read.parquet(out.resolve(name).toString)
        val js = spark.read.schema(pq.schema).json(file.toString)
        def rows(d: org.apache.spark.sql.DataFrame) =
          d.select(pq.columns.toSeq.map(org.apache.spark.sql.functions.col)*)
            .collect()
            .map(_.toString)
            .sorted
            .toList
        assertEquals(rows(js), rows(pq), name)
        assertEquals(rowCount, pq.count(), name)
      }
    }
    assert(CollaborationJob.NeptuneTables.forall(n => o.counts(s"jsonl.$n") > 0))
    // Tables outside the neptune and dynamodb manifests get no JSON Lines copy.
    assert(!Files.exists(out.resolve("jsonl/semantic_summaries.jsonl")))
    assert(!manifest("s3-vectors")("tables").arr.head.obj.contains("jsonLinesPath"))

    // Determinism: a rerun into another output gives byte-identical JSON Lines files and the same
    // manifests apart from the output location.
    val out2 = root.resolve("out2")
    val o2 = CollaborationJob.run(spark, cfg.copy(outDir = out2.toUri.toString))
    assertEquals(o2.manifest.runId, o.manifest.runId)
    (CollaborationJob.NeptuneTables ++ CollaborationJob.DynamoTables).foreach { n =>
      val a = Files.readAllBytes(out.resolve(s"jsonl/$n.jsonl"))
      val b = Files.readAllBytes(out2.resolve(s"jsonl/$n.jsonl"))
      assert(java.util.Arrays.equals(a, b), n)
    }
    Seq("neptune", "dynamodb").foreach { t =>
      val a = Files.readString(out.resolve(s"_load-manifests/$t.json"))
      val b = Files.readString(out2.resolve(s"_load-manifests/$t.json"))
      assertEquals(
        b.replace(out2.toUri.toString.stripSuffix("/"), "OUT"),
        a.replace(out.toUri.toString.stripSuffix("/"), "OUT"),
        t
      )
    }
  }
