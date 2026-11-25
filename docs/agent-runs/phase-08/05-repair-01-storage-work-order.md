# Phase 8 repair 01 — storage-engineer (fix review findings on work order 00)

Date: 2026-11-25. Routed by: orchestrator. Agent: `storage-engineer`.
Findings: `docs/agent-runs/phase-08/04-review-storage-findings.md`. Write only under `modules/storage/**`.
Do not change public port signatures that rag already consumes (`EmbeddingModelRef`, `Embedder`,
`SemanticDocument`, `EmbeddingIngestor.ingest`, `IngestReport` fields, `SemanticText.fetch/fetchAll`,
`VectorMetadataReader`) unless strictly required; if you must, list every change in the report.

## Required
1. **Finding 1 (MAJOR):** preflight rejections must never be silently lost. Content-address the rejection
   object (or otherwise make a second call with different rejections persist them), and treat any
   `PutOutcome.Conflict` in `retain` as a `Left`. Test: two calls under the same run/index that differ only in
   rejected documents → both rejection sets persisted (fails before, passes after).
2. **Finding 2:** `activate` checks the claimed model version and text hash and refuses on mismatch. Test the
   concurrent-model interleaving described in the finding.
3. **Finding 3:** require `vectorKey` in metadata for `schemaVersion >= 2` on fetch; legacy behaviour documented. Test.

## Also fix (small)
4. Finding 4 (`reembedded` on resume): count only from this claim. 6: surface FAILED-row save errors in `error`.
   7: remove unused `val model`. 8: escape `;` in `sourceRefs` metadata (or reject refs containing it), with test.
5. Finding 5: document as a risk; no code change required.

## Run
`JAVA_HOME=/Library/Java/JavaVirtualMachines/temurin-17.jdk/Contents/Home PATH=$JAVA_HOME/bin:/Users/abdulswork/Downloads/sbt/bin:$PATH .claude/hooks/run-sbt-check.sh`
Never commit. Report exact results with every report-contract field. Work fast.
