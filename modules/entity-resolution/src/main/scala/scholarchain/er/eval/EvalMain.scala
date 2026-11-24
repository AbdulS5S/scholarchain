package scholarchain.er.eval

import java.nio.file.{Files, Path}
import scala.jdk.CollectionConverters.*
import scholarchain.er.adjudication.AdjudicationCache
import scholarchain.er.resolve.Resolver
import scholarchain.er.review.{CandidateBuilder, ReviewQueue, SampleLoader}

/** `sbt "entityResolution/runMain scholarchain.er.eval.EvalMain [gold.jsonl [sidecar.jsonl]]"`:
  * resolves the sample candidates (no adjudicator) and evaluates them against a blind labeled gold
  * file (default `gold/gold-v2-200.jsonl`) joined by `candidate_id` to the analysis sidecar
  * (default `gold/review-queue-v2-200.meta.jsonl`). Pass both paths to evaluate another file pair
  * (for example the full `gold/gold-v2.jsonl` with `gold/review-queue-v2.meta.jsonl`). Prints a
  * BLOCKED line when there are no labels.
  */
object EvalMain:
  def main(args: Array[String]): Unit =
    val root = SampleLoader
      .findRepoRoot(Path.of("."))
      .getOrElse(throw new IllegalStateException("datasets/samples not found"))
    val goldPath = root.resolve(args.headOption.getOrElse(ReviewQueue.SubsetGoldPath))
    val metaPath = root.resolve(args.lift(1).getOrElse(ReviewQueue.SubsetMetaPath))
    val runId = ReviewQueue.runManifest(root, ReviewQueue.Seed).runId
    val inputs = CandidateBuilder.build(SampleLoader.loadAll(root, runId))
    val batch = Resolver
      .resolveAll(inputs, ReviewQueue.config(runId), None, AdjudicationCache.Empty)
      .fold(e => throw new IllegalStateException(e.mkString("; ")), identity)
    def read(p: Path) = if Files.exists(p) then Files.readAllLines(p).asScala.toList else Nil
    val lines = read(goldPath)
    val meta = read(metaPath)
    println(
      s"eval: gold=${root.relativize(goldPath)} lines=${lines.count(_.trim.nonEmpty)} sidecar=${root.relativize(metaPath)} lines=${meta.count(_.trim.nonEmpty)}"
    )
    val gold = if lines.isEmpty then GoldFile.parse(Nil) else GoldFile.join(lines, meta)
    Evaluator.render(Evaluator.evaluate(batch.resolutions, gold)).foreach(println)
