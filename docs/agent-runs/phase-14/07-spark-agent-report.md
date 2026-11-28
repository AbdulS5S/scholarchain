# Phase 14 report 07: spark-engineer (verbatim final report)

STATUS: COMPLETE. Items 1 to 4 are done. Item 5 is routed: it belongs to storage-engineer, not Spark (see ASSUMPTIONS 4). `sbt check` PASSED. No AWS calls were made, and nothing was written outside `modules/spark/**` apart from scratchpad files.

Before any EMR run, see RISKS 1. The Scala runtime on EMR may not match the jar. This is unverified, but if it holds, the Spark step fails no matter what changed here.

OWNER: spark-engineer

WORK ORDER: docs/agent-runs/phase-14/06-spark-work-order.md, items 1 to 5, including the items added after storage report 01 / decision 02. Base bccf3f1.

FILES CREATED
- modules/spark/src/test/scala/scholarchain/spark/CollaborationJobEmrSuite.scala (3 tests)
- modules/spark/src/test/scala/scholarchain/spark/JobFixture.scala
  - The existing job fixture, moved out of CollaborationJobSuite unchanged.
  - New `addEmrLayout`: adds the Hadoop EMR flat-layout side files (`_run-manifest.json` as a core RecordedRunManifest, `_pipeline.json`, `_emr-run.json`, `_SUCCESS`, `_counters.json`, `rejects`, and an unrelated stage).

FILES MODIFIED
- modules/spark/src/main/scala/scholarchain/spark/CollaborationJob.scala
  - **Strict argument parser** `CollaborationJob.parseArgs(args): Either[String, Cli]`:
    - Unknown, duplicate or valueless flags are refused.
    - `--hadoop` and `--out` are required and must not be equal or contain each other.
    - Integer flags are range-checked, and `--start` must be <= `--end`.
    - Before this change, a typo was ignored and the default used.
    - `main` throws IllegalArgumentException with the usage text, so the driver and the EMR step fail.
  - **New optional `--run-label`** (same rule as Hadoop: `^[a-z0-9][a-z0-9-]{0,63}$`):
    - Recorded in `_run-manifest.json` `inputs.runLabel` and as `runLabel` in every load manifest.
    - Kept out of `Config.canonical`, so it never changes the core RunId or any row.
  - **Default cluster checkpoint dir:** a cluster run without `--checkpoint` now uses reliable checkpoints in `/tmp/scholarchain/spark-checkpoints`.
    - That path is resolved against `fs.defaultFS`, which is HDFS on EMR. Before, it used executor-local checkpoints, which are lost when an executor is.
    - After a successful run the job removes only its own subdirectory.
  - **JSON Lines copies (item 4)** for the 10 tables in the neptune and dynamodb manifests:
    - Each is one uncompressed file `<out>/jsonl/<table>.jsonl` with the same rows and columns as the Parquet table. Partition columns become fields; null fields are omitted, which storage reads as null.
    - Rows are written by one partition, sorted by the partition columns, then the sort keys, then the whole row as JSON.
    - The file is staged in `<out>/_jsonl-staging/<table>` and renamed through the Hadoop FileSystem API. The staging dir is removed afterwards.
    - The job counts the lines back. It throws if the count differs from the Parquet count, and records `jsonl.<table>` in the counts.
  - Manifest writing now uses a `Written` case class instead of a tuple.
- modules/spark/src/main/scala/scholarchain/spark/Support.scala
  - `Fs.contentHash` now streams through a 64 KiB buffer instead of `readAllBytes`. The hash is the same; the driver no longer loads whole S3 part files into memory.
  - New helpers: `Fs.moveSinglePart`, `Fs.lineCount`, `Fs.deleteScratch`.
- modules/spark/src/test/scala/scholarchain/spark/CollaborationJobSuite.scala
  - Now uses `JobFixture`, with imports trimmed. Test logic is unchanged.
- modules/spark/README.md
  - Documents the EMR entry, arguments, run label, checkpoint default, JSON Lines copies, and the new suite.

