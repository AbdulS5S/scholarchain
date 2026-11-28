package scholarchain.services

import scholarchain.core.RunId
import scholarchain.services.AwsFakes.*
import scholarchain.storage.*
import scholarchain.storage.aws.{AwsClientSet, AwsStorageConfig}

import java.nio.charset.StandardCharsets.UTF_8
import java.nio.file.Files
import scala.collection.mutable

/** Phase 14: the `load` entrypoint. End to end over in-memory ports and a fixture of real
  * `CollaborationJob` sample output (`src/test/resources/spark-sample`, byte-identical to the
  * storage fixture of report 08a: the manifests name the root `file:///spark-sample-out/`), driving
  * [[SparkRunLoader.load]]; the AWS composition over stub SDK clients. No network.
  */
class LoaderSuite extends munit.FunSuite:
  private val Token = "file:///spark-sample-out/"
  private val sampleRun = "run:sc:v1:58310ce7e4e5fc8451df93c7172d2896"
  private val mv = "metrics.v1"

  private val fixtureRoot: String =
    getClass
      .getResource("/spark-sample/_load-manifests/neptune.json")
      .toURI
      .toString
      .stripSuffix("_load-manifests/neptune.json")

  /** Serves the manifests' `file:///spark-sample-out/` root from the fixture; `patch` rewrites
    * single files (tampered inputs).
    */
  final class Rebased(patch: Map[String, String => String] = Map.empty) extends SparkFileReader:
    private val local = LocalSparkFiles()
    def read(uri: String, maxBytes: Long): Either[String, Array[Byte]] =
      if !uri.startsWith(Token) then Left(s"NOT_FOUND $uri")
      else
        val rel = uri.stripPrefix(Token)
        local
          .read(fixtureRoot + rel, maxBytes)
          .map(b => patch.get(rel).fold(b)(f => f(String(b, UTF_8)).getBytes(UTF_8)))

  final class Stores:
    val graph = InMemoryGraph()
    val kv = InMemoryKeyValueStore()
    val objects = InMemoryObjectStore()
    var loads = 0
    def load(files: SparkFileReader, limits: SparkLoadLimits)(prefix: String) =
      loads += 1
      SparkRunLoader.load(prefix, files, _ => Right(graph), kv, objects, mv, limits)

  private def args(extra: String*): List[String] =
    List("--spark-out", Token, "--run-id", sampleRun) ++ extra

  private def run(
      st: Stores,
      files: SparkFileReader = Rebased(),
      a: List[String] = args(),
      limits: SparkLoadLimits = SparkLoadLimits()
  ): (Int, List[ujson.Value]) =
    val out = mutable.ListBuffer.empty[String]
    val parsed = LoaderMain.parseArgs(a).fold(e => fail(e), identity)
    val code = LoaderMain.run(parsed, files, limits, st.load(files, limits), out += _)
    (code, out.toList.map(ujson.read(_)))

  test("arguments are strict"):
    assert(LoaderMain.parseArgs(args()).isRight)
    val bad = List(
      Nil -> "--spark-out is required",
      List("--spark-out", Token) -> "--run-id is required",
      args("--bogus", "x") -> "unknown argument",
      args("--run-id", sampleRun) -> "given twice",
      List("--spark-out", Token, "--run-id") -> "needs a value",
      List("--spark-out", Token, "--run-id", "run-1") -> "not a run id",
      List(
        "--spark-out",
        "http://x/y/",
        "--run-id",
        sampleRun
      ) -> "unsupported Spark output prefix",
      List("--spark-out", "s3://b/a/../c/", "--run-id", sampleRun) -> "relative segment"
    )
    bad.foreach((a, want) =>
      val e = LoaderMain.parseArgs(a).left.getOrElse(fail(s"accepted $a"))
      assert(e.contains(want), s"$a: $e")
    )
    val p = LoaderMain.parseArgs(
      List("--spark-out", "s3://b/graph/spark/v1/run=x/_load-manifests", "--run-id", sampleRun)
    )
    assertEquals(p.map(_.sparkOut), Right("s3://b/graph/spark/v1/run=x/"))

  test("end to end over the sample output: loaded, reported, and idempotent on rerun"):
    val st = Stores()
    val tmp = Files.createTempDirectory("loader-report")
    val reportFile = tmp.resolve("report.jsonl")
    val (code, lines) = run(st, a = args("--report-file", reportFile.toString))
    assertEquals(code, 0, lines.toString)
    val head = lines.head
    assertEquals(head("kind").str, "load-report")
    assertEquals(head("schema").str, LoaderMain.ReportSchema)
    assertEquals(head("status").str, "SUCCEEDED")
    assertEquals(head("runId").str, sampleRun)
    assertEquals(head("error"), ujson.Null)
    val g = head("graph")
    assertEquals(g("written").num.toInt, 120)
    assertEquals(g("rejected").num.toInt, 0)
    assertEquals(
      g("rowsRead").obj.map((k, v) => k -> v.num.toLong).toMap,
      Map(
        "nodes" -> 50L,
        "institutions" -> 2L,
        "authored" -> 30L,
        "work_edges" -> 12L,
        "affiliated_with" -> 2L,
        "coauthor_edges" -> 24L
      )
    )
    val m = head("metrics")
    assertEquals(m("rejected").num.toInt, 0)
    assertEquals(m("skippedTables").arr.map(_.str).toList, List("path_evidence"))
    assertEquals(
      m("rowsRead").obj.map((k, v) => k -> v.num.toLong).toMap,
      Map("metrics" -> 46L, "communities" -> 46L, "bridges" -> 46L)
    )
    val copies = head("evidence")("copies").arr.toList
    assertEquals(copies.size, 4)
    assert(copies.forall(_("outcome").str == "Written"), copies.toString)
    assertEquals(lines.size, 1, "no rejected records on the sample")
    assertEquals((st.graph.nodeCount, st.graph.edgeCount), (52, 68))
    assertEquals(
      Files.readString(reportFile, UTF_8),
      lines.map(ujson.write(_)).mkString("", "\n", "\n")
    )
    // a SparkRunLoadReport-shaped evidence ref resolves through storage
    val keys = st.objects.list("graph/")
    assert(keys.exists(_.endsWith("evidence-manifest.json")), keys.toString)

    val (code2, lines2) = run(st)
    assertEquals(code2, 0, lines2.toString)
    val h2 = lines2.head
    assertEquals(h2("status").str, "SUCCEEDED")
    assert(h2("evidence")("copies").arr.forall(_("outcome").str == "Unchanged"), h2.toString)
    assertEquals((st.graph.nodeCount, st.graph.edgeCount), (52, 68))
    assertEquals(st.objects.list("graph/"), keys)
    Files.deleteIfExists(reportFile)
    Files.deleteIfExists(tmp)

  test("wrong expected run id: refused before anything is loaded"):
    val st = Stores()
    val other = RunId.parse("run:sc:v1:" + "1" * 32).toOption.get.value
    val (code, lines) = run(st, a = List("--spark-out", Token, "--run-id", other))
    assertEquals(code, 1)
    assertEquals(lines.size, 1)
    assertEquals(lines.head("status").str, "FAILED")
    assert(lines.head("error").str.startsWith("RUN_ID_MISMATCH"), lines.toString)
    assertEquals(st.loads, 0)
    assertEquals((st.graph.nodeCount, st.objects.list("").size), (0, 0))

  test("rejected rows are reported one per line with their reason codes"):
    val st = Stores()
    // one node row from another run: rejected RUN_MISMATCH by storage, nothing else changes
    val tamper: String => String = text =>
      val ls = text.linesIterator.toList
      (ls.head.replace(sampleRun, "run:sc:v1:" + "2" * 32) :: ls.tail).mkString("", "\n", "\n")
    val (code, lines) = run(st, files = Rebased(Map("jsonl/nodes.jsonl" -> tamper)))
    val rejected = lines.tail
    assert(rejected.nonEmpty, lines.toString)
    assert(rejected.forall(_("kind").str == "rejected"))
    assert(rejected.exists(_("reasonCode").str == "RUN_MISMATCH"), rejected.toString)
    assertEquals(
      lines.head("graph")("rejected").num.toInt,
      rejected.count(_("target").str == "neptune")
    )
    assertEquals(
      lines.head("graph")("rejectedByReason")("RUN_MISMATCH").num.toInt,
      rejected.count(_("reasonCode").str == "RUN_MISMATCH")
    )
    val status = lines.head("status").str
    assertEquals(code, if status == "SUCCEEDED" then 0 else 1)

  test("a failed load is FAILED with exit 1 and its reason"):
    val st = Stores()
    val files = new SparkFileReader:
      private val inner = Rebased()
      def read(uri: String, maxBytes: Long) =
        if uri.endsWith("_load-manifests/dynamodb.json") then Left(s"NOT_FOUND $uri")
        else inner.read(uri, maxBytes)
    val (code, lines) = run(st, files = files)
    assertEquals(code, 1)
    assertEquals(lines.head("status").str, "FAILED")
    assert(lines.head("error").str.contains("NOT_FOUND"), lines.toString)
    val (code2, lines2) = run(st, limits = SparkLoadLimits(maxRowsPerTable = 45))
    assertEquals(code2, 1)
    assert(lines2.head("error").str.contains("LOAD_LIMIT"), lines2.toString)

  // ---------------------------------------------------------------- AWS composition

  private def awsLoad(
      env: Map[String, String],
      a: List[String],
      clients: AwsStorageConfig => AwsClientSet
  ) =
    val out = mutable.ListBuffer.empty[String]
    val code = Main.load(a, env, out += _, clients)
    (code, out.toList.map(ujson.read(_)))

  test("aws loader: invalid configuration or arguments exit 2 without building clients"):
    val never: AwsStorageConfig => AwsClientSet = _ => throw new AssertionError("built")
    val s3Out = s"s3://$curated/graph/spark/v1/run=sample/"
    assertEquals(awsLoad(Map.empty, List("--spark-out", s3Out, "--run-id", sampleRun), never)._1, 2)
    val noRole = terraformEnv - "SCHOLARCHAIN_SERVICES_LOADER_NEPTUNE_LOAD_ROLE_ARN"
    assertEquals(awsLoad(noRole, List("--spark-out", s3Out, "--run-id", sampleRun), never)._1, 2)
    assertEquals(awsLoad(terraformEnv, List("--spark-out", s3Out), never)._1, 2)

  test("aws loader: AwsLoaderPorts.loadSparkRun over stub clients reads the curated bucket only"):
    val c = Clients()
    val s3Out = s"s3://$curated/graph/spark/v1/run=sample/"
    val (code, lines) =
      awsLoad(terraformEnv, List("--spark-out", s3Out, "--run-id", sampleRun), _ => c.set)
    assertEquals(code, 1)
    assertEquals(lines.head("status").str, "FAILED")
    assert(lines.head("error").str.contains("NOT_FOUND"), lines.toString)
    assertEquals(
      c.calls.all,
      List(s"s3.head $curated/graph/spark/v1/run=sample/_load-manifests/neptune.json")
    )
    assertEquals(c.calls.closed.size, 5, "clients are closed after the load")

    val c2 = Clients()
    val (code2, lines2) = awsLoad(
      terraformEnv,
      List("--spark-out", "s3://some-other-bucket/out/", "--run-id", sampleRun),
      _ => c2.set
    )
    assertEquals(code2, 1)
    assert(lines2.head("error").str.contains("not in the configured bucket"), lines2.toString)
    assertEquals(c2.calls.all, Nil)

    // the manifest is served: run id checked, then the full load starts (and fails at the
    // first JSON Lines read, which the stub does not serve)
    val c3 = Clients()
    val manifest = LocalSparkFiles()
      .read(fixtureRoot + "_load-manifests/neptune.json", Long.MaxValue)
      .toOption
      .get
    c3.s3c.objects((curated, "graph/spark/v1/run=sample/_load-manifests/neptune.json")) = manifest
    val (code3, lines3) =
      awsLoad(terraformEnv, List("--spark-out", s3Out, "--run-id", sampleRun), _ => c3.set)
    assertEquals(code3, 1)
    assert(lines3.head("error").str.contains("NOT_FOUND"), lines3.toString)
    assert(
      c3.calls.has(s"s3.head $curated/graph/spark/v1/run=sample/_load-manifests/dynamodb.json"),
      c3.calls.all.toString
    )
