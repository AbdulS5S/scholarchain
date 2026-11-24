# Phase 6 repair 03 (section B) — spark-engineer final report (verbatim)

Orchestrator verification: `.claude/state/sbt-check-last` reads
`exit=0 status=PASSED seq=271 time=2026-11-24T13:37:43Z head=a3f281c`;
`.claude/.last-test-run` reads `result=PASSED suites=31 passed=258`;
`modules/spark/target/sample-run-final` holds 20 table directories plus
`_plans`, `_load-manifests`, `_run-manifest.json`, `_stage-metrics.json`.

---

STATUS: COMPLETE. Review findings 1-11 and 13 are fixed with tests, and the Institution table and AFFILIATED_WITH edges are added. `sbt check` passed once on the final code. The final local sample run finished in 73 s. Finding 12 is BLOCKED-ON entity-resolution-engineer.

Watch first: the sample data has no `affiliationRaw` values, so `institutions` and `affiliated_with` are 0 rows on the sample. Those two tables are tested only on the fixture.

I ran over the 5-minute budget. Two things took the time: heavy machine load (load average about 193 at one point, from other sbt JVMs and mediaanalysisd), and finding the real cause of the hang. I added a stats-free RDD-level checkpoint and a convergence fix after the first check; the check reported below covers the final tree.

OWNER: spark-engineer
WORK ORDER: section B of /Users/abdulswork/Desktop/scholarchain/docs/agent-runs/phase-06/05-repair-03-work-order.md (repairs /Users/abdulswork/Desktop/scholarchain/docs/agent-runs/phase-06/03-review-findings.md)

## What was fixed, by finding

1. **S3-capable side files.** A new `Fs` helper in Support.scala uses the Hadoop FileSystem API for `writeText`, `readText` and `contentHash`. All side files and input hashes go through it: `_plans`, `_schema.json`, `_run-manifest.json`, `_stage-metrics.json`, `_load-manifests`, the Hadoop manifest read, and the input hashes. `java.nio` paths are removed. The job test writes to a `file:` URI output path.
2. **`invalid_edge_id` rejection.** Coauthorship now rejects pairs whose core `CoauthorEdgeId` cannot be derived. New test: an `orcid:0000-0000-0000-0000` checksum error gives 0 edges and one `invalid_edge_id` row.
3. **Provenance columns.** `runId`, `stage` (spark-graph) and `stageVersion` (spark-graph-v1) are on every output table. `rejected` keeps its own sub-stage as `rejectStage` (it is partitioned by `rejectStage`, `reasonCode`). The test checks all three columns on every table.
4. **Run ID tied to input content.** Snapshot IDs are:
   - the Hadoop run ID, when one exists;
   - `hadoop-content:sha256`, over the raw bytes of every data file in `graph-export-v1` and `teams-v1`;
   - `er:sha256`, over the ER file bytes;
   - `path-pairs:sha256`, over the benchmark file.
   The test checks that a changed title in the Hadoop input gives a different run ID with the same config.
5. **Rejections no longer repeat per window.** `rejected` now holds only integrity violations, taken once from the full window. Window filtering goes into a new `window_filter_counts` table (per window and reason).
6. **Convergence flags.** Connected components and LPA now return `converged`. The manifest has `converged.*` and `invariant.notConverged.*`, plus `invariant.nullEdgeIds.*`.
   - The sample run exposed a real defect: LPA oscillated for all 20 iterations on a pair edge of weight > 1.
   - Fix: the self-vote is now weighted by the node's heaviest incident edge. New test: a weight-2 pair converges to one label.
7. **Content-based determinism test.** The test now compares every table's sorted rows between two runs, not only counts.
8. **Documented the T_r/A_r/M_r effect.** Unresolved mentions lower T_r, A_r and M_r. This is documented in ResearcherStats and the README.
9. **Benchmark path pairs.** New `--path-pairs` CSV input (`sourceId,targetId`). The old selection is kept as a documented fallback. The fixture uses a 2-pair file.
10. **Windowed profile sources.** `researcher_profile` sourceIds are filtered to the window.
11. **Core node IDs.** Venue, Topic and Institution node IDs now come from core `VenueId`, `TopicId` and `InstitutionId` via UDFs (`NodeIds`). Blank or punctuation-only names are dropped, and a string that already parses as a TopicId is kept. The test checks the Venue, Topic and Institution IDs against core `derive`.
13. **Performance.** The cause was not my per-window job count. A thread dump showed Spark 3.5 `Dataset.checkpoint` → `LogicalRDD.fromDataset` → `rewriteStatsAndConstraints` recomputing statistics on every LPA round, and planning time grew each round (10 s, 56 s, 94 s, then stalled).
    - Fix: `Support.checkpoint` now checkpoints at RDD level and builds a fresh `createDataFrame(rdd, schema)`.
    - Also: CC and LPA count changes on the checkpointed rows (no second join); `spark.sql.constraintPropagation.enabled=false` is set in `run`; local mode turns off the UI and uses 2 shuffle partitions.
    - Result: the sample run went from more than 9 minutes (killed by my 540 s bound, no output) to 73 s.

