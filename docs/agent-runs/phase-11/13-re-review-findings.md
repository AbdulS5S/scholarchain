# Phase 11 work order 12: code-reviewer re-review report (verbatim)

Copied by the orchestrator on 2026-11-26. Scope: repairs 01-06 (modules/spark/** excluded). Verdict: **REQUEST_CHANGES** (R1 major).

---

STATUS: COMPLETE

OWNER: code-reviewer

WORK ORDER: /Users/abdulswork/Desktop/scholarchain/docs/agent-runs/phase-11/12-re-review-work-order.md. Phase 11 re-review of repairs 01-06 against 54fc436. modules/spark/** is excluded.

FILES CREATED: None
FILES MODIFIED: None
COMMANDS RUN: None. I have no shell and used only Read, Grep and Glob.

TEST RESULTS: I ran no tests. I checked the claims against /Users/abdulswork/Desktop/scholarchain/docs/agent-runs/phase-11/02-command-output/sbt-check-repair06-test.txt:
- Line 637211: `[error] Failed: Total 119, Failed 2, Errors 0, Passed 117`.
- There are only two `==> X` lines, at 637175 and 637181. Both are GraphKnownCasesSuite :323 and :338 (Spark S1/S2, out of scope).
- The other project totals (12, 13, 82, 8, 12, 82, 27, 100, 70, 68, 19, 57, plus six with Total 0) all show 0 failed, which matches the repair 06 report.
- UNVERIFIED: the copied log does not contain the `exit=1 status=FAILED seq=479` line. That line is only in the reports.

VALIDATION RESULTS

Verdict: REQUEST_CHANGES for this scope. The reason is R1 (major). Everything else is minor or nit.

Original findings:
- **D1: FIXED.**
  - AwsSupport.scala:40-41 adds `idempotentRetryable` (retryable or 408). It is used only by the three S3 Vectors calls (S3VectorsStore.scala:37, :67, :99), and the default `retryable` is unchanged.
  - Tests: AwsAdapterSuite.scala:380-388 (2 puts, 0 rejected) and :390-398 (DynamoDB stays single-attempt on 408). Both would fail if the fix were reverted.
- **D2: FIXED.**
  - Chunking.scala:56-62 strips `\p{Cf}` and splits on `[\p{Z}\p{Cntrl}]+`. The policy is bumped to `chunk-policy.v2` (:33).
  - Test: ChunkingSuite.scala:79-91.
  - Residual edge case: R7.
- **D3: FIXED.**
  - SemanticContext.scala:375-392: `neutral` neutralizes every string field at render time. Version is `semantic-context.v2` (:353) and the format doc is updated (:338-350).
  - Test: SemanticContextSuite.scala:223-235.
- **D4: FIXED, following the human's owner-scoped decision.**
  - AppServices.scala:275-289 and Ports.scala:139-161: evidence is indexed per producing query, the lookup filters on owner, and a non-owner gets the same 404 message as an unknown id. Http.scala:233 passes the principal.
  - Tests: ApiSuite.scala:144-175 (T5b, T5c). ApiAdversarialSuite also passes in the log.
  - Gap: R6.
- **D5: FIXED in core.**
  - StableHash.scala:51-61 adds V3 and moves the alias to it. V1 and V2 are unchanged and a migration note is included.
  - Tests: TextNormalizationContractSuite.scala:87-116 and ConfigAndUnicodeSuite.
  - The downstream stage versions were not bumped: R1.
- **F1: ids FIXED, contract adoption PARTIAL.**
  - Core scheme v2 is in Ids.scala:169-250, with a migration note at :183-187 and EvidenceIdV2ContractSuite (9 tests).
  - The rag-local id is gone (Evidence.scala:40-58).
  - The v5 prompt and schema use the new pattern (answer-claims.v5.json:93, collab-synthesis.v5.txt:20), loaded at Prompts.scala:28.
  - `AnswerClaims.wellFormedId` is at Synthesis.scala:73-74.
  - The services examples were regenerated and contain no `ev:` strings.
  - Residual: R4 and R5.
- **N1: PARTIALLY FIXED.** See R2.
- **N2: FIXED, according to the repair 06 report.** I did not re-read GraphKnownCasesSuite in detail because it is spark-adjacent. UNVERIFIED beyond the report.

Findings:

**R1. Severity: major. Owners: hadoop-engineer and entity-resolution-engineer (the orchestrator or human picks the fix).**
- Location:
  - The alias move is at /Users/abdulswork/Desktop/scholarchain/modules/core/src/main/scala/scholarchain/core/StableHash.scala:51.
  - Its outputs feed /Users/abdulswork/Desktop/scholarchain/modules/hadoop/src/main/scala/scholarchain/hadoop/Keys.scala:102, :134, :146, :175 and /Users/abdulswork/Desktop/scholarchain/modules/entity-resolution/src/main/scala/scholarchain/er/normalize/Text.scala:68.
  - The version labels did not change: `Stages.Blocking`/`Candidates` are still `"1"` (hadoop Model.scala:16-17) and `Text.Version` is still `"er-normalize-v1"` (Text.scala:19).
- Failure input: an author mention "Hans Mül­ler" or "Wei​Wang".
  - Before the repair, hadoop.blocking v1 and er-normalize-v1 keyed these as "hans mül ler" / "wei wang".
  - Now the same labels produce "hans müller" / "weiwang".
- Impact:
  - The same input with the same recorded stage and policy version gives different blocking and match keys.
  - Provenance and match decisions (invariant 3) can no longer explain or reproduce which normalization produced them.
  - This breaks the determinism and provenance rules for the records that contain `\p{Cf}`.
  - The core migration note documents the change, but nothing downstream records it.
- Fix: either bump the hadoop stage versions and `er-normalize` (plus any feature or policy version that embeds it), or pin those callers to `normalizeTextV2` until a planned migration.

**R2. Severity: minor. Owner: test-engineer.**
- Location: /Users/abdulswork/Desktop/scholarchain/tests/src/test/scala/scholarchain/tests/core/ConfigAndUnicodeSuite.scala:126.
- The file still contains the raw invisible characters, not `\uXXXX` escapes. A Grep for U+00AD/200B/200D/FEFF/2060 matches this line, and there is no `­` text.
- The comment at :124 ("Escaped so ...") is false. So is the repair 06 report's claim, including the orchestrator note that the escapes were only rendered as raw characters.
- Mitigation: the code-point assertion at :127 makes silent stripping fail loudly (an empty string's `.head` throws, or the list differs). So the N1 risk itself is contained.
- Failure input: none at runtime. The problem is that the record and comment are inaccurate.
- Fix: use `"­"` and the other escapes, as N1 asked.

**R3. Severity: minor. Owner: test-engineer.**
- Location: /Users/abdulswork/Desktop/scholarchain/tests/src/test/scala/scholarchain/tests/hadoop/UnicodeAndMissingFieldsSuite.scala:57. It contains a raw U+200B.
- Failure input: an editor strips the ZWSP. `"WeiWang"` still normalizes to `"weiwang"`, so the test passes even if D5 regresses.
- This is the same class of problem as N1. Line 59 (raw U+3000) would fail loudly if the character were lost.
- Fix: use `​` and `　`.

**R4. Severity: minor. Owner: rag-engineer.**
- Location: /Users/abdulswork/Desktop/scholarchain/modules/rag/src/main/scala/scholarchain/rag/workflow/CoreEvidence.scala:35, :46, :57. The core `Provenance` fields are filled with the wrong things:
  - `sourceDatasetId` is `"GraphStore"`/`"MetricStore"` (FactSource names) or the vector index name.
  - `sourceRecordId` is the `+`-joined rendered `dataset:record` refs, which is empty for membership facts (SemanticContext.scala:198-203).
  - `runId` is the bundle run, not each fact's run.
- Failure input: graph evidence built from `GraphFact.fromMembership` gives `Provenance("GraphStore", "", "rag-evidence", ...)`.
- Impact: the core contract carries no real source dataset or record id, which violates the provenance rule.
- No test checks provenance: Repair11Suite has no provenance assertion.
- Production does not use this path. Its only callers are in Repair11Suite.

**R5. Severity: minor (residual of F1; needs the orchestrator or human to accept it). Owners: rag-engineer and service-engineer.**
- Location: CoreEvidence.scala:63-64 sets `EvidencePath.edgeIds = Nil`. Services do not use CoreEvidence: a Grep shows no production callers.
- Impact:
  - Runtime answers can now be parsed as core EvidenceIds.
  - They still cannot be joined to `GraphEdge.evidenceIds` or `GraphEdgeId`.
  - The API wire format still does not follow core's `AnswerClaim`/`EvidenceBundle`.
- The work order allowed this ("explain why internal and provide the mapping"), and it is documented. It does not fully meet the original F1 traceability goal.

**R6. Severity: minor. Owner: service-engineer.**
- Location: /Users/abdulswork/Desktop/scholarchain/modules/services/src/main/scala/scholarchain/services/Ports.scala:152-156.
- The eviction path that removes only the evicted query's evidence entries has no test: a Grep finds no `InMemoryQueryStore` or `maxQueries` in services tests.
- Each eviction also scans every evidence id.
- Failure input: with `maxQueries=1`, A asks, then B asks the same question. A's evidence must now 404 while B's still returns 200. This is untested.

**R7. Severity: minor. Owner: rag-engineer.**
- Location: /Users/abdulswork/Desktop/scholarchain/modules/rag/src/main/scala/scholarchain/rag/semantic/Chunking.scala:59. Java `\p{Cntrl}` covers ASCII only.
- Failure input: an abstract of `"\u0085\u0085"` (NEL, a C1 control) or other U+0080-U+009F characters. It still yields one contentless token and a chunk instead of EMPTY_TEXT. This is the D2 failure for another class of characters.
- Fix: use `\p{Cc}`, with a new chunk-policy version.

**R8. Severity: nit. Owner: rag-engineer.**
- Location: Verification.scala:133 still says "(answer-claims.v4)", but the current schema is v5.

**R9. Severity: nit. Owner: domain-engineer.**
- Location: Enums.scala:37-49. The new `graph_fact` and `semantic_context` values are documented as additive, but readers built before this change reject them. It is documented, but no record schema version was bumped. This is acceptable if no persisted reader exists.

Ownership:
- Each modified path falls inside its reporting owner's territory:
  - build-engineer: build.sbt and project/Dependencies.scala (comment and `testsDeps` only; `Versions.spark` is still referenced; Versions.scala and plugins.sbt are unchanged, so there is no ledger-field issue).
  - domain-engineer: modules/core/**.
  - rag-engineer: modules/rag/**.
  - service-engineer: modules/services/**. The temporary RegenExamplesTmp.scala is confirmed deleted.
  - storage-engineer: modules/storage/**.
  - test-engineer: tests/**. tests/fixtures/pending-spark/ is confirmed removed.
  - The orchestrator wrote only under docs/agent-runs/phase-11/**.
- UNVERIFIED: who actually wrote each working-tree change. There is no blame for uncommitted edits.
- The module DAG is unchanged: the build adds a test-scope library dependency, not a module edge.
- The orchestrator's U+200B decision is recorded in 10-repair-06-test-work-order.md item 4, and UnicodeAndMissingFieldsSuite:57-59 implements it.

Weakening check (item 4):
- LlmGroundingSuite.scala:62-98 keeps every adversarial assertion.
- The fabricated id is now a well-formed v2 id that is not in the bundle, and :65 asserts that it parses.
- Harness.scala:90-93 adds a non-empty check.
- UnicodeAndMissingFieldsSuite:57 changes intent as the orchestrator decided and adds a U+3000 case (:59). It is not weakened, apart from the R3 fragility.

ASSUMPTIONS:
- R1 counts as a regression because the original review asked for a "coordinated new version" for D5. The core migration note does not version the downstream keys.
- R5 may be accepted as design by the human.

RISKS:
- Re-running hadoop or entity-resolution on data that contains `\p{Cf}` characters produces different keys under unchanged version labels (R1).
- Spark S1/S2 are still red, so `sbt check` cannot pass until repair 07 lands.

MANUAL ACTION REQUIRED: The human or orchestrator decides the R1 approach: bump the downstream versions, or pin those callers to V2. The human decides whether to accept R5.

BLOCKED-ON OWNER: None for this review.

BLOCKED-ON EVIDENCE: None. N2 and the exit status line are UNVERIFIED, as noted above.

NEXT GATE:
- Route R1 to hadoop-engineer and entity-resolution-engineer after a decision.
- Route R2 and R3 to test-engineer.
- Route R4 and R7 (and the R8 nit) to rag-engineer.
- Route R6 to service-engineer.
- Then rerun `.claude/hooks/run-sbt-check.sh` once repair 07 (Spark) lands, and re-review.

(Orchestrator note: in this copy, invisible characters in the reviewer's failure inputs are written as `\uXXXX` escapes.)
