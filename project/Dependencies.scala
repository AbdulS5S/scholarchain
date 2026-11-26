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

  // AWS SDK for Java v2 (storage only; rag and services go through storage
  // interfaces). The Maven BOM is not usable from sbt, so every module is pinned
  // to Versions.awsSdk. url-connection-client is the only HTTP client; the
  // default Netty and Apache clients are excluded to keep the classpath small.
  val awsSdk: Seq[ModuleID] =
    Seq("s3", "dynamodb", "neptunedata", "s3vectors", "secretsmanager").map { m =>
      ("software.amazon.awssdk" % m % Versions.awsSdk)
        .exclude("software.amazon.awssdk", "netty-nio-client")
        .exclude("software.amazon.awssdk", "apache-client")
    } :+ ("software.amazon.awssdk" % "url-connection-client" % Versions.awsSdk)

  val coreDeps: Seq[ModuleID] = Seq(upickle, munit)
  val hadoopDeps: Seq[ModuleID] = hadoopProvided ++ Seq(slf4jApi, munit)
  val entityResolutionDeps: Seq[ModuleID] = Seq(munit)
  val sparkDeps: Seq[ModuleID] = sparkProvided ++ Seq(slf4jApi, munit)
  val storageDeps: Seq[ModuleID] = awsSdk ++ Seq(slf4jApi, munit)
  val ragDeps: Seq[ModuleID] = Seq(slf4jApi, munit)
  val servicesDeps: Seq[ModuleID] = Seq(slf4jApi, logback, munit)
  // Cross-module tests compile and run Spark suites, so the tests project puts
  // the Spark Provided libraries on its Test classpath only (Provided does not
  // flow through dependsOn). Never a production dependency.
  val testsDeps: Seq[ModuleID] =
    sparkProvided.map(_.withConfigurations(Some(Test.name))) ++ Seq(munit)
  val datasetsDeps: Seq[ModuleID] = Seq(
    upickle % Test,
    munit
  )
}
