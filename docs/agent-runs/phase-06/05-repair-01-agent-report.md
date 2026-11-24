# Phase 6 follow-up 01 — spark-engineer final report (verbatim)

STATUS: COMPLETE. The Spark job now reads the Hadoop outputs, ran on the sample data, and saved every Parquet table. `sbt check` passed on the final tree. One gap: there is no entity-resolution output on disk, so the sample run used no ER decisions (details below).
OWNER: spark-engineer
WORK ORDER: /Users/abdulswork/Desktop/scholarchain/docs/agent-runs/phase-06/05-repair-01-work-order.md. The earlier slice from 00-work-order.md also passed `sbt check`; see the previous report.

FILES CREATED:
- /Users/abdulswork/Desktop/scholarchain/modules/spark/src/main/scala/scholarchain/spark/CollaborationJob.scala: the job entrypoint `scholarchain.spark.CollaborationJob`.
  - Reads JSON lines in the real contract formats:
    - `<hadoop>/graph-export-v1/mentions` (core AuthorMention)
    - `<hadoop>/graph-export-v1/works` (core WorkRecord)
    - `<hadoop>/graph-export-v1/pairs` (core PairCandidateV1)
    - `<hadoop>/teams-v1/authorships` (core AuthorshipRecord)
    - optional `--resolutions` (entity-resolution `ResolutionV1`, format `er-resolution-v1`, decoded through its `decision` field, the core MatchDecision)
  - Wires them through Authorship, Coauthorship, ResearcherStats, connected components, label propagation, bridges, k-core and bounded BFS.
  - Writes partitioned Parquet tables. `nodes` is partitioned by label. `authored`, `coauthor_edges`, `metrics`, `components`, `communities` (includes coreness), `bridges` and `path_evidence` are partitioned by windowStart and windowEnd. `rejected` is partitioned by stage and reasonCode.
  - Sorts rows within partitions before writing, writes `_schema.json` for each table (empty tables have no Parquet files), and writes `_run-manifest.json`. The manifest holds a core RecordedRunManifest/RunId (seed 0, input snapshot ids `hadoop:<hadoop runId>` and `er:sha256:<content>` or `er:none`), the config, the input paths, and per-table plus input row counts and iteration counts.
- /Users/abdulswork/Desktop/scholarchain/modules/spark/src/test/scala/scholarchain/spark/CollaborationJobSuite.scala: integration test.
  - Builds a fixture laid out like the Hadoop output tree, written with the real core and ER codecs: one matching ResolutionV1 and one non-match.
  - Asserts that every table directory exists, with exact row counts: nodes 5, authored 4, coauthor_edges 2, metrics 3, components 3, communities 3, bridges 3, path_evidence 3, rejected 3.
  - Also checks the partition directories, that the matched mentions merge into one researcher carrying an `erdec:v1:` decision ID, that the manifest contains the run ID, and that a second run gives the same run ID and counts.

FILES MODIFIED:
- /Users/abdulswork/Desktop/scholarchain/modules/spark/src/test/scala/scholarchain/spark/SparkSuite.scala: test timeout raised to 10 minutes (the MUnit default of 30 s is too short for Spark).
- Files from the earlier slice in this session (Support, Authorship, Coauthorship, ResearcherStats, GraphAlgorithms, and the two existing suites) are unchanged by this work order, apart from scalafmt.

ER MAPPING USED (no ER mention-to-researcher table exists, so this is my mapping):
- Each mention starts with its Hadoop AuthorshipRecord researcherId.
- ResolutionV1 rows with kind="researcher" and decision.outcome="match" link two mention IDs (leftId and rightId). Linked mentions form clusters via connected components, and every mention in a cluster takes the cluster's smallest Hadoop researcherId (String order, so an ORCID beats a derived ID).
- decisionIds record the ER decision IDs, or "hadoop-teams" when no ER decision applies.
- Non-match resolutions are never merged. Mentions with no authorship record are kept as rejected `unresolved_mention`.

COMMANDS RUN:
- `sbt -batch "sparkAnalytics/testOnly *CollaborationJobSuite"`: failed twice. First a compile error (a discarded `Files.writeString` value). Then the 30 s MUnit timeout. Passed 1/1 after both fixes.
- `sbt -batch "sparkAnalytics/Test/runMain scholarchain.spark.CollaborationJob --local --hadoop <repo>/modules/hadoop/target/pipeline/a/run=0e4523b4642fdf405e76cfab72c13ce3/snapshot=samples --out <repo>/modules/spark/target/sample-run --checkpoint <repo>/modules/spark/target/sample-run-ckpt --shuffle-partitions 4"`
  - The first attempt failed: reading back an empty table threw UNABLE_TO_INFER_SCHEMA. I fixed it to count from the checkpointed table and write `_schema.json`, and the second attempt succeeded.
  - It runs via `Test/runMain` because plain `runMain` lacks the Provided Spark classpath (NoClassDefFoundError).
