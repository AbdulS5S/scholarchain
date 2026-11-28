// ScholarChain sbt build. Owner: build-engineer (docs/agents.md).
//
// Environment-variable input surface: NONE.
//   Build behavior does not read any environment variable. (sbt and the JVM
//   themselves honor JAVA_HOME, SBT_OPTS, and JAVA_OPTS; the build does not
//   read them.) Any future variable must be listed here before it is used.
//
// Versions: every library version is referenced through Versions.<name>
// (project/Versions.scala). No literal library versions appear here.
//
// Module DAG (CLAUDE.md "Module boundaries"); verified by `checkModuleGraph`
// against project/ModuleGraph.scala on every `sbt check`:
//   core              -> (nothing)
//   hadoop            -> core
//   entityResolution  -> core
//   sparkAnalytics    -> core, entityResolution
//   storage           -> core
//   rag               -> core, storage
//   services          -> core, storage, rag      (nothing depends on services)
//   tests             -> every module, test scope only ("test->compile;test->test")
//   datasets          -> (nothing); dataset validation tests in datasets/tests
//
// Test selection (MUnit everywhere):
//   * Tests that need AWS or a local emulator are tagged with an MUnit tag
//     named "aws" or "emulator" (for example `val Aws = new munit.Tag("aws")`
//     and `test("...".tag(Aws))`). Every `test`/`testOnly` run in this build
//     excludes those tags (--exclude-tags=aws,emulator), so `sbt check` never
//     needs AWS, credentials, network services, or emulators.
//   * "Contract tests that do not need AWS" are, mechanically, test classes
//     whose name ends in `ContractSuite` (in any project) and that carry
//     neither tag. The `contractTest` alias runs exactly those; `check` runs
//     them explicitly and then runs every test.
//
// Aliases:
//   fmt          scalafmtAll + scalafmtSbt
//   check        format checks, module graph check, compile and Test/compile
//                with fatal warnings, entrypoint check, contract tests,
//                all tests, markTestRun
//   contractTest testOnly *ContractSuite (AWS and emulator tags excluded)
//   packageJobs  assembly jars for hadoop and sparkAnalytics (Provided excluded);
//                Main-Class: EmrPipeline and CollaborationJob (project/Entrypoints.scala)
//   dockerLocal  build the services image into the local Docker daemon; never pushes;
//                always linux/amd64 (project/ContainerImage.scala, checkImagePlatform)

ThisBuild / organization := "scholarchain"
ThisBuild / version := "0.1.0-dev"
ThisBuild / scalaVersion := Versions.scala3
ThisBuild / versionScheme := Some("early-semver")

// Fail resolution on cross-version suffix conflicts (_2.13 vs _3) and on
// version conflicts that sbt would otherwise evict silently.
ThisBuild / conflictWarning := ConflictWarning.default("scholarchain")

lazy val markTestRun =
  taskKey[Unit]("Run every required test, then write .claude/.last-test-run only if all passed")
lazy val clearTestMarker =
  taskKey[Unit]("Replace .claude/.last-test-run with result=RUNNING before any test runs")
lazy val checkModuleGraph =
  taskKey[Unit]("Fail unless project dependencies match the CLAUDE.md module DAG")
lazy val checkEntrypoints =
  taskKey[Unit]("Fail unless the pinned main classes match project/Entrypoints.scala")
lazy val checkImagePlatform =
  taskKey[Unit]("Fail unless the services image builds locally for project/ContainerImage.scala")

val munitFramework = TestFrameworks.MUnit

lazy val commonSettings: Seq[Setting[_]] = Seq(
  scalacOptions ++= Seq(
    "-encoding",
    "utf8",
    "-release",
    Versions.javaRelease,
    "-deprecation",
    "-feature",
    "-unchecked",
    "-explain-types",
    "-Wunused:all",
    "-Wvalue-discard",
    "-Werror"
  ),
  javacOptions ++= Seq("--release", Versions.javaRelease, "-Xlint:all", "-Werror"),
  // Exclude AWS- and emulator-dependent tests from every test run.
  Test / testOptions += Tests.Argument(munitFramework, "--exclude-tags=aws,emulator"),
  // Local `run` sees Provided dependencies (Hadoop, Spark) like the tests do.
  Compile / run := Defaults
    .runTask(Compile / fullClasspath, Compile / run / mainClass, Compile / run / runner)
    .evaluated,
  // Deterministic test order.
  Test / parallelExecution := false,
  publish / skip := true
)

