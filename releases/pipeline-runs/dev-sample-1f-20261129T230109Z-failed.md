# Pipeline run report: sample-1f (dev) - FAILED

- Executor: deploy-engineer
- Approval: human's message, as relayed by the orchestrator, for one dev run of sample-1f on f646d3a, raw/sample-1/ (4 files, 20 records), up to 5 instances
- Gates checked at 2026-11-29T23:01:01Z: HEAD f646d3a55545b5f1e7d625d96be4eeccbb7914ba; `git status --porcelain` empty; run-pipeline.sh tracked, unchanged from HEAD, `bash -n` OK
- Command: `infra/scripts/run-pipeline.sh dev --run-label sample-1f --input-prefix raw/sample-1/ --max-instances 5 --wait-seconds 3600 > /tmp/scholarchain-release/pipeline-sample-1f.log 2>&1; rc=$?`
- Exit code: 1 (SCHOLARCHAIN_EXIT code=1)
- Wrapper times (UTC): start 2026-11-29T23:01:09Z, end 2026-11-29T23:09:36Z (8m27s)
- Execution: arn:aws:states:us-east-1:188382149954:execution:scholarchain-dev-pipeline:sample-1f-f646d3a55545 (started 23:01:23Z, FAILED at 490s elapsed)
- EMR cluster: j-0742203785FYDRRGWBA. Capacity: 3 effective (1 primary, 2 core), ceiling 5, threshold 10
- Provisioning: got past it this time. The hadoop-normalize step was created at 23:06:04Z, so the KMS fix from dev-f646d3a-001 appears to work.
- Failing state: hadoop-normalize step s-02185103DU0SVJC2JDLZ (EMR addStep.sync, States.TaskFailed). Step start 23:06:11Z, end 23:06:13Z (about 2 s). FailureDetails.Reason "Unknown Error."
- Step log: s3://scholarchain-dev-logs-188382149954/emr/j-0742203785FYDRRGWBA/steps/s-02185103DU0SVJC2JDLZ/
- Execution failure: ExecutionFailed at 23:09:04Z, error PipelineFailed, "A pipeline state failed; see execution history and EMR step logs"
- Spark step: never ran. Planned outputs (probably empty or absent): hadoop s3://scholarchain-dev-curated-188382149954/curated/hadoop/v1/run=sample-1f-f646d3a55545/, spark s3://scholarchain-dev-curated-188382149954/graph/spark/v1/run=sample-1f-f646d3a55545/
- Counters, rejected counts, output checksums, Spark runId: none (no step produced output)
- Snapshot: 4 objects, 12680 bytes, listing_sha256 c8f56fcfa410a0867ab8965708699218c4cfd883242ea7454637824ef3918d8a, dataset_manifest_sha256 568a89b1b1893140fe9c6443ad54ce7585db7c0a8ff01bfe8200e989140239c1
- Retry: none. No AWS commands were run by deploy-engineer.
- Files: pipeline-sample-1f.{start,end,exit,log}, sample-1f-f646d3a55545.json (copy of infra/plans/dev/pipeline-runs/sample-1f-f646d3a55545.json, which git ignores), this report
