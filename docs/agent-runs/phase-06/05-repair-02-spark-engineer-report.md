# Phase 6 follow-up 02 (section B) — spark-engineer final report (verbatim)

STATUS: COMPLETE (section B code is final; `sbt check` PASSED, run exactly once after the code was final).

`sbt check` covers the whole tree, so it also ran whatever entity-resolution-engineer had on disk at the time. The modules/entity-resolution suites passed (70/70).

As instructed, I did not run the final sample run, so there are no sample-run counts in this report. The new tables and side files are tested only on the in-test fixture.

OWNER: spark-engineer
WORK ORDER: section B of /Users/abdulswork/Desktop/scholarchain/docs/agent-runs/phase-06/05-repair-02-work-order.md

## FILES CREATED
- /Users/abdulswork/Desktop/scholarchain/modules/spark/src/main/scala/scholarchain/spark/Analytics.scala
  - `pathHops`: one row per hop, with edgeId, jointPublicationCount and supportingWorkIds.
  - `pathLengthEstimates`: per-component sampled BFS. Sources are the nodes with the smallest `xxhash64(id, seed)`. Outputs avgPathLength, effectiveDiameter90 (exact Spark `percentile` 0.9), sampledSources, pairsMeasured, seed, samplesPerComponent, maxDepth and depthBoundReached.
  - `communitySummary`: communityId, size, internalEdges, crossEdges.
  - `temporalDeltas`: consecutive windows, full outer join per researcher. Outputs delta_* for distinct coauthors, average and maximum team size, component size, community size, participation coefficient and cross-community degree. Also activeFrom/activeTo, the component and community labels on each side, and the stated limitation text.
  - `semanticSummaries`: researcher_profile, community_summary, collaboration_path and work_summary texts. They are built only with format_string over computed columns. Each carries sourceIds (work IDs, member IDs, edge IDs plus works, or the source record), and summaryId is the core `ProfileId.derive`.
- /Users/abdulswork/Desktop/scholarchain/modules/spark/src/main/scala/scholarchain/spark/StageMetrics.scala: a SparkListener recording stages, tasks, partitions, duration, input and output records, and shuffle read/write bytes and records, plus totals.
- /Users/abdulswork/Desktop/scholarchain/modules/spark/src/test/scala/scholarchain/spark/AnalyticsSuite.scala: 4 hand-checkable tests.
  - Per-hop path a->f gives hops e-ac, e-cd, e-df with their works.
  - Path length on the 4-node path a-b-c-d: avg 20/12, p90 2.9. depthBoundReached is false at depth 5 and true at depth 3. Sampling 2 of 4 sources is deterministic for a fixed seed.
  - Community summary on two triangles: a=(3,3,1), d=(3,3,1), g=(2,1,0), i=(1,0,0).
  - Temporal deltas: r1 +2 coauthors, +2 component size, +0.5 participation coefficient. r2 is active only in the earlier window, delta −1. 4 rows over 3 windows, and 0 rows for a single window.
- /Users/abdulswork/Desktop/scholarchain/modules/spark/README.md: entrypoint; table and partition layout; shuffle boundaries per stage; checkpointing; driver-collection policy; algorithm parameters; bridge-measure definitions and limits; temporal comparability limits.

## FILES MODIFIED
- /Users/abdulswork/Desktop/scholarchain/modules/spark/src/main/scala/scholarchain/spark/CollaborationJob.scala
  - Reads more contract fields: works now include doi, sourceType and topicIds; mentions include affiliationRaw.
  - New config: pathLengthSamples=16, seed=42, yearlyWindows=true. All three are included in configHash, and the seed is recorded in RunManifest.
  - Windows: one per distinct year present plus the full window. For each window it computes coauthor edges, stats, connected components, LPA, k-core, bridges, community summary and a snapshot.
  - New tables:
    - nodes: Researcher, Work, Venue, Topic
    - work_edges: PUBLISHED_IN, HAS_TOPIC
    - affiliations
    - windows (with inclusionRule)
    - community_summary
    - path_hops
    - path_length_estimates
    - temporal_deltas
    - semantic_summaries
  - Existing per-window tables are now unioned across all windows. Rejected rows now record their window.
  - Writes `_plans/<table>.txt` (explain formatted, taken before the checkpoint), `_stage-metrics.json`, and `_load-manifests/{neptune,dynamodb,s3-vectors,s3}.json`. Each load manifest lists table paths, partition columns, row counts and schemas, plus target-specific roles and keys.
  - `_run-manifest.json` now also records the windows and their inclusion rules, the temporal limitation, the algorithm parameters (LPA method and maxIter, path and path-length parameters), per-window connected-component and LPA iteration counts, and per-window invariant counts (danglingEdgeEndpoints, duplicateEdges).
  - Tables with no partition columns are written with coalesce(1).
