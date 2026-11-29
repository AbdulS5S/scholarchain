# Pipeline run report: sample-1d-7ef88b755cae (dev) - FAILED

- Work order: /run-pipeline dev sample-1d 20 (human approval: one dev run of sample-1d on 7ef88b7, 20 records, up to 5 machines; ask before retrying)
- Executor: deploy-engineer
- Deployed release: dev-7ef88b7-001 (no stack change)
- Previous attempt: sample-1c-7ef88b755cae (FAILED, missing AWSServiceRoleForEMRCleanup; see run-report-sample-1c.md)

## Gates (re-checked 2026-11-29T07:20:10Z)
- `git rev-parse HEAD` = 7ef88b755cae1f74751c3ca89e9594e776d37023
- `git status --porcelain` = empty (also empty after the run)
- `bash -n infra/scripts/run-pipeline.sh` OK; `bash -n infra/scripts/rollback.sh` OK
- sbt check PASSED on 7ef88b7 (seq 583, per orchestrator)

## Invocation
`infra/scripts/run-pipeline.sh dev --run-label sample-1d --input-prefix raw/sample-1/ --max-instances 5 --wait-seconds 3600 > /tmp/scholarchain-release/pipeline-sample-1d.log 2>&1`
- Wrapper start 2026-11-29T07:20:40Z, end 2026-11-29T07:22:32Z (112 s); exit code 1
- Execution started 07:20:57Z, FAILED at 92 s elapsed; record ended 07:22:32Z (95 s)

## Key lines
- SCHOLARCHAIN_PIPELINE_SNAPSHOT objects=4 bytes=12680 listing_sha256=601a1b98bfde681e05aa617a3679a7a162357a7b2346904a829442b96f967b77 dataset_manifest_sha256=568a89b1b1893140fe9c6443ad54ce7585db7c0a8ff01bfe8200e989140239c1
- SCHOLARCHAIN_PIPELINE_INTENT max_instances=5 approved=5 threshold=10 wait_seconds=3600
- SCHOLARCHAIN_PIPELINE_STARTED execution=arn:aws:states:us-east-1:188382149954:execution:scholarchain-dev-pipeline:sample-1d-7ef88b755cae
- SCHOLARCHAIN_PIPELINE_RECORD .../infra/plans/dev/pipeline-runs/sample-1d-7ef88b755cae.json emr_cluster_id=unknown status=FAILED
- SCHOLARCHAIN_FAIL reason=pipeline execution sample-1d-7ef88b755cae ended FAILED
- SCHOLARCHAIN_EXIT code=1

## Failure
- State: createCluster.sync (TaskFailed, States.TaskFailed) -> ExecutionFailed PipelineFailed
- EMR cluster: j-0192980WL6Q4YW07HY4 (from the cause; the record says unknown), state TERMINATED_WITH_ERRORS, NormalizedInstanceHours 0, lifetime about 3.6 s
- Cause: VALIDATION_ERROR "ServiceAccessSecurityGroup is missing ingress rule from EmrManagedMasterSecurityGroup on port 9443"
- Security groups: ServiceAccess sg-080cff34628ac198b; EmrManagedMaster sg-07139481636ecee3c; EmrManagedSlave sg-0bf9677a94b71d823
- The previous blocker (AWSServiceRoleForEMRCleanup) did not recur.
- EMR log prefix: s3://scholarchain-dev-logs-188382149954/emr/ ; events queue: https://sqs.us-east-1.amazonaws.com/188382149954/scholarchain-dev-pipeline-events

## Outputs
None produced. Hadoop and Spark steps never ran; no counters, rejected counts, output checksums, or Spark runId.

## Files
- /tmp/scholarchain-release/pipeline-sample-1d.log
- /tmp/scholarchain-release/pipeline-sample-1d.times
- /tmp/scholarchain-release/sample-1d-7ef88b755cae.json (copy of the script's record)
- /tmp/scholarchain-release/run-report-sample-1d.md (this file)

No retry. Fixing the security group rule is Terraform work for infra-engineer, and a new run needs new human approval.
