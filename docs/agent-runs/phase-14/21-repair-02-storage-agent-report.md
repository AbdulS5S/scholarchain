# Phase 14 repair 02: storage-engineer (review 18 storage MINORs) — summary of verbatim report

STATUS: COMPLETE.
- `aws/S3ObjectStore.scala`: `readRaw` refuses negative maxBytes; GetObject sends `range("bytes=0-$maxBytes")`;
  OBJECT_TOO_LARGE check kept; 416 on the ranged read treated as empty.
- `SparkRunLoad.scala`: `jsonLinesFormat` must be present and `jsonl` (`NO_JSONL ... missing or not 'jsonl'`);
  `LocalSparkFiles.read` refuses `%`, `?`, `#` in file: URIs before `Paths.get(URI)`.
- Tests: `S3RawReadSuite` (range-aware fake, replaced-object test, empty/exact-size test); `SparkRunLoadSuite`
  (missing format refused; `%2e%2e` refused directly and through the row source).
- Failing-before proof (fixes reverted): `Failed: Total 13, Failed 4`; with fixes `Passed: Total 13, Failed 0`.
- `run-sbt-check.sh`: first FAILED seq 567 (scalafmt only), then after `storage/scalafmtAll` PASSED
  `exit=0 status=PASSED seq=568 time=2026-11-27T13:26:04Z`; `.last-test-run` `result=PASSED suites=69 passed=619`.
- Fixtures already carry `"jsonLinesFormat": "jsonl"` (6 neptune, 4 dynamodb); services copy identical (`diff -r`).
- UNVERIFIED: S3 Range/416 semantics taken from RFC 7233 (no aws-docs tool).
