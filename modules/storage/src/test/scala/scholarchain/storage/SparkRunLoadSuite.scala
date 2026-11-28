package scholarchain.storage

import scholarchain.core.*

import java.nio.charset.StandardCharsets.UTF_8
import scala.collection.mutable

/** Phase 14 follow-up: the JSON Lines row source, the metric and coauthor evidence copies, and the
  * loader entrypoint, over a fixture of real `CollaborationJob` sample output
  * (`src/test/resources/spark-sample`, copied byte for byte from a local[*] run over the Hadoop EMR
  * layout of `datasets/samples`; only the absolute output root in the manifests was replaced by
  * `file:///spark-sample-out`). No network and no file writes.
  */
class SparkRunLoadSuite extends munit.FunSuite:
  private val Token = "file:///spark-sample-out/"
  private val sampleRun = "run:sc:v1:58310ce7e4e5fc8451df93c7172d2896"

  /** Directory URI of the fixture on the test classpath, with a trailing `/`. */
  private val fixtureRoot: String =
    val u = getClass.getResource("/spark-sample/_load-manifests/neptune.json").toURI.toString
    u.stripSuffix("_load-manifests/neptune.json")

  /** Maps the manifests' `file:///spark-sample-out/` root to the fixture directory, so the loader
    * sees exactly the absolute URIs a real run writes, and reads through [[LocalSparkFiles]].
    */
  final class Rebased extends SparkFileReader:
    val reads = mutable.ListBuffer.empty[String]
    private val local = LocalSparkFiles()
    def read(uri: String, maxBytes: Long): Either[String, Array[Byte]] =
      reads += uri
      if uri.startsWith(Token) then local.read(fixtureRoot + uri.stripPrefix(Token), maxBytes)
      else Left(s"NOT_FOUND $uri")

  /** Files held in memory by URI (for tampered inputs). */
  final class MemFiles(files: Map[String, Array[Byte]]) extends SparkFileReader:
    def read(uri: String, maxBytes: Long): Either[String, Array[Byte]] =
      files.get(uri).toRight(s"NOT_FOUND $uri").filterOrElse(_.length <= maxBytes, "too large")

  private def fixtureBytes(rel: String): Array[Byte] =
    LocalSparkFiles().read(fixtureRoot + rel, Long.MaxValue).toOption.get

  private def fixtureFiles: Map[String, Array[Byte]] =
    val names = List("_load-manifests/neptune.json", "_load-manifests/dynamodb.json") ++
      List(
        "nodes",
        "institutions",
        "authored",
        "work_edges",
        "affiliated_with",
        "coauthor_edges",
        "metrics",
        "communities",
        "bridges",
        "path_evidence"
      ).map(t => s"jsonl/$t.jsonl")
    names.map(n => (Token + n) -> fixtureBytes(n)).toMap

  private def manifest(t: String): SparkLoadManifest =
    SparkLoadManifest.parse(String(fixtureBytes(s"_load-manifests/$t.json"), UTF_8)).toOption.get

  private def load(
      files: SparkFileReader,
      graph: InMemoryGraph,
      kv: KeyValueStore,
      objects: ObjectStore,
      limits: SparkLoadLimits = SparkLoadLimits()
  ) =
    SparkRunLoader.load(Token, files, _ => Right(graph), kv, objects, "m1", limits)

  test("real sample output: evidence copied, graph and metrics loaded, every evidenceRef resolves"):
    val files = Rebased()
    val graph = InMemoryGraph()
    val kv = InMemoryKeyValueStore()
    val objects = InMemoryObjectStore()
    val r = load(files, graph, kv, objects).fold(e => fail(e), identity)
    assertEquals(r.runId.value, sampleRun)
    assertEquals(r.outputPrefix, Token)
    assertEquals(r.error, None)
    // graph: 50 nodes + 2 institutions, 30 + 24 + 12 + 2 edges (the spark report 07 counts)
    assertEquals(
      r.graph.rowsRead,
      Map(
        "nodes" -> 50L,
        "institutions" -> 2L,
        "authored" -> 30L,
        "work_edges" -> 12L,
        "affiliated_with" -> 2L,
        "coauthor_edges" -> 24L
      )
    )
    assertEquals(r.graph.rejected, Nil)
    assertEquals(r.graph.written, 52 + 68)
    assertEquals((graph.nodeCount, graph.edgeCount), (52, 68))
    val m = r.metrics.get
    assertEquals(m.rowsRead, Map("metrics" -> 46L, "communities" -> 46L, "bridges" -> 46L))
    assertEquals(m.rejected, Nil)
    assertEquals(m.skippedTables, List("path_evidence"))
    assertEquals(m.error, None)
    // evidence: three metric tables and coauthor_edges, verbatim, then one manifest per dataset
    val hash = ObjectKeys.runHash(r.runId)
    val mp = s"graph/metrics/v1/run=$hash/"
    val cp = s"graph/coauthor_edges/v1/run=$hash/"
    assertEquals(
      r.evidence.copies.map(c => (c.key, c.rows, c.outcome)),
      List(
        (s"${mp}metrics.jsonl", 46L, PutOutcome.Written),
        (s"${mp}communities.jsonl", 46L, PutOutcome.Written),
        (s"${mp}bridges.jsonl", 46L, PutOutcome.Written),
        (s"${cp}coauthor_edges.jsonl", 24L, PutOutcome.Written)
      )
    )
    assertEquals(
      r.evidence.manifests,
      List(mp + SparkEvidence.ManifestName, cp + "evidence-manifest.json")
    )
    r.evidence.copies.foreach { c =>
      val (meta, bytes) = objects.get(c.key).get
      assertEquals(bytes.toList, fixtureBytes(s"jsonl/${c.table}.jsonl").toList, c.key)
      assertEquals(meta.runId, r.runId)
      assertEquals(meta.contentSha256, ContentHash.of(bytes))
    }
    // every stored metric record and ranking points at an object that carries its fragment
    val items = kv
      .query(Table.ArtifactRegistry, s"RUN#$sampleRun", "ARTIFACT#", 1000)
      .fold(e => fail(e), identity)
    assertEquals(items.size, m.written)
    val records = items.filter(_.sk.startsWith("ARTIFACT#metrics."))
    val ranks = items.filter(_.sk.startsWith("ARTIFACT#metric-rank."))
    assertEquals(records.size, 46)
    assert(ranks.nonEmpty)
    items.foreach { it =>
      val ref = it.attrs("evidenceRef")
      assert(ref.startsWith(mp), ref)
      val res = SparkEvidence.resolve(objects, ref).fold(e => fail(e), identity)
      assert(res.rows >= 1, ref)
    }
    // every loaded COAUTHORED_WITH edge resolves to its coauthor_edges row
    val (_, edges, _, _) = SparkOutputLoader
      .graphRows(manifest("neptune"), JsonLinesSparkRowSource(files, Token))
      .toOption
      .get
    val coRefs = edges.flatMap(_.props.get("evidenceRef")).map(_.render)
    assertEquals(coRefs.size, 24)
    coRefs.foreach { ref =>
      assertEquals(
        SparkEvidence.resolve(objects, ref).map(r => (r.keys, r.rows)),
        Right((List(s"${cp}coauthor_edges.jsonl"), 1))
      )
    }
    assert(
      SparkEvidence
        .resolve(objects, s"$mp#researcher:sc:v1:00000000000000000000000000000000")
        .left
        .exists(_.startsWith("UNRESOLVED"))
    )
    assert(SparkEvidence.resolve(objects, s"$mp#rank:notAMetric").isLeft)
    assert(SparkEvidence.resolve(objects, s"${cp}#coedge:sc:v1:missing").isLeft)
    assert(SparkEvidence.resolve(objects, "graph/metrics/v1/run=nope/#x").isLeft)
    // the loader read only manifests and JSON Lines copies inside the output prefix
    assert(files.reads.forall(_.startsWith(Token)))
    assert(files.reads.forall(u => u.endsWith(".json") || u.endsWith(".jsonl")))

  test("rerun of the same output is idempotent: evidence Unchanged, nothing new written"):
    val graph = InMemoryGraph()
    val kv = InMemoryKeyValueStore()
    val objects = InMemoryObjectStore()
    val first = load(Rebased(), graph, kv, objects).fold(e => fail(e), identity)
    val keys = objects.list("")
    val items = kv.query(Table.ArtifactRegistry, s"RUN#$sampleRun", "", 1000).toOption.get
    val again = load(Rebased(), graph, kv, objects).fold(e => fail(e), identity)
    assert(again.evidence.copies.forall(_.outcome == PutOutcome.Unchanged))
    assertEquals(again.evidence.copies.map(_.sha256), first.evidence.copies.map(_.sha256))
    assertEquals(objects.list(""), keys)
    assertEquals(kv.query(Table.ArtifactRegistry, s"RUN#$sampleRun", "", 1000).toOption.get, items)
    assertEquals(again.metrics.map(_.written), first.metrics.map(_.written))
    assertEquals(again.metrics.map(_.rejected), Some(Nil))
    assertEquals((graph.nodeCount, graph.edgeCount), (52, 68))
    // the manifest directory is accepted as the prefix too
    val viaDir = SparkRunLoader.load(
      Token + "_load-manifests/",
      Rebased(),
      _ => Right(graph),
      kv,
      objects,
      "m1"
    )
    assertEquals(viaDir.map(_.outputPrefix), Right(Token))

  test("evidence copy refuses to overwrite different bytes; nothing is loaded after a refusal"):
    val objects = InMemoryObjectStore()
    val run = RunId.parse(sampleRun).toOption.get
    val key = s"graph/metrics/v1/run=${ObjectKeys.runHash(run)}/metrics.jsonl"
    val other = "{\"x\":1}\n".getBytes(UTF_8)
    assertEquals(
      objects.putIfAbsent(ObjectMeta(key, ContentHash.of(other), run, Nil), other),
      Right(PutOutcome.Written)
    )
    val graph = InMemoryGraph()
    val kv = InMemoryKeyValueStore()
    val r = load(Rebased(), graph, kv, objects)
    assert(r.left.exists(_.startsWith(s"EVIDENCE_CONFLICT $key")), r.toString)
    assertEquals(objects.get(key).map(_._2.toList), Some(other.toList), "never overwritten")
    assertEquals(graph.nodeCount, 0)
    assertEquals(kv.query(Table.ArtifactRegistry, s"RUN#$sampleRun", "", 1000), Right(Nil))

  test("evidence copy refuses rows of another run and short copies"):
    val base = fixtureFiles
    val metricsUri = Token + "jsonl/metrics.jsonl"
    val text = String(base(metricsUri), UTF_8)
    val tampered = text.replaceFirst(sampleRun, "run:sc:v1:00000000000000000000000000000000")
    val r1 = load(
      MemFiles(base + (metricsUri -> tampered.getBytes(UTF_8))),
      InMemoryGraph(),
      InMemoryKeyValueStore(),
      InMemoryObjectStore()
    )
    assert(r1.left.exists(_.startsWith("RUN_MISMATCH metrics")), r1.toString)
    val short = text.linesIterator.drop(1).mkString("\n")
    val objects = InMemoryObjectStore()
    val r2 = load(
      MemFiles(base + (metricsUri -> short.getBytes(UTF_8))),
      InMemoryGraph(),
      InMemoryKeyValueStore(),
      objects
    )
    assert(r2.left.exists(_.startsWith("ROW_COUNT_MISMATCH metrics")), r2.toString)
    assertEquals(objects.list(""), Nil)
    val bad = load(
      MemFiles(base + (metricsUri -> Array(0xc3.toByte, 0x28.toByte))),
      InMemoryGraph(),
      InMemoryKeyValueStore(),
      InMemoryObjectStore()
    )
    assert(bad.left.exists(_.contains("not valid UTF-8")), bad.toString)

  test("JSON Lines row source refuses tables it cannot verify, and respects the row limit"):
    val src = JsonLinesSparkRowSource(Rebased(), Token)
    val t = manifest("neptune").table("nodes").get
    assertEquals(src.rows(t, 100).map(_.size), Right(50))
    def refused(tt: SparkLoadTable, max: Int, code: String) =
      val got = src.rows(tt, max)
      assert(got.left.exists(_.startsWith(code)), s"$code: $got")
    refused(t.copy(hints = t.hints - "jsonLinesPath"), 100, "NO_JSONL nodes")
    refused(t.copy(hints = t.hints - "jsonLinesRowCount"), 100, "NO_JSONL nodes")
    refused(t.copy(hints = t.hints - "jsonLinesFormat"), 100, "NO_JSONL nodes")
    refused(
      t.copy(hints = t.hints + ("jsonLinesFormat" -> ujson.Str("csv"))),
      100,
      "NO_JSONL nodes"
    )
    refused(
      t.copy(hints = t.hints + ("jsonLinesRowCount" -> ujson.Num(49))),
      100,
      "JSONL_COUNT_MISMATCH nodes"
    )
    refused(t, 49, "LOAD_LIMIT nodes")
    refused(
      t.copy(hints =
        t.hints + ("jsonLinesPath" -> ujson.Str("file:///elsewhere/jsonl/nodes.jsonl"))
      ),
      100,
      "'file:///elsewhere"
    )
    refused(
      t.copy(hints = t.hints + ("jsonLinesPath" -> ujson.Str(Token + "jsonl/../x.jsonl"))),
      100,
      s"'${Token}jsonl/../x.jsonl' has"
    )
    // a table without a copy (the s3 manifest's `components`) fails the load, never loads a subset
    val noCopy = manifest("dynamodb")
    val stripped = noCopy.copy(tables =
      noCopy.tables.map(x =>
        if x.name == "bridges" then x.copy(hints = x.hints - "jsonLinesPath") else x
      )
    )
    val r = SparkOutputLoader.loadMetrics(stripped, src, InMemoryKeyValueStore(), "m1")
    assert(r.left.exists(_.contains("NO_JSONL bridges")), r.toString)
    // the loader's row limit is applied before any read
    val files = Rebased()
    val limited = load(
      files,
      InMemoryGraph(),
      InMemoryKeyValueStore(),
      InMemoryObjectStore(),
      SparkLoadLimits(maxRowsPerTable = 45)
    )
    assert(limited.left.exists(_.startsWith("LOAD_LIMIT metrics")), limited.toString)
    assert(!files.reads.exists(_.endsWith(".jsonl")), "refused before reading any copy")
    val tiny = load(
      Rebased(),
      InMemoryGraph(),
      InMemoryKeyValueStore(),
      InMemoryObjectStore(),
      SparkLoadLimits(maxBytesPerFile = 100)
    )
    assert(tiny.left.exists(_.contains("OBJECT_TOO_LARGE")), tiny.toString)

  test("output prefix, manifest and run checks"):
    assertEquals(
      SparkUris.outputPrefix("s3://b-1/graph/spark/v1/run=x"),
      Right("s3://b-1/graph/spark/v1/run=x/")
    )
    assertEquals(
      SparkUris.outputPrefix("s3://b-1/graph/spark/v1/run=x/_load-manifests/"),
      Right("s3://b-1/graph/spark/v1/run=x/")
    )
    assert(SparkUris.outputPrefix("http://x/y").isLeft)
    assert(SparkUris.outputPrefix("s3://b-1/a/../b").isLeft)
    assert(SparkUris.outputPrefix("").isLeft)
    val base = fixtureFiles
    val nep = Token + "_load-manifests/neptune.json"
    val dyn = Token + "_load-manifests/dynamodb.json"
    def run(files: Map[String, Array[Byte]]) =
      load(MemFiles(files), InMemoryGraph(), InMemoryKeyValueStore(), InMemoryObjectStore())
    assert(run(base - dyn).left.exists(_.startsWith("manifest dynamodb: NOT_FOUND")))
    assert(run(base + (dyn -> base(nep))).left.exists(_.contains("has target 'neptune'")))
    val otherRun =
      String(base(dyn), UTF_8).replace(sampleRun, "run:sc:v1:00000000000000000000000000000000")
    assert(
      run(base + (dyn -> otherRun.getBytes(UTF_8))).left.exists(_.contains("different runIds"))
    )

  test("S3-backed Spark files: only the configured bucket, raw bytes without provenance metadata"):
    val store = InMemoryObjectStore()
    val run = RunId.parse(sampleRun).toOption.get
    val b = "{\"a\":1}\n".getBytes(UTF_8)
    store.putIfAbsent(
      ObjectMeta("graph/spark/v1/run=x/jsonl/t.jsonl", ContentHash.of(b), run, Nil),
      b
    )
    val files = ObjectStoreSparkFiles(store, "curated-bucket")
    assertEquals(
      files.read("s3://curated-bucket/graph/spark/v1/run=x/jsonl/t.jsonl", 100).map(_.toList),
      Right(b.toList)
    )
    assertEquals(
      files.read("s3a://curated-bucket/graph/spark/v1/run=x/jsonl/t.jsonl", 100).map(_.size),
      Right(b.length)
    )
    assert(
      files
        .read("s3://other-bucket/graph/spark/v1/run=x/jsonl/t.jsonl", 100)
        .left
        .exists(_.contains("configured bucket"))
    )
    assert(files.read("s3://curated-bucket/missing", 100).left.exists(_.startsWith("NOT_FOUND")))
    assert(
      files
        .read("s3://curated-bucket/graph/spark/v1/run=x/jsonl/t.jsonl", 3)
        .left
        .exists(_.startsWith("OBJECT_TOO_LARGE"))
    )
    assert(files.read("file:///x", 100).isLeft)
    assert(LocalSparkFiles().read("s3://curated-bucket/x", 100).isLeft)

  test("LocalSparkFiles refuses percent-encoded segments, so %2e%2e cannot escape the prefix"):
    val local = LocalSparkFiles()
    assert(local.read(fixtureRoot + "jsonl/nodes.jsonl", Long.MaxValue).isRight)
    // decodes to jsonl/../jsonl/nodes.jsonl, an existing file: must be refused, not read
    val escaped = fixtureRoot + "jsonl/%2e%2e/jsonl/nodes.jsonl"
    assert(local.read(escaped, Long.MaxValue).left.exists(_.contains("percent-encoding")))
    assert(local.read(fixtureRoot + "jsonl/nodes.jsonl?x", Long.MaxValue).isLeft)
    // through the row source: `within` sees literal segments only; the reader must still refuse
    val src = JsonLinesSparkRowSource(Rebased(), Token)
    val t = manifest("neptune").table("nodes").get
    val tt =
      t.copy(hints =
        t.hints + ("jsonLinesPath" -> ujson.Str(Token + "jsonl/%2e%2e/jsonl/nodes.jsonl"))
      )
    val got = src.rows(tt, 100)
    assert(got.left.exists(_.contains("percent-encoding")), got.toString)