**Institutions and AFFILIATED_WITH.**
- `institutions` table: label Institution, core `InstitutionId`, name, sourceMentionIds.
- `affiliated_with` table: researcherId, institutionId, sourceMentionIds, workIds.
- Both are in the Neptune load manifest (vertices and edges) and the S3 load manifest.
- Fixture: "Uni X" on Alice and Bob, and " -- " on Carol. Result: 1 institution, 2 AFFILIATED_WITH edges, 3 `affiliations` rows; the blank name is dropped.

## BLOCKED-ON entity-resolution-engineer (finding 12)
`SampleResolve.scala` hashes ISO-8859-1-decoded strings instead of the file bytes, and never closes two `Files.list` streams (lines 52 and 64). That file is not mine, and I did not touch it. The Spark side now hashes the ER input's raw bytes itself.

## FILES CREATED
None in this round.

## FILES MODIFIED
- /Users/abdulswork/Desktop/scholarchain/modules/spark/src/main/scala/scholarchain/spark/Support.scala
- /Users/abdulswork/Desktop/scholarchain/modules/spark/src/main/scala/scholarchain/spark/Coauthorship.scala
- /Users/abdulswork/Desktop/scholarchain/modules/spark/src/main/scala/scholarchain/spark/GraphAlgorithms.scala
- /Users/abdulswork/Desktop/scholarchain/modules/spark/src/main/scala/scholarchain/spark/ResearcherStats.scala
- /Users/abdulswork/Desktop/scholarchain/modules/spark/src/main/scala/scholarchain/spark/Analytics.scala
- /Users/abdulswork/Desktop/scholarchain/modules/spark/src/main/scala/scholarchain/spark/CollaborationJob.scala
- /Users/abdulswork/Desktop/scholarchain/modules/spark/README.md
- /Users/abdulswork/Desktop/scholarchain/modules/spark/src/test/scala/scholarchain/spark/CollaborationJobSuite.scala
- /Users/abdulswork/Desktop/scholarchain/modules/spark/src/test/scala/scholarchain/spark/CollaborationPipelineSuite.scala
- /Users/abdulswork/Desktop/scholarchain/modules/spark/src/test/scala/scholarchain/spark/GraphAlgorithmsSuite.scala

## COMMANDS RUN
- `sbt sparkAnalytics/scalafmtAll`, `sparkAnalytics/Test/compile` and `testOnly` (inner loop). One failure along the way: the new `stage` column overwrote rejected's `stage`. Fixed by renaming to `rejectStage`.
- `.claude/hooks/run-sbt-check.sh` ran three times in total. The runs at seq=266 and seq=271 both passed. The seq=266 run came before I found the checkpoint and LPA fixes, so code changed after it. seq=271 is the run on the final tree.
- Sample runs via `perl -e 'alarm N'` bounds:
  - Probe 1: killed by me (load average 193).
  - Run 2: hit the 540 s bound with no output.
  - Run 3: killed after the thread dump.
  - Run 4: 113 s, before the LPA convergence fix.
  - Final run: 73 s.

## TEST RESULTS
- `.claude/hooks/run-sbt-check.sh` (final code): "run-sbt-check: sbt check PASSED; result recorded at .claude/state/sbt-check-last".
- State file: `exit=0 status=PASSED seq=271 time=2026-11-24T13:37:43Z head=a3f281c`.
- markTestRun wrote suites=31, passed=258.
- Spark suites:

| Suite | Result |
|---|---|
| GraphAlgorithmsSuite | 7/7 |
| AnalyticsSuite | 4/4 |
| CollaborationPipelineSuite | 6/6 |
| CollaborationJobSuite | 1/1 (232.6 s under load) |

## VALIDATION RESULTS (final sample run)
**Command:** `sbt -batch "sparkAnalytics/Test/runMain scholarchain.spark.CollaborationJob --local --hadoop modules/hadoop/target/pipeline/a/run=0e4523b4642fdf405e76cfab72c13ce3/snapshot=samples --resolutions modules/entity-resolution/target/sample-resolutions/resolutions.jsonl --out modules/spark/target/sample-run-final"`

