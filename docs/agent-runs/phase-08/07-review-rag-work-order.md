# Phase 8 work order 07 — code-reviewer (rag diff, work order 01)

Date: 2026-11-25. Routed by: orchestrator. Agent: `code-reviewer`.
Review the new `modules/rag/src/**/scholarchain/rag/semantic/**` files (untracked, against HEAD 4ae68ec),
produced for `01-rag-work-order.md` and reported in `06-rag-agent-report.md`. Requirements and gate:
`prompt.md`. Check ownership, module boundaries (rag -> core, storage only; no AWS SDK), determinism of
templates and chunking, provenance, the gate items (model version stored and enforced at query time;
fetch-back via S3 pointer; retrieval smoke tests pass; exact counts/paths/components/bridge metrics only from
graph/metric stores, never similarity), prompt-injection handling of the context format, and whether report
claims match code and recorded output (`02-command-output/sbt-check-wo01-rag.txt`). Storage is being repaired
concurrently; review rag's use of storage ports only. Read-only. Return verdict and ranked findings.