- `sbt -batch "sparkAnalytics/scalafmtAll"`, then `.claude/hooks/run-sbt-check.sh`.

TEST RESULTS:
- `.claude/hooks/run-sbt-check.sh`: "run-sbt-check: sbt check PASSED; result recorded at .claude/state/sbt-check-last", exit=0.
- markTestRun: result=PASSED, projects=9, suites=28, passed=245, failed=0, skipped=0, git_head=a3f281c.
- sparkAnalytics: Passed 12/12 (GraphAlgorithmsSuite 6, CollaborationPipelineSuite 5, CollaborationJobSuite 1).

VALIDATION RESULTS (actual sample run on the existing Hadoop sample output; I did not re-run Hadoop):
- Spark runId: run:sc:v1:9479da36a820a30d6f3913953a3a85b4. Input snapshot: hadoop:run:sc:v1:0e4523b4642fdf405e76cfab72c13ce3, er:none.
- Config: window 1900-2100, policy er-policy-v1, pathSample 5, pathDepth 4, lpaMaxIter 20.
- Output root: /Users/abdulswork/Desktop/scholarchain/modules/spark/target/sample-run. The manifest is /Users/abdulswork/Desktop/scholarchain/modules/spark/target/sample-run/_run-manifest.json.
- Inputs: mentions 12, works 7, authorships 12, pairs 6, resolutions 0.

| Table | Rows |
|---|---|
| nodes | 15 |
| authored | 12 |
| coauthor_edges | 6 |
| metrics | 8 |
| components | 8 |
| communities | 8 |
| bridges | 8 |
| path_evidence | 10 |
| rejected | 0 (written as an empty table) |

- Iterations: connected components 2, label propagation 2.
- 9 Parquet part files in total; partition directories confirmed, for example coauthor_edges/windowStart=1900/windowEnd=2100.
- Count check: authored 12 equals authorships 12 equals mentions 12, so nothing was unresolved; pairs 6 equals coauthor_edges 6 with 0 rejected.
- I did not break down the component count or path found/not-found split for the sample.

ASSUMPTIONS:
- The ER mapping above.
- The default window is 1900-2100, since the sample has no configured window.
- Path pairs are all pairs among the 5 smallest researcher IDs.
- Hadoop JSON is read with explicit schemas using only the subset of fields needed (FAILFAST mode).

RISKS:
- The sample run has no ER decisions, so the merge path is tested only on the fixture.
- `CollaborationJob.main` must run via `Test/runMain` locally (Compile `runMain` does not see Provided Spark). Changing that is a build-engineer matter, not blocking.
- Spark writes Parquet schema dumps at INFO to stderr, which sbt labels `[error]`; they are not failures.
- Each table is checkpointed before writing, which costs extra storage on large inputs.

REMAINING / NOT DONE:
1. No real ER output (ResolutionV1 JSONL) exists for the samples. Producing it needs an ER batch runner, which is entity-resolution-engineer's work. The Spark side accepts `--resolutions`.
2. Topic, Institution and Venue tables, plus Work node details beyond title and year.
3. Per-hop edge and work evidence in path_evidence, and path-length or diameter estimation.
4. Temporal multi-window deltas and semantic summaries.
5. Load manifests for Neptune, DynamoDB, S3 Vectors and S3.
6. Recorded stage DAGs and shuffle metrics, and partition/shuffle documentation beyond Scaladoc.
7. A component/community size summary in the manifest.
8. Code review.
9. EMR run (requires human approval via /run-pipeline).

MANUAL ACTION REQUIRED: The human reviews and commits; nothing was committed or pushed. Generated output is only under modules/spark/target/ (gitignored) and the system temp directory.
BLOCKED-ON OWNER: None. Item 1 is a follow-up for entity-resolution-engineer if real ER output is wanted.
BLOCKED-ON EVIDENCE: None
NEXT GATE: code-reviewer review of modules/spark/**.

## Orchestrator verification (2026-11-24)
- `.claude/state/sbt-check-last`: `exit=0 status=PASSED seq=222 time=2026-11-24T11:44:57Z head=a3f281c source=run-sbt-check.sh`
- `.claude/.last-test-run`: `result=PASSED projects=9 suites=28 passed=245 failed=0 skipped=0 run_id=8278cd8b-7ec5-40fd-aaee-700f1d1a7e1d`
- `ls modules/spark/target/sample-run`: `_run-manifest.json authored bridges coauthor_edges communities components metrics nodes path_evidence rejected`; `find ... -name '*.parquet' | wc -l` = 9
