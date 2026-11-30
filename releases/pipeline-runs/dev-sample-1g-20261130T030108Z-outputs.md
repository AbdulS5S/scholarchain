# Addendum: outputs of pipeline run sample-1g (dev)

- Adds to: releases/pipeline-runs/dev-sample-1g-20261130T030108Z-succeeded.md (not modified)
- Script run record: releases/pipeline-runs/sample-1g-d5d1c5e7fc91.json
- Writer: deploy-engineer, from facts the orchestrator gathered through read-only AWS inspection. deploy-engineer made no AWS calls for this addendum.
- Commit: d5d1c5e7fc914a935ceffac43ac7bd34a870f87b

## EMR and orchestration

- EMR cluster: j-0203483FFOIIX5ABCQA, 3/3 instances, 0 failed
- Step hadoop-normalize: 2026-11-30T03:07:31Z to about 03:11:58Z, COMPLETED
- Step spark-graph: about 2026-11-30T03:12:45Z to about 03:17:46Z, COMPLETED
- Afterwards the cluster was TERMINATED, with 0 active clusters
- Step Functions execution arn:aws:states:us-east-1:188382149954:execution:scholarchain-dev-pipeline:sample-1g-d5d1c5e7fc91: SUCCEEDED

## Spark output

- spark_out: s3://scholarchain-dev-curated-188382149954/graph/spark/v1/run=sample-1g-d5d1c5e7fc91/
- Contents: 20 table prefixes, plus `_load-manifests/`, `_plans/`, `_run-manifest.json` (7569 bytes), `_stage-metrics.json` (487547 bytes)
- Spark runId: run:sc:v1:58310ce7e4e5fc8451df93c7172d2896 (`recorded.runId` in `_run-manifest.json` and `runId` in `_load-manifests/neptune.json`)

## Reproducibility

The Spark runId matches the runId from the local MinIO verification
(docs/agent-runs/phase-14/02-command-output/46-verify-spark213-local.txt).
The cloud run therefore reproduced the local result for the same input.

## Outcome

This is the first end-to-end pipeline run in dev to succeed (Hadoop normalize, then Spark graph).
The loader is not part of this run. The loader is recorded separately in
releases/pipeline-runs/dev-loader-sample-1g-20261130T032554Z-failed.md.
