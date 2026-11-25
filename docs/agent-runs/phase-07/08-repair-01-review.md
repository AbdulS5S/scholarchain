# Phase 7 repair 01 re-review — code-reviewer (filed by orchestrator, summary)

Date: 2026-11-25. Diff: uncommitted vs HEAD a3d400d (`project/Versions.scala`, `project/Dependencies.scala`, `modules/storage/**`).

**VERDICT: APPROVE.** M1–M6, m1, m2, m4, m5 and the nits are resolved in the code, and each has a test that would fail against the earlier code. No BLOCKER or MAJOR finding remains.

## Check evidence
- `.claude/state/sbt-check-last`: `exit=0 status=PASSED seq=320 time=2026-11-25T19:42:09Z head=a3d400d source=run-sbt-check.sh`.
- `.claude/.last-test-run`: `result=PASSED projects=9 suites=35 passed=296 failed=0 skipped=0 run_id=436e489a-ccaf-4e48-934e-4c529fea31e2`.
- Storage has 37 tests: SparkConformanceSuite 5, StorageContractSuite 13, AwsAdapterSuite 18, LiveStorageIntegrationSuite 1. The reviewer counted these from the test definitions.
- The reviewer had left "tree unchanged since the check" UNVERIFIED. The orchestrator checked it: `find modules project tests build.sbt .scalafmt.conf -newer .claude/state/sbt-check-last` returned no files.

## Re-confirmed
- Ownership: only `modules/storage/**` changed; the ledger files are unchanged.
- Module DAG: unchanged (storage `.dependsOn(core)`).
- No live AWS calls.
- The live test is still `.tag(Aws).pending("Phase 14")`.
- `SparkGraphRows` matches what Spark emits for authored, work_edges, affiliated_with, institutions and coauthor_edges.

## MINOR (follow-ups, not gating)
- **m-a**, Loads.scala:122-182 and SparkConformanceSuite.scala:6-73. The conformance fixtures are hand-written, not read from Spark's emitted `_schema.json`, so Spark schema drift would go undetected. Owner: test-engineer or storage-engineer.
- **m-b**, Storage.scala:194-198. Nothing places Spark's `coauthor_edges` output at the `graph/coauthor_edges/v1/run=<hash>/` key that `evidenceRef` names. Traceability still holds through `supportingWorkIds` and `sourceRefs`. Owner: storage-engineer or infra-engineer.
- **m-c**, aws/Neptune.scala:93,117,123. `previous` is set even when a load job fails, so a reused loader instance chains new jobs onto the failed one. Owner: storage-engineer.
- **m-d**, aws/DynamoKeyValueStore.scala:74,85-88. When the m2 readback's `get` fails, it throws instead of returning `Left`. Owner: storage-engineer.
- **m-e**, Loads.scala:250-266. A work with two `sourceRecord` values produces a DUPLICATE_KEY reject. The row is kept, but its source reference is not merged into the loaded edge. Whether such works occur is UNVERIFIED.

## NIT
- The `STAGE#` prefix query also returns checkpoint rows.
- A partial load needs a distinct `loadName`, which should be documented.
- Credential failures are detected by searching the exception message, which is a heuristic.
- Edge rows carry `runId` but not `stage`/`stageVersion`; they link to them through the evidence fields.

## Other follow-ups
- Spark labels the coauthor edge `COAUTHORED` and storage uses `COAUTHORED_WITH` (spark-engineer).
- The unused `secretsmanager` dependency (build-engineer).
- The read-only Neptune IAM role (infra-engineer).
- The service limits are UNVERIFIED.

## UNVERIFIED risks
- Gremlin-CSV `(single)` compatibility with openCypher.
- How Neptune treats empty typed cells.
- The `` {`~id`: $rid} `` pattern in Neptune openCypher.
- Whether Neptune fails jobs that depend on a failed load.
- `NeptuneGraphLoader` is tested against fakes only.

## Pending
The live AWS run is PENDING. It is not executed and is left for the human (Phase 14).

## Human decision
_To be recorded by the human._
