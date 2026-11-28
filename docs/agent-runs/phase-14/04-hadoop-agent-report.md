# Phase 14 report 04: hadoop-engineer (verbatim final report)

STATUS: COMPLETE

The EMR entrypoint is in place and `sbt check` PASSED. Two things outside my territory still block a real EMR run: `hadoop_main_class` must be set (now required, see RISKS 1) and `run-pipeline.sh` must pass the new required `--run-label` argument. Both are in MANUAL ACTION REQUIRED. No AWS calls were made.

OWNER: hadoop-engineer

WORK ORDER: docs/agent-runs/phase-14/03-hadoop-work-order.md (S3-capable EMR entrypoint)

FILES CREATED:
- modules/hadoop/src/main/scala/scholarchain/hadoop/EmrPipeline.scala
- modules/hadoop/src/test/scala/scholarchain/hadoop/EmrPipelineSuite.scala

FILES MODIFIED:
- modules/hadoop/src/main/scala/scholarchain/hadoop/Pipeline.scala
  - Added `Pipeline.runAt(base, in, root: Path, snapshotIds, p)`, which writes everything directly under `root` with no `run=`/`snapshot=` nesting.
  - `Pipeline.run` now computes `runRoot(...)` and calls `runAt`. It behaves exactly as before; the existing `PipelineIntegrationSuite` (3 tests) still passes.

ENTRYPOINT (for infra-engineer)
- Class: `scholarchain.hadoop.EmrPipeline`. It is a Hadoop `Tool` started through `ToolRunner`, so generic `-D k=v` options work.
- Args: `--input <URI> --out <URI> --run-label <label> [--reducers N] [--export-partitions N] [--block-cap N] [--giant-threshold N] [--max-coauthor-context N]`
- URIs:
  - Allowed schemes: `s3`, `s3a`, `hdfs`, `file`.
  - The URI must name a path below the bucket or authority root.
  - `--input` and `--out` must not contain each other.
  - A trailing `/` is stripped.
- `--run-label` must match `^[a-z0-9][a-z0-9-]{0,63}$`, which fits run-pipeline.sh's `<label>-<sha12>` name.
- Each flag takes one value and may appear once; unknown flags are refused.
- Input layout: `<input>/{dblp,openalex,crossref,orcid}/`, searched recursively. Names starting with `_` or `.` are skipped. Accepted files:
  - dblp and orcid: `.xml`, `.xml.gz`, `.xml.bz2`
  - openalex and crossref: `.jsonl`, `.jsonl.gz`, `.jsonl.bz2`
- Output layout is flat, so `--out` is exactly the directory Spark reads with `--hadoop`:
  - `<out>/_run-manifest.json`
  - `<out>/_pipeline.json` (jobs and counters)
  - `<out>/<stage>-v<version>/{works,mentions,...,rejects}/part-r-NNNNN`, e.g. `graph-export-v1/works`, `teams-v1/authorships`
  - `<out>/_emr-run.json` (schema `scholarchain-hadoop-emr-run.v1`), written last and only after every job succeeded. It holds runLabel, core runId, pipelineVersion, configHash, input, out, snapshotIds, params, stages, inputFiles (dataset, uri, bytes) and jobs. It contains no timestamps.
- Provenance: every record carries the core `RunId`, derived the same way as in LocalPipeline from pipeline version, params and a per-dataset content hash. The hash is read in a stream through the Hadoop FileSystem API and gives the same bytes as `LocalPipeline.snapshotIds`. `_emr-run.json` links `--run-label` to that RunId. Rejected records go to `<stage>/rejects` with reason code, source dataset, source record id and provenance, as before.
- Exit codes:

| Code | Meaning |
|---|---|
| 0 | Success |
| 1 | Job failure or counter-accounting violation |
| 2 | Bad arguments (usage printed to stderr) |
| 3 | Output path is a file or is not empty (left untouched) |
| 4 | No input files found |
| 5 | The JVM cannot run Hadoop UGI |

- Suggested step args for run-pipeline.sh: `["--input", "s3://$RAW/$INPUT_PREFIX", "--out", "$HADOOP_OUT", "--run-label", "$NAME"]`

COMMANDS RUN:
1. `sbt -batch "hadoop/testOnly scholarchain.hadoop.EmrPipelineSuite scholarchain.hadoop.PipelineIntegrationSuite"`
   - First two attempts failed to compile because of my own mistakes: a `/**` inside a doc comment ("unclosed comment"), then an unused import. Both are fixed.
   - Final run: `Passed: Total 9, Failed 0, Errors 0, Passed 9` (EmrPipelineSuite 6/6, PipelineIntegrationSuite 3/3), JDK 17.0.21.1.
