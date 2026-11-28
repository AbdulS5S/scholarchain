# Phase 14 work order 08: storage-engineer (JSON Lines row source and evidence copies)

Date: 2026-11-27. Routed by: orchestrator. Agent: `storage-engineer`. Requirements: `docs/agent-runs/phase-14/prompt.md`.
No AWS calls. Same ownership and boundaries as work order 00 (write only under `modules/storage/**`).

## Inputs
- Your report: `01-storage-agent-report.md`.
- Spark report `07-spark-agent-report.md`: section MANIFEST SHAPE FOR storage-engineer, and ASSUMPTIONS 4.

## Work
1. A `SparkRowSource` that reads each table from its `jsonLinesPath` hint through `ObjectStore` (S3) and, for tests,
   from local files, using `SparkRows.parseJsonLines`. Refuse a table whose `jsonLinesRowCount` differs from
   `rowCount`, or that has no JSON Lines copy, with a clear error. Respect the existing row limit.
2. The metric and coauthor evidence copies (storage report 01 RISKS 3; spark report ASSUMPTIONS 4): copy
   `jsonl/metrics.jsonl` and `jsonl/coauthor_edges.jsonl` (or what `MetricArtifacts` / `CoauthorEvidence` need) to the
   storage-defined `graph/metrics/v1/run=<hash>/` and `graph/coauthor_edges/v1/run=<hash>/` keys, so every metric
   `evidenceRef` resolves. Idempotent; refuse to overwrite different bytes.
3. One loader-facing function the service-engineer entrypoint can call (manifest prefix in → graph, metrics and
   evidence loaded → combined report), so the services entrypoint stays a thin composition. Report its signature.
4. Feature tests, including one over the real local Spark sample output layout (build a fixture under your test tree;
   do not depend on scratchpad paths).

## Done
`.claude/hooks/run-sbt-check.sh` PASSED, exact result in the report.
