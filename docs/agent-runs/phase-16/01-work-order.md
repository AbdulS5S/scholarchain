# WO-16-01: read-only verification of evaluation figures

Routed by the orchestrator to `experiment-engineer` on 2026-11-30 at HEAD `8488243`.
Ownership basis: `experiment-engineer` owns experiments and raw results (docs/agents.md); no files
were to be written. Summary of the work order as sent:

- Phase 16 is the evaluation phase. The human asked for a short PARTIAL note from saved evidence
  only. No new runs, AWS calls, network access, or sbt runs. Write no files.
- Check each docs/evaluation.md figure against its cited evidence and quote path:line, with a
  MATCH, MISMATCH, or NOT FOUND verdict for each: entity resolution (P/R/F1, coverage,
  200 gold pairs, 43 unresolved); GraphKnownCasesSuite topics; retrieval smoke metrics and
  HASH_MISMATCH; the local API evidence-backed answer and unsupported-claim handling; sbt check
  seq 607; Experiment A headline figures (confirm only).
- Confirm that these are absent: a graph-only, vector-only, and fused retrieval comparison; a
  live AWS API answer; S3 Vectors writes or queries on AWS; observed EMR scale-in; load-test
  results.
- Report contract: status, check table, confirmed absences, files written: none.
