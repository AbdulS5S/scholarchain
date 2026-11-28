package scholarchain.hadoop

import java.nio.charset.StandardCharsets.UTF_8
import org.apache.hadoop.conf.Configuration
import org.apache.hadoop.fs.{FileSystem, Path}
import org.apache.hadoop.io.{NullWritable, Text}
import org.apache.hadoop.io.compress.DefaultCodec
import org.apache.hadoop.mapreduce.{InputFormat, Job, Mapper, Reducer}
import org.apache.hadoop.mapreduce.lib.input.{FileInputFormat, MultipleInputs}
import org.apache.hadoop.mapreduce.lib.output.{FileOutputFormat, LazyOutputFormat, TextOutputFormat}
import scala.jdk.CollectionConverters.*
import scholarchain.core.*
import upickle.default.{read, write, ReadWriter}

/** Raw input paths per source dataset (files or directories; local or `s3://`). */
final case class Inputs(
    dblp: Seq[String],
    openalex: Seq[String],
    crossref: Seq[String],
    orcid: Seq[String]
)

final case class Params(
    blockCap: Int = Conf.DefaultBlockCap,
    giantThreshold: Int = Conf.DefaultGiantThreshold,
    giantEmitPairs: Boolean = false,
    maxCoauthorContext: Int = Conf.DefaultMaxCoauthorContext,
    reducers: Int = 2,
    exportPartitions: Int = 4
) derives ReadWriter

final case class JobResult(
    job: String,
    output: String,
    reducers: Int,
    counters: Map[String, Long],
    reused: Boolean
) derives ReadWriter

final case class PipelineResult(manifest: RecordedRunManifest, root: String, jobs: List[JobResult])
    derives ReadWriter

/** Job graph:
  * {{{
  * dblp-extract ──────┐
  * external-normalize ┼─> identifiers
  *                    ├─> teams ──> blocking ──> candidates
  *                    └─> graph-export (works, mentions, topics, institutions + teams, pairs)
  * }}}
  * Output: `<outRoot>/run=<runId digest>/snapshot=<label>/<stage>-v<version>/<dir>/part-r-NNNNN`. A
  * job whose `_SUCCESS` exists is reused (idempotent); a partial output fails fast and is never
  * deleted by the pipeline.
  */
