import sbt._

// Library coordinates. Every version comes from Versions; no literals here.
object Dependencies {

  // JSON: uPickle only.
  val upickle = "com.lihaoyi" %% "upickle" % Versions.upickle

  // Logging. slf4j-api is a compile dependency; the implementation is Runtime.
  val slf4jApi = "org.slf4j" % "slf4j-api" % Versions.slf4j
  val logback = "ch.qos.logback" % "logback-classic" % Versions.logback % Runtime

  // Tests: MUnit everywhere, Test scope only.
  val munit = "org.scalameta" %% "munit" % Versions.munit % Test

  // Hadoop is Java. EMR supplies it at runtime, so it is Provided.
  val hadoopProvided: Seq[ModuleID] = Seq(
    "org.apache.hadoop" % "hadoop-client" % Versions.hadoop % Provided,
    "org.apache.hadoop" % "hadoop-mapreduce-client-core" % Versions.hadoop % Provided
  )

  // Spark has no Scala 3 artifacts. Use the _2.13 artifacts from Scala 3
  // (CrossVersion.for3Use2_13). EMR supplies Spark at runtime: Provided.
  val sparkProvided: Seq[ModuleID] = Seq(
    ("org.apache.spark" %% "spark-sql" % Versions.spark % Provided)
      .cross(CrossVersion.for3Use2_13)
  )

  val coreDeps: Seq[ModuleID] = Seq(upickle, munit)
  val hadoopDeps: Seq[ModuleID] = hadoopProvided ++ Seq(slf4jApi, munit)
  val entityResolutionDeps: Seq[ModuleID] = Seq(munit)
  val sparkDeps: Seq[ModuleID] = sparkProvided ++ Seq(slf4jApi, munit)
  val storageDeps: Seq[ModuleID] = Seq(slf4jApi, munit)
  val ragDeps: Seq[ModuleID] = Seq(slf4jApi, munit)
  val servicesDeps: Seq[ModuleID] = Seq(slf4jApi, logback, munit)
  val testsDeps: Seq[ModuleID] = Seq(munit)
  val datasetsDeps: Seq[ModuleID] = Seq(
    upickle % Test,
    munit
  )
}