- /Users/abdulswork/Desktop/scholarchain/modules/spark/src/main/scala/scholarchain/spark/GraphAlgorithms.scala: extracted a reusable multi-source `bfs`. `boundedShortestPaths` uses it, with unchanged behavior; the existing GraphAlgorithmsSuite path test still passes.
- /Users/abdulswork/Desktop/scholarchain/modules/spark/src/test/scala/scholarchain/spark/CollaborationJobSuite.scala
  - The fixture now has a venue, a topic and an affiliation.
  - Asserts exact row counts:

| Table | Rows |
|---|---|
| nodes | 7 |
| work_edges | 2 |
| affiliations | 1 |
| windows | 3 |
| authored | 4 |
| coauthor_edges | 4 |
| metrics | 7 |
| components | 7 |
| communities | 7 |
| community_summary | 3 |
| bridges | 7 |
| path_evidence | 3 |
| path_hops | 4 |
| path_length_estimates | 1 |
| temporal_deltas | 3 |
| semantic_summaries | 9 |
| rejected | 9 |

  - Also checks: star path length (avg 4/3, p90 2.0); all 9 summaries have a ProfileId and non-empty sourceIds; the stage-metrics, plan and four load-manifest files exist; the manifest contains inclusionRule; and the run is deterministic on re-run.

## FIELDS ABSENT FROM SAMPLES / CONTRACTS
- Institution: core defines no institution identifier. I emit a mention-level `affiliations` table and no Institution nodes rather than invent IDs.
- Topic: topicIds are empty in the Hadoop sample works I inspected (e.g. crossref example.0001), so Topic nodes will likely be 0 on the sample. Not verified on the full sample.
- Venue: venueId is a free-text name in the sample (e.g. "Journal of Fictional Examples").
- Abstracts (WorkDetailV1) are not read.

## COMMANDS RUN
- `sbt -batch sparkAnalytics/scalafmtAll sparkAnalytics/Test/compile`: a scalafmt parse error first, from a 2-space dedent in the assembled file. Fixed, then success.
- `sbt -batch sparkAnalytics/scalafmtAll "sparkAnalytics/testOnly *AnalyticsSuite *CollaborationJobSuite"`: 4/5 passed. The single-window temporal-delta assertion failed because an edit had not applied. Fixed.
- `sbt -batch sparkAnalytics/scalafmtAll "sparkAnalytics/testOnly *AnalyticsSuite"`: 4/4 passed.
- `.claude/hooks/run-sbt-check.sh`, once.

## TEST RESULTS
- `.claude/hooks/run-sbt-check.sh`: "run-sbt-check: sbt check PASSED; result recorded at .claude/state/sbt-check-last", exit=0.
- State file: `exit=0 status=PASSED seq=238 time=2026-11-24T12:07:21Z head=a3f281c`.
- markTestRun: result=PASSED, projects=9, suites=30, passed=251, failed=0, skipped=0.
- Spark suites: AnalyticsSuite 4/4, CollaborationJobSuite 1/1, CollaborationPipelineSuite 5/5, GraphAlgorithmsSuite 6/6 (16 total).

## VALIDATION RESULTS
No sample run (excluded by the work order). The earlier sample output at modules/spark/target/sample-run predates these changes and is stale.

## ASSUMPTIONS
- Yearly windows are taken from the years present in the works table within the configured window.
- Path, hop, path-length and summary tables are computed for the full window only.
- The load manifests describe layout only. Conversion to Neptune CSV and actual loading are storage-engineer's work.

## RISKS
- The listener is asynchronous, so `_stage-metrics.json` may miss the last stages before the snapshot. It records `stagesObserved` so this is visible.
- Plans are captured before the checkpoint, and upstream checkpointed inputs appear as scans in them.
- Every window reruns connected components, LPA and k-core, so cost grows linearly with the number of years.
- CollaborationJobSuite now takes about 55 s.

## REMAINING
1. Final sample run with real ER output. The orchestrator triggers it: run `sparkAnalytics/Test/runMain scholarchain.spark.CollaborationJob --local --hadoop <snapshot> --resolutions modules/entity-resolution/target/sample-resolutions --out modules/spark/target/sample-run --checkpoint modules/spark/target/sample-run-ckpt`, then record counts, stage metrics and plans.
2. Code review.
3. EMR run (needs human approval via /run-pipeline).
4. Institution nodes need a core institution ID; that is domain-engineer work if wanted.
5. Betweenness or an approximate betweenness measure was not implemented; the bridge measures are local and documented as such.

## OTHER FIELDS
- MANUAL ACTION REQUIRED: The human reviews and commits; nothing was committed or pushed.
- BLOCKED-ON OWNER: None
- BLOCKED-ON EVIDENCE: None
- NEXT GATE: the orchestrator's final sample run, then code-reviewer.
