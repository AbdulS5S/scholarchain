# Pipeline run record: exp-a-dblp-1 (dev) - FAILED

- Executor: deploy-engineer (script run); this record filed by deploy-engineer on the human's instruction ("file the run, deploy, and smoke-test records")
- Commit: 2c8e73b56ea80838818d1d411903e2a6b15c2f78
- Deployed release at run time: dev-2c8e73b-001 (releases/records/dev-2c8e73b-001.yaml; smoke FAILED, see below)
- Invocation: `infra/scripts/run-pipeline.sh dev --run-label exp-a-dblp-1 --input-prefix raw/exp-a-dblp-2026-11-01/ --max-instances 5 --wait-seconds 2700`
- Bounds (script INTENT line): max_instances=5 approved=5 threshold=10 wait_seconds=2700
- Log: releases/pipeline-runs/dev-exp-a-dblp-1-20261130T204916Z-failed.log (verbatim copy of /tmp/scholarchain-release/exp-a-dblp-1-2c8e73b56ea8.log)
- Script record: releases/pipeline-runs/exp-a-dblp-1-2c8e73b56ea8-wait-exceeded.json (verbatim copy of /tmp/scholarchain-release/exp-a-dblp-1-2c8e73b56ea8-wait-exceeded.json; written by deploy-engineer from the log because run-pipeline.sh writes no pipeline-run.v1 record on wait-exceeded). Its "UNKNOWN"/"may still be running" fields are superseded by the final outcome section below; the copy is kept unchanged.
- Execution: arn:aws:states:us-east-1:188382149954:execution:scholarchain-dev-pipeline:exp-a-dblp-1-2c8e73b56ea8
- Snapshot: input s3://scholarchain-dev-raw-188382149954/raw/exp-a-dblp-2026-11-01/ objects=1 bytes=52528217 listing_sha256=aa27fe67c37e21bdd2408107452bd5cabacf3d222b84aa85ddfb41295f304239 dataset_manifest_sha256=6237ae95b0550474c43f63f3f49140c7c5f48ec097d0567f677f55f1b7ec551e
- Entrypoints: hadoop_main=scholarchain.hadoop.EmrPipeline spark_main=scholarchain.spark.CollaborationJob
- Planned outputs: hadoop s3://scholarchain-dev-curated-188382149954/curated/hadoop/v1/run=exp-a-dblp-1-2c8e73b56ea8/, spark s3://scholarchain-dev-curated-188382149954/graph/spark/v1/run=exp-a-dblp-1-2c8e73b56ea8/

## Script result (from the log)

- Wrapper start 2026-11-30T20:49:16Z; execution started 20:49:36Z
- Last poll: status=RUNNING elapsed=2710s
- SCHOLARCHAIN_PIPELINE_WAIT_EXCEEDED after=2700s; wait-execution failed exit=1 at 2026-11-30T21:34:46Z
- SCHOLARCHAIN_EXIT script=run-pipeline.sh code=1 time=2026-11-30T21:34:46Z
- The execution was RUNNING when the script exited.

## Final outcome (orchestrator read-only observations, not script output)

Observed by the orchestrator through read-only AWS calls with the human's scholarchain profile at 2026-11-30T22:09-22:12Z, as relayed in the work order. deploy-engineer made no AWS calls for this record.

- Human action: the human extended the cutoff to 22:04:37Z and then terminated the cluster from their own terminal.
- EMR cluster j-074196237DTTJQI0E2NQ: TERMINATED, reason USER_REQUEST "Terminated by user request", end 22:09:11Z; NormalizedInstanceHours 80
- Steps: hadoop-normalize COMPLETED 20:55:04Z-21:03:46Z; spark-graph started 21:08:16Z, CANCELLED
- Step Functions execution: FAILED, error PipelineFailed, stopDate 22:12:14Z, after the cleanup (terminate) task succeeded at 22:12:14Z
- Capacity: 3 on-demand m5.xlarge (1 master, 2 core) created 20:49:45-20:50:18Z; managed scaling added 2 TASK instances (fleet if-2976GG5O7A623) at 21:00:18Z, 5 total until termination (within the approved 5; threshold 10)
- Estimated EMR compute cost: about 1.50 USD (about 6.27 instance-hours x 0.24 USD/h). UNVERIFIED rates; orchestrator estimate. The authoritative derived figure is being produced by experiment-engineer under experiments/results/derived/exp-a-hadoop-spark-baseline/.

## Not recorded

- Hadoop counters, rejected counts, output checksums, Spark runId, and whether the Hadoop output prefix is complete: not collected (no AWS calls by deploy-engineer).
- Cause of the spark-graph step's duration: not diagnosed here (incident-responder territory if the human asks).

## Release context: dev-2c8e73b-001

- Smoke test (releases/deployments/dev-2c8e73b-001-smoke.json) failed on one check only: api-readyz healthy_targets=0. All other checks passed; api HTTP check skipped.
- Not rolled back. Pending human decision: /incident or /rollback (rollback target dev-846afd8-001, releases/records/dev-846afd8-001.yaml; executed by incident-responder).

## Outcome

FAILED: script exit 1 on the wait limit; execution finally FAILED (PipelineFailed) after the human terminated the cluster. No retry, no second run, no loader.
