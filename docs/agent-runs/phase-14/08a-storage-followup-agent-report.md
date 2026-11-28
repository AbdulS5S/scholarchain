# Phase 14 report 08a: storage-engineer follow-up (verbatim final report)

STATUS: COMPLETE. All four work items are done, and `.claude/hooks/run-sbt-check.sh` PASSED on the final tree (seq 543). No AWS calls were made. Nothing was written outside `modules/storage/**`, apart from scratchpad files (check log, backup copy).

OWNER: storage-engineer

WORK ORDER: docs/agent-runs/phase-14/08-storage-followup-work-order.md (base bccf3f1). Inputs read: 01-storage-agent-report.md and 07-spark-agent-report.md (MANIFEST SHAPE, ASSUMPTIONS 4).

FILES CREATED
- modules/storage/src/main/scala/scholarchain/storage/SparkRunLoad.scala
  - `SparkFileReader` (bounded byte reads by URI)
  - `SparkUris`: s3/s3a parsing, output-prefix normalisation, a "must be inside the prefix" check, strict UTF-8 decoding
  - `ObjectStoreSparkFiles` (S3, only the configured bucket)
  - `LocalSparkFiles` (file: URIs)
  - `JsonLinesSparkRowSource`
  - `SparkEvidence` (`copy`, `resolve`, `plan`)
  - `SparkRunLoader.load`, plus the case classes `SparkRunLoadReport`, `EvidenceCopyReport`, `EvidenceCopy`, `ResolvedEvidence`
- modules/storage/src/test/scala/scholarchain/storage/SparkRunLoadSuite.scala (7 tests)
- modules/storage/src/test/scala/scholarchain/storage/aws/S3RawReadSuite.scala (3 tests, hand-written S3Client fake)
- modules/storage/src/test/resources/spark-sample/: a fixture of real `CollaborationJob` local[*] sample output (the spark-a run from report 07, runId run:sc:v1:58310ce7e4e5fc8451df93c7172d2896)
  - `_load-manifests/{neptune,dynamodb}.json`: the scratchpad output root was replaced by `file:///spark-sample-out` (12 and 8 occurrences); nothing else changed.
  - `jsonl/*.jsonl` (10 files, 268 lines): byte-identical to the source run (shasum diff printed IDENTICAL).
  - A grep found no remaining scratchpad paths, and git check-ignore shows the files are not ignored.

FILES MODIFIED
- modules/storage/src/main/scala/scholarchain/storage/Storage.scala: new port `trait RawObjectReader { def readRaw(key: String, maxBytes: Long): Either[String, Option[Array[Byte]]] }`. `InMemoryObjectStore` now also implements it.
- modules/storage/src/main/scala/scholarchain/storage/aws/S3ObjectStore.scala: now `extends ObjectStore with RawObjectReader`.
  - `readRaw` calls HeadObject first. A 404 returns None, and a Content-Length above maxBytes is refused before the body is fetched.
  - It then calls GetObject. Both calls retry with `AwsCall.idempotentRetryable`.
  - It needs no provenance metadata. Spark-written objects have none, so the existing `get` throws on them.
- modules/storage/src/main/scala/scholarchain/storage/SparkLoad.scala:
  - `SparkLoadLimits` gains `maxBytesPerFile: Long = 1L << 30` (range 1..Int.MaxValue-8). The new field has a default, so existing callers compile unchanged.
  - The `SparkRowSource` doc comment is updated.
- modules/storage/src/main/scala/scholarchain/storage/aws/AwsRuntime.scala:
  - `AwsLoaderPorts.objects` is now typed `ObjectStore & RawObjectReader`.
  - New: `sparkFiles`, `loadSparkRun`, and `AwsLoaderPorts.SparkGraphLoadName = "spark-graph"`.
  - AwsSupport.scala appears as modified in git status only because of the earlier work order 00 change. It was not touched here.

