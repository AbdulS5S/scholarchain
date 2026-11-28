# Phase 14 work order 03: hadoop-engineer (S3-capable EMR entrypoint)

Date: 2026-11-27. Routed by: orchestrator. Agent: `hadoop-engineer`. Requirements: `docs/agent-runs/phase-14/prompt.md`.
No AWS calls; everything is tested locally.

## Ownership and boundaries
- Write only under `modules/hadoop/**`. `hadoop` depends only on `core`. New library deps → `BLOCKED-ON OWNER: build-engineer`.
- Do not change the Terraform; report what infra-engineer must set instead.

## Context
Phase 12 left this open: "hadoop-engineer (S3-capable EMR entrypoint)". The only entrypoint is
`modules/hadoop/src/main/scala/scholarchain/hadoop/LocalPipeline.scala`, which forces `fs.defaultFS=file:///` and reads
`datasets/samples`. The pipeline state machine (`infra/terraform/modules/workflow/main.tf`, around lines 231–295) runs
`s3://<artifacts>/jars/<sha>/scholarchain-hadoop-job.jar` as an EMR step with `Args = $.hadoop.args` and an optional
`MainClass` (`var.hadoop_main_class`, empty today, so the jar manifest's Main-Class is used). Spark then reads
`$.spark.hadoopOut`. Look at `infra/scripts/run-pipeline.sh` for the exact input it builds (`--input-prefix raw/<...>`).

## Work
1. An EMR entrypoint that takes input and output URIs (`s3://` and, for tests, `file://`), uses the cluster's
   Hadoop configuration (no forced local FS), runs the same jobs as `LocalPipeline`, writes rejected records with
   reason codes, and records provenance (source dataset, record id, stage+version, run id; run id passed as an arg).
   Fail with a clear nonzero exit on bad args or a non-empty output path. Keep output deterministic.
2. Make sure the assembly jar's Main-Class (or a documented `hadoop_main_class`) points at it; if the manifest setting
   lives in `build.sbt`, report the exact change for build-engineer instead.
3. A feature test that runs the entrypoint end to end over `file://` URIs on the committed samples and checks it
   matches `LocalPipeline` output.

## Done
`.claude/hooks/run-sbt-check.sh` PASSED, exact result in the report. Report the entrypoint's class name and args so
infra-engineer can wire `hadoop_main_class` and `run-pipeline.sh`.
