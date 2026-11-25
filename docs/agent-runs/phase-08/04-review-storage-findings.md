# Phase 8 work order 03 — code-reviewer findings on storage diff (verbatim)

Filed by: orchestrator, 2026-11-25. Verdict: **CHANGES-REQUESTED**.

---

STATUS: COMPLETE

OWNER: code-reviewer

WORK ORDER: /Users/abdulswork/Desktop/scholarchain/docs/agent-runs/phase-08/03-review-storage-work-order.md (review of the uncommitted storage diff against HEAD 4ae68ec, from work order 00)

FILES CREATED: None

FILES MODIFIED: None

COMMANDS RUN: None. I have no shell. I used Read and Grep only.

TEST RESULTS (checked against the recorded evidence)
- `/Users/abdulswork/Desktop/scholarchain/.claude/state/sbt-check-last` reads `exit=0 status=PASSED seq=337 time=2026-11-25T20:24:54Z head=4ae68ec source=run-sbt-check.sh`. This matches the report.
- `/Users/abdulswork/Desktop/scholarchain/docs/agent-runs/phase-08/02-command-output/sbt-check-wo00-storage.txt`:
  - Per-project totals are 12, 13, 68, 12, 68, 70, 47, 57, 19, 33, all with 0 failed. This matches the report.
  - EmbeddingIngestorSuite: 9 total, 0 failed. AwsAdapterSuite: 19 total, 0 failed.
  - The harness line `local-harness vectors=10000 batches=100 seconds=4.108 vectorsPerSecond=2435 objects=10002` appears verbatim at line 174.
- UNVERIFIED: that the storage tree is unchanged since seq 337. I cannot see file times or git output.
- UNVERIFIED: the "earlier runs" throughput numbers (4.026 s and 4.341 s). They are not in the supplied output.

VALIDATION RESULTS

Verdict: CHANGES-REQUESTED. There is one MAJOR finding. The rest are minor. The gates themselves are met.

Ownership and boundaries
- All 7 changed paths are under `modules/storage/**`, which storage-engineer owns. No ledger, build, or Terraform files changed.
- `Embedding.scala` imports only `scholarchain.core.*`, upickle and the JDK. No new module edge.
- No AWS SDK use outside `storage/aws`.

Gate items (verified in code and tests)
- A key cannot silently refer to different text: met.
  - `VectorKeyRegistry.claim` (Embedding.scala:270) rejects `KEY_REBIND` whenever the hash differs, whatever the model version.
  - A first claim uses `Condition.NotExists`, so a racing second text fails and is then rejected.
  - Duplicates within one input are caught in preflight (lines 408-412).
  - Test: EmbeddingIngestorSuite.scala:105-131. It checks that the vector and the binding are unchanged after a rebind attempt, across calls, across a model bump, and within one input.
- Model version stored: met.
  - `modelVersion` is written to the metadata (line 161), the registry and the manifest. It is part of the batch fingerprint, and `previousModelVersion` is recorded.
  - Test: lines 133-153.
- S3 fetch-back from a vector result: met.
  - `SemanticText.fetch`/`fetchAll` check the stored vectorKey, the object's recorded `contentSha256`, and a fresh SHA-256 of the bytes.
  - Test: lines 239-272, including tampered bytes.
  - `S3VectorsStore.getMetadata` uses GetVectors with returnMetadata=true and returnData=false, in chunks of 100 keys called in order. It is covered in AwsAdapterSuite.scala:331.

Findings

1. MAJOR: preflight rejections can be silently lost. Location: `/Users/abdulswork/Desktop/scholarchain/modules/storage/src/main/scala/scholarchain/storage/Embedding.scala:385-393` (`retain`), used at line 356.
   - The manifest holds only accepted items (lines 341-349). A second `ingest` under the same run and index can keep the same accepted set but pass a different set of rejected documents. The manifest put then returns `Unchanged`, not a conflict.
   - `retain` then calls `putIfAbsent` on the fixed key `rejected/preflight.json`. The result is mapped with `.map(_ => ())`, so a `PutOutcome.Conflict` is discarded.
   - The new rejections appear in the in-memory `IngestReport` but are never persisted. The stale object stays.
   - This breaks the CLAUDE.md rule that rejected records are kept with a reason code and never silently dropped.
   - Fix options: treat a Conflict in `retain` as a Left, or content-address the rejection object (for example `preflight-<sha>.json`), or include the rejected keys and codes in the manifest. Add a test with two calls that differ only in their rejected documents.