LOADER-FACING SIGNATURES (item 3, for service-engineer)
```scala
// AWS (the thin services entrypoint calls this):
final class AwsLoaderPorts:
  def loadSparkRun(outputPrefix: String, metricVersion: String,
                   limits: SparkLoadLimits = SparkLoadLimits()): Either[String, SparkRunLoadReport]
// Port-level (any wiring, tests):
object SparkRunLoader:
  def load(outputPrefix: String, files: SparkFileReader,
           graphLoader: RunId => Either[String, GraphLoader], keyValue: KeyValueStore,
           objects: ObjectStore, metricVersion: String,
           limits: SparkLoadLimits = SparkLoadLimits()): Either[String, SparkRunLoadReport]
final case class SparkRunLoadReport(outputPrefix: String, runId: RunId, evidence: EvidenceCopyReport,
    graph: SparkLoadReport, metrics: Option[SparkLoadReport], error: Option[String])
```
- `outputPrefix` is the Spark `--out` URI, for example `s3://<curated>/graph/spark/v1/run=<label>/`. Its `_load-manifests/` directory is accepted too.
- What `load` does, in order:
  1. Reads `_load-manifests/neptune.json` and `_load-manifests/dynamodb.json`, checks each target, and requires the same runId in both.
  2. Copies the evidence first, so every pointer written afterwards resolves.
  3. Loads the graph.
  4. Loads the metrics. This is skipped (`metrics = None`, `error` set) when the graph load reports an error.
- Returns `Left` when a manifest is missing or invalid, the runIds differ, or an evidence copy is refused (conflict, run mismatch, count mismatch, limit).
- Row-level rejects and skipped tables are in the nested `SparkLoadReport`s.

Behaviour of each item:
- **Item 1, `JsonLinesSparkRowSource(files, outputPrefix, maxBytesPerFile)`.** It refuses before any read:
  - `NO_JSONL`: no `jsonLinesPath`, `jsonLinesFormat` other than `jsonl`, or a missing or non-integer `jsonLinesRowCount`
  - `JSONL_COUNT_MISMATCH`: `jsonLinesRowCount` differs from `rowCount`
  - `LOAD_LIMIT`: more rows than the existing row limit (the limit also stays enforced inside `parseJsonLines`)
  - a path outside the output prefix, or with an empty, `.` or `..` segment
  - Files over `maxBytesPerFile` are refused (`OBJECT_TOO_LARGE`), and invalid UTF-8 is an error.
  - `ObjectStoreSparkFiles` refuses any bucket other than the configured curated bucket.
- **Item 2, evidence copies.** The JSONL copies are written verbatim (put-if-absent) to these keys:
  - `graph/metrics/v1/run=<hash>/{metrics,communities,bridges}.jsonl`: every `SparkOutputLoader.MetricTables` table in the dynamodb manifest, which are the tables a metric record is merged from
  - `graph/coauthor_edges/v1/run=<hash>/coauthor_edges.jsonl`
  - Then one `evidence-manifest.json` per dataset is written last. It holds the run, pipelineVersion, and per object the key, table, rowCount, sha256 and `fragmentColumn`.
  - Before writing, the copy checks that the row count equals the manifest and that every row carries the manifest runId (`ROW_COUNT_MISMATCH`, `RUN_MISMATCH`).
  - A rerun gives `Unchanged`. Different bytes under an existing key are refused with `EVIDENCE_CONFLICT` and not overwritten.
  - `SparkEvidence.resolve(objects, ref)` resolves `#<researcherId>`, `#rank:<metric>` and `#<edgeId>` pointers through the evidence manifest. Anything else is `UNRESOLVED`.

COMMANDS RUN
1. Copied the fixture from the scratchpad spark-a run (sed for the two manifests, cp for the jsonl files), then compared shasums: IDENTICAL.
2. `sbt -batch storage/compile`: success.
3. `sbt -batch "storage/testOnly scholarchain.storage.SparkRunLoadSuite scholarchain.storage.aws.S3RawReadSuite scholarchain.storage.SparkLoadSuite"`: `Passed: Total 19, Failed 0, Errors 0, Passed 19`.
4. Mutation check: I disabled the `jsonLinesRowCount == rowCount` check and removed coauthor_edges from the evidence plan. SparkRunLoadSuite then reported `Failed: Total 7, Failed 2`. I restored the file from a scratchpad backup and confirmed the mutation text was gone (grep count 0).
5. `sbt -batch storage/scalafmtAll storage/Test/scalafmt storage/scalafmtCheckAll`: success.
6. `.claude/hooks/run-sbt-check.sh` (started 5:39:08, after the last source change at 5:38:42).

TEST RESULTS (run-sbt-check.sh, verbatim)
- `[info] Passed: Total 97, Failed 0, Errors 0, Passed 97` (storage, including the 10 new tests)
- The other module totals: 73, 24, 64 and 119 passed, 0 failed each.
- `[info] markTestRun: wrote /Users/abdulswork/Desktop/scholarchain/.claude/.last-test-run (suites=67, passed=602)`
- `[success] Total time: 571 s (0:09:31.0), completed Nov 27, 2026, 5:48:41 AM`
- `run-sbt-check: sbt check PASSED; result recorded at .claude/state/sbt-check-last`
- State: `exit=0 status=PASSED seq=543 time=2026-11-27T11:48:41Z head=bccf3f1 source=run-sbt-check.sh`
- These tests could not pass before this change, because the new API did not exist and neither suite compiled without it.

