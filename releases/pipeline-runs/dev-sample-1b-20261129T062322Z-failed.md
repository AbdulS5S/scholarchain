Pipeline run record: dev / sample-1b (FAILED)

Work order: /run-pipeline dev sample-1b 20 (one run, commit da2d30b, raw/sample-1/ 4 files 20 records, up to 5 instances)
Executor: deploy-engineer
Commit: da2d30b64c89d0899dc9d3f1215c6fd849db6b98 (re-confirmed 06:23:12Z; git status --porcelain empty; bash -n run-pipeline.sh ok)
sbt check (orchestrator evidence): exit=0 status=PASSED seq=579 time=2026-11-29T06:21:51Z head=da2d30b
dataset_manifest_sha256: 568a89b1b1893140fe9c6443ad54ce7585db7c0a8ff01bfe8200e989140239c1 (local shasum matches the script's record)
Input snapshot: s3://scholarchain-dev-raw-188382149954/raw/sample-1/ objects=4 bytes=12680 listing_sha256=601a1b98bfde681e05aa617a3679a7a162357a7b2346904a829442b96f967b77
Capacity: configured ceiling max_instances=5 (approved 5, threshold 10); effective EMR capacity 3 (primary 1 + core 2, no task fleet, so managed scaling cannot add nodes), per orchestrator read-only check.

Invocation:
  infra/scripts/run-pipeline.sh dev --run-label sample-1b --input-prefix raw/sample-1/ --max-instances 5 --wait-seconds 3600
  > /tmp/scholarchain-release/pipeline-sample-1b.log 2>&1
Start (wrapper): 2026-11-29T06:23:22Z  End (wrapper): 2026-11-29T06:25:13Z  Duration: 111 s
Execution start/end (record): 06:23:38Z / 06:25:12Z
Exit code: 1

Execution ARN: arn:aws:states:us-east-1:188382149954:execution:scholarchain-dev-pipeline:sample-1b-da2d30b64c89
Final status: FAILED (ExecutionFailed error=PipelineFailed)
Failing state: createCluster.sync (resource elasticmapreduce), error States.TaskFailed
Cause: EMR Status.State=TERMINATING, StateChangeReason Code=VALIDATION_ERROR,
  Message="EMR service role arn:aws:iam::188382149954:role/scholarchain-dev-emr-service is invalid"
EMR cluster: j-0722170V52RHL0WJUKU (run record says emr_cluster_id=unknown; id taken from the TaskFailed cause), NormalizedInstanceHours=0, State TERMINATING at failure time
EMR log prefix: s3://scholarchain-dev-logs-188382149954/emr/
Events queue: https://sqs.us-east-1.amazonaws.com/188382149954/scholarchain-dev-pipeline-events

Key lines:
  SCHOLARCHAIN_PIPELINE_STARTED execution=arn:aws:states:us-east-1:188382149954:execution:scholarchain-dev-pipeline:sample-1b-da2d30b64c89
  SCHOLARCHAIN_PIPELINE_STATUS execution=sample-1b-da2d30b64c89 status=FAILED elapsed=92s
  SCHOLARCHAIN_PIPELINE_RECORD .../infra/plans/dev/pipeline-runs/sample-1b-da2d30b64c89.json emr_cluster_id=unknown status=FAILED
  SCHOLARCHAIN_FAIL script=run-pipeline.sh reason=pipeline execution sample-1b-da2d30b64c89 ended FAILED
  SCHOLARCHAIN_EXIT script=run-pipeline.sh code=1 time=2026-11-29T06:25:13Z

Outputs: none produced (Hadoop and Spark steps never ran). Counters, rejected counts, Spark runId, output checksums: not applicable.
Smoke test: not run (pipeline failed before any output).
Retry: none, per approval ("Ask me before retrying").

Files:
  /tmp/scholarchain-release/pipeline-sample-1b.log      sha256 4fda30fccdea284477dabe046b1cbc6d0757c40283cf676ee502d9fad00666c8
  /tmp/scholarchain-release/pipeline-sample-1b.times
  /tmp/scholarchain-release/sample-1b-da2d30b64c89.json sha256 d362eb588f01b37c3d26a7d0ac4b07470e018d384c9e3a4e9a9c99fa6cc00372 (copy of infra/plans/dev/pipeline-runs/, git-ignored)