2. MINOR: `activate` does not check what was claimed. Location: Embedding.scala:281-292.
   - `activate` flips any PENDING row to ACTIVE without checking that the row still holds the model version (and hash) this batch claimed.
   - Scenario: two concurrent calls with different models (A on m1, B on m2). B re-claims the row as m2 PENDING (lines 275-278). A then writes its m1 vector and activates the row. If B then fails, the registry says ACTIVE m2 while the stored vector carries m1 metadata, and later m2 runs skip that key as `Unchanged`.
   - `maxInFlightBatches = 1` applies only within one call. Nothing prevents concurrent calls.
   - Fix: pass the expected model version (and sha) to `activate`, and refuse when they differ.

3. MINOR: `fetch` accepts hits that have no `vectorKey`. Location: Embedding.scala:196-198.
   - When `vectorKey` is absent, `fetch` returns Right. Text from legacy or Phase 7 vectors is then still checked against its hash but not against the key.
   - Either require the key for schemaVersion >= 2, or document the exemption for rag.

4. MINOR: the `reembedded` count can be wrong on resume. Location: Embedding.scala:273-274.
   - On a resumed PENDING claim, `Proceed(attrs.contains("previousModelVersion"))` reports re-embedded = true for any key that was ever re-embedded in the past.
   - Only the `IngestReport.reembedded` count is affected.

5. MINOR: an ACTIVE binding is trusted without checking the vector exists. Location: Embedding.scala:272.
   - If the index is recreated or vectors are deleted outside the ingestor, those keys are skipped as `Unchanged` forever, and nothing reconciles the registry against the index.
   - This should be noted as a risk for rag and Phase 14.

6. NIT: the error from a failed FAILED-row save is discarded. Location: Embedding.scala:508.
   - `val _ = save(...)` throws away a failure to write the FAILED ledger row. Attempts are then undercounted and the cause is lost.
   - Consider appending the save error to `error`.

7. NIT: `val model` is unused. Location: `/Users/abdulswork/Desktop/scholarchain/modules/storage/src/test/scala/scholarchain/storage/LiveStorageIntegrationSuite.scala:195`. The embedder defines its own `model`.

8. NIT: the `sourceRefs` metadata value is not escaped. Location: Embedding.scala:165.
   - It is joined with `;` without escaping, so a SourceRef containing `;` would be ambiguous.
   - The manifest work items carry structured `sourceRefs`, so provenance is still recoverable.

Report claims checked against code
- Accurate: `traverseInOrder` (Storage.scala:32-40), the split byte limits (Storage.scala:691-725), any-element list filters (Storage.scala:747-749), `TableKeys.vectorKey` (Storage.scala:540), the reader on InMemoryVectorStore and S3VectorsStore, the key formats, the ledger attrs, and `sanitize` capping errors at 200 chars on one line.
- Security: rejections carry no payload text (asserted at suite line 324). FETCH_FAILED logs only the exception class name. No secrets appear.
- Live harness: the destructive cleanup is limited to the `scholarchain-it-` prefix and the recorded keys. It is tagged `aws`, pending, and was not run.

ASSUMPTIONS
- The diff is the set of files named in the report and git status. I read the new files in full and the changed regions of the modified files. I did not see a line-level diff against HEAD.
- I ignored `modules/rag/**` as instructed.

RISKS
- The S3 Vectors limits, list-filter semantics and prices are UNVERIFIED, as the author also states.
- The live ingestion path has not been run.

MANUAL ACTION REQUIRED
- These items from the author's report still route to infra-engineer through the orchestrator:
  - `nonFilterableMetadataKeys` on every index.
  - `s3vectors:GetVectors` and `PutVectors` IAM for the ingestion role, and `GetVectors` for the runtime query role.

BLOCKED-ON OWNER: None

BLOCKED-ON EVIDENCE: None

NEXT GATE
- storage-engineer fixes finding 1, with a failing-then-passing test. Findings 2 and 3 are recommended.
- A fresh `.claude/hooks/run-sbt-check.sh` PASSED result, then a re-review of the changed lines.