VALIDATION RESULTS (fixture of real sample output, in SparkRunLoadSuite)
- runId is run:sc:v1:58310ce7e4e5fc8451df93c7172d2896.
- Graph: rows read are nodes 50, institutions 2, authored 30, work_edges 12, affiliated_with 2, coauthor_edges 24. Written 120, rejected 0, and the in-memory graph holds 52 nodes and 68 edges. This matches report 07.
- Metrics: rows read are metrics, communities and bridges 46 each. Rejected 0, skipped `path_evidence`. 46 record items plus ranking items are stored, and the item count equals `written`.
- Evidence: 4 copies, all Written, byte-identical to the fixture, plus 2 evidence manifests.
- Every stored record and ranking `evidenceRef` resolves, and all 24 COAUTHORED_WITH `evidenceRef`s resolve to exactly 1 row each. Unknown fragments return UNRESOLVED.
- Rerun: all evidence copies are Unchanged, the object keys and ArtifactRegistry items are unchanged, and the graph counts are unchanged.
- Conflict: pre-seeded different bytes are refused, nothing is overwritten, and nothing is loaded afterwards.
- Refusal cases tested: tampered runId, short copy, invalid UTF-8, missing manifest, wrong target, runId mismatch between manifests, row limit 45 (refused before any .jsonl read), byte limit 100.
- S3 fake: an object without metadata is readable through `readRaw` (where `get` throws); the size limit is refused after HeadObject only; a transient 503 is retried with 1 ms and 2 ms backoff and gives up after 3 attempts.
- No bounded load test was run. No existing adapter throughput or batching changed; the new code reuses the existing metric batching and the bulk loader. No aws-docs lookup was made. The S3 behaviour relied on (HeadObject Content-Length, 404 on a missing key) comes from SDK model classes and is UNVERIFIED against the docs.

ASSUMPTIONS
1. Spark output lives in the curated bucket. This comes from run-pipeline.sh:95 (`SPARK_OUT="s3://$CURATED/graph/spark/v1/run=$NAME/"`), and `loadSparkRun` reads only that bucket.
2. Evidence objects carry `sourceRefs = Nil` in their S3 metadata, which has a 2 KB limit. Provenance is in the rows themselves (runId, stage, stageVersion, sourceRecords where Spark emits them) and in the run's runId.
3. The evidence manifest deliberately omits the Spark source URI, so a rerun of the same runId under a different run label stays idempotent. The source URIs are returned in `EvidenceCopy.sourceUri`.
4. The graph load name for Spark runs is fixed as `spark-graph`.
5. `components` has no JSON Lines copy and is not in the dynamodb manifest, so it is neither loaded nor copied. That is the same as before.

RISKS
1. Each JSONL file is read fully into memory. With the defaults (2,000,000 rows, 1 GiB per file) a loader task needs several GiB of heap at the limit. Size the loader task, or lower `maxBytesPerFile`.
2. The metric and coauthor JSONL files are read twice per run, once for the evidence copy and once for the load. This is acceptable at sample scale.
3. `AwsLoaderPorts.loadSparkRun` is not exercised end to end against fakes in this work order. Its parts are tested: `SparkRunLoader.load`, `ObjectStoreSparkFiles` and `S3ObjectStore.readRaw`. Wiring it in services needs an API test.
4. The open items from report 01 still apply: the Neptune load role ARN output and environment, the vector dimension environment variable, and semantic document loading.
5. The curated-bucket read permission for the loader role on `graph/spark/v1/*` and write on `graph/metrics/v1/*` and `graph/coauthor_edges/v1/*` are UNVERIFIED in Terraform. Route to infra-engineer to confirm.

MANUAL ACTION REQUIRED: None.

BLOCKED-ON OWNER: None. Follow-ups:
- service-engineer: wire `AwsLoaderPorts.loadSparkRun` into the loader entrypoint.
- infra-engineer: loader IAM prefixes (RISKS 5) and the open items from report 01.

BLOCKED-ON EVIDENCE: None.

NEXT GATE: code-reviewer reviews the storage diff, then the service-engineer loader entrypoint work order.