ITEM 1 FINDINGS (cluster mode with s3:// URIs)
- Already fine before this change, and kept:
  - There is no `java.io.File` or `java.nio.file` in main code.
  - `.master("local[*]")` is set only with `--local`.
  - Every side file, manifest and input hash already went through the Hadoop FileSystem API.
- Fixed:
  - no run label;
  - loose argument parsing;
  - executor-local checkpoints on clusters;
  - whole-file reads in the input hash.

ITEM 2 (input layout)
- CollaborationJob reads these paths under `--hadoop`, exactly the Hadoop EmrPipeline `--out`:
  - `graph-export-v1/{mentions,works,pairs}`
  - `teams-v1/authorships`
  - `_run-manifest.json` (core RecordedRunManifest)
- Everything else is ignored: other stages, `rejects`, and `_*` files. Spark skips `_` names, and `Fs.contentHash` skips `_` and `.` names.
- This is shown by the real sample run below and by the `addEmrLayout` test.

FOR infra-engineer (main class and args)
- Main class: `scholarchain.spark.CollaborationJob`
- Args: `--hadoop <hadoop --out URI> --out <spark out URI> [--run-label <label>]`
- Optional:
  - `--checkpoint <URI>` (default `/tmp/scholarchain/spark-checkpoints` on fs.defaultFS)
  - `--shuffle-partitions N` (default 8 on a cluster)
  - `--resolutions <URI>`, `--path-pairs <URI>`, `--start Y`, `--end Y`, `--policy V`, `--path-sample N`, `--path-depth N`, `--path-length-samples N`, `--seed N`
- The current state machine args (`--hadoop $.spark.hadoopOut --out $.spark.out`) are still accepted unchanged.
- Recommended change to the args in infra/terraform/modules/workflow/main.tf:291:
  `States.Array('spark-submit','--deploy-mode','cluster','--class','scholarchain.spark.CollaborationJob', $.spark.jar, '--hadoop', $.spark.hadoopOut, '--out', $.spark.out, '--run-label', $.runLabel)`.
  `runLabel` is already in the run-pipeline.sh input as `NAME`.

MANIFEST SHAPE FOR storage-engineer (no storage change needed)
- Each `tables[]` entry in `_load-manifests/{neptune,dynamodb}.json` keeps `path`/`format: "parquet"`/`rowCount` and adds:
  - `jsonLinesPath` (string URI)
  - `jsonLinesFormat: "jsonl"`
  - `jsonLinesRowCount` (equals `rowCount`)
  - `jsonLinesOrder` (string array)
- `SparkLoadManifest.parse` puts these into `hints`. A reader is `SparkRows.parseJsonLines(read(t.hint("jsonLinesPath").get), max)`.
- The manifests also carry a top-level `runLabel` when one is given; parse ignores it.
- The `s3` manifest carries the same keys for those 10 tables. `s3-vectors` and the other tables have no JSON Lines copy.

COMMANDS RUN
1. `sbt -batch "hadoop/Test/runMain scholarchain.hadoop.EmrPipeline --input file:///Users/abdulswork/Desktop/scholarchain/datasets/samples --out file://<scratchpad>/emr/run=sample-a --run-label sample-a"`
   - Exit 3 (refused: that output already existed from the hadoop-engineer's run). No data changed.
2. The same command with `--out .../emr/run=spark-in --run-label spark-in`: `[success]`.
3. `sbt -batch sparkAnalytics/compile`: success.
4. `sbt -batch "sparkAnalytics/testOnly scholarchain.spark.CollaborationJobEmrSuite scholarchain.spark.CollaborationJobSuite"`: `Passed: Total 4, Failed 0, Errors 0, Passed 4`.
5. Two local sample runs over file:// URIs:
   - `sbt -batch "sparkAnalytics/Test/runMain scholarchain.spark.CollaborationJob --local --hadoop file://<scratchpad>/emr/run=spark-in/ --out file://<scratchpad>/spark-a --run-label spark-in"`
   - The same into `spark-b` with `--checkpoint file://<scratchpad>/ckpt-b`.
   - Exit 0, two `[success]`.
6. `shasum -a 256` of every `jsonl/*.jsonl` file in both runs, `diff` of the two lists, and `diff` of the neptune/dynamodb manifests with the output directory name normalized.
7. Read-only storage-loader check: a script `:load`ed into `sbt storage/Test/console`. It ran `SparkLoadManifest.parse`, `SparkRows.parseJsonLines`, `SparkOutputLoader.graphRows` and `metricRecords` on spark-a. It wrote no files.
8. `sbt -batch sparkAnalytics/scalafmtAll` (reformatted 2 sources).
9. `.claude/hooks/run-sbt-check.sh`

TEST RESULTS
- `.claude/hooks/run-sbt-check.sh`:
  - exit 0
  - `[info] markTestRun: wrote /Users/abdulswork/Desktop/scholarchain/.claude/.last-test-run (suites=65, passed=592)`
  - `[success] Total time: 594 s (0:09:54.0), completed Nov 27, 2026, 5:28:25 AM`
  - `run-sbt-check: sbt check PASSED`
  - State: `exit=0 status=PASSED seq=536 time=2026-11-27T11:28:25Z head=bccf3f1 source=run-sbt-check.sh`
  - No source was changed after this run.
- CollaborationJobEmrSuite inside `sbt check`: `0 failed, 0 ignored, 3 total`. These tests could not pass before this change, because `parseArgs`, `runLabel`, `NeptuneTables`/`DynamoTables` and the JSON Lines copies did not exist.
  1. The state-machine command line with s3:// URIs is accepted (trailing `/` stripped, cluster checkpoint default); the label does not change `canonical`.
  2. 11 malformed command lines are each refused with a reason, and `main` throws with the usage text.
  3. End to end over file:// URIs on the EMR flat layout:
     - The Hadoop RunId appears in the snapshots, and the run label is in `_run-manifest.json` and both manifests.
     - Manifest table lists equal NeptuneTables/DynamoTables, and each JSONL row count equals `rowCount` equals the Parquet count.
     - Every line is a JSON object carrying the runId and stage, with the same rows as the Parquet table.
     - No staging dir is left, and semantic_summaries has no copy.
     - A rerun gives byte-identical JSONL and identical manifests apart from the output path.
- CollaborationJobSuite is unchanged and passes (1 test).

VALIDATION RESULTS (local[*] sample run over the Hadoop EMR flat output of datasets/samples)
- Hadoop input: run `run:sc:v1:2807b55e99d4654af49b0011e704174c`, with mentions 30, works 19, pairs 12, authorships 30 lines.
- Spark runId in both runs: `run:sc:v1:58310ce7e4e5fc8451df93c7172d2896`. runLabel `spark-in`.
- Snapshots: `hadoop:run:sc:v1:2807b55e99d4654af49b0011e704174c`, `hadoop-content:sha256:dac87567db183f519e7c56349272955603700249a549db15959f3911297cdaff`, `er:none`, `path-pairs:none`. The Hadoop provenance link holds.
- Counts were identical in both runs:

| Group | Counts |
|---|---|
| Inputs | mentions 30, works 19, authorships 30, pairs 12, resolutions 0 |
| Graph tables | nodes 50, authored 30, coauthor_edges 24, work_edges 12, institutions 2, affiliated_with 2 |
| Metric tables | metrics 46, communities 46, bridges 46, components 46, community_summary 22 |
| Path tables | path_evidence 10, path_hops 9, path_length_estimates 11 |
| Other tables | affiliations 2, temporal_deltas 44, semantic_summaries 58, window_filter_counts 6, windows 7, rejected 0 |
| JSON Lines copies | jsonl.* equal the table counts for all 10 tables (268 lines in total) |

- Invariants: danglingEdgeEndpoints, duplicateEdges, nullEdgeIds and notConverged are 0 in all 7 windows (1900-2100, 2019, 2021 through 2025).
- Determinism: the 10 JSONL sha256 lists printed `JSONL-IDENTICAL`; the sha256 of the list is `b283bcd4f879b6b5510c0ae177338631123d9928819898ff59853fc47f3f5714`. The neptune and dynamodb manifests are identical apart from the output path.
- The storage loader reads the output:
  - neptune manifest parsed; graphRows gave nodes=52, edges=68, rejected=0, with every table's rows read equal to its rowCount.
  - dynamodb manifest parsed; metricRecords gave records=46, rejected=0, read metrics/communities/bridges = 46 each.
- Not exercised locally: the default cluster checkpoint path and its cleanup. They run only without `--local`, and the test covers the selection logic only.

ASSUMPTIONS
1. `--run-label` is optional, so the state machine as deployed keeps working. Infra should pass it (see FOR infra-engineer).
2. The JSONL copy keeps `path`/`format` pointing to Parquet and adds `jsonLines*` keys, rather than replacing `path`. This keeps the existing manifest meaning stable, so no contract version bump is needed.
3. Spark SQL division by zero gives null, so no NaN or Infinity reaches the JSON. None were found on the sample. A NaN would be written as a bare `NaN`, which `parseJsonLines` rejects for the whole table, so it fails loudly rather than loading bad data.
4. Item 5 does not belong to Spark:
   - `graph/metrics/v1/run=<hash>/` (and `graph/coauthor_edges/v1/run=<hash>/`) are storage key layouts defined by `ObjectKeys.datasetPrefix` / `MetricArtifacts` / `CoauthorEvidence` in modules/storage. Spark may not depend on storage, and copying the layout would duplicate a storage contract.
   - Spark `--out` is `graph/spark/v1/run=<label>/`, and the RunId hash is known only at runtime.
   - Owner: storage-engineer, as part of the loader through its `ObjectStore`. Suggested sources: `jsonl/metrics.jsonl` and `jsonl/coauthor_edges.jsonl` (or the Parquet tables) from the manifests. Started by the service-engineer loader entrypoint.

RISKS
1. **Scala binary mismatch on EMR (UNVERIFIED, likely blocking):** the Spark job is Scala 3 compiled against spark-sql `_2.13` (project/Versions.scala, Dependencies.scala). EMR release `emr-7.9.0` (infra/terraform/stack/variables.tf:185) ships, to my knowledge, Spark 3.5 built for Scala 2.12. If so, the cluster's Spark classes are not binary compatible with this jar, and the step fails at runtime (for example NoSuchMethodError) regardless of this work order. Route to build-engineer and infra-engineer, likely a human decision. Options include a Scala 2.13 Spark runtime on EMR (custom image or EMR on EKS/Serverless with a custom image) or a different build target. The Hadoop jar has no such problem (Java APIs only).
2. Each JSONL copy is one file written by one task. That is fine within the loader bound (2,000,000 rows per table), but it runs serially and is held fully in memory by `parseJsonLines` on the loader side.
3. The rename from staging to final file relies on EMRFS/S3A rename (copy then delete) of one file. This is not tested against real S3.
4. On a long-lived cluster, a failed run leaves its checkpoint subdirectory under `/tmp/scholarchain/spark-checkpoints` on HDFS. Only successful runs remove theirs.
5. When the default checkpoint is used on a cluster, HDFS on the core nodes must have room for the checkpointed tables.

MANUAL ACTION REQUIRED
- infra-engineer:
  - Set `spark_main_class = "scholarchain.spark.CollaborationJob"`.
  - Optionally add `'--run-label', $.runLabel` to the spark-submit args at workflow/main.tf:291.
- build-engineer / infra-engineer / human: decide on RISKS 1 before any `/run-pipeline`.
- storage-engineer: metric and coauthor evidence copies (item 5), and a JSONL `SparkRowSource` over `jsonLinesPath`. The services loader entrypoint wires it.
- The EMR sample run happens only after the human invokes `/run-pipeline`.

BLOCKED-ON OWNER: None for this work order. Follow-ups: storage-engineer (item 5), build-engineer and infra-engineer (RISKS 1), infra-engineer (main class and run label args).

BLOCKED-ON EVIDENCE: None.

NEXT GATE: code-reviewer reviews the spark diff. Then the RISKS 1 runtime decision, infra-engineer's spark_main_class and args change, and storage-engineer's JSONL row source and evidence copy. After that the human may invoke `/run-pipeline`.
