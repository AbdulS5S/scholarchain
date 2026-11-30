# Addendum: cause of the failed sample-1f run (dev)

- Refers to: releases/pipeline-runs/dev-sample-1f-20261129T230109Z-failed.md (unchanged; this is a new file)
- Run: sample-1f-f646d3a55545, commit f646d3a55545b5f1e7d625d96be4eeccbb7914ba, environment dev
- Written by: deploy-engineer, 2026-11-29, from facts the orchestrator collected with read-only AWS calls and local checks. deploy-engineer made no AWS calls for this addendum.
- Step logs: releases/pipeline-runs/dev-sample-1f-20261129T230109Z-hadoop-step-stderr.txt and releases/pipeline-runs/dev-sample-1f-20261129T230109Z-hadoop-step-controller.txt (decompressed unchanged from the EMR step log files the orchestrator downloaded read-only)

## Cluster j-0742203785FYDRRGWBA

- Created 23:01:34Z. All 3 instances came up with 0 failures, so the KMS fix in dev-f646d3a-001 worked.
- BOOTSTRAPPING 23:03:13Z (Spark 2.13 bootstrap).
- WAITING "Cluster ready to run steps" 23:05:42Z.
- After the failure: TERMINATED "Terminated by user request". This is the state machine's terminate-on-failure path.
- 0 active clusters afterwards.
- No output under curated/hadoop/v1/run=sample-1f-f646d3a55545/.

## Failing step

- hadoop-normalize, s-02185103DU0SVJC2JDLZ: started 23:06:11Z, ended 23:06:13Z, exit code 2.
- stderr: "EmrPipeline: ERROR: unknown argument: scholarchain.hadoop.EmrPipeline"
- The controller log shows the command it ran: `hadoop jar .../scholarchain-hadoop-job.jar scholarchain.hadoop.EmrPipeline --input ...`

## Cause (confirmed)

The manifest of the hadoop job jar already sets Main-Class scholarchain.hadoop.EmrPipeline, and the state machine's HadoopJarStep also passes MainClass. `hadoop jar` therefore passed the class name to the program as its first argument, and EmrPipeline rejected it as an unknown argument. The Spark step (spark-submit --class) does not have this problem.

## Fix

infra-engineer is preparing the fix: stop passing MainClass in the HadoopJarStep. A new run needs a new approved work order.
