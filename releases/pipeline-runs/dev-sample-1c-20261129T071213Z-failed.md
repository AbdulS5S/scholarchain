# Pipeline run record: dev sample-1c (FAILED)

- Run label: sample-1c, execution `sample-1c-7ef88b755cae`
- Execution ARN: arn:aws:states:us-east-1:188382149954:execution:scholarchain-dev-pipeline:sample-1c-7ef88b755cae
- Commit: 7ef88b755cae1f74751c3ca89e9594e776d37023 (clean tree, checked just before the run at 07:10:54Z)
- Release under test: dev-7ef88b7-001
- Approval: the human's own message approving one dev run of sample-1c on 7ef88b7, raw/sample-1/ (4 files, 20 records), up to 5 instances
- Bounds: max_instances=5 (approved 5, threshold 10), wait_seconds=3600. Effective EMR capacity is 3 instances (primary 1, core 2); the configured ceiling is 5
- Input: s3://scholarchain-dev-raw-188382149954/raw/sample-1/ objects=4 bytes=12680 listing_sha256=601a1b98bfde681e05aa617a3679a7a162357a7b2346904a829442b96f967b77
- dataset_manifest_sha256: 568a89b1b1893140fe9c6443ad54ce7585db7c0a8ff01bfe8200e989140239c1 (matches the local `shasum -a 256`)

## Invocation
`infra/scripts/run-pipeline.sh dev --run-label sample-1c --input-prefix raw/sample-1/ --max-instances 5 --wait-seconds 3600`
Output went to /tmp/scholarchain-release/pipeline-sample-1c.log.

- Wrapper start: 2026-11-29T07:12:13Z. Wrapper end: 07:13:33Z. Exit code: 1
- Execution start: 07:12:29Z. FAILED at 07:13:23Z, after 62 s of polling
- Total wall time: 80 s

## Failure
- Final line: SCHOLARCHAIN_FAIL script=run-pipeline.sh reason=pipeline execution sample-1c-7ef88b755cae ended FAILED
- Exit line: SCHOLARCHAIN_EXIT script=run-pipeline.sh code=1
- Failing state: the EMR `createCluster.sync` task, which raised States.TaskFailed. The execution then failed with ExecutionFailed / PipelineFailed
- Cluster: j-01239781LXR6QOVMPERQ (scholarchain-dev-pipeline-sample-1c-7ef88b755cae, emr-7.9.0). State TERMINATED_WITH_ERRORS; it was created at 1795936349750 and ended at 1795936352012, about 2 s later. NormalizedInstanceHours=0
- Cause: VALIDATION_ERROR. "Service-linked role 'AWSServiceRoleForEMRCleanup' for EMR is required. Please create this role directly or add permission to create it in your IAM entity."
- The previous error, the service-role trust SourceArn, did not come back. The cluster got as far as validation using ServiceRole scholarchain-dev-emr-service
- EMR log prefix: s3://scholarchain-dev-logs-188382149954/emr/
- Events queue: https://sqs.us-east-1.amazonaws.com/188382149954/scholarchain-dev-pipeline-events
- The script's run record shows emr_cluster_id=unknown. The cluster id above comes from the failure cause text

## Outputs
None. No Hadoop or Spark step ran, so there are no counters, rejected counts, output checksums, or Spark runId. These output prefixes were planned but almost certainly hold nothing: curated/hadoop/v1/run=sample-1c-7ef88b755cae/ and graph/spark/v1/run=sample-1c-7ef88b755cae/

## Files
- /tmp/scholarchain-release/pipeline-sample-1c.log
- /tmp/scholarchain-release/pipeline-sample-1c.times
- /tmp/scholarchain-release/sample-1c-7ef88b755cae.json (copy of infra/plans/dev/pipeline-runs/sample-1c-7ef88b755cae.json)
- /tmp/scholarchain-release/run-report-sample-1c.md (this file)

## Not done
No retry, no aws commands, no loader, no change to secrets or api_desired_count.
