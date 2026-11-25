# Phase 8 work order 11 — code-reviewer re-review of storage repair 01 (verbatim)

Filed by: orchestrator, 2026-11-25. Verdict: **APPROVE**. Residual MINOR (CLAIM_LOST cannot undo an
overwriting putBatch under concurrent different-model runs) and F5 (registry/index reconciliation) are carried
as Phase 14 follow-ups for storage-engineer; not repaired in Phase 8.

---

STATUS: COMPLETE

OWNER: code-reviewer

WORK ORDER: /Users/abdulswork/Desktop/scholarchain/docs/agent-runs/phase-08/11-re-review-storage-work-order.md (re-review of storage repair 01 against /Users/abdulswork/Desktop/scholarchain/docs/agent-runs/phase-08/04-review-storage-findings.md)

FILES CREATED: None

FILES MODIFIED: None

COMMANDS RUN: None. I have no shell, so I used Read and Grep only. I ignored modules/rag/** as instructed.

TEST RESULTS (checked against /Users/abdulswork/Desktop/scholarchain/docs/agent-runs/phase-08/02-command-output/sbt-check-repair01-storage.txt)
- The recorded state line reads `exit=0 status=PASSED seq=355 time=2026-11-25T20:53:53Z head=4ae68ec source=run-sbt-check.sh`. This matches the report.
- EmbeddingIngestorSuite: 14 total, 0 failed (log line 204). The storage project total is 52, which matches 13 + 5 + 1 + 19 + 14.
- The final line is `markTestRun: wrote .../.last-test-run (suites=41, passed=337)`. The per-project totals in the test run (12+68+26+70+52+57+19+33) add up to 337.
- The harness line `local-harness vectors=10000 batches=100 seconds=3.445 vectorsPerSecond=2903 objects=10002` appears verbatim at log line 201.
- UNVERIFIED: the testOnly harness figure (`seconds=3.262`). It is not in the supplied output.
- UNVERIFIED: that the new tests fail on the old code. The author says it did not run them against the old code and reasoned from reading it instead. I agree with that reasoning for F1, F2, F3, F6 and F8. For F4, the old code returned `previousModelVersion` presence, which would give reembedded=2 in the rOther case, so that test would also fail.
- UNVERIFIED: that the tree is unchanged since seq 355.

VALIDATION RESULTS

Verdict: APPROVE. The MAJOR finding F1 is resolved. F2, F3, F4, F6, F7 and F8 are resolved, and F5 is carried as a risk. No blocking regression. One MINOR residual issue remains in F2 (below) and should be tracked.

Ownership: the 3 changed paths are under modules/storage/**, which storage-engineer owns. No build, ledger, Terraform or rag files were touched by this repair. Embedding.scala imports only core, upickle and the JDK.

Each finding checked against the code (all in /Users/abdulswork/Desktop/scholarchain/modules/storage/src/main/scala/scholarchain/storage/Embedding.scala):
- F1 (MAJOR): resolved.
  - `retain` (lines 444-461) stores rejections at a content-addressed key, `rejected/<part>-<sha>.json`.
  - A `Conflict` now becomes `Left("REJECTION_CONFLICT ...")`.
  - Batch-level retention (line 549) now sits inside the result chain, so a failure there marks the batch FAILED instead of being dropped.
  - Test at EmbeddingIngestorSuite.scala:328-382 covers two calls with different rejection sets, the idempotent retry, and the Conflict-to-Left case.
- F2 (MINOR): resolved for the reported scenario. `activate` (lines 326-347) checks the hash and model version and returns `CLAIM_LOST`. Test at suite lines 384-422.
- F3: resolved. The vectorKey check is at lines 220-227. A `schemaVersion` of 2 or more requires `vectorKey`, and an empty `vectorKey` falls into KEY_MISMATCH.
  - The S3 Vectors reader decodes numbers as `MetaValue.Num(Long)` (S3VectorsStore.scala:119), so the `keyed` check also works on live reads.
  - Test at suite lines 473-484.
- F4: resolved (claim logic at lines 302-315). The takeover path is a version-checked put and keeps `previousModelVersion`. Test at suite lines 424-442.
- F6: resolved (lines 575-580). Test at suite lines 444-462.
- F7: resolved. LiveStorageIntegrationSuite.scala:195-197 uses `itModel`, and the val is used at line 292. The author's correction is right: my earlier finding wrongly called the val unused.
- F8: resolved. `joinRefs`/`splitRefs` are at lines 152-167, and the round trip is tested at suite lines 464-472. When no ref contains `;` or a backslash, the output is the same as before.

New and residual findings
1. MINOR: the F2 fix catches a lost claim but cannot undo its effect.
   - Location: Embedding.scala:625-627. `activate` runs after `vectors.putBatch`.
   - Interleaving: A claims m1, then B claims m2, writes its m2 vector, and activates (ACTIVE m2). A then runs `putBatch` and overwrites the vector with m1 metadata, and A's `activate` returns `CLAIM_LOST`.
   - End state: the registry says ACTIVE m2 while the stored vector carries m1. Later m2 runs skip that key as `Unchanged`. Only a later m1 resume repairs it.
   - The new test only covers the case where B fails, so this interleaving is not exercised.
   - The test comment at suite line 408 ("Registry and vector never disagree") and the report's RISKS line ("each step is consistent") overstate the guarantee.
   - Fix options: on CLAIM_LOST, set the row back to PENDING with a version-checked put so the owning model re-embeds; or re-check the claim just before `putBatch`, which narrows the window but does not close it; or use a lease.
   - This does not block approval: the original finding was MINOR, and the concurrency is outside what this queue claims to handle (`maxInFlightBatches = 1` per call).
2. NIT: if a run takes over another run's PENDING claim (counted reembedded=false, lines 307-315), fails, and then resumes itself, the resume counts as a re-embed because `previousModelVersion` was kept (line 306). Only the report count is affected.
3. NIT: a reporting error. The report's per-project list says "... 57, 19, 33, 19, 33". The log shows 19 and 33 only once (lines 255-256). The suites=41/passed=337 summary is correct.

Signature changes: `VectorKeyRegistry.activate` now takes `sha` and `model`, and rejection keys moved from `rejected/preflight.json` to `rejected/preflight-<sha>.json`. The author says rag does not call either. I did not grep rag because it is excluded and being edited. rag compiled and its tests passed (26 tests) in the seq-355 run, which supports the claim for that snapshot only.

Security and provenance: rejections still carry no payload text (suite line 326). Ledger errors are passed through `sanitize`. No secrets appear.

ASSUMPTIONS
- I reviewed the full current Embedding.scala, the changed suite regions and the LiveStorageIntegrationSuite model lines. I had no line-level diff.

RISKS
- F5 is still open: an ACTIVE binding is trusted without checking that the vector exists, and nothing reconciles the registry with the index. This needs a reconciliation pass before or during Phase 14.
- The residual race in finding 1 above, plus the livelock the author describes when two models run concurrently.
- The S3 Vectors limits and IAM remain unverified. The live path has not been run.

MANUAL ACTION REQUIRED
- Carried over for infra-engineer, routed through the orchestrator: `nonFilterableMetadataKeys` on every index, plus `s3vectors:GetVectors`/`PutVectors` IAM for the ingestion role and `GetVectors` for the runtime query role.

BLOCKED-ON OWNER: None

BLOCKED-ON EVIDENCE: None

NEXT GATE
- The orchestrator can accept storage repair 01.
- Optional: route finding 1 (CLAIM_LOST recovery) and the F5 reconciliation pass to storage-engineer as follow-up work orders.
