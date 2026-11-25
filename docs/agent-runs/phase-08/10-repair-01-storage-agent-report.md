# Phase 8 repair 01 — storage-engineer final report (verbatim)

Filed by: orchestrator, 2026-11-25. Recorded check: `02-command-output/sbt-check-repair01-storage.txt`
(`exit=0 status=PASSED seq=355 time=2026-11-25T20:53:53Z head=4ae68ec`). The agent's own copy of its output
went to `/tmp/sc-check-r01.txt`; the filed evidence is taken from `.claude/state/sbt-check.log` instead.

---

STATUS: COMPLETE

OWNER: storage-engineer

WORK ORDER: /Users/abdulswork/Desktop/scholarchain/docs/agent-runs/phase-08/05-repair-01-storage-work-order.md (fixes for the findings in /Users/abdulswork/Desktop/scholarchain/docs/agent-runs/phase-08/04-review-storage-findings.md)

FILES CREATED: None. Embedding.scala and EmbeddingIngestorSuite.scala were already untracked from work order 00 and were edited, not created.

FILES MODIFIED
- /Users/abdulswork/Desktop/scholarchain/modules/storage/src/main/scala/scholarchain/storage/Embedding.scala
- /Users/abdulswork/Desktop/scholarchain/modules/storage/src/test/scala/scholarchain/storage/EmbeddingIngestorSuite.scala
- /Users/abdulswork/Desktop/scholarchain/modules/storage/src/test/scala/scholarchain/storage/LiveStorageIntegrationSuite.scala

