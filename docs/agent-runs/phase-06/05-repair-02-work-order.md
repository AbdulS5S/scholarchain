# Phase 6 follow-up 02 — work orders (parallel)

Date: 2026-11-24. Routed by: orchestrator.

## Human prompt (verbatim)
> Finish only what's left in the professor's Phase 6 work order. Do one final local sample run with the entity-resolution links and check all the required outputs together. Run sbt check once after the code is ready, get the required code review and ask me before starting EMR. Save the results in the Phase 6 folder. Keep this to five minutes total. If time runs out, save your progress and tell me exactly what's left. I'll review and commit.

## A. entity-resolution-engineer (owns `modules/entity-resolution/**`)
Remaining item 1 from 05-repair-01-agent-report.md: no ResolutionV1 output
exists for the samples.
- Add a batch entrypoint in `modules/entity-resolution/src/main/**` that runs
  the existing Resolver over the Phase 4 MatchCandidate records from the
  Hadoop sample output
  (`modules/hadoop/target/pipeline/a/run=0e4523b4642fdf405e76cfab72c13ce3/snapshot=samples`)
  and writes `er-resolution-v1` ResolutionV1 JSON lines (researcher and work
  kinds; accepted, rejected, unresolved, conflict) to
  `modules/entity-resolution/target/sample-resolutions/`.
- No LLM calls (adjudication disabled or cache-only). Deterministic.
- A test in `modules/entity-resolution/src/test/**` for the entrypoint.
- Do not change gold sets or thresholds. Use the module test task for the
  inner loop; run `.claude/hooks/run-sbt-check.sh` exactly once, when your code
  is final (the Stop hook requires a check after a source change).
- Report output path and counts by kind and outcome.

## B. spark-engineer (owns `modules/spark/**`)
Remaining items 2-7 from 05-repair-01-agent-report.md:
1. Topic, Institution, Venue node tables and fuller Work nodes from the
   fields Hadoop emits (state which fields are absent in the samples).
2. Per-hop path evidence (edgeId, supportingWorkIds per hop) and a sampled
   average path length / effective diameter (90th percentile) estimate
   per component, with seed and sample size recorded.
3. Community summary table (communityId, size, internal/cross edge counts),
   plus LPA parameters and iteration counts persisted in the manifest.
4. Temporal analysis: run the stats/components/communities/bridges for
   configured windows (default yearly snapshots plus the full window) and a
   `temporal_deltas` table of changes in distinct coauthors, team sizes,
   component, community and bridge measures between consecutive windows;
   inclusion rule recorded per window and the comparability limitation stated.
5. Semantic-summary table (researcher, community, path, work/topic) generated
   only from computed columns and source records, each with its source IDs.
6. Load manifests (JSON) for Neptune (bulk-load CSV/openCypher layout
   pointers), DynamoDB, S3 Vectors (summary text to embed), and plain S3,
   listing table paths, schemas and row counts.
7. `modules/spark/README.md`: partitioning and shuffle boundaries for each
   stage, checkpointing, driver-collection policy, bridge-measure definitions
   and limits.
8. Write the Spark physical plans (`explain("formatted")`) and the
   SparkListener stage metrics (stages, tasks, partitions, shuffle read/write
   bytes and records) into the output as `_stage-metrics.json` and `_plans/`.
- Extend tests with hand-checkable fixtures for each new table.
- Use `sbt sparkAnalytics/test` for the inner loop; run
  `.claude/hooks/run-sbt-check.sh` exactly once, when your code is final. Do not run the final sample
  run; the orchestrator triggers it after ER output exists.
- Write only under `modules/spark/**`. No AWS/EMR, no commit/push.

## Time
About five minutes. Stop with a compiling tree and list exactly what's left.