// Spark and Hadoop on Java 17 need these module openings in forked JVMs.
lazy val jvmOpens: Seq[String] = Seq(
  "--add-opens=java.base/java.lang=ALL-UNNAMED",
  "--add-opens=java.base/java.lang.invoke=ALL-UNNAMED",
  "--add-opens=java.base/java.lang.reflect=ALL-UNNAMED",
  "--add-opens=java.base/java.io=ALL-UNNAMED",
  "--add-opens=java.base/java.net=ALL-UNNAMED",
  "--add-opens=java.base/java.nio=ALL-UNNAMED",
  "--add-opens=java.base/java.util=ALL-UNNAMED",
  "--add-opens=java.base/java.util.concurrent=ALL-UNNAMED",
  "--add-opens=java.base/sun.nio.ch=ALL-UNNAMED",
  "--add-opens=java.base/sun.nio.cs=ALL-UNNAMED",
  "--add-opens=java.base/sun.security.action=ALL-UNNAMED",
  "--add-opens=java.base/sun.util.calendar=ALL-UNNAMED"
)

lazy val forkedJvmSettings: Seq[Setting[_]] = Seq(
  Test / fork := true,
  Test / javaOptions ++= jvmOpens,
  run / fork := true,
  run / javaOptions ++= jvmOpens
)

// Job jars: Provided dependencies (Hadoop, Spark) are not on the Runtime
// classpath, so sbt-assembly leaves them out. Tests are not run by assembly.
lazy val jobAssemblySettings: Seq[Setting[_]] = Seq(
  assembly / test := {},
  assembly / assemblyJarName := s"${name.value}-job-${version.value}.jar",
  assembly / assemblyMergeStrategy := {
    case PathList("META-INF", "services", _*) => MergeStrategy.concat
    case PathList("META-INF", "versions", _, "module-info.class") => MergeStrategy.discard
    case "module-info.class" => MergeStrategy.discard
    case PathList("META-INF", xs @ _*)
        if xs.lastOption
          .exists(f => f.endsWith(".SF") || f.endsWith(".DSA") || f.endsWith(".RSA")) =>
      MergeStrategy.discard
    case x =>
      val old = (assembly / assemblyMergeStrategy).value
      old(x)
  }
)

lazy val core = (project in file("modules/core"))
  .settings(commonSettings)
  .settings(name := "scholarchain-core", libraryDependencies ++= Dependencies.coreDeps)

lazy val hadoop = (project in file("modules/hadoop"))
  .dependsOn(core)
  .settings(commonSettings, forkedJvmSettings, jobAssemblySettings)
  .settings(
    name := "scholarchain-hadoop",
    libraryDependencies ++= Dependencies.hadoopDeps,
    // Two mains: `sbt hadoop/run` stays the local pipeline; the job jar's
    // Main-Class is the EMR entrypoint (hadoop jar <jar> with no class name).
    Compile / mainClass := Some(Entrypoints.hadoopRun),
    assembly / mainClass := Some(Entrypoints.hadoopJob)
  )

lazy val entityResolution = (project in file("modules/entity-resolution"))
  .dependsOn(core)
  .settings(commonSettings)
  .settings(
    name := "scholarchain-entity-resolution",
    libraryDependencies ++= Dependencies.entityResolutionDeps
  )

lazy val sparkAnalytics = (project in file("modules/spark"))
  .dependsOn(core, entityResolution)
  .settings(commonSettings, forkedJvmSettings, jobAssemblySettings)
  .settings(
    name := "scholarchain-spark",
    libraryDependencies ++= Dependencies.sparkDeps,
    assembly / mainClass := Some(Entrypoints.sparkJob)
  )

lazy val storage = (project in file("modules/storage"))
  .dependsOn(core)
  .settings(commonSettings)
  .settings(name := "scholarchain-storage", libraryDependencies ++= Dependencies.storageDeps)

lazy val rag = (project in file("modules/rag"))
  .dependsOn(core, storage)
  .settings(commonSettings)
  .settings(name := "scholarchain-rag", libraryDependencies ++= Dependencies.ragDeps)

