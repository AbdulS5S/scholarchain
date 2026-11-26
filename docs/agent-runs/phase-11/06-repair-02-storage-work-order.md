# Phase 11 repair 02: storage-engineer (D1, S3 Vectors 408 not retried)

Date: 2026-11-26. Routed by: orchestrator. Agent: `storage-engineer`. Write only under `modules/storage/**`.
Source: `04-review-findings.md` D1 (CONFIRMED, minor).

## Finding D1
- `modules/storage/src/main/scala/scholarchain/storage/aws/AwsSupport.scala:28-34`: `AwsCall.retryable` retries
  throttling, 429, >=500 and 409 ConditionalRequestConflict only. SDK retries are disabled (line 90).
- Path: `S3VectorsStore.scala:36` sends PutVectors through `AwsCall.run`.
- Input: `putVectors` throws `RequestTimeoutException` (HTTP 408) once, then would succeed.
- Observed: 1 call; all 3 records `WRITE_FAILED "RequestTimeoutException status=408 code=-"`.
- Expected: retried within `RetryPolicy`; records written.
- Failing adversarial test: `tests/src/test/scala/scholarchain/tests/storage/StorageFaultsSuite.scala:228-233`.

## Reviewer caution
`retryable` is also the default for DynamoDB and Neptune. Allow 408 only for calls that are safe to repeat
(keyed PutVectors, reads/queries), not globally; conditional writes and non-idempotent loader calls must not gain
retries.

## Gate
Add a module test in `modules/storage/src/test/**` that fails before and passes after, plus one proving a
DynamoDB conditional write is still single-attempt on 408. Run `.claude/hooks/run-sbt-check.sh`; other owners'
Phase 11 defect tests may still fail. Report exact counts and confirm StorageFaultsSuite now passes
(`sbt "tests/testOnly scholarchain.tests.storage.StorageFaultsSuite"`).
