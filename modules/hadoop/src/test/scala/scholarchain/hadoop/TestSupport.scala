package scholarchain.hadoop

import java.nio.file.{Files, Path}
import scala.collection.mutable
import scholarchain.core.*

object TestSupport:
  lazy val root: Path = LocalPipeline.repoRoot()
  lazy val samples: Path = root.resolve("datasets/samples")
  def sample(rel: String): String =
    new String(Files.readAllBytes(samples.resolve(rel)), "ISO-8859-1")
  def sampleUtf8(rel: String): String = Files.readString(samples.resolve(rel))

  val runId: RunId =
    RunManifest(SchemaVersions.V1, "test", "cfg", List("test:snapshot"), 0L).runId

  def ctx(dataset: String, stage: Stage = Stages.ExternalNormalize): ParseCtx =
    ParseCtx(dataset, stage, runId, s"$dataset@test:0")

  /** In-memory sink recording writes per directory and counters. */
  final class MemSink extends Sink:
    val out: mutable.LinkedHashMap[String, mutable.ListBuffer[String]] = mutable.LinkedHashMap.empty
    val counters: mutable.Map[String, Long] = mutable.Map.empty
    def write(dir: String, json: String): Unit =
      out.getOrElseUpdate(dir, mutable.ListBuffer.empty) += json
    def count(name: String, n: Long): Unit = counters(name) = counters.getOrElse(name, 0L) + n
    def lines(dir: String): List[String] = out.get(dir).fold(Nil)(_.toList)
    def c(name: String): Long = counters.getOrElse(name, 0L)
    def balanced: Boolean =
      c(Ctr.ReduceIn) == c(Ctr.ReduceOut) + c(Ctr.ReduceRejected) + c(Ctr.ReduceMerged)

  def mention(workId: WorkId, pos: Int, name: String, orcid: Option[String] = None): AuthorMention =
    AuthorMention(
      SchemaVersions.V1,
      Mentions.id(workId, pos),
      workId,
      pos,
      name,
      orcid,
      None,
      Prov.of("test", workId.value, Stages.DblpExtract, runId)
    )

  def work(key: String, title: String = "A Title", year: Option[Int] = Some(2024)): WorkRecord =
    val id = WorkId.fromSource("dblp", key).toOption.get
    WorkRecord(
      SchemaVersions.V1,
      id,
      title,
      year,
      Some("Venue"),
      None,
      SourceType.Dblp,
      Nil,
      Prov.of("dblp", key, Stages.DblpExtract, runId)
    )