2. `sbt -batch "hadoop/runMain scholarchain.hadoop.EmrPipeline ..."` failed with `NoClassDefFoundError: org/apache/hadoop/util/Tool`. `runMain` does not see the Provided Hadoop classpath (only `run` is overridden in build.sbt). On EMR, Hadoop is supplied by the cluster.
3. `sbt -batch "hadoop/Test/runMain scholarchain.hadoop.EmrPipeline --input file:///Users/abdulswork/Desktop/scholarchain/datasets/samples --out file://<scratchpad>/emr/run=sample-a --run-label sample-a"`, then the same into `run=sample-b`, then `run=sample-a` again.
   - Runs 1 and 2: `[success]`.
   - Run 3: `EmrPipeline: ERROR: output path ... is not empty; use a new run label or output prefix` and `nonzero exit code returned from runner: 3`, as intended. sbt stopped there, so the `show` commands in that batch did not run.
4. `shasum -a 256` over every sorted `*/part-*` file in both outputs, then `diff` of the two sum files.
5. `sbt -batch "show hadoop/Compile/mainClass" "show hadoop/assembly/mainClass" "show hadoop/Compile/discoveredMainClasses"`: None, None, and `[scholarchain.hadoop.EmrPipeline, scholarchain.hadoop.LocalPipeline]` (with warning "multiple main classes detected").
6. `.claude/hooks/run-sbt-check.sh`

TEST RESULTS:
- `.claude/hooks/run-sbt-check.sh`: exit=0. Recorded `exit=0 status=PASSED seq=519 time=2026-11-27T10:55:05Z head=bccf3f1 source=run-sbt-check.sh`, sbt `[success] Total time: 501 s`, every test group `Failed 0, Errors 0`. No source was changed after this run.
- New EmrPipelineSuite tests (6). They could not pass before this change because `EmrPipeline` did not exist.
  1. Argument parsing accepts s3 and file URIs, params and a run label.
  2. Every malformed command line is refused with a reason: missing input, out or label; bad label; unknown, duplicate or valueless flag; non-positive int; relative URI; missing bucket; bucket root; input and out containing each other; http scheme.
  3. Bad args exit 2 with usage.
  4. Input listing works: recursive, `_` and `.` names skipped, suffix filter. Streaming snapshot ids equal `LocalPipeline.snapshotIds`, including a file holding all bytes 0x00 to 0xFF.
  5. End to end over `file://` on datasets/samples:
     - The run manifest and all stage-output checksums equal a `LocalPipeline.runOnce` run, and counters match per job.
     - Two entrypoint runs into different outputs are identical.
     - The layout is flat (`_run-manifest.json`, `graph-export-v1/works`, `graph-export-v1/mentions`, `teams-v1/authorships` exist under `--out`).
     - Works carry the RunId and a source record id, and `_emr-run.json` has the right content.
     - A non-empty output gives exit 3 with the tree unchanged; a file as output gives exit 3; an empty input gives exit 4.
  6. A malformed openalex line gives exactly one `("openalex", "malformed_json")` reject with a source record id and the RunId, and the counters stay balanced.