object Pipeline:
  val PipelineVersion = "scholarchain-hadoop/1"

  def configHash(p: Params): String =
    StableHash.sha256Hex(write(p) + Stages.all.map(s => s"${s.name}=${s.version}").mkString(";"))

  def manifest(snapshotIds: Seq[String], p: Params): RecordedRunManifest =
    RecordedRunManifest.of(
      RunManifest(SchemaVersions.V1, PipelineVersion, configHash(p), snapshotIds.toList, 0L)
    )

  def runRoot(outRoot: String, runId: RunId, snapshot: String): Path =
    new Path(s"$outRoot/run=${runId.value.stripPrefix("run:sc:v1:")}/snapshot=$snapshot")

  /** The accounting equations every job must satisfy. */
  def accountingErrors(c: Map[String, Long]): List[String] =
    def g(k: String) = c.getOrElse(k, 0L)
    val map =
      if g(Ctr.Input) != g(Ctr.Accepted) + g(Ctr.Rejected) then
        List(s"INPUT ${g(Ctr.Input)} != ACCEPTED ${g(Ctr.Accepted)} + REJECTED ${g(Ctr.Rejected)}")
      else Nil
    val red =
      val rhs = g(Ctr.ReduceOut) + g(Ctr.ReduceRejected) + g(Ctr.ReduceMerged)
      if g(Ctr.ReduceIn) != rhs then
        List(s"REDUCE_IN ${g(Ctr.ReduceIn)} != REDUCE_OUT + REDUCE_REJECTED + REDUCE_MERGED ($rhs)")
      else Nil
    val emitted = if g(Ctr.MapEmitted) != g(Ctr.ReduceIn) then
      List(s"MAP_EMITTED ${g(Ctr.MapEmitted)} != REDUCE_IN ${g(Ctr.ReduceIn)}")
    else Nil
    map ++ red ++ emitted

  final class AccountingException(msg: String) extends RuntimeException(msg)

  def run(
      base: Configuration,
      in: Inputs,
      outRoot: String,
      snapshot: String,
      snapshotIds: Seq[String],
      p: Params
  ): PipelineResult =
    val rm = manifest(snapshotIds, p)
    runAt(base, in, runRoot(outRoot, rm.runId, snapshot), snapshotIds, p)

  /** Runs every job with `root` as the run root (no `run=`/`snapshot=` nesting): `root` holds
    * `_run-manifest.json`, `_pipeline.json` and one `<stage>-v<version>/` directory per job. The
    * EMR entrypoint uses it so the step's `--out` is exactly the directory Spark reads.
    */
  def runAt(
      base: Configuration,
      in: Inputs,
      root: Path,
      snapshotIds: Seq[String],
      p: Params
  ): PipelineResult =
    val rm = manifest(snapshotIds, p)
    val conf = new Configuration(base)
    conf.set(Conf.RunIdKey, rm.runId.value)
    conf.setInt(Conf.BlockCap, p.blockCap)
    conf.setInt(Conf.GiantThreshold, p.giantThreshold)
    conf.setBoolean(Conf.GiantEmitPairs, p.giantEmitPairs)
    conf.setInt(Conf.MaxCoauthorContext, p.maxCoauthorContext)
    conf.setBoolean("mapreduce.map.output.compress", true)
    conf.setClass(
      "mapreduce.map.output.compress.codec",
      classOf[DefaultCodec],
      classOf[org.apache.hadoop.io.compress.CompressionCodec]
    )
    val fs = root.getFileSystem(conf)
    writeText(fs, new Path(root, "_run-manifest.json"), write(rm))
    def out(s: Stage) = new Path(root, s"${s.name.stripPrefix("hadoop.")}-v${s.version}")
    def dirs(s: Stage, names: String*): Seq[Path] = names.map(new Path(out(s), _)).filter(fs.exists)
    val (dblp, ext) = (out(Stages.DblpExtract), out(Stages.ExternalNormalize))
    def norm(names: String*) =
      names.flatMap(n => Seq(new Path(dblp, n), new Path(ext, n))).filter(fs.exists)

    val j1 = job(
      conf,
      fs,
      Stages.DblpExtract,
      out(Stages.DblpExtract),
      p.reducers,
      classOf[DedupReducer]
    ) { j =>
      in.dblp.foreach(x =>
        MultipleInputs.addInputPath(j, new Path(x), classOf[DblpInputFormat], classOf[DblpMapper])
      )
      in.dblp.nonEmpty
    }
    val j2 = job(conf, fs, Stages.ExternalNormalize, ext, p.reducers, classOf[DedupReducer]) { j =>
      def add(
          xs: Seq[String],
          f: Class[? <: InputFormat[?, ?]],
          m: Class[? <: Mapper[?, ?, ?, ?]]
      ) =
        xs.foreach(x => MultipleInputs.addInputPath(j, new Path(x), f, m))
      add(in.openalex, classOf[PathLineInputFormat], classOf[OpenAlexMapper])
      add(in.crossref, classOf[PathLineInputFormat], classOf[CrossrefMapper])
      add(in.orcid, classOf[WholeFileInputFormat], classOf[OrcidMapper])
      in.openalex.nonEmpty || in.crossref.nonEmpty || in.orcid.nonEmpty
    }
    val j3 = job(
      conf,
      fs,
      Stages.Identifiers,
      out(Stages.Identifiers),
      p.reducers,
      classOf[IdentifierReducer]
    ) { j =>
      lines(j, norm("xids"), classOf[IdentifierMapper])
    }
    val j6 = job(conf, fs, Stages.Teams, out(Stages.Teams), p.reducers, classOf[TeamReducer]) { j =>
      lines(j, norm("works", "mentions"), classOf[TeamMapper])
    }
    val j4 =
      job(conf, fs, Stages.Blocking, out(Stages.Blocking), p.reducers, classOf[BlockReducer]) { j =>
        lines(j, dirs(Stages.Teams, "contexts") ++ norm("works"), classOf[BlockMapper])
      }
    val j5 = job(
      conf,
      fs,
      Stages.Candidates,
      out(Stages.Candidates),
      p.reducers,
      classOf[CandidateReducer]
    ) { j =>
      lines(j, dirs(Stages.Blocking, "blocks"), classOf[CandidateMapper])
    }
    val j7 = job(
      conf,
      fs,
      Stages.Export,
      out(Stages.Export),
      p.exportPartitions,
      classOf[DedupReducer]
    ) { j =>
      lines(
        j,
        norm("works", "mentions", "topics", "institutions") ++ dirs(Stages.Teams, "teams", "pairs"),
        classOf[ExportMapper]
      )
    }
    val result = PipelineResult(rm, root.toString, List(j1, j2, j3, j6, j4, j5, j7).flatten)
    writeText(fs, new Path(root, "_pipeline.json"), write(result))
    result

  private def lines(j: Job, paths: Seq[Path], m: Class[? <: Mapper[?, ?, ?, ?]]): Boolean =
    paths.foreach(FileInputFormat.addInputPath(j, _))
    j.setInputFormatClass(classOf[PathLineInputFormat])
    j.setMapperClass(m)
    paths.nonEmpty

  private def job(
      conf: Configuration,
      fs: FileSystem,
      stage: Stage,
      out: Path,
      reducers: Int,
      reducer: Class[? <: Reducer[?, ?, ?, ?]]
  )(setup: Job => Boolean): Option[JobResult] =
    val countersPath = new Path(out, "_counters.json")
    if fs.exists(new Path(out, "_SUCCESS")) && fs.exists(countersPath) then
      Some(read[JobResult](readText(fs, countersPath)).copy(reused = true))
    else if fs.exists(out) then
      throw new IllegalStateException(
        s"partial output exists at $out (no _SUCCESS); refusing to overwrite. " +
          "Remove it by hand or use a new output root."
      )
    else
      val c = new Configuration(conf)
      c.set(Conf.StageName, stage.name)
      val j =
        Job.getInstance(c, s"scholarchain ${stage.name} v${stage.version} ${c.get(Conf.RunIdKey)}")
      j.setJarByClass(classOf[BaseMapper])
      j.setMapOutputKeyClass(classOf[Text])
      j.setMapOutputValueClass(classOf[NullWritable])
      j.setOutputKeyClass(classOf[Text])
      j.setOutputValueClass(classOf[NullWritable])
      j.setPartitionerClass(classOf[GroupPartitioner])
      j.setGroupingComparatorClass(classOf[GroupComparator])
      j.setReducerClass(reducer)
      j.setNumReduceTasks(reducers)
      LazyOutputFormat.setOutputFormatClass(j, classOf[TextOutputFormat[?, ?]])
      FileOutputFormat.setOutputPath(j, out)
      if !setup(j) then None
      else
        if !j.waitForCompletion(false) then
          throw new IllegalStateException(
            s"job ${stage.name} failed: ${j.getStatus.getFailureInfo}"
          )
        val counters = j.getCounters
          .getGroup(Ctr.Group)
          .iterator()
          .asScala
          .map(x => x.getName -> x.getValue)
          .toMap
        val res = JobResult(stage.name, out.toString, reducers, counters, reused = false)
        Pipeline.accountingErrors(counters) match
          case Nil => writeText(fs, countersPath, write(res))
          case es =>
            fs.rename(new Path(out, "_SUCCESS"), new Path(out, "_ACCOUNTING_FAILED"))
            throw new AccountingException(s"${stage.name}: ${es.mkString("; ")}")
        Some(res)

  def writeText(fs: FileSystem, p: Path, s: String): Unit =
    val o = fs.create(p, true)
    try o.write(s.getBytes(UTF_8))
    finally o.close()

  def readText(fs: FileSystem, p: Path): String =
    val i = fs.open(p)
    try new String(i.readAllBytes(), UTF_8)
    finally i.close()

  /** Part files of an output directory, sorted by name. */
  def partFiles(fs: FileSystem, dir: Path): List[Path] =
    if !fs.exists(dir) then Nil
    else
      fs.listStatus(dir)
        .toList
        .map(_.getPath)
        .filter(_.getName.startsWith("part-"))
        .sortBy(_.getName)

  def readLines(fs: FileSystem, dir: Path): List[String] =
    partFiles(fs, dir).flatMap(p => readText(fs, p).split('\n').filter(_.nonEmpty))

  /** sha256 over the concatenated sorted part files of a directory. */
  def checksum(fs: FileSystem, dir: Path): String =
    StableHash.sha256Hex(
      partFiles(fs, dir).map(p => p.getName + "\n" + readText(fs, p)).mkString("\u0000")
    )

  /** Every output directory of a run with its checksum and line count. */
  def outputs(fs: FileSystem, r: PipelineResult): List[(String, Long, String)] =
    r.jobs.flatMap { j =>
      val out = new Path(j.output)
      fs.listStatus(out).toList.filter(_.isDirectory).map(_.getPath).sortBy(_.getName).map { d =>
        (s"${out.getName}/${d.getName}", readLines(fs, d).size.toLong, checksum(fs, d))
      }
    }

/** Fails fast with an actionable message when the JVM cannot run Hadoop's UserGroupInformation. */
object HadoopRuntime:
  def check(): Either[String, Unit] =
    scala.util.Try(org.apache.hadoop.security.UserGroupInformation.getCurrentUser).toEither match
      case Right(_) => Right(())
      case Left(e) =>
        Left(
          s"Hadoop ${org.apache.hadoop.util.VersionInfo.getVersion} cannot run on Java " +
            s"${Runtime.version()}: ${e.getClass.getName}: ${e.getMessage}. Hadoop 3.4.x UGI calls " +
            "Subject.getSubject, which JDK 23+ no longer supports. Run sbt on JDK 17 (the EMR target), " +
            "for example `sbt -java-home <jdk17>`."
        )
