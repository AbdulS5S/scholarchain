package scholarchain.hadoop

import java.io.PrintStream
import java.net.URI
import java.security.MessageDigest
import org.apache.hadoop.conf.{Configuration, Configured}
import org.apache.hadoop.fs.Path
import org.apache.hadoop.util.{Tool, ToolRunner}
import scala.collection.mutable.ListBuffer
import scholarchain.core.*
import upickle.default.{write, ReadWriter}

/** EMR (and any cluster) entrypoint for the Hadoop pipeline. Runs the same seven jobs as
  * [[LocalPipeline]] with the cluster's Hadoop configuration (no forced local file system).
  *
  * {{{
  * hadoop jar scholarchain-hadoop-job.jar scholarchain.hadoop.EmrPipeline [-D k=v ...]
  *   --input URI --out URI --run-label LABEL
  *   [--reducers N] [--export-partitions N] [--block-cap N] [--giant-threshold N]
  *   [--max-coauthor-context N]
  * }}}
  *
  * Input layout: `<input>/<dataset>/` for dblp, openalex, crossref and orcid (searched recursively;
  * names starting with `_` or `.` are skipped). dblp and orcid take `.xml`, openalex and crossref
  * take `.jsonl`, each optionally with a `.gz` or `.bz2` suffix.
  *
  * Output layout (flat; `--out` is the directory Spark reads with `--hadoop`):
  * `<out>/_run-manifest.json`, `<out>/_pipeline.json`, `<out>/_emr-run.json` (written last, after
  * every job succeeded) and `<out>/<stage>-v<version>/{<dir>,rejects}/part-r-NNNNN`.
  *
  * Provenance: every record carries the core `RunId`, derived (as in `LocalPipeline`) from the
  * pipeline version, the parameters and a content hash of each dataset's input files, so identical
  * input and configuration give identical bytes. `--run-label` (the Step Functions execution name)
  * is recorded with that `RunId` in `_emr-run.json`; it does not enter record bytes.
  *
  * Exit codes: 0 success; 1 job failure or counter-accounting violation; 2 bad arguments; 3 output
  * path is a file or is not empty; 4 no input files found; 5 the JVM cannot run Hadoop.
  */
final class EmrPipeline extends Configured with Tool:
  def run(args: Array[String]): Int =
    EmrPipeline.execute(
      Option(getConf).getOrElse(new Configuration()),
      args,
      System.out,
      System.err
    )

