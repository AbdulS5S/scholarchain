// The pinned entrypoints of the runnable artifacts, as data. The build-level
// check `checkEntrypoints` (part of `sbt check`) fails if a pinned main class
// differs from this table or names a class the project does not define.
//
//   hadoop         Compile / mainClass   LocalPipeline  (`sbt hadoop/run`)
//   hadoop         assembly / mainClass  EmrPipeline    (job jar Main-Class)
//   sparkAnalytics assembly / mainClass  CollaborationJob (job jar Main-Class)
//   services       Compile / mainClass   Main           (image bin/scholarchain-services)
object Entrypoints {

  val hadoopRun = "scholarchain.hadoop.LocalPipeline"
  val hadoopJob = "scholarchain.hadoop.EmrPipeline"
  val sparkJob = "scholarchain.spark.CollaborationJob"
  val servicesMain = "scholarchain.services.Main"

  /** One pinned entrypoint: where it is set, its value, and the project's main classes. */
  final case class Pin(
      where: String,
      expected: String,
      actual: Option[String],
      discovered: Seq[String]
  )

  /** Returns the list of violations; empty means every entrypoint is pinned as stated. */
  def violations(pins: Seq[Pin]): Seq[String] =
    pins.flatMap { p =>
      val value =
        if (p.actual.contains(p.expected)) Nil
        else Seq(s"${p.where} is ${p.actual.getOrElse("unset")}; expected ${p.expected}")
      val exists =
        if (p.discovered.contains(p.expected)) Nil
        else
          Seq(
            s"${p.where}: ${p.expected} is not a main class of the project " +
              s"(found: ${p.discovered.sorted.mkString(", ")})"
          )
      value ++ exists
    }
}
