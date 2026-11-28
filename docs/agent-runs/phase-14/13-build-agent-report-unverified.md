# Phase 14 report 13: build-engineer, first attempt (FAILED: sbt unreachable; edits unverified)

Summary of the verbatim report (orchestrator-filed; the agent was re-sent the Done gate, final report follows as 13a).

STATUS: FAILED. Edits for items 1–3 made but never compiled: every `sbt` call failed with
`bash: /Users/abdulswork/Downloads/sbt/bin/sbt: Operation not permitted` (macOS privacy block on `~/Downloads`).
`.claude/hooks/run-sbt-check.sh` recorded `exit=126 status=FAILED seq=563 time=2026-11-27T12:18:11Z head=bccf3f1`
(seq 562 identical). Not a test or compile failure.

FILES CREATED: `project/Entrypoints.scala` (pins: hadoopRun=LocalPipeline, hadoopJob=EmrPipeline,
sparkJob=CollaborationJob, servicesMain=scholarchain.services.Main; `violations(pins)`).
FILES MODIFIED: `build.sbt` — hadoop `Compile / mainClass` and `assembly / mainClass`; sparkAnalytics
`assembly / mainClass`; services `Compile / mainClass`; new root task `checkEntrypoints` added to the `check` alias
after `Test/compile`.

Item 4 facts (from the build and the Nov 26 jars): Spark job is Scala 3.3.9 against `spark-sql_2.13`
(`CrossVersion.for3Use2_13`, Versions.spark 3.5.10); assembly excludes Spark, bundles scala-library 2.13.18 and the
Scala 3 library. It cannot run on a Spark built for Scala 2.12 (expect NoSuchMethodError/LinkageError;
userClassPathFirst or shading does not fix it). Hadoop jar uses only Java Hadoop APIs (should work; UNVERIFIED).
Options, none implemented: (a) build Spark path for Scala 2.12 (cross-build/rewrite of sparkAnalytics, core,
entity-resolution); (b) bootstrap an Apache `spark-3.5.x-bin-hadoop3-scala2.13` on EMR and run its spark-submit on
YARN; (c) EMR on EKS / Serverless custom image; (d) self-run Spark on EKS/ECS; (e) redesign the Spark stage.

Old jars (Nov 26): hadoop `Main-Class: scholarchain.hadoop.LocalPipeline` (must not be uploaded for EMR); spark
`Main-Class: scholarchain.spark.CollaborationJob`. Expected ECS loader override (UNVERIFIED until Docker/stage):
`["load","--spark-out","s3://<curated>/graph/spark/v1/run=<label>/","--run-id","run:sc:v1:<32 hex>"]`.