object EmrPipeline:
  val ExitOk = 0
  val ExitFailed = 1
  val ExitUsage = 2
  val ExitOutputNotEmpty = 3
  val ExitNoInput = 4
  val ExitRuntime = 5

  val RunRecordSchema = "scholarchain-hadoop-emr-run.v1"
  val RunRecordFile = "_emr-run.json"

  val Usage: String =
    "usage: EmrPipeline --input URI --out URI --run-label LABEL [--reducers N] " +
      "[--export-partitions N] [--block-cap N] [--giant-threshold N] [--max-coauthor-context N]"

  val AllowedSchemes: Set[String] = Set("s3", "s3a", "hdfs", "file")
  private val LabelRe = "^[a-z0-9][a-z0-9-]{0,63}$".r

  /** Accepted file suffixes per dataset; matching is on the lower-cased file name. */
  val Suffixes: List[(String, List[String])] =
    def withCodecs(ext: String) = List(ext, s"$ext.gz", s"$ext.bz2")
    List(
      "dblp" -> withCodecs(".xml"),
      "openalex" -> withCodecs(".jsonl"),
      "crossref" -> withCodecs(".jsonl"),
      "orcid" -> withCodecs(".xml")
    )

  final case class Args(input: String, out: String, runLabel: String, params: Params)

  final case class InputFile(dataset: String, uri: String, bytes: Long) derives ReadWriter

  final case class StageRef(name: String, version: String) derives ReadWriter

  /** `_emr-run.json`: links the execution label to the core run ID. No timestamps. */
  final case class RunRecord(
      schema: String,
      runLabel: String,
      runId: RunId,
      pipelineVersion: String,
      configHash: String,
      input: String,
      out: String,
      snapshotIds: List[String],
      params: Params,
      stages: List[StageRef],
      inputFiles: List[InputFile],
      jobs: List[JobResult]
  ) derives ReadWriter

  def main(args: Array[String]): Unit =
    sys.exit(ToolRunner.run(new Configuration(), new EmrPipeline, args))

  private def uri(flag: String, v: String): Either[String, String] =
    scala.util.Try(new URI(v)).toOption match
      case Some(u) if u.getScheme != null && AllowedSchemes(u.getScheme.toLowerCase) =>
        val p = Option(u.getPath).getOrElse("")
        if u.getScheme.toLowerCase != "file" && Option(u.getAuthority).forall(_.isEmpty) then
          Left(s"$flag $v has no bucket or authority")
        else if p.isEmpty || p == "/" then
          Left(s"$flag $v must name a path below the bucket or authority root")
        else Right(v.stripSuffix("/"))
      case _ =>
        Left(
          s"$flag $v must be an absolute URI with scheme ${AllowedSchemes.toList.sorted.mkString("|")}"
        )

  private def positive(flag: String, v: String): Either[String, Int] =
    v.toIntOption.filter(_ > 0).toRight(s"$flag must be a positive integer, got '$v'")

  /** Strict argument parsing: every flag takes one value, appears at most once, and is known. */
  def parse(args: Seq[String]): Either[String, Args] =
    val known = Set(
      "--input",
      "--out",
      "--run-label",
      "--reducers",
      "--export-partitions",
      "--block-cap",
      "--giant-threshold",
      "--max-coauthor-context"
    )
    @annotation.tailrec
    def pairs(xs: List[String], acc: Map[String, String]): Either[String, Map[String, String]] =
      xs match
        case Nil => Right(acc)
        case f :: _ if !known(f) => Left(s"unknown argument: $f")
        case f :: _ if acc.contains(f) => Left(s"duplicate argument: $f")
        case f :: v :: rest if !v.startsWith("--") => pairs(rest, acc + (f -> v))
        case f :: _ => Left(s"$f needs a value")
    for
      m <- pairs(args.toList, Map.empty)
      in <- m.get("--input").toRight("--input URI is required").flatMap(uri("--input", _))
      out <- m.get("--out").toRight("--out URI is required").flatMap(uri("--out", _))
      label <- m
        .get("--run-label")
        .toRight("--run-label LABEL is required")
        .filterOrElse(
          l => LabelRe.matches(l),
          s"--run-label must match ${LabelRe.regex}"
        )
      _ <- Either.cond(
        out != in && !out.startsWith(in + "/") && !in.startsWith(out + "/"),
        (),
        s"--out $out and --input $in must not contain each other"
      )
      d = Params()
      reducers <- m.get("--reducers").fold(Right(d.reducers))(positive("--reducers", _))
      exports <- m
        .get("--export-partitions")
        .fold(Right(d.exportPartitions))(positive("--export-partitions", _))
      cap <- m.get("--block-cap").fold(Right(d.blockCap))(positive("--block-cap", _))
      giant <- m
        .get("--giant-threshold")
        .fold(Right(d.giantThreshold))(positive("--giant-threshold", _))
      ctx <- m
        .get("--max-coauthor-context")
        .fold(Right(d.maxCoauthorContext))(positive("--max-coauthor-context", _))
    yield Args(
      in,
      out,
      label,
      d.copy(
        blockCap = cap,
        giantThreshold = giant,
        maxCoauthorContext = ctx,
        reducers = reducers,
        exportPartitions = exports
      )
    )

  private def accepted(dataset: String, name: String): Boolean =
    val n = name.toLowerCase
    Suffixes.find(_._1 == dataset).exists(_._2.exists(n.endsWith))

  private def hidden(p: Path, below: Path): Boolean =
    val rel = p.toUri.getPath.stripPrefix(below.toUri.getPath).split('/').filter(_.nonEmpty)
    rel.exists(s => s.startsWith("_") || s.startsWith("."))

  /** Input files per dataset, sorted by URI; datasets without a directory yield no files. */
  def listInputs(conf: Configuration, input: String): List[(String, List[(Path, Long)])] =
    val root = new Path(input)
    val fs = root.getFileSystem(conf)
    Suffixes.map { (d, _) =>
      val dir = new Path(root, d)
      val found = ListBuffer.empty[(Path, Long)]
      if fs.exists(dir) then
        val it = fs.listFiles(dir, true)
        while it.hasNext do
          val s = it.next()
          if s.isFile && accepted(d, s.getPath.getName) && !hidden(s.getPath, dir) then
            found += (s.getPath -> s.getLen)
      d -> found.toList.sortBy(_._1.toString)
    }

  /** Streaming equivalent of [[LocalPipeline.snapshotIds]] over the Hadoop FileSystem API:
    * `<dataset>:sha256:<hex>` of the UTF-8 encoding of the files' ISO-8859-1 text joined by NUL. A
    * byte below 0x80 encodes as itself and any other byte `b` as `0xC0 | b >> 6, 0x80 | b & 0x3F`,
    * so no file is held in memory.
    */
  def snapshotIds(conf: Configuration, files: List[(String, List[(Path, Long)])]): List[String] =
    files.collect {
      case (d, fs) if fs.nonEmpty =>
        val md = MessageDigest.getInstance("SHA-256")
        val buf = new Array[Byte](1 << 16)
        val enc = new Array[Byte](2 << 16)
        fs.zipWithIndex.foreach { case ((p, _), i) =>
          if i > 0 then md.update(0.toByte)
          val in = p.getFileSystem(conf).open(p)
          try
            var n = in.read(buf)
            while n >= 0 do
              var j = 0
              var k = 0
              while j < n do
                val b = buf(j) & 0xff
                if b < 0x80 then
                  enc(k) = b.toByte
                  k += 1
                else
                  enc(k) = (0xc0 | (b >> 6)).toByte
                  enc(k + 1) = (0x80 | (b & 0x3f)).toByte
                  k += 2
                j += 1
              md.update(enc, 0, k)
              n = in.read(buf)
          finally in.close()
        }
        s"$d:sha256:${md.digest().map(b => f"${b & 0xff}%02x").mkString}"
    }

  /** `Right(())` when `out` does not exist or is an empty directory. */
  def checkOutput(conf: Configuration, out: String): Either[String, Unit] =
    val p = new Path(out)
    val fs = p.getFileSystem(conf)
    if !fs.exists(p) then Right(())
    else if fs.getFileStatus(p).isFile then Left(s"output path $out is a file")
    else if fs.listStatus(p).nonEmpty then
      Left(s"output path $out is not empty; use a new run label or output prefix")
    else Right(())

  def execute(conf: Configuration, argv: Array[String], out: PrintStream, err: PrintStream): Int =
    def fail(code: Int, msg: String): Int =
      err.println(s"EmrPipeline: ERROR: $msg")
      code
    parse(argv.toList) match
      case Left(msg) =>
        err.println(s"EmrPipeline: ERROR: $msg")
        err.println(Usage)
        ExitUsage
      case Right(a) =>
        HadoopRuntime.check() match
          case Left(msg) => fail(ExitRuntime, msg)
          case Right(()) =>
            scala.util.Try(runChecked(conf, a, out, err)) match
              case scala.util.Success(code) => code
              case scala.util.Failure(e: Pipeline.AccountingException) =>
                fail(ExitFailed, s"counter accounting violated: ${e.getMessage}")
              case scala.util.Failure(e) =>
                fail(ExitFailed, s"${e.getClass.getName}: ${e.getMessage}")

  private def runChecked(conf: Configuration, a: Args, out: PrintStream, err: PrintStream): Int =
    checkOutput(conf, a.out) match
      case Left(msg) =>
        err.println(s"EmrPipeline: ERROR: $msg")
        ExitOutputNotEmpty
      case Right(()) =>
        val listed = listInputs(conf, a.input)
        if listed.forall(_._2.isEmpty) then
          err.println(
            s"EmrPipeline: ERROR: no input files under ${a.input}/{dblp,openalex,crossref,orcid}"
          )
          ExitNoInput
        else
          val snaps = snapshotIds(conf, listed)
          def uris(d: String) = listed.find(_._1 == d).toList.flatMap(_._2).map(_._1.toString)
          val in = Inputs(uris("dblp"), uris("openalex"), uris("crossref"), uris("orcid"))
          val root = new Path(a.out)
          val r = Pipeline.runAt(conf, in, root, snaps, a.params)
          val rec = RunRecord(
            RunRecordSchema,
            a.runLabel,
            r.manifest.runId,
            r.manifest.manifest.pipelineVersion,
            r.manifest.manifest.configHash,
            a.input,
            a.out,
            snaps,
            a.params,
            Stages.all.map(s => StageRef(s.name, s.version)),
            listed.flatMap((d, fs) => fs.map((p, n) => InputFile(d, p.toString, n))),
            r.jobs
          )
          Pipeline.writeText(root.getFileSystem(conf), new Path(root, RunRecordFile), write(rec))
          out.println(s"run label: ${a.runLabel}")
          out.println(s"run id: ${r.manifest.runId.value}")
          out.println(s"snapshots: ${snaps.mkString(", ")}")
          out.println(s"params: ${write(a.params)}")
          out.println(s"root: ${r.root}")
          r.jobs.foreach { j =>
            out.println(s"== ${j.job} reducers=${j.reducers} reused=${j.reused} accounting=OK")
            j.counters.toList.sorted.foreach((k, v) => out.println(f"   $k%-34s $v%d"))
          }
          ExitOk
