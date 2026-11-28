package scholarchain.services

import scholarchain.core.RunId
import scholarchain.storage.{
  RejectedRecord,
  SparkFileReader,
  SparkLoadLimits,
  SparkLoadReport,
  SparkRunLoadReport,
  SparkRunLoader,
  SparkUris
}
import scholarchain.storage.aws.AwsLoaderPorts

import java.nio.charset.StandardCharsets
import java.nio.file.{Files, Path, StandardOpenOption}
import scala.util.control.NonFatal

/** Parsed `load` arguments. */
final case class LoaderArgs(
    sparkOut: String,
    runId: RunId,
    reportFile: Option[Path],
    coreConfig: Option[Path],
    servicesConfig: Option[Path]
)

/** The loader entrypoint, run in the services image as `scholarchain-services load ...` (the
  * `loader` ECS task definition supplies it as the container command). A thin composition over
  * storage: it checks the expected run ID against the `neptune` load manifest, then calls one load
  * function (`AwsLoaderPorts.loadSparkRun` on AWS, see [[aws]]) and writes the load report.
  *
  * The report is JSON Lines on stdout (and in `--report-file` when given): one `load-report` line
  * with the outcome, evidence copies and per-target counts, then one `rejected` line per rejected
  * record with its reason code (none is dropped). Exit codes: 0 loaded, 1 load failed or refused, 2
  * usage or configuration error. Every storage step is keyed and put-if-absent, so a rerun of the
  * same output resumes or reports `Unchanged`.
  */