What changed, by finding
- F1 (MAJOR), `retain`: rejection objects are now stored at a key based on their content, `rejected/<part>-<sha256 of the JSON>.json`. This applies to both preflight and batch rejections. A second call that rejects different documents therefore writes its own object. A retry with the same set returns `Unchanged`. If `putIfAbsent` returns `PutOutcome.Conflict`, the call now fails with `Left("REJECTION_CONFLICT <key>")` instead of discarding it.
- F2, `VectorKeyRegistry.activate`: it now takes the hash and model version the batch claimed and refuses with `CLAIM_LOST` if the row no longer matches. `processBatch` passes each record's claimed `textSha256` and `model.render`.
- F3, `SemanticText.fetch`: when `schemaVersion >= 2`, `vectorKey` is now required; without it the result is `Left("MISSING_METADATA vectorKey")`. Older metadata (no `schemaVersion`, or a value below 2) is still checked against its text hash only, not against the key. The scaladoc says this.
- F4, re-embed count: a resumed PENDING claim with the same model counts as a re-embed only if this run made the claim (the row's `runId` matches). A PENDING claim left by another run is taken over with a version-checked put that records the current `runId` and keeps `previousModelVersion`, and is counted as a plain write.
- F6: if saving the FAILED ledger row fails, the report's `error` now ends with `; FAILED-row save failed: <sanitized error>`.
- F7: the finding was partly wrong. `val model` in LiveStorageIntegrationSuite was used, at line 291 in the log line, so deleting it broke the compile. The real duplicate was the embedder building the same model again. I renamed the val to `itModel` and the embedder's `def model` now returns it.
- F8: `sourceRefs` metadata is now built by the new `EmbeddingMetadata.joinRefs`, which escapes a backslash or `;` inside a ref with a backslash. The new `EmbeddingMetadata.splitRefs` splits the value back into refs. When no ref contains `;` or a backslash, the value is the same as before.
- F5: no code change; it is listed under RISKS.

Port signature changes (the work order asks for every one to be listed)
- `VectorKeyRegistry.activate(kv, index, key)` became `activate(kv, index, key, sha: String, model: String)`. rag does not call it; I checked with grep over `modules/rag/src`.
- `EmbeddingMetadata.joinRefs` and `EmbeddingMetadata.splitRefs` are new.
- `EmbeddingMetadata.rejectedKey` keeps its signature, but callers now pass `<part>-<sha>` as the part, so the stored key `rejected/preflight.json` became `rejected/preflight-<sha>.json`. rag does not use it.
- These are unchanged: `EmbeddingModelRef`, `Embedder`, `SemanticDocument`, `EmbeddingIngestor.ingest`, the `IngestReport` fields, `SemanticText.fetch`/`fetchAll` and `VectorMetadataReader`.
- The F3 tightening changes what `fetch` returns for schemaVersion-2 metadata without `vectorKey`. Everything the ingestor writes includes `vectorKey`, and the rag suites pass.

COMMANDS RUN
1. `sbt -batch scalafmtAll "storage/testOnly scholarchain.storage.EmbeddingIngestorSuite"` (JAVA_HOME set to temurin-17). The first run failed to compile because of the F7 issue above; the second run passed.
2. `JAVA_HOME=/Library/Java/JavaVirtualMachines/temurin-17.jdk/Contents/Home PATH=$JAVA_HOME/bin:/Users/abdulswork/Downloads/sbt/bin:$PATH .claude/hooks/run-sbt-check.sh`, with output saved to /tmp/sc-check-r01.txt.
3. Read-only commands: grep over modules/rag and modules/core, and `git diff --stat`.

TEST RESULTS
- EmbeddingIngestorSuite, run on its own: `Passed: Total 14, Failed 0, Errors 0, Passed 14`. It had 9 tests and now has 14. The 5 new tests are:
  - "rejections that differ under the same run and index are all persisted, never dropped" (F1, including the Conflict-to-Left case)
  - "activate refuses a claim lost to a concurrent call with another model" (F2: an embedder that runs a nested m2 ingest which then fails. It checks `CLAIM_LOST`, that the row stays PENDING on m2, and that after resuming the registry model version equals the vector's `modelVersion` metadata, plus direct activate checks)
  - "reembedded counts only claims made by this run; another run's PENDING claim is a write" (F4)
  - "FAILED-row save errors are surfaced in the report error" (F6)
  - "sourceRefs metadata escapes ';' and round-trips; schemaVersion 2 requires vectorKey" (F8 and F3)
- I also updated the existing rejection test to find the preflight object by listing the `rejected/preflight-` prefix.
- Fails before, passes after: I did not run the new tests against the old code; I had no saved copy of the old Embedding.scala. Reading the old code, each assertion would have failed:
  - F1: the second rejection set was never stored.
  - F2: `ra.error` was None and the row ended ACTIVE on m2.
  - F3: the old code returned Right.
  - F4: `reembedded` was 2.
  - F6: no save message was added.
  - F8: `splitRefs` did not exist, so the test would not have compiled.
- Full `sbt check` totals, per project as printed: 0 (x7), 12, 13, 68, 12, 68, 26, 70, 52, 57, 19, 33, 19, 33, all with 0 failed. Final line: `markTestRun: wrote .../.claude/.last-test-run (suites=41, passed=337)`.
- Bounded harness (in memory, declared at most 10000 vectors and 120 s), verbatim: `local-harness vectors=10000 batches=100 seconds=3.445 vectorsPerSecond=2903 objects=10002`. The earlier testOnly run printed `seconds=3.262 vectorsPerSecond=3066`.

VALIDATION RESULTS
- `.claude/hooks/run-sbt-check.sh` printed `run-sbt-check: sbt check PASSED; result recorded at .claude/state/sbt-check-last`. That file reads `exit=0 status=PASSED seq=355 time=2026-11-25T20:53:53Z head=4ae68ec source=run-sbt-check.sh`.
- rag stays green inside the same `sbt check`. Nothing was edited outside `modules/storage/**`.

ASSUMPTIONS
- F4 "count only from this claim" is read as: a re-embed counts only when this run made the claim. A PENDING claim taken over from another run counts as a plain write, even though an older-model vector may exist.
- F7 is fixed by removing the duplication (the val is reused), not by deleting the val, because the val is used.

RISKS
- F5, not fixed: an ACTIVE registry entry is trusted without checking that the vector exists. If an index is recreated or vectors are deleted outside the ingestor, those keys are skipped as `Unchanged` forever, and nothing reconciles the registry with the index. This needs a reconciliation pass that compares the registry to `GetVectors`, before or during Phase 14, and rag should know about it.
- Rejection objects stored by an earlier, uncommitted run as `rejected/preflight.json` are not migrated. They stay where they are and the new keys sit beside them. There are no deployed data, so the impact is only local.
- A `CLAIM_LOST` batch is recorded FAILED and retried by the next call. Two calls with different models running at the same time keep conflicting until one stops; each step is consistent, but there is no lock or lease.
- S3 Vectors limits and IAM are still unverified, carried over from earlier reports. The live path has not been run.

MANUAL ACTION REQUIRED
- Still carried over: `nonFilterableMetadataKeys` on every index, plus `s3vectors:GetVectors`/`PutVectors` IAM for the ingestion role and `GetVectors` for the runtime query role. These go to infra-engineer through the orchestrator.
- None new.

BLOCKED-ON OWNER: None

BLOCKED-ON EVIDENCE: None

NEXT GATE: code-reviewer re-reviews the changed lines in Embedding.scala, EmbeddingIngestorSuite.scala and LiveStorageIntegrationSuite.scala against the recorded PASSED result (seq 355).
