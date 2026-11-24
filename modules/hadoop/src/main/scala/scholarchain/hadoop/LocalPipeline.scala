package scholarchain.hadoop

import java.nio.file.{Files, Path as JPath, Paths}
import org.apache.hadoop.conf.Configuration
import org.apache.hadoop.fs.{FileSystem, Path}
import scala.jdk.CollectionConverters.*
import scholarchain.core.*
import upickle.default.read

/** Bounded local pipeline on the committed samples with the LocalJobRunner.
  *
  * `sbt "hadoop/run [--samples DIR] [--out DIR] [--snapshot LABEL] [--verify-determinism]"`.
  * Default output: `modules/hadoop/target/pipeline` (generated, gitignored).
  */
object LocalPipeline:

  def repoRoot(): JPath =
    Iterator
      .iterate(Paths.get("").toAbsolutePath)(_.getParent)
      .takeWhile(_ != null)
      .find(p =>
        Files.isDirectory(p.resolve("datasets/samples")) && Files.exists(p.resolve("build.sbt"))
      )
      .getOrElse(
        throw new IllegalStateException("repository root (datasets/samples + build.sbt) not found")
      )

  def files(dir: JPath, ext: String): List[JPath] =
    if !Files.isDirectory(dir) then Nil
    else
      Files.list(dir).iterator().asScala.filter(_.toString.endsWith(ext)).toList.sortBy(_.toString)

  def sampleInputs(samples: JPath): Inputs =
    Inputs(
      files(samples.resolve("dblp"), ".xml").map(_.toUri.toString),
      files(samples.resolve("openalex"), ".jsonl").map(_.toUri.toString),
      files(samples.resolve("crossref"), ".jsonl").map(_.toUri.toString),
      files(samples.resolve("orcid"), ".xml").map(_.toUri.toString)
    )

  /** `<dataset>:sha256:<hex>` over the dataset's sorted input files. */
  def snapshotIds(samples: JPath): List[String] =
    List("dblp" -> ".xml", "openalex" -> ".jsonl", "crossref" -> ".jsonl", "orcid" -> ".xml")
      .flatMap { (d, ext) =>
        val fs = files(samples.resolve(d), ext)
        if fs.isEmpty then Nil
        else
          val all = fs.map(f => new String(Files.readAllBytes(f), "ISO-8859-1")).mkString("\u0000")
          List(s"$d:sha256:${StableHash.sha256Hex(all)}")
      }

  def localConf(scratch: JPath): Configuration =
    val c = new Configuration()
    c.set("mapreduce.framework.name", "local")
    c.set("fs.defaultFS", "file:///")
    c.set("hadoop.tmp.dir", scratch.toAbsolutePath.toString)
    c

  final case class Stats(
      maxTeamSize: Int,
      maxTeamWork: String,
      largestPairExpansion: Long,
      largestBlock: Int,
      largestBlockKey: String,
      rejectsByReason: Map[String, Int]
  )

  def stats(fs: FileSystem, r: PipelineResult): Stats =
    def dir(stage: Stage, d: String) =
      r.jobs.find(_.job == stage.name).map(j => new Path(j.output, d))
    val teams = dir(Stages.Teams, "teams").toList
      .flatMap(Pipeline.readLines(fs, _))
      .map(read[PublicationTeam](_))
    val biggest = teams.maxByOption(t => (t.researcherIds.size, t.workId.value))
    val blocks =
      dir(Stages.Blocking, "blocks").toList.flatMap(Pipeline.readLines(fs, _)).map(read[BlockV1](_))
    val bigBlock = blocks.maxByOption(b => (b.observedSize, b.blockKey))
    val rejects = r.jobs
      .flatMap(j => Pipeline.readLines(fs, new Path(j.output, Dirs.Rejects)))
      .map(read[RejectRecordV1](_))
    Stats(
      biggest.fold(0)(_.researcherIds.size),
      biggest.fold("none")(_.workId.value),
      biggest.fold(0L)(t => Pairs.potential(t.researcherIds.size)),
      bigBlock.fold(0)(_.observedSize),
      bigBlock.fold("none")(_.blockKey),
      rejects.groupBy(_.reasonCode).view.mapValues(_.size).toMap
    )

  def runOnce(
      samples: JPath,
      outRoot: JPath,
      snapshot: String,
      p: Params
  ): (FileSystem, PipelineResult) =
    val conf = localConf(outRoot.resolve("_scratch"))
    val r = Pipeline.run(
      conf,
      sampleInputs(samples),
      outRoot.toUri.toString,
      snapshot,
      snapshotIds(samples),
      p
    )
    (new Path(r.root).getFileSystem(conf), r)

  def main(args: Array[String]): Unit =
    def opt(name: String): Option[String] =
      args.sliding(2).collectFirst { case Array(`name`, v) => v }
    HadoopRuntime.check() match
      case Left(msg) =>
        System.err.println(s"LocalPipeline: BLOCKED: $msg")
        sys.exit(2)
      case Right(()) => ()
    val root = repoRoot()
    val samples = opt("--samples").map(Paths.get(_)).getOrElse(root.resolve("datasets/samples"))
    val out =
      opt("--out").map(Paths.get(_)).getOrElse(root.resolve("modules/hadoop/target/pipeline"))
    val snapshot = opt("--snapshot").getOrElse("samples")
    val p = Params()
    val (fs, r) = runOnce(samples, out.resolve("a"), snapshot, p)
    println(s"run id: ${r.manifest.runId.value}")
    println(s"snapshots: ${r.manifest.manifest.inputSnapshotIds.mkString(", ")}")
    println(s"params: ${upickle.default.write(p)}")
    println(s"root: ${r.root}")
    r.jobs.foreach { j =>
      println(
        s"== ${j.job} reducers=${j.reducers} reused=${j.reused} accounting=" +
          (if Pipeline.accountingErrors(j.counters).isEmpty then "OK" else "VIOLATED")
      )
      j.counters.toList.sorted.foreach((k, v) => println(f"   $k%-34s $v%d"))
    }
    val s = stats(fs, r)
    println(
      s"max team size: ${s.maxTeamSize} (${s.maxTeamWork}); largest pair expansion: ${s.largestPairExpansion}"
    )
    println(s"largest block: ${s.largestBlock} (${s.largestBlockKey})")
    println(s"rejects by reason: ${s.rejectsByReason.toList.sorted.mkString(", ")}")
    val outs = Pipeline.outputs(fs, r)
    outs.foreach((d, n, h) => println(f"   $d%-40s lines=$n%-5d sha256=$h"))
    if args.contains("--verify-determinism") then
      val (fs2, r2) = runOnce(samples, out.resolve("b"), snapshot, p)
      val outs2 = Pipeline.outputs(fs2, r2)
      val same = outs.map(x => (x._1, x._2, x._3)) == outs2.map(x => (x._1, x._2, x._3))
      println(
        s"determinism (second run into ${r2.root}): ${if same then "IDENTICAL" else "DIFFERENT"}"
      )
      if !same then sys.exit(1)
