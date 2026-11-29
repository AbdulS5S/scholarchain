# Pipeline run report: dev sample-1e (ABORTED)

- Owner: deploy-engineer
- Work order: /run-pipeline dev sample-1e 20 (human approval: one dev run of sample-1e on commit 142e955, raw/sample-1/ 4 files / 20 records, up to 5 instances)
- Commit: 142e9559c190ec53135a82953154bf26c867f466 (HEAD re-confirmed, `git status --porcelain` empty, before and after)
- Previous release record: dev-142e955-001 (/tmp/scholarchain-release/dev-142e955-001.yaml); rollback.sh `bash -n` OK
- Invocation: `infra/scripts/run-pipeline.sh dev --run-label sample-1e --input-prefix raw/sample-1/ --max-instances 5 --wait-seconds 3600`
- Log: /tmp/scholarchain-release/pipeline-sample-1e.log
- Run record copy: /tmp/scholarchain-release/sample-1e-142e9559c190.json

## Timing (UTC)
- Wrapper start 21:55:46Z, end 22:42:36Z (46m50s)
- Execution started 21:56:00Z; ExecutionAborted event 22:42:29Z (16:42:29-06:00); script saw ABORTED at elapsed=2793s
- Wait limit was 3600s; WAIT_EXCEEDED was not reached

## Outcome
- Exit code: 1
- `SCHOLARCHAIN_FAIL script=run-pipeline.sh reason=pipeline execution sample-1e-142e9559c190 ended ABORTED`
- `SCHOLARCHAIN_PIPELINE_RECORD ... emr_cluster_id=unknown status=ABORTED`
- Failure evidence: one event, `ExecutionAborted` (id 8, previousEventId 0), empty details. No failing state, step, or cause text in the output.
- Execution ARN: arn:aws:states:us-east-1:188382149954:execution:scholarchain-dev-pipeline:sample-1e-142e9559c190
- EMR cluster id: unknown (not in the record or the evidence)
- EMR logs: s3://scholarchain-dev-logs-188382149954/emr/
- Events queue: https://sqs.us-east-1.amazonaws.com/188382149954/scholarchain-dev-pipeline-events

## Bounds and inputs
- max_instances=5, approved=5, threshold=10; the effective EMR capacity stated by the orchestrator is 3 (primary 1, core 2)
- Input snapshot: 4 objects, 12680 bytes, listing_sha256 c8f56fcfa410a0867ab8965708699218c4cfd883242ea7454637824ef3918d8a
- dataset_manifest_sha256 568a89b1b1893140fe9c6443ad54ce7585db7c0a8ff01bfe8200e989140239c1 (matches the work order)

## Outputs
- Planned hadoop out: s3://scholarchain-dev-curated-188382149954/curated/hadoop/v1/run=sample-1e-142e9559c190/
- Planned spark out: s3://scholarchain-dev-curated-188382149954/graph/spark/v1/run=sample-1e-142e9559c190/
- Whether either output was written is NOT VERIFIED. There are no counters, rejected counts, output checksums, step timings, or Spark runId.

## Notes
- deploy-engineer did not send the abort; it ran no aws or StopExecution command. The execution was stopped by someone outside this agent.
- No retry, loader, secrets access, or api_desired_count change.
