package scholarchain.er.batch

import java.nio.charset.StandardCharsets
import java.nio.file.{Files, Path}
import scala.jdk.CollectionConverters.*
import scholarchain.core.*
import scholarchain.er.adjudication.AdjudicationCache
import scholarchain.er.model.EntityRecord
import scholarchain.er.policy.Policies
import scholarchain.er.resolve.{Category, ResolutionInput, ResolutionV1, Resolver}
import scholarchain.er.review.ReviewQueue
import upickle.default.*

/** A candidate that could not be resolved because a side has no block member (kept, never dropped).
  */
final case class UnresolvableInputV1(
    candidateId: String,
    kind: String,
    leftId: String,
    rightId: String,
    reasonCode: String
) derives ReadWriter

final case class SampleResolveResult(
    runManifest: RunManifest,
    resolutions: List[ResolutionV1],
    unresolvable: List[UnresolvableInputV1],
    counts: Map[String, Int]
)

/** Deterministic batch entrypoint (stage `er.sample-resolve`): reads the Hadoop `candidates-v2`
  * [[MatchCandidateV1]] and `blocking-v2` [[BlockV1]] part files of one snapshot directory, builds
  * [[EntityRecord]]s from the block members, runs the existing [[Resolver]] with the frozen
  * policies (`ReviewQueue.config`, adjudication disabled, no adjudicator: no LLM calls) and writes
  * `er-resolution-v1` JSON lines sorted by candidate ID.
  *
  * Run:
  * `sbt "entityResolution/runMain scholarchain.er.batch.SampleResolve <snapshotDir> <outDir>"`.
  */
object SampleResolve:
  val Stage: String = "er.sample-resolve"
  val StageVersion: String = "er-sample-resolve-v2"

  /** Hadoop stage output version this reader consumes. It MUST match the Hadoop stage version
    * (`modules/hadoop` `Model.scala` stage versions, laid out by `Pipeline.scala` as
    * `<stage>-v<version>/<subdir>`). It is a documented constant, not a code dependency, because
    * `entity-resolution` depends only on `core`. Bump it together with the Hadoop stage version.
    */
  val HadoopStageVersion: String = "v2"
  val CandidatesStage: String = s"candidates-$HadoopStageVersion"
  val BlockingStage: String = s"blocking-$HadoopStageVersion"
  val CandidatesDir: String = s"$CandidatesStage/candidates"
  val BlocksDir: String = s"$BlockingStage/blocks"
  val ResolutionsFile: String = "resolutions.jsonl"
  val UnresolvableFile: String = "unresolvable-inputs.jsonl"
  val ManifestFile: String = "_run-manifest.json"
  val SummaryFile: String = "_summary.json"
  val MissingMember: String = "missing-block-member"

  private def partLines(dir: Path): List[String] =
    if !Files.isDirectory(dir) then
      throw new IllegalArgumentException(s"missing input directory: $dir")
    val parts = Files
      .list(dir)
      .iterator()
      .asScala
      .toList
      .filter(_.getFileName.toString.startsWith("part-"))
      .sortBy(_.getFileName.toString)
    parts.flatMap(p =>
      Files.readAllLines(p, StandardCharsets.UTF_8).asScala.toList.filter(_.trim.nonEmpty)
    )

  private def fileIds(dir: Path, label: String): List[String] =
    Files
      .list(dir)
      .iterator()
      .asScala
      .toList
      .filter(_.getFileName.toString.startsWith("part-"))
      .sortBy(_.getFileName.toString)
      .map { p =>
        val bytes = new String(Files.readAllBytes(p), StandardCharsets.ISO_8859_1)
        s"hadoop:$label/${p.getFileName}:${StableHash.sha256Hex(bytes)}"
      }

  def resolve(snapshot: Path): SampleResolveResult =
    val candDir = snapshot.resolve(CandidatesDir)
    val blockDir = snapshot.resolve(BlocksDir)
    val candidates = partLines(candDir).map(read[MatchCandidateV1](_))
    val blocks = partLines(blockDir).map(read[BlockV1](_))
    // First occurrence per (kind, memberId) in sorted block-key order: deterministic.
    val members: Map[(String, String), BlockMemberV1] = blocks
      .sortBy(_.blockKey)
      .flatMap(_.members)
      .foldLeft(Map.empty[(String, String), BlockMemberV1]) { (acc, m) =>
        if acc.contains((m.kind, m.memberId)) then acc else acc.updated((m.kind, m.memberId), m)
      }
    val manifest = RunManifest(
      SchemaVersions.V1,
      s"$StageVersion/${Resolver.StageVersion}",
      StableHash.sha256Hex(
        List(
          Policies.ResearcherV1.version,
          Policies.WorkV1.version,
          "adjudication-disabled"
        ).mkString("|")
      ),
      (fileIds(candDir, CandidatesStage) ++ fileIds(blockDir, BlockingStage)).sorted,
      0L
    )
    val runId = manifest.runId
    val (inputs, missing) = candidates.partitionMap { c =>
      (members.get((c.kind, c.leftId)), members.get((c.kind, c.rightId))) match
        case (Some(l), Some(r)) =>
          Left(ResolutionInput(c, EntityRecord.fromBlockMember(l), EntityRecord.fromBlockMember(r)))
        case _ =>
          Right(UnresolvableInputV1(c.candidateId, c.kind, c.leftId, c.rightId, MissingMember))
    }
    val batch = Resolver
      .resolveAll(inputs, ReviewQueue.config(runId), None, AdjudicationCache.Empty)
      .fold(e => throw new IllegalStateException(e.mkString("; ")), identity)
    val keys = for
      k <- List("researcher", "work")
      c <- Category.values.toList.map(_.wire)
    yield s"$k|$c"
    val counts =
      keys.map(k => k -> batch.resolutions.count(r => s"${r.kind}|${r.category}" == k)).toMap
    SampleResolveResult(manifest, batch.resolutions, missing.sortBy(_.candidateId), counts)

  def writeOutput(result: SampleResolveResult, out: Path): Unit =
    Files.createDirectories(out)
    def lines(p: String, ls: List[String]): Unit =
      Files.write(out.resolve(p), ls.map(_ + "\n").mkString.getBytes(StandardCharsets.UTF_8)): Unit
    lines(ResolutionsFile, result.resolutions.map(write(_)))
    lines(UnresolvableFile, result.unresolvable.map(write(_)))
    lines(ManifestFile, List(write(RecordedRunManifest.of(result.runManifest))))
    val summary = ujson.Obj(
      "stage" -> Stage,
      "stageVersion" -> StageVersion,
      "resolutionFormat" -> Resolver.Format,
      "runId" -> result.runManifest.runId.value,
      "adjudicatorCalls" -> 0,
      "resolutions" -> result.resolutions.size,
      "unresolvableInputs" -> result.unresolvable.size,
      "counts" -> ujson.Obj.from(result.counts.toList.sorted.map((k, v) => k -> ujson.Num(v)))
    )
    lines(SummaryFile, List(ujson.write(summary)))

  def main(args: Array[String]): Unit =
    if args.length != 2 then
      throw new IllegalArgumentException("usage: SampleResolve <snapshotDir> <outDir>")
    val result = resolve(Path.of(args(0)))
    writeOutput(result, Path.of(args(1)))
    println(
      s"sample-resolve: runId=${result.runManifest.runId.value} resolutions=${result.resolutions.size} unresolvable=${result.unresolvable.size}"
    )
    result.counts.toList.sorted.foreach((k, v) => println(s"  $k=$v"))
