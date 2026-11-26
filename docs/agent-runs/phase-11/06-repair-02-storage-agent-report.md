# Phase 11 repair 02: storage-engineer final report (verbatim)

Copied by the orchestrator on 2026-11-26. Recorded check: `exit=1 status=FAILED seq=456 time=2026-11-26T09:07:51Z head=54fc436 source=run-sbt-check.sh`.

---

STATUS: COMPLETE for D1. The repository-wide `sbt check` FAILED, but only because of 4 tests owned by other agents, all outside storage. You said those failures were expected.

Final recorded line: `run-sbt-check: sbt check FAILED with exit 1; report the output above as FAILED.` State record: `exit=1 status=FAILED seq=456 time=2026-11-26T09:07:51Z head=54fc436 source=run-sbt-check.sh`

OWNER: storage-engineer

WORK ORDER: /Users/abdulswork/Desktop/scholarchain/docs/agent-runs/phase-11/06-repair-02-storage-work-order.md (D1 only: S3 Vectors 408 was not retried)

FILES CREATED: None

FILES MODIFIED:
- /Users/abdulswork/Desktop/scholarchain/modules/storage/src/main/scala/scholarchain/storage/aws/AwsSupport.scala: added `AwsCall.idempotentRetryable(t) = retryable(t) || statusCode == 408`. The default `AwsCall.retryable` is unchanged, so DynamoDB, Neptune and S3 do not retry on 408.
- /Users/abdulswork/Desktop/scholarchain/modules/storage/src/main/scala/scholarchain/storage/aws/S3VectorsStore.scala: `putVectors` (keyed upsert), `getVectors` and `queryVectors` (both reads) now pass `retryOn = AwsCall.idempotentRetryable` to `AwsCall.run`. Updated the class doc comment.
- /Users/abdulswork/Desktop/scholarchain/modules/storage/src/test/scala/scholarchain/storage/aws/AwsAdapterSuite.scala: two new tests.
  - "D1: S3 Vectors PutVectors 408 RequestTimeout is retried (keyed upsert) and written": 3 written, 0 rejected, 2 put calls, 1 backoff of `policy.delayMs(1)`, 3 stored.
  - "D1: DynamoDB conditional write is still single-attempt on 408": the put returns Left after exactly 1 request, and `AwsCall.retryable` is false for a 408.

COMMANDS RUN:
1. `sbt -batch "storage/testOnly scholarchain.storage.aws.AwsAdapterSuite" "tests/testOnly scholarchain.tests.storage.StorageFaultsSuite"`
2. `.claude/hooks/run-sbt-check.sh`, first run: FAILED at `storage / Compile / scalafmtCheck` ("2 files must be formatted"). My Bash edits had not been auto-formatted.
3. `sbt -batch "storage/scalafmtAll" "storage/Test/scalafmt"`: reformatted 2 Scala sources.
4. `.claude/hooks/run-sbt-check.sh`, final run: FAILED with exit 1, failures in other owners' suites only.

TEST RESULTS:
- AwsAdapterSuite: `Passed: Total 22, Failed 0, Errors 0, Passed 22`
- StorageFaultsSuite (run with `tests/testOnly`): `Passed: Total 12, Failed 0, Errors 0, Passed 12`. It now passes, including "S3 Vectors RequestTimeout (408) on an idempotent keyed put is retried as transient".
- Final `sbt check`: every module project passed, including storage. The `tests` project reported `Failed: Total 104, Failed 4, Errors 0, Passed 100`. The failing suites are not owned by storage:
  - scholarchain.tests.rag.SemanticAdversarialSuite (2): "an abstract of only Unicode spaces (NBSP, ideographic, zero-width) is EMPTY_TEXT" and "poisoned vector metadata (docType, key) cannot close the semantic context block"
  - scholarchain.tests.services.ApiAdversarialSuite (1): "evidence fetched by another principal never reveals the owner's query id"
  - scholarchain.tests.core.ConfigAndUnicodeSuite (1): "invisible format characters (soft hyphen, ZWSP, ZWJ, BOM) do not split name tokens"

VALIDATION RESULTS: The 408 retry is limited to the three S3 Vectors calls. DynamoDB conditional writes, Neptune `startLoaderJob` (still `throttledOnly`) and S3 keep their previous retry rules. The new DynamoDB test covers this.

ASSUMPTIONS:
- I did not run the new PutVectors test against the old code to watch it fail. I am relying on the reviewer's confirmed observation for that: 1 call, all records `WRITE_FAILED "RequestTimeoutException status=408 code=-"`. The new test asserts 2 calls and 0 rejected, which the old predicate (no 408) cannot produce.
- I did not consult `aws-docs`. The fix follows from the existing keyed-upsert semantics of PutVectors already in the adapter, not from a new API detail.

RISKS: Low. Retries on 408 are still capped by `RetryPolicy.maxAttempts`.

MANUAL ACTION REQUIRED: None

BLOCKED-ON OWNER: None

BLOCKED-ON EVIDENCE: None

NEXT GATE: code-reviewer verification of D1. The other owners' Phase 11 repairs (rag, services, core) need to land before `sbt check` can pass.
