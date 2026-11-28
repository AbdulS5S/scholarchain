package scholarchain.storage

import scholarchain.core.*

import scala.collection.mutable

/** Phase 14: loading `modules/spark` `CollaborationJob` output through its load manifests into the
  * graph and the metric registry. Rows follow the Parquet columns Spark writes; IDs are derived
  * through the same core functions Spark calls. No network.
  */
class SparkLoadSuite extends munit.FunSuite:
  private val run = RunManifest(1, "p14", "cfg", List("snap"), 42L).runId
  private val otherRun = RunManifest(1, "p14", "cfg", List("other"), 42L).runId
  private val rv = run.value
  private val work = WorkId.fromSource("doi", "10.1/x").toOption.get
  private val m0 = MentionId.derive(work, 0)
  private val m1 = MentionId.derive(work, 1)
  private val a = ResearcherId.derive(m0)
  private val b = ResearcherId.derive(m1)
  private val (lo, hi) = if a.value < b.value then (a, b) else (b, a)
  private val venue = VenueId.derive(None, "Journal of Tests")
  private val topic = TopicId.derive(None, "graphs")
  private val inst = InstitutionId.derive(None, "Test University")
  private val pair = CanonicalPair.of(lo, hi).toOption.get
  private val edgeId = CoauthorEdgeId.derive(pair, TimeWindow(2019, 2021), "er-policy-v1").value

  private def s(v: String): ujson.Value = ujson.Str(v)
  private def n(v: Long): ujson.Value = ujson.Num(v.toDouble)
  private def d(v: Double): ujson.Value = ujson.Num(v)
  private def arr(vs: String*): ujson.Value = ujson.Arr.from(vs.map(ujson.Str(_)))
  private def row(kv: (String, ujson.Value)*): SparkRow = kv.toMap

  private def nodeRow(id: String, label: String, name: String, src: Option[String] = None) =
    row(
      "id" -> s(id),
      "label" -> s(label),
      "name" -> s(name),
      "year" -> (if label == "Work" then n(2020) else ujson.Null),
      "mentionCount" -> (if label == "Researcher" then n(1) else ujson.Null),
      "doi" -> (if label == "Work" then s("10.1/x") else ujson.Null),
      "sourceRecord" -> src.fold(ujson.Null: ujson.Value)(s),
      "runId" -> s(rv)
    )

  private val graphTables: Map[String, List[SparkRow]] = Map(
    "nodes" -> List(
      nodeRow(lo.value, "Researcher", "Ada  LOVELACE"),
      nodeRow(hi.value, "Researcher", "Bob"),
      nodeRow(work.value, "Work", "T", Some("ds/rec-1")),
      nodeRow(venue.value, "Venue", "Journal of Tests", Some("ds/rec-1")),
      nodeRow(topic.value, "Topic", "graphs", Some("ds/rec-1"))
    ),
    "institutions" -> List(
      row(
        "id" -> s(inst.value),
        "label" -> s("Institution"),
        "name" -> s("Test U"),
        "sourceMentionIds" -> arr(m0),
        "runId" -> s(rv)
      )
    ),
    "authored" -> List(lo, hi).zipWithIndex.map((r, i) =>
      row(
        "researcherId" -> s(r.value),
        "workId" -> s(work.value),
        "position" -> n(i.toLong),
        "mentionIds" -> arr(m0),
        "decisionIds" -> arr(),
        "sourceRecords" -> arr("ds/rec-1"),
        "windowStart" -> n(2019),
        "windowEnd" -> n(2021),
        "runId" -> s(rv)
      )
    ),
    "work_edges" -> List(
      row(
        "edgeType" -> s("PUBLISHED_IN"),
        "fromId" -> s(work.value),
        "toId" -> s(venue.value),
        "sourceRecord" -> s("ds/rec-1"),
        "runId" -> s(rv)
      ),
      row(
        "edgeType" -> s("HAS_TOPIC"),
        "fromId" -> s(work.value),
        "toId" -> s(topic.value),
        "sourceRecord" -> s("ds/rec-1"),
        "runId" -> s(rv)
      )
    ),
    "affiliated_with" -> List(
      row(
        "researcherId" -> s(lo.value),
        "institutionId" -> s(inst.value),
        "sourceMentionIds" -> arr(m0),
        "workIds" -> arr(work.value),
        "edgeType" -> s("AFFILIATED_WITH"),
        "runId" -> s(rv)
      )
    ),
    "coauthor_edges" -> List(
      row(
        "researcherA" -> s(lo.value),
        "researcherB" -> s(hi.value),
        "jointPublicationCount" -> n(1),
        "firstCollaborationYear" -> n(2020),
        "lastCollaborationYear" -> n(2020),
        "supportingWorkIds" -> arr(work.value),
        "sourceRecords" -> arr("ds/rec-1", "ds/rec-2"),
        "windowStart" -> n(2019),
        "windowEnd" -> n(2021),
        "policyVersion" -> s("er-policy-v1"),
        "edgeId" -> s(edgeId),
        "runId" -> s(rv)
      )
    ),
    "components" -> Nil
  )

  /** The manifest JSON shape `CollaborationJob.writeLoadManifests` writes. */
  private def manifestJson(
      target: String,
      tables: Map[String, List[SparkRow]],
      runId: String = rv,
      counts: Map[String, Long] = Map.empty
  ): String =
    ujson.write(
      ujson.Obj(
        "target" -> target,
        "runId" -> runId,
        "pipelineVersion" -> "scholarchain-spark/1",
        "note" -> "test",
        "tables" -> ujson.Arr.from(tables.toList.sortBy(_._1).map { (name, rows) =>
          ujson.Obj(
            "table" -> name,
            "path" -> s"/out/$name",
            "format" -> "parquet",
            "partitionBy" -> ujson.Arr("windowStart", "windowEnd"),
            "rowCount" -> counts.getOrElse(name, rows.size.toLong).toDouble,
            "schema" -> ujson.Obj("type" -> "struct", "fields" -> ujson.Arr()),
            "role" -> "edges"
          )
        })
      )
    )

  private def manifest(target: String, tables: Map[String, List[SparkRow]]): SparkLoadManifest =
    SparkLoadManifest.parse(manifestJson(target, tables)).fold(e => fail(e), identity)

  test("load manifest: parses the Spark shape and refuses malformed manifests"):
    val m = manifest("neptune", graphTables)
    assertEquals(m.runId, run)
    assertEquals(m.target, "neptune")
    assertEquals(m.table("coauthor_edges").map(_.rowCount), Some(1L))
    assertEquals(m.table("nodes").map(_.partitionBy), Some(List("windowStart", "windowEnd")))
    assertEquals(m.table("nodes").flatMap(_.hint("role")), Some("edges"))
    assert(!m.table("nodes").get.hints.contains("schema"), "schema is not kept as a hint")
    def bad(js: String) = assert(SparkLoadManifest.parse(js).isLeft, js)
    bad("not json")
    bad(manifestJson("redshift", graphTables))
    bad(manifestJson("neptune", graphTables, runId = "run:bogus"))
    bad(manifestJson("neptune", graphTables, counts = Map("nodes" -> -1L)))
    bad(
      ujson.write(
        ujson.Obj(
          "target" -> "neptune",
          "runId" -> rv,
          "pipelineVersion" -> "p",
          "tables" -> ujson.Arr(
            ujson.Obj("table" -> "nodes", "path" -> "p", "format" -> "parquet", "rowCount" -> 0),
            ujson.Obj("table" -> "nodes", "path" -> "p", "format" -> "parquet", "rowCount" -> 0)
          )
        )
      )
    )

  test("graph load: every Spark graph table loads; Researcher nodes get normalizedName"):
    val g = InMemoryGraph()
    val r = SparkOutputLoader
      .loadGraph(manifest("neptune", graphTables), InMemorySparkRowSource(graphTables), g)
      .fold(e => fail(e), identity)
    assertEquals(r.rejected, Nil)
    assertEquals((g.nodeCount, g.edgeCount), (6, 6))
    assertEquals(r.written, 12)
    assertEquals(r.skippedTables, List("components"), "unloaded tables are named, not ignored")
    assertEquals(r.rowsRead("nodes"), 5L)
    val dir = GraphResearcherDirectory(g)
    val got = dir.candidates(ResearcherDirectory.normalize("ada lovelace"), 10)
    assertEquals(got.map(_.map(_.researcherId)), Right(List(lo)))
    val again = SparkOutputLoader
      .loadGraph(manifest("neptune", graphTables), InMemorySparkRowSource(graphTables), g)
    assertEquals(again.map(_.rejected), Right(Nil))
    assertEquals((g.nodeCount, g.edgeCount), (6, 6), "reload is idempotent")

  test("graph load: wrong run, malformed rows and dangling edges are rejected with reasons"):
    val badNode = nodeRow(hi.value, "Researcher", "Bob") + ("runId" -> s(otherRun.value))
    val malformed = row("id" -> n(7), "label" -> s("Work"), "runId" -> s(rv))
    val tables = graphTables ++ Map(
      "nodes" -> (graphTables("nodes").filterNot(_("id") == s(hi.value)) :+ badNode :+ malformed)
    )
    val g = InMemoryGraph()
    val r = SparkOutputLoader
      .loadGraph(manifest("neptune", tables), InMemorySparkRowSource(tables), g)
      .fold(e => fail(e), identity)
    val codes = r.rejected.map(_.reasonCode)
    assert(codes.contains("RUN_MISMATCH"), codes.toString)
    assert(codes.contains("MALFORMED_ROW"), codes.toString)
    assert(codes.contains("DANGLING_ENDPOINT"), "edges to the rejected node are kept as rejects")
    assert(r.rejected.exists(_.key == s"nodes:${hi.value}"), r.rejected.toString)
    assert(r.rejected.exists(_.key == "nodes#5"), "a row without a string key gets its position")

  test("graph load: row-count mismatch and the row limit fail the load before any write"):
    val g = InMemoryGraph()
    val short = graphTables + ("nodes" -> graphTables("nodes").take(2))
    val r1 = SparkOutputLoader.loadGraph(
      manifest("neptune", graphTables),
      InMemorySparkRowSource(short),
      g
    )
    assert(r1.left.exists(_.startsWith("ROW_COUNT_MISMATCH nodes")), r1.toString)
    val r2 = SparkOutputLoader.loadGraph(
      manifest("neptune", graphTables),
      InMemorySparkRowSource(graphTables),
      g,
      SparkLoadLimits(maxRowsPerTable = 3)
    )
    assert(r2.left.exists(_.startsWith("LOAD_LIMIT nodes")), r2.toString)
    assertEquals((g.nodeCount, g.edgeCount), (0, 0))
    val r3 = SparkOutputLoader.loadGraph(
      manifest("dynamodb", graphTables),
      InMemorySparkRowSource(graphTables),
      g
    )
    assert(r3.isLeft, "a dynamodb manifest is not a graph load")

  test("graph load through NeptuneGraphLoader: CSV in S3, checkpointed, rerun skips bulk load"):
    val objects = InMemoryObjectStore()
    val kv = InMemoryKeyValueStore()
    val started = mutable.ListBuffer.empty[String]
    val bulk = new BulkFileLoader:
      def loadAndAwait(sourceUri: String): Either[String, String] =
        started += sourceUri; Right(s"load-${started.size}")
    def once() = SparkOutputLoader
      .loadGraph(
        manifest("neptune", graphTables),
        InMemorySparkRowSource(graphTables),
        aws.NeptuneGraphLoader(objects, "curated-bucket", bulk, kv, run, "collab")
      )
      .fold(e => fail(e), identity)
    val r = once()
    assertEquals(r.rejected, Nil)
    assertEquals(started.size, 2, "one node file then one edge file")
    assert(started.head.contains("-nodes-") && started(1).contains("-edges-"), started.toString)
    assert(started.forall(_.startsWith("s3://curated-bucket/graph/neptune-csv/v1/")))
    val nodesCsv = objects.list("graph/neptune-csv/").find(_.contains("-nodes-")).get
    val csv = new String(objects.get(nodesCsv).get._2, "UTF-8")
    assert(csv.contains("normalizedName"), "normalizedName is a loaded property")
    assertEquals(once().rejected, Nil)
    assertEquals(started.size, 2, "rerun of the same input is skipped by checkpoint")

  // ---------------------------------------------------------------- metrics

  private def metricRow(r: ResearcherId, pubs: Long, degree: Long, ws: Int = 2019) = row(
    "researcherId" -> s(r.value),
    "windowStart" -> n(ws.toLong),
    "windowEnd" -> n(2021),
    "publicationCount" -> n(pubs),
    "degree" -> n(degree),
    "averageCoauthorsPerPaper" -> d(1.5),
    "componentId" -> s(lo.value),
    "runId" -> s(rv),
    "stage" -> s("spark")
  )
  private def communityRow(r: ResearcherId, community: String, coreness: Long) = row(
    "id" -> s(r.value),
    "windowStart" -> n(2019),
    "windowEnd" -> n(2021),
    "communityId" -> s(community),
    "coreness" -> n(coreness),
    "runId" -> s(rv)
  )
  private val metricTables: Map[String, List[SparkRow]] = Map(
    "metrics" -> List(metricRow(lo, 3, 1), metricRow(hi, 1, 1)),
    "communities" -> List(communityRow(lo, "c1", 1), communityRow(hi, "c1", 1)),
    "bridges" -> Nil,
    "path_evidence" -> List(row("sourceId" -> s(lo.value)))
  )

  test("metric load: tables merge by researcher and window into the artifact registry"):
    val kv = InMemoryKeyValueStore()
    val r = SparkOutputLoader
      .loadMetrics(
        manifest("dynamodb", metricTables),
        InMemorySparkRowSource(metricTables),
        kv,
        "metrics.v1"
      )
      .fold(e => fail(e), identity)
    assertEquals(r.rejected, Nil)
    assertEquals(r.error, None)
    assertEquals(r.skippedTables, List("path_evidence"))
    val reader = ArtifactRegistryMetricReader(kv)
    val w = TimeWindow(2019, 2021)
    val got = reader.get(lo, run, w, "metrics.v1").fold(e => fail(e), identity).get
    assertEquals(got.values("publicationCount"), 3.0)
    assertEquals(got.values("coreness"), 1.0)
    assertEquals(got.values("averageCoauthorsPerPaper"), 1.5)
    assertEquals(got.labels, Map("componentId" -> lo.value, "communityId" -> "c1"))
    assert(got.evidenceRef.startsWith("graph/metrics/v1/"), got.evidenceRef)
    val top = reader.topK("publicationCount", run, w, "metrics.v1", 5).fold(e => fail(e), identity)
    assertEquals(top.entries.map(_.researcherId), List(lo, hi))
    // 2 records + rankings for publicationCount, degree, averageCoauthorsPerPaper, coreness
    assertEquals(r.written, 6)
    assertEquals(r.checkpoints.map(_._1), List("metrics-metrics.v1", "metric-rank-metrics.v1"))

  test("metric load: rerun is idempotent; changed input under the same run is refused"):
    val kv = InMemoryKeyValueStore()
    def load(t: Map[String, List[SparkRow]]) = SparkOutputLoader
      .loadMetrics(manifest("dynamodb", t), InMemorySparkRowSource(t), kv, "metrics.v1")
      .fold(e => fail(e), identity)
    val first = load(metricTables)
    assertEquals(first.error, None)
    val second = load(metricTables)
    assertEquals(second.error, None)
    assertEquals(second.checkpoints.map(_._2.skipped), List(1, 1), "every batch skipped")
    assertEquals(second.written, first.written)
    val changed = metricTables + ("metrics" -> List(metricRow(lo, 9, 1), metricRow(hi, 1, 1)))
    val third = load(changed)
    assert(third.error.exists(_.contains("checkpoint mismatch")), third.toString)
    assert(third.rejected.forall(_.reasonCode == "WRITE_FAILED") && third.rejected.nonEmpty)
    val kept = ArtifactRegistryMetricReader(kv)
      .get(lo, run, TimeWindow(2019, 2021), "metrics.v1")
      .toOption
      .flatten
    assertEquals(kept.map(_.values("publicationCount")), Some(3.0), "never overwritten")

  test("metric load: conflicting tables, bad IDs and wrong runs are rejected, not loaded"):
    val kv = InMemoryKeyValueStore()
    val t = metricTables ++ Map(
      "bridges" -> List(
        row(
          "id" -> s(lo.value),
          "windowStart" -> n(2019),
          "windowEnd" -> n(2021),
          "communityId" -> s("c2"),
          "runId" -> s(rv)
        ),
        row(
          "id" -> s("not-a-researcher"),
          "windowStart" -> n(2019),
          "windowEnd" -> n(2021),
          "runId" -> s(rv)
        ),
        row(
          "id" -> s(hi.value),
          "windowStart" -> n(2019),
          "windowEnd" -> n(2021),
          "runId" -> s(otherRun.value)
        )
      )
    )
    val r = SparkOutputLoader
      .loadMetrics(manifest("dynamodb", t), InMemorySparkRowSource(t), kv, "metrics.v1")
      .fold(e => fail(e), identity)
    assertEquals(
      r.rejected.map(_.reasonCode).sorted,
      List("MALFORMED_ROW", "METRIC_CONFLICT", "RUN_MISMATCH")
    )
    assertEquals(
      ArtifactRegistryMetricReader(kv).get(lo, run, TimeWindow(2019, 2021), "metrics.v1"),
      Right(None),
      "a conflicted researcher is not loaded with either value"
    )
    assert(
      ArtifactRegistryMetricReader(kv)
        .get(hi, run, TimeWindow(2019, 2021), "metrics.v1")
        .exists(_.isDefined)
    )
    assert(
      SparkOutputLoader
        .loadMetrics(manifest("dynamodb", t), InMemorySparkRowSource(t), kv, "Bad Version")
        .isLeft
    )

  test("JSON Lines rows parse with a row limit"):
    assertEquals(
      SparkRows.parseJsonLines("{\"a\":1}\n\n{\"a\":null}\n", 10),
      Right(List[SparkRow](Map("a" -> ujson.Num(1)), Map("a" -> ujson.Null)))
    )
    assert(SparkRows.parseJsonLines("[1]", 10).isLeft)
    assert(SparkRows.parseJsonLines("{}\n{}\n{}", 2).left.exists(_.startsWith("LOAD_LIMIT")))
