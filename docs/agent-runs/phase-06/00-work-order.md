# Phase 6 work order — spark-engineer

Date: 2026-11-24. Routed by: orchestrator. Agent: `spark-engineer`.
Ownership row relied on: `spark-engineer` owns `modules/spark/**` (docs/agents.md).
Full requirements: `docs/agent-runs/phase-06/prompt.md` (verbatim human prompt).

## Time budget
The human asked for about five minutes total. Deliver the smallest complete,
tested vertical slice first, then stop and list remaining items precisely.

## Scope (in priority order)
1. Pure-DataFrame (spark-sql only; no GraphFrames dependency exists) jobs in
   `modules/spark/src/main/scala/**`: canonical authorship builder with
   dangling-edge validation and preserved unresolved mentions; canonical,
   self-pair-free, order-canonicalized, aggregated coauthor edges with
   jointPublicationCount, first/lastCollaborationYear, supporting work IDs, and
   an explicit year window column; per-researcher P_r, C_r, T_r, A_r, M_r,
   W_r, and M_r work IDs.
2. Iterative DataFrame algorithms with checkpointing: connected components
   (min-label propagation), label-propagation communities (deterministic
   tie-break), k-core by iterative peeling, bounded BFS shortest paths for
   selected pairs, cross-community degree / participation coefficient as the
   bridge measure (definition and limits documented).
3. Hand-checkable fixture tests in `modules/spark/src/test/scala/**` (local
   SparkSession) for every measure above.
4. Later if time allows: temporal deltas, semantic summaries, Parquet export,
   load manifests, run manifest, partition/shuffle notes.

## Constraints
- Use only existing `core` / `entity-resolution` contracts; do not edit any
  path outside `modules/spark/**`. Needs elsewhere → `BLOCKED-ON` with owner.
- No `collect()` of full node or edge tables on the driver.
- Deterministic output; seeds recorded.
- Do NOT run EMR or any AWS command. The human approves EMR separately.
- Finish with `.claude/hooks/run-sbt-check.sh` and report the exact result.
- Never commit or push.

## Report
Report-contract fields, files changed, tests and their results, the exact
`sbt check` result, and a precise list of what is not done.
