# Pipeline run record: dev sample-1 retry (FAILED)

- Record type: pipeline run record (deploy-engineer). For filing on master under
  `releases/pipeline-runs/`. Written to /tmp because HEAD was detached at 0ed33d5.
- References the earlier attempt: `releases/pipeline-runs/dev-sample-1-20261129T053409Z-refused.md` (exit 5, verify-deployed-revision, no execution).
- Human approval (quoted): "I am on the version we deployed. I approve one retry of sample-1 on dev with the same limits: 20 records up to 5 machines and a check in after one hour. Ask me before any further retry."
- Deployed release: dev-0ed33d5-001

## Gates (checked at 2026-11-29T05:38:38Z, right before the run)
- `git rev-parse HEAD` -> 0ed33d5cde186c298cedb573be4865d9df5547f1
- `git status --porcelain` -> empty (it was still empty after the run)
- `bash -n infra/scripts/run-pipeline.sh` -> ok
- sbt check PASSED on 5d661b8 (seq 577), per the orchestrator. 5d661b8..0ed33d5 changes only infra/scripts/deploy.sh.
- Bounds: max_instances=5, approved=5, threshold=10. wait_seconds=3600.
- Dataset manifest: `datasets/dataset-manifest.yaml` sha256 568a89b1b1893140fe9c6443ad54ce7585db7c0a8ff01bfe8200e989140239c1. The script looks for `datasets/manifest.yaml`, which does not exist, so it recorded `dataset_manifest_sha256=none`.

## Invocation
`infra/scripts/run-pipeline.sh dev --run-label sample-1 --input-prefix raw/sample-1/ --max-instances 5 --wait-seconds 3600`
I ran it once. The full log is at /tmp/scholarchain-release/pipeline-sample-1-retry.log.

## Timing (UTC)
- Wrapper start 2026-11-29T05:39:17Z, end 2026-11-29T05:40:11Z (54 s)
- Execution started 05:39:36Z, record ended 05:40:10Z

## Result
- Exit code: 1
- Execution: arn:aws:states:us-east-1:188382149954:execution:scholarchain-dev-pipeline:sample-1-0ed33d5cde18, status FAILED
- Snapshot: 4 objects, 12680 bytes, listing_sha256 601a1b98bfde681e05aa617a3679a7a162357a7b2346904a829442b96f967b77
- Failing state: EMR `createCluster.sync` TaskFailed, error `EMR.AmazonElasticMapReduceException`:
  "The instance fleet (task) should have a value of one or greater for either targetOnDemandCapacity or targetSpotCapacity. (Service: AmazonElasticMapReduce; Status Code: 400; Error Code: ValidationException; Request ID: 0bb5abed-b8c2-46e8-bacd-6e4e144080e7)"
- Execution error: PipelineFailed
- EMR cluster: emr_cluster_id=unknown. The request failed validation, so the history suggests no cluster was created.
- Hadoop and Spark steps: not reached. No counters, no rejected counts, no Spark runId, no outputs.
- Evidence: emr_logs=s3://scholarchain-dev-logs-188382149954/emr/, events_queue=https://sqs.us-east-1.amazonaws.com/188382149954/scholarchain-dev-pipeline-events
- Script record: infra/plans/dev/pipeline-runs/sample-1-0ed33d5cde18.json (git-ignored), copied to /tmp/scholarchain-release/sample-1-0ed33d5cde18.json

## Key SCHOLARCHAIN lines
- SCHOLARCHAIN_PIPELINE_STARTED execution=arn:aws:states:us-east-1:188382149954:execution:scholarchain-dev-pipeline:sample-1-0ed33d5cde18
- SCHOLARCHAIN_PIPELINE_STATUS execution=sample-1-0ed33d5cde18 status=FAILED elapsed=30s
- SCHOLARCHAIN_PIPELINE_RECORD .../infra/plans/dev/pipeline-runs/sample-1-0ed33d5cde18.json emr_cluster_id=unknown status=FAILED
- SCHOLARCHAIN_FAIL script=run-pipeline.sh reason=pipeline execution sample-1-0ed33d5cde18 ended FAILED
- SCHOLARCHAIN_EXIT script=run-pipeline.sh code=1 time=2026-11-29T05:40:11Z

## Outcome
FAILED at the configuration stage. The likely cause is that the state machine's EMR task instance fleet is sized at 0 capacity, which EMR rejects. This needs a fix from infra-engineer. I did not retry.
The execution name sample-1-0ed33d5cde18 is now used. Step Functions does not allow a name to be reused within 90 days, so a later retry at this same commit will probably need a different label or execution name.
