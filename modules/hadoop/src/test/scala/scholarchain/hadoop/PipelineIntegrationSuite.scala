package scholarchain.hadoop

import java.nio.file.{Files, Path}
import org.apache.hadoop.fs.{Path as HPath}
import scholarchain.core.*
import upickle.default.read

/** LocalJobRunner integration tests. They need a JVM on which Hadoop's UserGroupInformation works
  * (JDK 17, the EMR target); on JDK 23+ they are reported as skipped with the reason, never passed.
  */
class PipelineIntegrationSuite extends munit.FunSuite:
  override val munitTimeout = scala.concurrent.duration.Duration(10, "min")

  private def requireHadoop(): Unit =
    HadoopRuntime.check().left.foreach(msg => assume(false, msg))

  private def scratch(name: String): Path =
    val base = TestSupport.root.resolve("modules/hadoop/target/it")
    Files.createDirectories(base)
    Files.createTempDirectory(base, name + "-")

  private def dir(r: PipelineResult, stage: Stage, d: String) =
    new HPath(r.jobs.find(_.job == stage.name).get.output, d)

  test(
    "full pipeline on the committed samples: counts, accounting, provenance, run twice identical"
  ) {
    requireHadoop()
    val p = Params(reducers = 2, exportPartitions = 3)
    val (fs, a) = LocalPipeline.runOnce(TestSupport.samples, scratch("full-a"), "samples", p)
    val (_, b) = LocalPipeline.runOnce(TestSupport.samples, scratch("full-b"), "samples", p)
    assertEquals(
      a.jobs.map(_.job),
      List(
        Stages.DblpExtract,
        Stages.ExternalNormalize,
        Stages.Identifiers,
        Stages.Teams,
        Stages.Blocking,
        Stages.Candidates,
        Stages.Export
      ).map(_.name)
    )
    a.jobs.foreach(j => assertEquals(Pipeline.accountingErrors(j.counters), Nil, j.job))
    val c1 = a.jobs.head.counters
    assertEquals((c1(Ctr.Input), c1(Ctr.Accepted), c1.getOrElse(Ctr.Rejected, 0L)), (9L, 9L, 0L))
    val c2 = a.jobs(1).counters
    assertEquals((c2(Ctr.Input), c2(Ctr.Accepted)), (14L, 14L))
    val works = Pipeline.readLines(fs, dir(a, Stages.Export, "works")).map(read[WorkRecord](_))
    assertEquals(works.size, 19)
    assert(
      works.forall(w =>
        w.provenance.runId == a.manifest.runId && w.provenance.sourceRecordId.nonEmpty
      )
    )
    assertEquals(Pipeline.readLines(fs, dir(a, Stages.Export, "pairs")).size, 12)
    assertEquals(Pipeline.readLines(fs, dir(a, Stages.Export, "teams")).size, 19)
    val doi1 = Pipeline
      .readLines(fs, dir(a, Stages.Identifiers, "identifiers"))
      .map(read[IdentifierKeyV1](_))
      .find(_.key == "doi:10.5555/example.0001")
      .get
    assertEquals((doi1.distinctEntities, doi1.crossSource, doi1.conflict), (4, true, false))
    assert(a.root.contains("run=") && a.root.contains("snapshot=samples"))
    assertEquals(Pipeline.outputs(fs, a), Pipeline.outputs(fs, b))
  }

  test(
    "dblp extraction with tiny splits equals one split; malformed inputs are rejected with reasons"
  ) {
    requireHadoop()
    val samples = scratch("samples")
    List("dblp", "openalex", "crossref", "orcid").foreach(d =>
      Files.createDirectories(samples.resolve(d))
    )
    val dblp = TestSupport
      .sample("dblp/dblp-sample.xml")
      .replace(
        "</dblp>",
        "<article key=\"bad/1\"><title>&bogus;</title></article>\n<article><title>No key</title></article>\n</dblp>"
      )
    Files.write(samples.resolve("dblp/d.xml"), dblp.getBytes("ISO-8859-1"))
    Files.writeString(
      samples.resolve("openalex/o.jsonl"),
      TestSupport.sampleUtf8("openalex/openalex-works-sample.jsonl") + "{not json\n"
    )
    Files.writeString(
      samples.resolve("crossref/c.jsonl"),
      """{"message-type":"work","message":{"title":["T"]}}""" + "\n"
    )
    val p = Params(reducers = 1, exportPartitions = 1)
    val (fs, whole) = LocalPipeline.runOnce(samples, scratch("one-split"), "fixture", p)
    val conf = LocalPipeline.localConf(scratch("tmp"))
    conf.setLong("mapreduce.input.fileinputformat.split.maxsize", 97L)
    val tiny = Pipeline.run(
      conf,
      LocalPipeline.sampleInputs(samples),
      scratch("tiny-split").toUri.toString,
      "fixture",
      LocalPipeline.snapshotIds(samples),
      p
    )
    val c = whole.jobs.head.counters
    assertEquals((c(Ctr.Input), c(Ctr.Accepted), c(Ctr.Rejected)), (11L, 9L, 2L))
    assertEquals(
      Pipeline.checksum(fs, dir(tiny, Stages.DblpExtract, "works")),
      Pipeline.checksum(fs, dir(whole, Stages.DblpExtract, "works"))
    )
    assertEquals(tiny.jobs.head.counters(Ctr.Input), 11L)
    val rejects = whole.jobs
      .flatMap(j => Pipeline.readLines(fs, new HPath(j.output, Dirs.Rejects)))
      .map(read[RejectRecordV1](_))
      .map(r => (r.sourceDatasetId, r.reasonCode))
      .sorted
    assertEquals(
      rejects,
      List(
        ("crossref", Reasons.MissingKey),
        ("dblp", Reasons.MissingKey),
        ("dblp", Reasons.UnknownEntity),
        ("openalex", Reasons.MalformedJson)
      )
    )
  }

  test(
    "mappers count and reject a truncated dblp record, an untitled ORCID work and a control-char ID"
  ) {
    requireHadoop()
    val samples = scratch("repair-samples")
    List("dblp", "openalex", "crossref", "orcid").foreach(d =>
      Files.createDirectories(samples.resolve(d))
    )
    val dblp = TestSupport
      .sample("dblp/dblp-sample.xml")
      .replace("</dblp>\n", "<article key=\"t/trunc\"><title>Trunc")
    Files.write(samples.resolve("dblp/d.xml"), dblp.getBytes("ISO-8859-1"))
    val orcid = TestSupport
      .sampleUtf8("orcid/orcid-record-sample.xml")
      .replace(
        "<work:title><common:title>A Synthetic Study of Example Graphs</common:title></work:title>",
        ""
      )
    Files.writeString(samples.resolve("orcid/r.xml"), orcid)
    Files.writeString(
      samples.resolve("crossref/c.jsonl"),
      "{\"DOI\":\"10.5555/bad\\u0001id\",\"title\":[\"Bad\"]}\n" +
        "{\"DOI\":\"10.5555/good\",\"title\":[\"Good\"]}\n"
    )
    val p = Params(reducers = 2, exportPartitions = 1)
    val (fs, r) = LocalPipeline.runOnce(samples, scratch("repair-out"), "repair", p)
    r.jobs.foreach(j => assertEquals(Pipeline.accountingErrors(j.counters), Nil, j.job))
    def g(c: Map[String, Long], k: String) = c.getOrElse(k, 0L)
    val c1 = r.jobs.head.counters
    assertEquals(
      List(Ctr.Input, Ctr.Accepted, Ctr.Rejected, Ctr.reason(Reasons.TruncatedRecord))
        .map(g(c1, _)),
      List(10L, 9L, 1L, 1L)
    )
    val c2 = r.jobs(1).counters
    assertEquals(
      List(
        Ctr.Input,
        Ctr.Accepted,
        Ctr.Rejected,
        Ctr.PartRejected,
        Ctr.reason(Reasons.MissingTitle),
        Ctr.reason(Reasons.InvalidIdentifier)
      ).map(g(c2, _)),
      List(3L, 2L, 1L, 1L, 1L, 1L)
    )
    val rejects = r.jobs
      .take(2)
      .flatMap(j => Pipeline.readLines(fs, new HPath(j.output, Dirs.Rejects)))
      .map(read[RejectRecordV1](_))
      .map(x => (x.sourceDatasetId, x.reasonCode, x.sourceRecordId))
      .sorted
    assertEquals(
      rejects.map(x => (x._1, x._2)),
      List(
        ("crossref", Reasons.InvalidIdentifier),
        ("dblp", Reasons.TruncatedRecord),
        ("orcid", Reasons.MissingTitle)
      )
    )
    assertEquals(rejects.head._3, "10.5555/bad\u0001id")
    assertEquals(rejects(1)._3, s"dblp@d.xml:${dblp.indexOf("<article key=\"t/trunc\"")}")
  }

  test(
    "dblp top-level non-record elements (<data>, <person>, unknown) are rejected as unsupported_record_type and counted"
  ) {
    requireHadoop()
    val samples = scratch("foreign-samples")
    List("dblp", "openalex", "crossref", "orcid").foreach(d =>
      Files.createDirectories(samples.resolve(d))
    )
    val big = "x" * 20000
    val dblp =
      "<?xml version=\"1.0\" encoding=\"ISO-8859-1\"?>\n<dblp>\n" +
        "<article key=\"f/a1\"><author>A One</author><title>First.</title><year>2020</year></article>\n" +
        "<data mdate=\"2024-01-01\" key=\"data/10/1\"><author>D Ata</author><title>A dataset.</title><note>" +
        big + "</note></data>\n" +
        "<person key=\"homepages/p/1\"><author>P Erson</author></person>\n" +
        "<mystery><title>No key here</title></mystery>\n" +
        "<inproceedings key=\"f/i1\"><author>B Two</author><title>Second.</title><booktitle>C</booktitle></inproceedings>\n" +
        "</dblp>\n"
    Files.write(samples.resolve("dblp/d.xml"), dblp.getBytes("ISO-8859-1"))
    val p = Params(reducers = 1, exportPartitions = 1)
    val (fs, whole) = LocalPipeline.runOnce(samples, scratch("foreign-one"), "foreign", p)
    val conf = LocalPipeline.localConf(scratch("foreign-tmp"))
    conf.setLong("mapreduce.input.fileinputformat.split.maxsize", 61L)
    val tiny = Pipeline.run(
      conf,
      LocalPipeline.sampleInputs(samples),
      scratch("foreign-tiny").toUri.toString,
      "foreign",
      LocalPipeline.snapshotIds(samples),
      p
    )
    def g(c: Map[String, Long], k: String) = c.getOrElse(k, 0L)
    for r <- List(whole, tiny) do
      val c = r.jobs.head.counters
      assertEquals(Pipeline.accountingErrors(c), Nil)
      assertEquals(
        List(Ctr.Input, Ctr.Accepted, Ctr.Rejected, Ctr.reason(Reasons.UnsupportedType))
          .map(g(c, _)),
        List(5L, 2L, 3L, 3L)
      )
    def rejects(r: PipelineResult) =
      Pipeline
        .readLines(fs, dir(r, Stages.DblpExtract, Dirs.Rejects))
        .map(read[RejectRecordV1](_))
        .sortBy(_.sourceRecordId)
    val rs = rejects(whole)
    val mysteryId = s"dblp@d.xml:${dblp.indexOf("<mystery>")}"
    assertEquals(
      rs.map(x => (x.reasonCode, x.sourceRecordId)),
      List(
        (Reasons.UnsupportedType, "data/10/1"),
        (Reasons.UnsupportedType, mysteryId),
        (Reasons.UnsupportedType, "homepages/p/1")
      ).sortBy(_._2)
    )
    assert(rs.forall(x => x.sourceDatasetId == "dblp"))
    assert(
      rs.forall(x =>
        x.provenance == Prov.of("dblp", x.sourceRecordId, Stages.DblpExtract, whole.manifest.runId)
      )
    )
    assertEquals(
      rs.map(_.detail).sorted,
      List(
        "top-level element <data> is not a supported record type",
        "top-level element <mystery> is not a supported record type",
        "top-level element <person> is not a supported record type"
      )
    )
    val dataReject = rs.find(_.sourceRecordId == "data/10/1").get
    assert(dataReject.excerpt.startsWith("<data mdate="), dataReject.excerpt)
    assert(dataReject.excerpt.length <= Rejects.MaxExcerpt)
    assertEquals(
      rejects(tiny).map(x => (x.reasonCode, x.sourceRecordId, x.detail, x.excerpt)),
      rs.map(x => (x.reasonCode, x.sourceRecordId, x.detail, x.excerpt))
    )
    assertEquals(
      Pipeline.checksum(fs, dir(tiny, Stages.DblpExtract, "works")),
      Pipeline.checksum(fs, dir(whole, Stages.DblpExtract, "works"))
    )
  }
