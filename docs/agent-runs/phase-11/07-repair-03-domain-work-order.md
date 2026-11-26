# Phase 11 repair 03: domain-engineer (D5 normalization V3; F1 core evidence contract)

Date: 2026-11-26. Routed by: orchestrator. Agent: `domain-engineer`. Write only under `modules/core/**`.
Source: `04-review-findings.md` D5 and F1.
Human direction (given in conversation, 2026-11-26): D5 "Yes, add V3 now"; F1 "Adopt core in rag now".

## D5 (CONFIRMED, minor in practice)
- `modules/core/src/main/scala/scholarchain/core/StableHash.scala:59-66`: NFKC keeps U+00AD, U+200B, U+200D, U+FEFF,
  U+2060 and the `TokenV2` regex treats them as separators. `"Hans Mül­ler"` -> `"hans mül ler"`; expected
  `"hans müller"`.
- Fix: add `normalizeTextV3` that removes default-ignorable format characters (`\p{Cf}`, at least the ones above)
  before tokenizing; move the `normalizeText` alias to V3; leave V1 and V2 byte-for-byte unchanged. Add a migration
  note (invariants 1 and 2) stating which ids/keys change and that existing V2 outputs stay valid.
- Failing adversarial test: `tests/src/test/scala/scholarchain/tests/core/ConfigAndUnicodeSuite.scala:122-132`.
- Moving the alias may change Hadoop blocking keys and entity-resolution `Text.key` (er normalize/Text.scala:68). If a
  downstream module test or gold-set evaluation changes, do NOT edit that module: report the exact failing tests and
  BLOCKED-ON the owner. If identifier derivations (`*Id.derive`) use the alias, keep them on the version they use
  today unless an id-version bump is the intended contract; say which you chose.

## F1 (CONFIRMED, major), core side
- rag defines its own `EvidenceId` (`ev:[gs]:<32hex>`, domains `evidence-graph:v1`, `evidence-semantic:v1`,
  `modules/rag/src/main/scala/scholarchain/rag/workflow/Evidence.scala:10-18`) and its own `EvidenceBundle`. Core
  already has `EvidenceId` (`evidence:sc:v1:`, Ids.scala:161-181) and `EvidenceItem`, `EvidencePath`,
  `EvidenceBundle`, `AnswerClaim`, `AnswerResponse` (Records.scala:185-240). No production code outside core uses
  core's versions; answer evidence ids cannot be parsed by core or joined to `GraphEdge.evidenceIds`.
- Task: make core's contract able to carry Graph-RAG runtime evidence so rag can drop its own id scheme. rag needs:
  content-addressed ids for (a) deterministic graph/metric evidence built from storage facts (kind, key, window,
  subjects, facts) and (b) semantic context (index, vectorKey, textSha256, modelVersion); a way to tell semantic from
  graph evidence. Read the rag Evidence.scala to see exactly what it derives.
- Prefer an additive change (new derive functions and/or `EvidenceType` values; a new schema version for any record
  whose wire shape changes) with a migration note. Do not break existing v1 parsing.
- State the exact API rag-engineer must use; it is the next work order.

## Gate
Contract tests in `modules/core/src/test/**` for V3 and the evidence contract. Run `.claude/hooks/run-sbt-check.sh`;
report exact counts and any downstream test that changed.
