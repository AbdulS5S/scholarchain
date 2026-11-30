# Loader run record: sample-1g (dev), FAILED

- Executor: the human, from their own terminal (not deploy-engineer)
- Writer: deploy-engineer, from facts the orchestrator supplied. deploy-engineer made no AWS calls and did not read the task log.
- Input run: releases/pipeline-runs/dev-sample-1g-20261130T030108Z-succeeded.md and releases/pipeline-runs/dev-sample-1g-20261130T030108Z-outputs.md
- ECS task definition: scholarchain-dev-loader:7
- Task: a01b33c30e044033a23da4e5fdbcb7ee, exit code 1
- Start (from the record name): 2026-11-30T03:25:54Z

## load-report.v1

- status: FAILED
- expectedRunId = runId = run:sc:v1:58310ce7e4e5fc8451df93c7172d2896 (the runId check passed)

### Evidence copies (written)

| Table | Rows |
|---|---|
| metrics/metrics | 46 |
| metrics/communities | 46 |
| metrics/bridges | 46 |
| coauthor_edges/coauthor_edges | 24 |

The keys are under `graph/metrics/v1/run=58310ce7…` and `graph/coauthor_edges/v1/run=58310ce7…`. Each has an `evidence-manifest.json`.

### Graph target: neptune

| Input | rowsRead |
|---|---|
| affiliated_with | 2 |
| authored | 30 |
| coauthor_edges | 24 |
| institutions | 2 |
| nodes | 50 |
| work_edges | 12 |

- written: 0
- rejected: 120 (reason WRITE_FAILED)

## Failure

- First specific error: `SdkClientException: Unable to execute HTTP request: Read timed out` (cause `SocketTimeoutException`)
- Request: POST https://scholarchain-dev-graph.cluster-c05ko6qm40b8.us-east-1.neptune.amazonaws.com:8182/loader
- The request timed out after about 35 s (2026-11-30T03:25:59Z to 03:26:34Z)
- Cause: the Neptune security group has no egress rule, so the Neptune bulk loader could not reach S3.
- Fix: a `neptune_s3` egress rule, prepared by infra-engineer (uncommitted, in infra/terraform/modules/network/main.tf). It needs a plan, review, and an approved deploy before any retry.

## Security note

- The task's log stream also contains AWS SDK DEBUG lines that include the task role's temporary session token. This happened because the services image had no logging config.
- Fix: modules/services/src/main/resources/logback.xml, prepared by service-engineer (uncommitted).
- The orchestrator did not copy the log and has deleted its local copies. Do not copy that log stream into the repository.
- The human should decide whether to rotate or revoke the exposed task-role session and whether to delete or restrict that log stream.

## Outcome

FAILED. No retry has been made. A retry needs the network fix and the logging fix deployed through approved gates, plus a human-invoked run.
