# Phase 14 work order 12: build-engineer (entrypoints in the jars and image; EMR Spark runtime compatibility)

Date: 2026-11-27. Routed by: orchestrator. Agent: `build-engineer`. Requirements: `docs/agent-runs/phase-14/prompt.md`.
No AWS calls. Docker is not installed on this Mac; do not pretend an image was built.

## Ownership and boundaries
- Write only `build.sbt`, `project/**` structure (not ledger version values), `packaging/**`, `.gitignore`.
- Any version value change is `dependency-updater` territory; a major upgrade needs human approval. Report, do not edit.

## Inputs
- `04-hadoop-agent-report.md` (RISKS 1–2, MANUAL ACTION REQUIRED, build-engineer item)
- `07-spark-agent-report.md` (RISKS 1: Scala 3 / spark `_2.13` jar vs EMR `emr-7.9.0` Spark, believed Scala 2.12)
- `10-services-agent-report.md` (loader main class; it must be runnable from the services image)

## Work
1. `hadoop`: `Compile / mainClass := Some("scholarchain.hadoop.LocalPipeline")` and
   `assembly / mainClass := Some("scholarchain.hadoop.EmrPipeline")`. Keep `sbt hadoop/run` documented behaviour.
2. `sparkAnalytics`: `assembly / mainClass := Some("scholarchain.spark.CollaborationJob")`.
3. Services image (`sbt dockerLocal`): the loader is the `load` subcommand of `scholarchain.services.Main` (report 10).
   Pin `services` `Compile / mainClass := Some("scholarchain.services.Main")` so the image start script stays stable,
   and confirm from the generated `target/docker/stage` start script that `bin/scholarchain-services load ...` runs it.
   Report the exact ECS container command.
4. EMR Spark runtime compatibility (spark report RISKS 1). Establish the facts from the build: which Scala binary
   version the Spark job jar needs at runtime, what the assembly includes or excludes (Spark is Provided), and
   whether the job can run on a cluster whose Spark is built for Scala 2.12. List the realistic options with what each
   changes (build target, bundling a Scala 2.13 Spark distribution and running its spark-submit on YARN via EMR
   bootstrap, EMR Serverless/EKS custom image, or other). Do not implement an option that changes the runtime target
   or versions; that is a human decision. Mark any EMR fact you cannot verify locally as UNVERIFIED (infra-engineer
   will check it against AWS documentation).

## Done
`.claude/hooks/run-sbt-check.sh` PASSED, exact result in the report; `sbt packageJobs` output jars show the
Main-Class in their manifests (paste `unzip -p <jar> META-INF/MANIFEST.MF | grep Main-Class`).
