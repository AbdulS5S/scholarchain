# Phase 5 work order: entity resolution

Routed by the orchestrator to `entity-resolution-engineer` (owner of
`modules/entity-resolution/**`, per `docs/agents.md` ownership map).
Human prompt: `prompt.md` in this directory.

Orchestrator deviations from the prompt, stated to the human before routing:

- Gold labels are not written by any agent. Agent-written labels would not be
  human-reviewed, and `docs/agents.md` escalation rule 8 forbids changing
  gold-set labels and match thresholds in the same work order. This work order
  sets initial thresholds and produces an unlabeled review queue only.
- The five-minute target was flagged as not achievable (`sbt check` alone took
  about 4.5 minutes in the previous run).

## Work order sent (verbatim)

Phase 5 work order (orchestrator). You own modules/entity-resolution/** only (main, test, gold/**). Work fast; the human wants speed, but never skip the required check or fabricate data.

Context: modules/entity-resolution depends only on core (no HTTP, no AWS SDK, no LLM SDK). Core contracts to use (do not redefine): scholarchain.core MatchCandidateV1, BlockMemberV1, MatchFeature, MatchDecision, MatchOutcome (Match/NonMatch/Review), Provenance, WorkId, ResearcherId (incl. fromOrcid), MentionId, StableHash, RunId, plus Validation/normalization helpers already in core (reuse core text normalization where it exists; stable identifiers are defined in core only). If a contract you need is missing from core (e.g. a conflict or adjudication record that must cross stage boundaries), keep it module-local with a `V1` schema version and list it under RISKS as a domain-engineer promotion follow-up; do not edit core.

Implement:
1. Exact identifier rules: DOI, arXiv ID, ORCID (with checksum), OpenAlex ID, Semantic Scholar ID, repository URL — normalize then compare.
2. Normalization: Unicode (NFKC + diacritics folding), punctuation, whitespace, title markup (HTML/MathML/LaTeX tags), initials, name order ("Last, First"), DOI prefixes (https://doi.org/, doi:).
3. Feature functions (each a named, documented, deterministic MatchFeature in [0,1] or explicit missing): researcher-name similarity, initials compatibility, author order, coauthor overlap, affiliation compatibility, ORCID/external-ID agreement, title similarity, year distance, venue compatibility, citation-neighborhood overlap (optional input; missing when absent), source reliability.
4. Versioned scoring policy (e.g. `er-policy-v1`) with explicit weights and three distinct thresholds: accept ≥ t_accept, reject ≤ t_reject, unresolved band between. Separate policies for researcher and work resolution.
5. Match paths recorded on every decision: exact-id, deterministic-bibliographic, probabilistic, llm-adjudicated.
6. Conflict detection: when authoritative IDs (DOI, ORCID, OpenAlex, S2) disagree, output a conflict record; never merge. Exact-ID agreement short-circuits accept only when no authoritative ID conflicts.
7. LLM adjudication as an interface only (trait `Adjudicator`), invoked only for candidates inside a bounded unresolved band (configurable, with a max-calls bound). Strict JSON schema for the response: {"decision": "accept"|"reject"|"abstain", "rationale": string, "evidence_ids": [ids present in the candidate]}; reject any response with extra fields, unknown decision, or any identifier not present in the candidate input (treated as abstain + reason code). The adjudicator receives an immutable view and cannot alter source records. Prompt template versioned (e.g. `er-adjudication-prompt-v1`) stored under modules/entity-resolution/src/main/resources/. Model version is a config string (default `claude-opus-5-5`), recorded, never called in tests: tests use a deterministic fake adjudicator. Abstain → stays unresolved.
8. Adjudication cache keyed by StableHash of (input hash, prompt version, model version, policy version); deterministic, no clock or random.
9. Outputs: accepted, rejected, unresolved, conflict — each a MatchDecision (or module-local record) with features, score, threshold, policy version, path, and Provenance (stage `er.resolve`, version, runId). Nothing silently dropped.
10. Review queue generator: from MatchCandidateV1 inputs produce a deterministic, stratified (by path and score band, explicit recorded seed) queue of ≥200 UNLABELED candidate pairs written to modules/entity-resolution/gold/review-queue-v1.jsonl, each traceable to source dataset ID + source record IDs + candidate ID. Build candidates from committed samples under datasets/samples/** (read-only) via a small runner or test fixture; if the samples can't yield 200 pairs, say exactly how many and why.
   IMPORTANT: Do NOT write any gold labels. Labels must come from the human (constitution escalation rule 8: gold labels and thresholds may not change in the same work order; and agent-written labels would not be human-reviewed). Leave a label schema (`gold/README.md` describing `label: match|non_match|unsure`, `reviewer`, `reviewed_at`) and an empty slot.
11. Evaluation harness: given a labeled gold file, compute per task (researcher, work) precision, recall, F1, confusion matrix, coverage, unresolved rate; metrics per match path; error analysis listing up to 10 FPs and 10 FNs with source traceability; threshold sensitivity sweep. Test it with a tiny synthetic labeled fixture under src/test (clearly marked synthetic, not the gold set). The harness must never feed labels into scoring (no label-derived weights or thresholds); the evaluator lives in a separate package from matching logic.
12. Tests (MUnit, in modules/entity-resolution/src/test): normalization, each ID rule, each feature, threshold banding, conflict → no merge, LLM band bounds and max calls, schema rejection of extra fields/unknown IDs, abstain handling, cache key determinism, determinism of outputs and queue.

Finish by running `JAVA_HOME=/Library/Java/JavaVirtualMachines/temurin-17.jdk/Contents/Home .claude/hooks/run-sbt-check.sh` and report its exact line. Final report in your contract format, and include: policy version(s), feature definitions table, thresholds, model and prompt versions, review-queue size and per-stratum counts, and an explicit statement that gold evaluation is BLOCKED-ON human labels.
