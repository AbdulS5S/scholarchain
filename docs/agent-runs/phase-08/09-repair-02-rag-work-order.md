# Phase 8 repair 02 — rag-engineer (review findings on work order 01)

Date: 2026-11-25. Routed by: orchestrator. Agent: `rag-engineer`.
Findings: `docs/agent-runs/phase-08/08-review-rag-findings.md`. Write only under `modules/rag/**`.
Dispatched after storage repair 01 finished; storage ports may have changed slightly — read
`10-repair-01-storage-agent-report.md` if present.

1. Finding 1: `SynthesisContext.render` — sanitize every graph-fact field (Fmt.clean + `<`/`>` replacement or
   Ids.plain validation in `GraphFact.from*`), bound fact count and total size. Test: forged END/GRAPH_FACTS
   marker via pathId, communityId, and a sourceRecordId cannot produce an extra line or marker.
2. Finding 2: private-constructor test asserts the access error text; add a `copy` case.
3. Finding 3: `GraphFact.fromPath` validates hop connectivity (reuse the template check). Test.
4. Finding 5: add an end-to-end hit-level model check using a store that ignores filters.
5. Finding 4: document the sourceVersion-in-key dedup trade-off in the report (no code change).

Run `.claude/hooks/run-sbt-check.sh` with JAVA_HOME temurin-17 (as in 01-rag-work-order.md). Never commit.
Report exact results with every report-contract field.
