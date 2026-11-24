# Phase 6 follow-up 01 — work order (spark-engineer)

Date: 2026-11-24. Routed by: orchestrator. Agent: `spark-engineer`.
Ownership row: `spark-engineer` owns `modules/spark/**`.

## Human prompt (verbatim)
> Have spark-engineer connect the Hadoop and entity-resolution outputs to Spark. Run it on our sample data and check that it saves the Parquet tables. Keep it to five minutes total. If time's up, save what you did and tell me what's left. Ask me before running EMR.

## Scope
1. Add a job entrypoint in `modules/spark/src/main/scala/**` that reads the
   Hadoop outputs (author mentions, pair candidates, works) and the
   entity-resolution outputs (accepted links / match decisions) in their
   `core` serialization-contract formats, and wires them through the existing
   Authorship, Coauthorship, ResearcherStats and GraphAlgorithms stages.
   Use the real committed formats; drop the assumed ER link layout if a real
   one exists, otherwise state the mapping used.
2. Write partitioned Parquet tables (nodes, authored edges, coauthor edges,
   metrics, components, communities, path evidence, rejected records) plus a
   run manifest with run ID, inputs, config, and row counts.
3. Produce the sample inputs by running the existing Hadoop and ER local
   paths on `datasets/samples/**` (read-only use of other modules; do not edit
   them), or use their existing committed outputs if present. Write generated
   output only under `target/` or the scratch/tmp area, never into source trees.
4. Add an integration test in `modules/spark/src/test/**` that runs the
   entrypoint on a small fixture and asserts each Parquet table exists with
   expected row counts.
5. Run the job on the sample data and report output paths, per-table row
   counts, and rejected-record counts from the actual run.

## Constraints
- Write only under `modules/spark/**` (plus generated output under
  `target/` or `/tmp`). Anything needing another module or `build.sbt` →
  `BLOCKED-ON` with the owner.
- No full-graph driver collection. No AWS or EMR. No commit or push.
- Finish with `.claude/hooks/run-sbt-check.sh`; report the exact result.
- Time budget about five minutes: if short, stop, keep work compiling, and
  list precisely what is left.
