# Phase 14 work order 06: spark-engineer (CollaborationJob on EMR with S3 paths)

Date: 2026-11-27. Routed by: orchestrator. Agent: `spark-engineer`. Requirements: `docs/agent-runs/phase-14/prompt.md`.
No AWS calls.

## Ownership and boundaries
- Write only under `modules/spark/**`. New library deps or assembly changes → `BLOCKED-ON OWNER: build-engineer`.

## Context
The state machine (`infra/terraform/modules/workflow/main.tf`, around line 290) runs
`spark-submit --deploy-mode cluster --class <spark_main_class> <jar> --hadoop <spark.hadoopOut> --out <spark.out>`,
with both paths `s3://` URIs. `CollaborationJob.main` (`modules/spark/.../CollaborationJob.scala`, line ~818) is the
target. The hadoop-engineer's EMR entrypoint report is in `docs/agent-runs/phase-14/04-hadoop-agent-report.md`
(its output layout is Spark's input).

## Work
1. Check that `CollaborationJob` works when both paths are `s3://` URIs in cluster mode: no local `java.io.File` or
   `Paths` use on those paths, no `.master("local")` hard-coded, manifests written through the Hadoop FileSystem API,
   a run id argument for provenance. Fix what does not.
2. Make sure it reads the layout the hadoop EMR entrypoint writes.
3. A feature test with `file://` URIs proving the behaviour (fails before, passes after) if you changed anything;
   otherwise point at the existing tests that prove it and state behaviour is unchanged.

## Done
`.claude/hooks/run-sbt-check.sh` PASSED, exact result in the report. Report the main class and args for infra-engineer.

## Added after storage report 01 (orchestrator decision 02)
4. Also write a JSON Lines copy of every table listed in the `neptune` and `dynamodb` load manifests (same rows,
   same columns, deterministic order), and record its location and row count in the manifests, so that
   `scholarchain.storage.SparkRows.parseJsonLines` / `SparkLoadManifest.parse` (`modules/storage/.../SparkLoad.scala`)
   can read it. Do not edit storage; if the manifest shape must change, report the exact change for storage-engineer.
5. Write the metric evidence copy under `graph/metrics/v1/run=<hash>/` if that belongs to the Spark output
   (storage report 01, RISKS 3); otherwise say who should.
