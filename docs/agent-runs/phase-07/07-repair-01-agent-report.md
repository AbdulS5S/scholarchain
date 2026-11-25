# Phase 7 repair 01 — storage-engineer final report (filed by orchestrator)

Date: 2026-11-25. Work order: `06-repair-01-work-order.md`. Status: COMPLETE.

## Deviation from the work order
The human asked for one `sbt check` run on Java 17. Two runs were made:
1. FAILED, formatting only: `[error] (storage / Compile / scalafmtCheck) scalafmt: 4 files must be formatted`, `[error] (storage / Test / scalafmtCheck) scalafmt: 1 files must be formatted`, exit 1.
2. After `sbt -batch storage/scalafmtAll`: PASSED.

## Recorded result (`02-command-output/sbt-check-last-repair01.txt`, `.claude/.last-test-run`)
- `exit=0 status=PASSED seq=320 time=2026-11-25T19:42:09Z head=a3d400d source=run-sbt-check.sh`
- `.last-test-run`: `result=PASSED projects=9 suites=35 passed=296 failed=0 skipped=0 run_id=436e489a-ccaf-4e48-934e-4c529fea31e2`
- Storage tests: `Passed: Total 37, Failed 0, Errors 0, Passed 37`. These are SparkConformanceSuite 5, StorageContractSuite 13, LiveStorageIntegrationSuite 1 and AwsAdapterSuite 18. The `aws`-tagged live test is pending and excluded, and nothing ran against AWS.

## Files modified (all `modules/storage/**`)
- Tests rewritten or extended: `StorageContractSuite.scala`, `SparkConformanceSuite.scala`, `aws/AwsAdapterSuite.scala`, `LiveStorageIntegrationSuite.scala`.
- Formatting only (scalafmt): `Storage.scala`, `Loads.scala`, `aws/Neptune.scala`, `aws/DynamoKeyValueStore.scala`.
- The agent says the main-source repairs were already in the working tree from the earlier pass. It checked them against the rulings and changed only the tests and the formatting.

## Per finding (agent's claims; for code-reviewer to verify)
- **M1:**
  - The coauthor edge `~id` is Spark's `edgeId` (Loads.scala:289), and the validator re-derives it with `CoauthorEdgeId.derive` (Storage.scala:259).
  - Other labels use core `GraphEdgeId.derive(label, from, to)` (Storage.scala:175).
  - Spark's `COAUTHORED` label maps to `COAUTHORED_WITH` (Loads.scala:185).
  - `coauthorsOf` filters by window, policy and an optional run (Storage.scala:399).
- **M2:**
  - `evidenceFor` is removed.
  - The evidence pointer is `supportingWorkIds`, `sourceRefs` and `evidenceRef` (the `graph/coauthor_edges/v1/run=<hash>/` prefix plus `#<edgeId>`, Storage.scala:194).
  - `evidenceIds` is accepted only when upstream supplies it and it parses.
- **M3:**
  - A coauthor edge requires non-empty, distinct, valid `supportingWorkIds`, with `jointPublicationCount` equal to its size.
  - It also requires collaboration years ordered and inside the window, and a correct `evidenceRef`.
  - `EdgeContract` defines endpoint types for every label (Storage.scala:180), and `GraphValidation.edge` enforces them (Storage.scala:243).
- **M4:**
  - `NeptuneGraphLoader` (aws/Neptune.scala:169) validates, rejects dangling endpoints, writes S3 CSV through `ObjectStore` without overwriting, loads nodes before edges, and returns `WRITE_FAILED` records.
  - `SparkGraphRows` maps institution, authored, work_edges and affiliated_with (Loads.scala:213–268).
- **M5:**
  - Metadata values are typed `MetaValue` Str/Num (Storage.scala:591), and the filterable fields are defined (Storage.scala:597).
  - Filters support `$eq`, `$in`, `$gte`, `$lte` and `$and` and are validated before any call (Storage.scala:677).
  - Numbers are written as JSON numbers.
- **M6:**
  - The access patterns are documented (Storage.scala:487).
  - `KeyValueStore.query` is added, as a DynamoDB `Query` with `begins_with`, strongly consistent and paginated.
  - Key components containing `#` or empty are rejected (Storage.scala:502).
- **m1:** cleanup runs one `Try` per key, and failure lines carry `ns=<it-uuid>`.
- **m2:**
  - DynamoDB reads the item back after a ConditionalCheckFailed on a retried attempt (aws/DynamoKeyValueStore.scala:74).
  - Neptune `startLoaderJob` is retried on throttling only.
- **m4:** the graph-file checkpoint fingerprint is the content SHA-256 (Loads.scala:107).
- **m5:** metadata keys are checked against `VectorMetadata.Allowed` (Storage.scala:619).
- **Nits:** `\r` escaping, typed `:Long` CSV props, and no retry on credential failures (aws/AwsSupport.scala:46).

## Noted only
- m3: a read-only Neptune runtime IAM role is an infra-engineer item.
- m6: the AWS SDK reaching other modules transitively is a build-engineer item.
- m7: service limits stay UNVERIFIED.
- The unused `secretsmanager` dependency is a build-engineer item.
- The `COAUTHORED` versus `COAUTHORED_WITH` label is a spark-engineer follow-up.

## Risks stated by agent
- `(single)` Gremlin-CSV headers with openCypher are UNVERIFIED.
- Credential failures are detected by searching the exception message, which is a heuristic.
- `NeptuneGraphLoader` is tested only against fakes.
- The `authored`, `work_edges` and `affiliated_with` columns were not checked field by field against the Spark source.

## Live AWS run
PENDING. It is not run and stays gated for the human.