**Measured runtime:** 73 s wall clock, including sbt startup (sbt task "Total time: 64 s"), exit 0.

**Run identity:**
- runId: `run:sc:v1:5c1e0a29659556fabef693a888306a2b`
- Snapshots:
  - `hadoop:run:sc:v1:0e4523b4642fdf405e76cfab72c13ce3`
  - `hadoop-content:sha256:5b131b4fb40e0f72abf54cfe7b22fe2b6d6f4afc09fc8b20ba66ce62a83b2839`
  - `er:sha256:fd68173405b2a71234caa9d240da9ac0bd517a696167a5c710e3aa61627c2a8e`
  - `path-pairs:none` (fallback selection)
- Config: `window=1900-2100;policy=er-policy-v1;pathSample=5;pathDepth=4;lpaMaxIter=20;pathLengthSamples=16;seed=42;yearlyWindows=true`
- Windows: 2024-2024 (yearly) and 1900-2100 (full). The sample's works are all from 2024 except one without a year.

**Inputs:** mentions 12, works 7, authorships 12, pairs 6, resolutions 30.

**Table row counts:**

| Table | Rows | Note |
|---|---|---|
| nodes | 13 | 7 works, 3 venues, 3 researchers |
| authored | 12 | |
| coauthor_edges | 4 | 2 per window |
| metrics | 6 | |
| components | 6 | |
| communities | 6 | |
| community_summary | 2 | 1 per window |
| bridges | 6 | |
| path_evidence | 3 | |
| path_hops | 4 | |
| path_length_estimates | 1 | |
| semantic_summaries | 13 | |
| work_edges | 4 | |
| windows | 2 | |
| temporal_deltas | 0 | only one yearly window |
| rejected | 0 | |
| window_filter_counts | 0 | |
| affiliations | 0 | no `affiliationRaw` in the sample |
| institutions | 0 | |
| affiliated_with | 0 | |

**Graph results:**
- 1 component in each window: 3 researchers, largest fraction 1.0.
- 1 community: `orcid:0000-0002-1825-0097`, 3 researchers, 2 internal edges, 0 cross-community edges.
- Converged in both windows: CC in 2 iterations, LPA in 2 iterations.
- Invariants all 0: notConverged, danglingEdgeEndpoints, nullEdgeIds, duplicateEdges.

**Metric distribution** (from the summary text in the Parquet output; I could not do a full per-column distribution because pyarrow is not installed):
- "Example Author A": P=3, C=1, T=3, A=1.000, M=1, W=3, component size 3, participation coefficient 0.000.
- "Example Author C": the same values.

**Paths:** 3 pairs among the 3 researchers. All found (path_hops 4). Example: `researcher:...04d0e7e1...` → `orcid:0000-0002-1825-0097` → `researcher:...18a94768...`, 2 hops, with supporting works listed.

**Stage metrics:**
- 596 stages observed, 790 tasks, max 8 partitions per stage, 0 failed stages.
- Summed stage time 32,444 ms.
- Shuffle read 127,409 B / 1,410 records; shuffle write 114,548 B / 1,256 records.

**Output paths** (all under /Users/abdulswork/Desktop/scholarchain/modules/spark/target/sample-run-final):
- 20 table directories
- `_plans/` (20 files)
- `_load-manifests/{neptune,dynamodb,s3-vectors,s3}.json`
- `_run-manifest.json`
- `_stage-metrics.json`

## ASSUMPTIONS
- Integrity violations are evaluated once, on the full configured window.
- Topic strings that already parse as a core `TopicId` are used as is.
- Turning off constraint propagation changes only filter inference, not results. The tests pass unchanged with it off.

## RISKS
- The SparkListener is asynchronous, so the last stages can be missing from `_stage-metrics.json` (`stagesObserved` is recorded).
- The RDD-level checkpoint goes through a Row round-trip, which costs some serialization per iteration.
- CollaborationJobSuite is slow under load (about 230 s).

## REMAINING
1. Finding 12: entity-resolution-engineer.
2. Per-column metric distributions for the sample (needs a Parquet reader; pyarrow is not installed).
3. Re-review by code-reviewer.
4. EMR run: human approval via /run-pipeline.
5. The human's decision on betweenness (still not implemented; local bridge measures only).

## MANUAL ACTION REQUIRED
The human reviews and commits; nothing was committed or pushed.

## BLOCKED-ON OWNER
entity-resolution-engineer (finding 12 only).

## BLOCKED-ON EVIDENCE
The `SampleResolve.scala` hashing and `Files.list` issues, as described in finding 12 of 03-review-findings.md.

## NEXT GATE
The orchestrator records this run, then code-reviewer re-reviews.