// Composition root and the only container image. Built with sbt-native-packager
// (JavaAppPackaging + DockerPlugin); the generated Dockerfile lives in target/.
lazy val services = (project in file("modules/services"))
  .dependsOn(core, storage, rag)
  .enablePlugins(JavaAppPackaging, DockerPlugin)
  .settings(commonSettings)
  .settings(
    name := "scholarchain-services",
    libraryDependencies ++= Dependencies.servicesDeps,
    // The image start script bin/scholarchain-services runs this class; the
    // API is the default and the loader is its `load` subcommand.
    Compile / mainClass := Some(Entrypoints.servicesMain),
    dockerBaseImage := Versions.runtimeBaseImage,
    dockerRepository := None,
    dockerUsername := None,
    dockerUpdateLatest := false,
    // Always build for the Fargate CPU (X86_64), on any host. Plain
    // `docker build --platform` loads into the local daemon; buildx platforms
    // would push (see project/ContainerImage.scala).
    dockerBuildOptions ++= Seq("--platform", ContainerImage.platform),
    Docker / packageName := "scholarchain-services",
    Docker / version := version.value,
    // Non-root runtime user.
    Docker / daemonUser := "scholarchain",
    Docker / daemonUserUid := Some("10001"),
    Docker / daemonGroup := "scholarchain",
    Docker / daemonGroupGid := Some("10001"),
    // Container-aware, percentage-based heap sizing.
    bashScriptExtraDefines ++= Seq(
      """addJava "-XX:InitialRAMPercentage=50.0"""",
      """addJava "-XX:MaxRAMPercentage=75.0"""",
      """addJava "-XX:+ExitOnOutOfMemoryError""""
    )
  )

// Cross-module adversarial tests (test-engineer writes tests/**). Every edge is
// test scope only; production code never depends on this project. Spark
// (Provided in sparkAnalytics) is added in Test scope through
// Dependencies.testsDeps; forkedJvmSettings gives Spark suites here the same
// forked JVM and --add-opens options as the spark module.
lazy val tests = (project in file("tests"))
  .dependsOn(
    core % "test->compile;test->test",
    hadoop % "test->compile;test->test",
    entityResolution % "test->compile;test->test",
    sparkAnalytics % "test->compile;test->test",
    storage % "test->compile;test->test",
    rag % "test->compile;test->test",
    services % "test->compile;test->test"
  )
  .settings(commonSettings, forkedJvmSettings)
  .settings(name := "scholarchain-tests", libraryDependencies ++= Dependencies.testsDeps)

// Dataset validation tests (dataset-engineer writes datasets/tests/**).
lazy val datasets = (project in file("datasets/tests"))
  .settings(commonSettings)
  .settings(
    name := "scholarchain-datasets",
    libraryDependencies ++= Dependencies.datasetsDeps,
    // Tests resolve datasets/manifest.yaml and friends from the repository root.
    Test / baseDirectory := (ThisBuild / baseDirectory).value
  )

lazy val aggregated: Seq[ProjectReference] = Seq(
  core,
  hadoop,
  entityResolution,
  sparkAnalytics,
  storage,
  rag,
  services,
  tests,
  datasets
)

// Every aggregated project's Test configuration (used by markTestRun).
lazy val testFilter =
  ScopeFilter(inAggregates(ThisProject, includeRoot = false), inConfigurations(Test))

