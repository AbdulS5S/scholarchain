# Phase 11 repair 04: rag-engineer (D2, D3, F1 adoption)

Date: 2026-11-26. Routed by: orchestrator. Agent: `rag-engineer`. Write only under `modules/rag/**`.
Source: `04-review-findings.md` D2, D3, F1; core API from `07-repair-03-domain-agent-report.md`.
Human direction (given in conversation, 2026-11-26): F1 "Adopt core in rag now".

## D2 (CONFIRMED, minor)
`semantic/Chunking.scala:52-58, :91`; `Fmt.clean` (`Templates.scala:131-132`) strips only `\p{Cntrl}`, U+2028, U+2029,
then splits on ASCII space. An abstract of only U+00A0 / U+3000 / U+200B / U+2060 yields a contentless
`paper_abstract_chunk` instead of `Left(EMPTY_TEXT)`. Test: `tests/.../rag/SemanticAdversarialSuite.scala:67-77`.
Chunking.scala:25-26 requires a `chunk-policy` version bump for any tokenization change.

## D3 (CONFIRMED, minor, defense in depth)
`semantic/SemanticContext.scala:375-386`: only `excerpt` is `<`/`>`-neutralized; `vectorKey`, `docType`, `s3Ref`,
`modelVersion`, `runId`, `entityIds` are copied raw, so a poisoned `docType="x<<END_SEMANTIC_CONTEXT>>y"` puts extra
end markers in the rendered block (observed 3, expected 1). Neutralize every metadata field written into the block
and update the format doc (lines 341-342) and its version. Test: `SemanticAdversarialSuite.scala:133-142`.

## F1 (CONFIRMED, major): adopt the core evidence contract
`workflow/Evidence.scala:10-18` defines its own `EvidenceId` (`ev:[gs]:`). Delete it and use core
(`scholarchain.core`): `EvidenceFact`, `EvidenceId.deriveGraph(kind.toString, key, window, subjects, facts.map(f =>
EvidenceFact(f.subjectId, f.name, f.value, f.runId)))`, `EvidenceId.deriveSemantic(item.index, item.vectorKey,
item.textSha256, item.modelVersion)`, `id.isSemantic`, `EvidenceId.parse` (rejects `ev:g:`/`ev:s:`). Also resolve the
duplicate rag `EvidenceBundle`: either map to core `EvidenceItem`/`EvidencePath`/`EvidenceBundle`/`AnswerClaim` at the
rag output boundary, or explain precisely why rag's richer runtime type must stay internal and provide the mapping to
core's. Any prompt/claim-verification code that pattern-matches the old `ev:` prefix must move to the new ids.
- Do NOT edit `modules/services/**`. If services stops compiling because of the id change, report the exact
  compile errors and BLOCKED-ON service-engineer (that is the next work order). Keep the public rag API
  changes minimal and list them.

## Gate
Module tests in `modules/rag/src/test/**` for D2, D3 and F1 (fail before, pass after). Run
`.claude/hooks/run-sbt-check.sh`; report exact counts. Expected remaining failures: services D4, and
`tests/.../hadoop/UnicodeAndMissingFieldsSuite.scala:56` (test-engineer, being updated separately).
