package scholarchain.hadoop

import java.nio.charset.StandardCharsets.ISO_8859_1
import java.nio.file.{Files, Path}
import org.apache.hadoop.fs.{Path as HPath}
import org.apache.hadoop.io.compress.{BZip2Codec, CompressionCodec, GzipCodec}
import org.apache.hadoop.mapreduce.{InputSplit, Job, TaskAttemptID}
import org.apache.hadoop.mapreduce.lib.input.FileInputFormat
import org.apache.hadoop.mapreduce.task.TaskAttemptContextImpl
import scala.jdk.CollectionConverters.*

/** DblpInputFormat split planning and DblpRecordReader delivery. Needs a JVM on which Hadoop's
  * UserGroupInformation works (JDK 17); otherwise the tests are reported as skipped.
  */
class InputFormatsSuite extends munit.FunSuite:

  private def requireHadoop(): Unit =
    HadoopRuntime.check().left.foreach(msg => assume(false, msg))

  private def scratch(name: String): Path =
    val base = TestSupport.root.resolve("modules/hadoop/target/it")
    Files.createDirectories(base)
    Files.createTempDirectory(base, name + "-")

  private val records: List[String] =
    (0 until 40).toList.map(i =>
      s"""<article key="k/r$i"><author>Author $i</author><title>Title number $i about ${i * 7919 % 1000}</title><year>${1990 + i}</year></article>"""
    )
  private val doc: String = records.mkString("<dblp>\n", "\n", "\n</dblp>\n")

  private def write(dir: Path, name: String, text: String, codec: Option[CompressionCodec]): Path =
    val f = dir.resolve(name)
    val raw = Files.newOutputStream(f)
    val out = codec.fold(raw)(_.createOutputStream(raw))
    try out.write(text.getBytes(ISO_8859_1))
    finally out.close()
    f

  private def codec[C <: CompressionCodec](c: C): C =
    c match
      case cf: org.apache.hadoop.conf.Configurable =>
        cf.setConf(LocalPipeline.localConf(scratch("codec")))
      case _ => ()
    c

  private def job(file: Path, maxSplit: Long): Job =
    val j = Job.getInstance(LocalPipeline.localConf(scratch("job")))
    FileInputFormat.addInputPath(j, new HPath(file.toUri))
    FileInputFormat.setMaxInputSplitSize(j, maxSplit)
    j

  private def read(j: Job, split: InputSplit): List[(String, String)] =
    val ctx = new TaskAttemptContextImpl(j.getConfiguration, new TaskAttemptID())
    val r = new DblpInputFormat().createRecordReader(split, ctx)
    r.initialize(split, ctx)
    try
      Iterator
        .continually(r.nextKeyValue())
        .takeWhile(identity)
        .map(_ => (r.getCurrentKey.toString, r.getCurrentValue.toString))
        .toList
    finally r.close()

  private def readAll(file: Path, maxSplit: Long): (Int, List[(String, String)]) =
    val j = job(file, maxSplit)
    val splits = new DblpInputFormat().getSplits(j).asScala.toList
    (splits.size, splits.flatMap(read(j, _)))

  test("a bzip2 (splittable codec) dblp file is one split, so every record is read once") {
    requireHadoop()
    val dir = scratch("bz2")
    val f = write(dir, "dblp.xml.bz2", doc, Some(codec(new BZip2Codec())))
    assert(Files.size(f) > 64L, s"compressed size ${Files.size(f)}")
    val (n, recs) = readAll(f, 32L)
    assertEquals(n, 1)
    assertEquals(recs.map(_._2), records)
  }

  test("gzip is one split; uncompressed input with tiny splits still yields each record once") {
    requireHadoop()
    val dir = scratch("gz")
    val gz = write(dir, "dblp.xml.gz", doc, Some(codec(new GzipCodec())))
    val (ng, gzRecs) = readAll(gz, 32L)
    assertEquals((ng, gzRecs.map(_._2)), (1, records))
    val plain = write(dir, "dblp.xml", doc, None)
    val (np, plainRecs) = readAll(plain, 97L)
    assert(np > 1, s"$np splits")
    assertEquals(plainRecs.map(_._2), records)
    assertEquals(plainRecs.map(_._1), records.map(r => s"dblp.xml:${doc.indexOf(r)}"))
  }

  test("a truncated final record is delivered exactly once, prefixed, after complete records") {
    requireHadoop()
    val dir = scratch("trunc")
    val cut = """<article key="k/t"><title>Trunc"""
    val text = records.mkString("<dblp>\n", "\n", "\n") + cut
    val f = write(dir, "dblp.xml", text, None)
    for maxSplit <- List(97L, 1000L, Long.MaxValue) do
      val (_, recs) = readAll(f, maxSplit)
      assertEquals(recs.map(_._2), records :+ (Parsers.TruncatedPrefix + cut), s"split $maxSplit")
      assertEquals(recs.last._1, s"dblp.xml:${text.indexOf(cut)}")
  }
