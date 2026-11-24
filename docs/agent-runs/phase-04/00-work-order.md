# Phase 4 work order: Hadoop MapReduce pipeline

- Routed to: `hadoop-engineer` (owner of `modules/hadoop/**` per docs/agents.md ownership map)
- Date: 2026-11-23
- Out of scope, routed elsewhere: EMR smoke-run script (`infra-engineer`, `infra/scripts/**`); adversarial cases (`test-engineer`, `tests/**`); review (`code-reviewer`); any build change (`build-engineer`); any core contract change, such as promoting a MatchCandidate record (`domain-engineer`).

The full human request is recorded verbatim in the session. Work order as sent:

Implement jobs 1 to 7 (DBLP whole-record extraction; per-dataset normalizers for OpenAlex, ORCID, and Crossref with versioned rejects; exact identifier extraction; bounded blocking; candidate feature construction emitting MatchCandidate records; publication teams, author-paper records, and n(n-1)/2 pair candidates with giant-team counters; partitioned graph-export outputs), plus the required counters, an explicit partitioner, idempotent run-ID and snapshot output paths, map-output compression, determinism, provenance, unit and LocalJobRunner integration tests, a local bounded pipeline run, and `.claude/hooks/run-sbt-check.sh`.
