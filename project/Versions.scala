// The dependency ledger. Every library version used by the build is declared
// here and referenced as Versions.<name>. dependency-updater owns the string
// values; build-engineer owns the object, the names, and the entries.
// Pinned exact versions only: no ranges, `+`, latest, or SNAPSHOT.
object Versions {
  // Scala 3 LTS line.
  val scala3 = "3.3.9"

  // Java bytecode and API level (`-release`). EMR 7.x and the runtime image
  // run Java 17.
  val javaRelease = "17"

  // Spark _2.13 artifacts used from Scala 3 (CrossVersion.for3Use2_13).
  val spark = "3.5.10"

  // Hadoop (Java artifacts).
  val hadoop = "3.4.1"

  // JSON (uPickle / ujson).
  val upickle = "4.4.3"

  // Test framework (MUnit everywhere).
  val munit = "1.3.6"

  // Logging API and the runtime implementation.
  val slf4j = "2.0.20"
  val logback = "1.5.38"

  // AWS SDK for Java v2. One version for every software.amazon.awssdk module
  // (sbt cannot import the Maven BOM, so each module is pinned to this value).
  // Must include the s3vectors and neptunedata modules.
  val awsSdk = "2.59.9"

  // Services container base image (exact version tag, not a digest).
  val runtimeBaseImage = "eclipse-temurin:17.0.21_9-jre-noble"
}