object LoaderMain:
  val Command: String = "load"
  val ReportSchema: String = "load-report.v1"

  val Usage: String =
    "usage: scholarchain-services load --spark-out <s3://bucket/graph/spark/v1/run=<label>/> " +
      "--run-id <run:sc:v1:...> [--report-file <path>] [--core-config <path>] " +
      "[--services-config <path>]"

  private val Flags =
    Set("--spark-out", "--run-id", "--report-file", "--core-config", "--services-config")

  /** Strict: unknown, repeated or valueless flags are refused. */
  def parseArgs(args: List[String]): Either[String, LoaderArgs] =
    @annotation.tailrec
    def pairs(
        rest: List[String],
        acc: Map[String, String]
    ): Either[String, Map[String, String]] =
      rest match
        case Nil => Right(acc)
        case f :: _ if !Flags(f) => Left(s"unknown argument '$f'")
        case f :: _ if acc.contains(f) => Left(s"$f given twice")
        case f :: v :: tail if !v.startsWith("--") && v.trim.nonEmpty => pairs(tail, acc + (f -> v))
        case f :: _ => Left(s"$f needs a value")
    for
      m <- pairs(args, Map.empty)
      out <- m.get("--spark-out").toRight("--spark-out is required")
      prefix <- SparkUris.outputPrefix(out)
      rawRun <- m.get("--run-id").toRight("--run-id is required")
      run <- RunId.parse(rawRun).left.map(_ => "--run-id is not a run id (run:sc:v1:<32 hex>)")
    yield LoaderArgs(
      prefix,
      run,
      m.get("--report-file").map(Path.of(_)),
      m.get("--core-config").map(Path.of(_)),
      m.get("--services-config").map(Path.of(_))
    )

  // ---------------------------------------------------------------- report

  private def rejectedLine(target: String, r: RejectedRecord): ujson.Obj =
    ujson.Obj(
      "kind" -> "rejected",
      "target" -> target,
      "key" -> r.key,
      "reasonCode" -> r.reasonCode,
      "detail" -> r.detail
    )

  private def summary(r: SparkLoadReport): ujson.Obj =
    ujson.Obj(
      "target" -> r.target,
      "runId" -> r.runId.value,
      "rowsRead" -> ujson.Obj.from(
        r.rowsRead.toList.sorted.map((k, v) => k -> ujson.Num(v.toDouble))
      ),
      "written" -> r.written,
      "rejected" -> r.rejected.size,
      "rejectedByReason" -> ujson.Obj.from(
        r.rejected
          .groupMapReduce(_.reasonCode)(_ => 1)(_ + _)
          .toList
          .sorted
          .map((k, n) => k -> ujson.Num(n.toDouble))
      ),
      "skippedTables" -> r.skippedTables,
      "checkpoints" -> r.checkpoints.map((name, c) =>
        ujson.Obj(
          "name" -> name,
          "skipped" -> c.skipped,
          "committed" -> c.committed,
          "failedAt" -> c.failedAt.fold[ujson.Value](ujson.Null)(ujson.Num(_)),
          "error" -> c.error.fold[ujson.Value](ujson.Null)(ujson.Str(_))
        )
      ),
      "error" -> r.error.fold[ujson.Value](ujson.Null)(ujson.Str(_))
    )

  /** The report lines for one outcome. `Left` is a refused or failed load with nothing reported by
    * storage beyond the reason.
    */
  def report(args: LoaderArgs, outcome: Either[String, SparkRunLoadReport]): List[String] =
    val head = ujson.Obj(
      "kind" -> "load-report",
      "schema" -> ReportSchema,
      "outputPrefix" -> args.sparkOut,
      "expectedRunId" -> args.runId.value
    )
    val lines = outcome match
      case Left(e) =>
        head("status") = "FAILED"
        head("error") = e
        List(head)
      case Right(r) =>
        head("status") = if r.error.isEmpty then "SUCCEEDED" else "FAILED"
        head("runId") = r.runId.value
        head("error") = r.error.fold[ujson.Value](ujson.Null)(ujson.Str(_))
        head("evidence") = ujson.Obj(
          "copies" -> r.evidence.copies.map(c =>
            ujson.Obj(
              "dataset" -> c.dataset,
              "table" -> c.table,
              "key" -> c.key,
              "sha256" -> c.sha256,
              "rows" -> ujson.Num(c.rows.toDouble),
              "outcome" -> c.outcome.toString
            )
          ),
          "manifests" -> r.evidence.manifests
        )
        head("graph") = summary(r.graph)
        head("metrics") = r.metrics.fold[ujson.Value](ujson.Null)(summary)
        head :: (r.graph.rejected.map(rejectedLine(r.graph.target, _)) ++
          r.metrics.toList.flatMap(m => m.rejected.map(rejectedLine(m.target, _))))
    lines.map(ujson.write(_))

  // ---------------------------------------------------------------- run

  /** Checks the expected run ID against the `neptune` manifest (nothing is loaded on a mismatch),
    * runs `load`, and emits the report. Returns the exit code.
    */
  def run(
      args: LoaderArgs,
      files: SparkFileReader,
      limits: SparkLoadLimits,
      load: String => Either[String, SparkRunLoadReport],
      emit: String => Unit
  ): Int =
    val outcome =
      try
        for
          m <- SparkRunLoader.manifest(args.sparkOut, "neptune", files, limits)
          _ <- Either.cond(
            m.runId == args.runId,
            (),
            s"RUN_ID_MISMATCH: the neptune manifest names ${m.runId.value}, expected ${args.runId.value}; nothing was loaded"
          )
          r <- load(args.sparkOut)
          _ <- Either.cond(
            r.runId == args.runId,
            (),
            s"RUN_ID_MISMATCH: the load reported ${r.runId.value}, expected ${args.runId.value}"
          )
        yield r
      catch case NonFatal(e) => Left(s"load failed: ${e.getClass.getSimpleName}")
    val lines = report(args, outcome)
    val written = args.reportFile.fold[Either[String, Unit]](Right(())) { p =>
      try
        Files.writeString(
          p,
          lines.mkString("", "\n", "\n"),
          StandardCharsets.UTF_8,
          StandardOpenOption.CREATE,
          StandardOpenOption.TRUNCATE_EXISTING,
          StandardOpenOption.WRITE
        )
        Right(())
      catch case NonFatal(e) => Left(s"cannot write report file: ${e.getClass.getSimpleName}")
    }
    lines.foreach(emit)
    written.left.foreach(e => emit(ujson.write(ujson.Obj("kind" -> "report-error", "error" -> e))))
    if outcome.exists(_.error.isEmpty) && written.isRight then 0 else 1

  /** AWS composition: Spark files from the curated bucket, [[AwsLoaderPorts.loadSparkRun]]. */
  def aws(
      ports: AwsLoaderPorts,
      metricVersion: String,
      limits: SparkLoadLimits
  ): (SparkFileReader, String => Either[String, SparkRunLoadReport]) =
    (ports.sparkFiles, prefix => ports.loadSparkRun(prefix, metricVersion, limits))