VALIDATION RESULTS (local sample run, twice, EMR entrypoint over file:// URIs):
- Run id in both runs: `run:sc:v1:2807b55e99d4654af49b0011e704174c`
- Snapshots:
  - `dblp:sha256:a3e1a7f3ab5d6f7a8f2208f4b93efbe84111695d759343403b9070e24984942b`
  - `openalex:sha256:fa775bd926bab23e9c3a564f830981ac30ad999aeac76e3436ea049ebb10e140`
  - `crossref:sha256:9c73bb4ce20249e2cadd162890311b33a58119912b9dadba906577db89b21df5`
  - `orcid:sha256:8083bcd50c99cd76c95f02a0e01fa60be900a94a60a448ceb54a0defc3abb4e6`
- Counters were identical in both runs, and read = emitted + rejected held in every job (0 rejects on the committed samples):

| Job | Counters |
|---|---|
| dblp-extract | INPUT 9, ACCEPTED 9, MAP_EMITTED 37, REDUCE_IN 37, REDUCE_OUT 37 |
| external-normalize | INPUT 14, ACCEPTED 14, MAP_EMITTED 88, REDUCE_IN 88, REDUCE_OUT 88 |
| identifiers | INPUT 51, ACCEPTED 51, CROSS_SOURCE_LINK 5, MAP_EMITTED 51, REDUCE_IN 51, REDUCE_OUT 51 |
| teams | INPUT 49, ACCEPTED 49, EMITTED_PAIR 12, MAP_EMITTED 49, REDUCE_IN 49, REDUCE_OUT 49 |
| blocking | INPUT 49, ACCEPTED 49, MAP_EMITTED 135, REDUCE_IN 135, REDUCE_OUT 135 |
| candidates | INPUT 65, ACCEPTED 65, MAP_EMITTED 152, REDUCE_IN 152, REDUCE_MERGED 73, REDUCE_OUT 79 |
| graph-export (4 reducers) | INPUT 81, ACCEPTED 81, MAP_EMITTED 81, REDUCE_IN 81, REDUCE_OUT 81 |

- Checksums: 50 part files per run. `diff` of the per-file sha256 lists printed IDENTICAL, and the sha256 of the sum list is `322882ff568f3f6571faafc79e1d3a676ce6c8445780070ca92a0502329777e4` for both runs.
- Rerun into the existing `run=sample-a` exited 3 and left the output untouched.

ASSUMPTIONS:
- `--run-label` is required. It is recorded in `_emr-run.json` but kept out of the core RunId and record bytes. This keeps CLAUDE.md invariant 1 (the RunId is defined only in core) and keeps output byte-identical for identical input and config, which is what lets the test compare against LocalPipeline. Folding the label into the RunId would be a domain-engineer decision.
- The step's `--out` is used directly as the run root (flat layout), because the state machine passes the same value as `spark.hadoopOut`. CollaborationJob reads `<hadoop>/graph-export-v1/...`, `<hadoop>/teams-v1/authorships` and `<hadoop>/_run-manifest.json`.
- Raw S3 input is staged as `<input-prefix>/{dblp,openalex,crossref,orcid}/` with the suffixes listed above.
- Default Params (reducers 2, export partitions 4) are kept unless flags are passed. Params enter the config hash and so the RunId.

RISKS:
1. The jar has no Main-Class now. Before this change LocalPipeline was the only main and was auto-picked. With two mains, sbt-assembly records no Main-Class (`show hadoop/assembly/mainClass` = None). EMR therefore needs `hadoop_main_class = "scholarchain.hadoop.EmrPipeline"` set; with it empty the step fails.
2. `sbt hadoop/run` without a class name now hits the "multiple main classes" path; I did not test whether batch mode prompts or fails. Prior phase evidence documents `hadoop/run`. Until build-engineer pins the default, use `sbt "hadoop/runMain scholarchain.hadoop.LocalPipeline ..."` or `hadoop/Test/runMain`. Plain `Compile/runMain` lacks the Provided Hadoop classpath.
3. The snapshot hash reads every input byte once on the driver (streaming, no memory build-up). For full-size dumps this adds driver time before the first job, and it cannot be skipped.
4. Real dump formats may not match the accepted suffixes. OpenAlex snapshot parts are named `*.gz` (not `*.jsonl.gz`), Crossref public data is `.json.gz` (not JSONL), and ORCID ships tarballs. Files with other names are ignored, not rejected, so the raw prefix must be staged with the accepted names. Staging and renaming belongs to dataset-engineer and infra-engineer.
5. Not tested against real S3/EMRFS (no AWS calls, per the work order). S3 behaviour depends on the EMRFS committer, `exists`/`listStatus` and directory markers on the cluster.
6. Stage outputs are refused if the output path is not empty, so a failed step cannot resume into the same `--out`. A new execution name gives a new prefix.

MANUAL ACTION REQUIRED:
- infra-engineer (Terraform and script; I changed neither):
  1. Set `hadoop_main_class = "scholarchain.hadoop.EmrPipeline"` for each environment. This is now required, not optional (RISKS 1).
  2. In `infra/scripts/run-pipeline.sh`, change the hadoop args to `["--input", $hin, "--out", $hout, "--run-label", $label]` (`$label` is the existing `NAME`). Without `--run-label` the step exits 2.
  3. Update the `hadoop_main_class` description in `infra/terraform/stack/variables.tf`, which still says no entrypoint exists.
- build-engineer, optional, in build.sbt `hadoop` project settings: `Compile / mainClass := Some("scholarchain.hadoop.LocalPipeline")` keeps `sbt hadoop/run` non-interactive, and `assembly / mainClass := Some("scholarchain.hadoop.EmrPipeline")` puts the entrypoint in the jar manifest so an empty `hadoop_main_class` would also work.
- dataset-engineer: stage raw S3 input to the accepted layout and suffixes (RISKS 4).
- After this, the human may invoke `/run-pipeline` for an EMR sample run, routed to deploy-engineer. I make no `aws emr` calls.

BLOCKED-ON OWNER: None

BLOCKED-ON EVIDENCE: None

NEXT GATE: code-reviewer reviews the diff. Then infra-engineer applies the `hadoop_main_class` and run-pipeline.sh changes, and build-engineer optionally pins the main classes. spark-engineer (work order 06) reads the flat layout under `--out`. The EMR sample run happens only after the human invokes `/run-pipeline`.