lazy val root = (project in file("."))
  .aggregate(aggregated: _*)
  .settings(
    name := "scholarchain",
    publish / skip := true,
    checkModuleGraph := {
      val classpath = buildDependencies.value.classpath
      val refs = buildStructure.value.allProjectRefs
      val wired = refs.map { r =>
        r.project -> classpath.getOrElse(r, Nil).map(d => d.project.project -> d.configuration)
      }.toMap
      val problems = ModuleGraph.violations(wired)
      if (problems.nonEmpty)
        sys.error(problems.mkString("Module graph violates CLAUDE.md:\n  ", "\n  ", ""))
      streams.value.log.info(s"Module graph matches CLAUDE.md (${wired.size} projects)")
    },
    checkEntrypoints := {
      import Entrypoints.Pin
      val pins = Seq(
        Pin(
          "hadoop / Compile / mainClass",
          Entrypoints.hadoopRun,
          (hadoop / Compile / mainClass).value,
          (hadoop / Compile / discoveredMainClasses).value
        ),
        Pin(
          "hadoop / assembly / mainClass",
          Entrypoints.hadoopJob,
          (hadoop / assembly / mainClass).value,
          (hadoop / Compile / discoveredMainClasses).value
        ),
        Pin(
          "sparkAnalytics / assembly / mainClass",
          Entrypoints.sparkJob,
          (sparkAnalytics / assembly / mainClass).value,
          (sparkAnalytics / Compile / discoveredMainClasses).value
        ),
        Pin(
          "services / Compile / mainClass",
          Entrypoints.servicesMain,
          (services / Compile / mainClass).value,
          (services / Compile / discoveredMainClasses).value
        )
      )
      val problems = Entrypoints.violations(pins)
      if (problems.nonEmpty)
        sys.error(
          problems.mkString("Entrypoints differ from project/Entrypoints.scala:\n  ", "\n  ", "")
        )
      streams.value.log.info(s"Entrypoints pinned as stated (${pins.size} pins)")
    },
    checkImagePlatform := {
      val command = (services / dockerBuildCommand).value
      // The plugin may read either scope; both must stay empty (no buildx push).
      val buildx =
        ((services / dockerBuildxPlatforms).value ++
          (services / Docker / dockerBuildxPlatforms).value).distinct
      val problems = ContainerImage.violations(command, buildx)
      if (problems.nonEmpty)
        sys.error(problems.mkString("Services image build is wrong:\n  ", "\n  ", ""))
      streams.value.log.info(s"Services image builds locally for ${ContainerImage.platform}")
    },
    clearTestMarker := {
      val marker = (ThisBuild / baseDirectory).value / ".claude" / ".last-test-run"
      // Overwrite any earlier marker first: a failed or aborted run must never
      // leave a PASSED marker behind.
      IO.write(marker, s"time=${java.time.Instant.now()}\nresult=RUNNING\n")
      streams.value.log.info(s"markTestRun: reset $marker to result=RUNNING")
    },
    // Def.sequential guarantees clearTestMarker finishes before any test starts,
    // and markTestRun always runs the full required test set itself, so it can
    // never write PASSED on the strength of an earlier invocation.
    markTestRun := Def
      .sequential(
        clearTestMarker,
        Def.task {
          // `test` fails the task when any test fails, so nothing below runs then.
          val _ = test.all(testFilter).value
          val outputs = executeTests.all(testFilter).value
          val base = (ThisBuild / baseDirectory).value
          val log = streams.value.log
          val suites = outputs.flatMap(_.events.values)
          val passed = suites.map(_.passedCount).sum
          val failed = suites.map(s => s.failureCount + s.errorCount).sum
          val skipped = suites.map(s => s.skippedCount + s.ignoredCount + s.canceledCount).sum
          val overall = outputs.map(_.overall).foldLeft[TestResult](TestResult.Passed) {
            case (TestResult.Passed, r) => r
            case (acc, _) => acc
          }
          val marker = base / ".claude" / ".last-test-run"
          val gitHead = scala.util
            .Try(
              scala.sys.process
                .Process(Seq("git", "rev-parse", "HEAD"), base)
                .!!(scala.sys.process.ProcessLogger(_ => ()))
                .trim
            )
            .toOption
            .filter(_.nonEmpty)
            .getOrElse("unknown")
          def content(result: String) =
            s"""time=${java.time.Instant.now()}
               |result=$result
               |projects=${outputs.size}
               |suites=${suites.size}
               |passed=$passed
               |failed=$failed
               |skipped=$skipped
               |git_head=$gitHead
               |run_id=${java.util.UUID.randomUUID()}
               |""".stripMargin
          if (overall != TestResult.Passed || failed > 0) {
            IO.write(marker, content("FAILED"))
            throw new MessageOnlyException(
              s"markTestRun: test result $overall; marker says result=FAILED"
            )
          }
          if (suites.isEmpty) {
            IO.write(marker, content("FAILED"))
            throw new MessageOnlyException(
              "markTestRun: 0 test suites ran; refusing to write result=PASSED"
            )
          }
          IO.write(marker, content("PASSED"))
          log.info(s"markTestRun: wrote $marker (suites=${suites.size}, passed=$passed)")
        }
      )
      .value
  )

addCommandAlias("fmt", "; scalafmtAll ; scalafmtSbt")
addCommandAlias("contractTest", "testOnly *ContractSuite")
addCommandAlias(
  "check",
  "; clearTestMarker ; scalafmtCheckAll ; scalafmtSbtCheck ; checkModuleGraph ; Compile/compile ; Test/compile ; checkEntrypoints ; checkImagePlatform ; testOnly *ContractSuite ; markTestRun"
)
addCommandAlias("packageJobs", "; hadoop/assembly ; sparkAnalytics/assembly")
addCommandAlias("dockerLocal", "services/Docker/publishLocal")
