---
description: Route a bounded ScholarChain pipeline run (Hadoop, entity resolution, Spark, load) to deploy-engineer through approved scripts only
argument-hint: <environment> <dataset-sample-id> <max-records> [stages]
disable-model-invocation: true
---

# /run-pipeline

Responsible agent: **deploy-engineer**. This is a human-only command
(`disable-model-invocation: true`): the human invokes `/run-pipeline`, and the
orchestrator then routes this work order to deploy-engineer. Local runs on
committed samples are done by the stage owner inside its own work order; this
command is for cloud runs, including EMR sample runs that hadoop-engineer or
spark-engineer report as needed.

Arguments: `$ARGUMENTS`

## Gates

1. A human approval in this conversation names the environment, dataset sample
   id, maximum records, maximum EMR instances (at or below
   `SCHOLARCHAIN_MAX_EMR_INSTANCES`, default 10, unless the approval states a
   cost estimate and a higher limit), and a time limit.
2. The working tree is clean and `sbt check` passed on `HEAD`.
3. `infra/scripts/run-pipeline.sh` exists at `HEAD` and passes `bash -n`.
4. The dataset sample is listed in `datasets/manifest.yaml` with a license
   record.

## Work order for deploy-engineer

- Run only `infra/scripts/run-pipeline.sh <environment> <dataset-sample-id>
  --max-records <n> --max-instances <n> --timeout <minutes> [--stages ...]`.
  Never run `aws emr`, `aws s3`, or storage loaders directly.
- Collect counters, rejected-record counts, output checksums, and timings.
- Write a new record under `releases/pipeline-runs/`.
- Stop at the first failed stage; do not retry with larger bounds.

Next gate: the stage owners verify deterministic output and invariants from the
run record.
