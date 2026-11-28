package scholarchain.hadoop

import java.io.{ByteArrayOutputStream, PrintStream}
import java.nio.file.{Files, Path, StandardCopyOption}
import org.apache.hadoop.conf.Configuration
import org.apache.hadoop.fs.{Path as HPath}
import scala.jdk.CollectionConverters.*
import scholarchain.core.*
import upickle.default.read

/** EMR entrypoint: argument contract (pure) and end-to-end runs over `file://` URIs with the
  * LocalJobRunner. Hadoop-dependent tests are skipped with the reason on JDK 23+, never passed.
  */
class EmrPipelineSuite extends munit.FunSuite:
  override val munitTimeout = scala.concurrent.duration.Duration(15, "min")

  private def requireHadoop(): Unit =
    HadoopRuntime.check().left.foreach(msg => assume(false, msg))

  private def scratch(name: String): Path =
    val base = TestSupport.root.resolve("modules/hadoop/target/it")
    Files.createDirectories(base)
    Files.createTempDirectory(base, name + "-")

  /** Cluster-like configuration: only the local job runner and a scratch dir; `fs.defaultFS` is
    * left at Hadoop's default, as on a cluster where it comes from core-site.xml.
    */
  private def conf(tmp: Path): Configuration =
    val c = new Configuration()
    c.set("mapreduce.framework.name", "local")
    c.set("hadoop.tmp.dir", tmp.toAbsolutePath.toString)
    c

  private def uri(p: Path): String = p.toUri.toString.stripSuffix("/")

  private def exec(c: Configuration, args: String*): (Int, String, String) =
    val (o, e) = (new ByteArrayOutputStream(), new ByteArrayOutputStream())
    val code =
      EmrPipeline.execute(c, args.toArray, new PrintStream(o, true), new PrintStream(e, true))
    (code, o.toString("UTF-8"), e.toString("UTF-8"))

  private val base =
    List("--input", "s3://raw-bucket/raw/x", "--out", "s3://cur/curated/hadoop/v1/run=a-1")

  test("arguments: s3 and file URIs, params, run label") {
    val a = EmrPipeline.parse(base ++ List("--run-label", "a-1", "--reducers", "8"))
    assertEquals(
      a.map(x => (x.input, x.out, x.runLabel, x.params)),
      Right(
        (
          "s3://raw-bucket/raw/x",
          "s3://cur/curated/hadoop/v1/run=a-1",
          "a-1",
          Params(reducers = 8)
        )
      )
    )
    val f = EmrPipeline.parse(
      List("--input", "file:///tmp/in/", "--out", "file:///tmp/out", "--run-label", "l")
    )
    assertEquals(f.map(x => (x.input, x.params)), Right(("file:///tmp/in", Params())))
  }

  test("arguments: every malformed command line is refused with a reason") {
    def err(xs: String*) = EmrPipeline.parse(xs.toList).left.toOption.getOrElse("accepted")
    val label = List("--run-label", "l")
    assert(err().contains("--input"))
    assert(err((base.take(2) ++ label)*).contains("--out URI is required"))
    assert(err(base*).contains("--run-label"))
    assert(err((base ++ List("--run-label", "Bad_Label"))*).contains("must match"))
    assert(err((base ++ label ++ List("--bogus", "1"))*).contains("unknown argument: --bogus"))
    assert(err((base ++ label ++ List("--input", "s3://b/c"))*).contains("duplicate"))
    assert(err((base ++ label ++ List("--reducers", "0"))*).contains("positive"))
    assert(err((base ++ List("--run-label"))*).contains("needs a value"))
    assert(
      err("--input", "raw/x", "--out", "s3://c/o", "--run-label", "l").contains("absolute URI")
    )
    assert(err("--input", "s3:///x", "--out", "s3://c/o", "--run-label", "l").contains("bucket"))
    assert(err("--input", "s3://b", "--out", "s3://c/o", "--run-label", "l").contains("below"))
    assert(
      err("--input", "s3://b/in", "--out", "s3://b/in/out", "--run-label", "l")
        .contains("must not contain")
    )
    assert(
      err("--input", "http://b/in", "--out", "s3://c/o", "--run-label", "l").contains("scheme")
    )
  }

  test("bad arguments exit 2 with usage before touching any file system") {
    val (code, _, e) = exec(new Configuration(), "--input", "s3://b/in")
    assertEquals(code, EmrPipeline.ExitUsage)
    assert(e.contains("--out URI is required") && e.contains("usage: EmrPipeline"), e)
  }

  test("input listing and streaming snapshot ids match LocalPipeline (including bytes >= 0x80)") {
    requireHadoop()
    val in = scratch("snap-in")
    LocalPipeline.files(TestSupport.samples.resolve("dblp"), ".xml").foreach { f =>
      Files.createDirectories(in.resolve("dblp"))
      Files.copy(f, in.resolve("dblp").resolve(f.getFileName))
    }
    Files.write(in.resolve("dblp/z-high.xml"), (0 until 256).map(_.toByte).toArray)
    Files.createDirectories(in.resolve("openalex/nested/_tmp"))
    Files.writeString(in.resolve("openalex/nested/a.jsonl"), "{}\n")
    Files.writeString(in.resolve("openalex/nested/_tmp/skip.jsonl"), "{}\n")
    Files.writeString(in.resolve("openalex/b.jsonl.gz"), "x")
    Files.writeString(in.resolve("openalex/c.txt"), "x")
    Files.writeString(in.resolve("openalex/.hidden.jsonl"), "x")
    val c = conf(scratch("snap-tmp"))
    val listed = EmrPipeline.listInputs(c, uri(in))
    assertEquals(
      listed.map((d, fs) => d -> fs.map(_._1.getName)),
      List(
        "dblp" -> List("dblp-sample.xml", "z-high.xml"),
        "openalex" -> List("b.jsonl.gz", "a.jsonl"),
        "crossref" -> Nil,
        "orcid" -> Nil
      )
    )
    val dblpOnly = listed.take(1)
    assertEquals(
      EmrPipeline.snapshotIds(c, dblpOnly),
      LocalPipeline.snapshotIds(in).filter(_.startsWith("dblp:"))
    )
    val samples = EmrPipeline.listInputs(c, uri(TestSupport.samples))
    assertEquals(
      EmrPipeline.snapshotIds(c, samples),
      LocalPipeline.snapshotIds(TestSupport.samples)
    )
  }

  test(
    "end to end over file:// URIs: same bytes as LocalPipeline, deterministic, run record, refusals"
  ) {
    requireHadoop()
    val c = conf(scratch("e2e-tmp"))
    val outA = scratch("e2e-a").resolve("run=label-a")
    val outB = scratch("e2e-b").resolve("run=label-b")
    val in = uri(TestSupport.samples)
    val (codeA, stdout, errA) =
      exec(c, "--input", in, "--out", uri(outA), "--run-label", "label-a")
    assertEquals(codeA, EmrPipeline.ExitOk, errA)
    assert(stdout.contains("run label: label-a"), stdout)
    val (codeB, _, errB) = exec(c, "--input", in, "--out", uri(outB), "--run-label", "label-b")
    assertEquals(codeB, EmrPipeline.ExitOk, errB)

    val fs = new HPath(uri(outA)).getFileSystem(c)
    def result(out: Path) =
      read[PipelineResult](Pipeline.readText(fs, new HPath(uri(out), "_pipeline.json")))
    val (a, b) = (result(outA), result(outB))
    val (lfs, local) =
      LocalPipeline.runOnce(TestSupport.samples, scratch("e2e-local"), "samples", Params())

    // Flat layout: --out is the run root Spark reads with --hadoop.
    List(
      "_run-manifest.json",
      "graph-export-v1/works",
      "graph-export-v1/mentions",
      "teams-v1/authorships"
    )
      .foreach(rel => assert(Files.exists(outA.resolve(rel)), rel))
    assertEquals(
      new HPath(a.root).toUri.getPath.stripSuffix("/"),
      outA.toUri.getPath.stripSuffix("/")
    )
    assertEquals(a.manifest, local.manifest)
    val outsA = Pipeline.outputs(fs, a)
    assert(outsA.nonEmpty)
    assertEquals(outsA, Pipeline.outputs(lfs, local))
    assertEquals(outsA, Pipeline.outputs(fs, b))
    a.jobs.foreach(j => assertEquals(Pipeline.accountingErrors(j.counters), Nil, j.job))
    assertEquals(a.jobs.map(j => j.job -> j.counters), local.jobs.map(j => j.job -> j.counters))
    val works = Pipeline.readLines(fs, new HPath(uri(outA.resolve("graph-export-v1/works"))))
    assert(
      works
        .map(read[WorkRecord](_))
        .forall(w =>
          w.provenance.runId == local.manifest.runId && w.provenance.sourceRecordId.nonEmpty
        )
    )

    val rec = read[EmrPipeline.RunRecord](Files.readString(outA.resolve(EmrPipeline.RunRecordFile)))
    assertEquals(
      (rec.schema, rec.runLabel, rec.runId, rec.input, rec.out),
      (EmrPipeline.RunRecordSchema, "label-a", local.manifest.runId, in, uri(outA))
    )
    assertEquals(rec.snapshotIds, LocalPipeline.snapshotIds(TestSupport.samples))
    assertEquals(rec.inputFiles.map(_.dataset), List("dblp", "openalex", "crossref", "orcid"))
    assertEquals(rec.jobs.map(_.job), a.jobs.map(_.job))

    // A non-empty output path is refused and left untouched.
    val before = Files.walk(outA).iterator().asScala.map(_.toString).toList.sorted
    val (again, _, e3) = exec(c, "--input", in, "--out", uri(outA), "--run-label", "label-a")
    assertEquals(again, EmrPipeline.ExitOutputNotEmpty)
    assert(e3.contains("is not empty"), e3)
    assertEquals(Files.walk(outA).iterator().asScala.map(_.toString).toList.sorted, before)
    val file = scratch("e2e-file").resolve("f")
    Files.writeString(file, "x")
    assertEquals(
      exec(c, "--input", in, "--out", uri(file), "--run-label", "l")._1,
      EmrPipeline.ExitOutputNotEmpty
    )
    val empty = scratch("e2e-empty-in")
    val (none, _, e4) = exec(
      c,
      "--input",
      uri(empty),
      "--out",
      uri(scratch("e2e-n").resolve("o")),
      "--run-label",
      "l"
    )
    assertEquals(none, EmrPipeline.ExitNoInput)
    assert(e4.contains("no input files"), e4)
  }

  test("entrypoint writes rejected records with reason codes and keeps counters balanced") {
    requireHadoop()
    val in = scratch("rej-in")
    List("dblp", "openalex", "crossref", "orcid").foreach { d =>
      Files.createDirectories(in.resolve(d))
      Files
        .list(TestSupport.samples.resolve(d))
        .iterator()
        .asScala
        .foreach(f =>
          Files.copy(f, in.resolve(d).resolve(f.getFileName), StandardCopyOption.REPLACE_EXISTING)
        )
    }
    Files.writeString(
      in.resolve("openalex/openalex-works-sample.jsonl"),
      TestSupport.sampleUtf8("openalex/openalex-works-sample.jsonl") + "{not json\n"
    )
    val c = conf(scratch("rej-tmp"))
    val out = scratch("rej-out").resolve("o")
    val (code, _, e) = exec(c, "--input", uri(in), "--out", uri(out), "--run-label", "rej")
    assertEquals(code, EmrPipeline.ExitOk, e)
    val fs = new HPath(uri(out)).getFileSystem(c)
    val r = read[PipelineResult](Pipeline.readText(fs, new HPath(uri(out), "_pipeline.json")))
    r.jobs.foreach(j => assertEquals(Pipeline.accountingErrors(j.counters), Nil, j.job))
    val ext = r.jobs.find(_.job == Stages.ExternalNormalize.name).get
    assertEquals(ext.counters(Ctr.Input), ext.counters(Ctr.Accepted) + ext.counters(Ctr.Rejected))
    assertEquals(ext.counters(Ctr.Rejected), 1L)
    val rejects = Pipeline
      .readLines(fs, new HPath(ext.output, Dirs.Rejects))
      .map(read[RejectRecordV1](_))
    assertEquals(
      rejects.map(x => (x.sourceDatasetId, x.reasonCode)),
      List(("openalex", Reasons.MalformedJson))
    )
    assert(rejects.forall(x => x.sourceRecordId.nonEmpty && x.provenance.runId == r.manifest.runId))
  }
