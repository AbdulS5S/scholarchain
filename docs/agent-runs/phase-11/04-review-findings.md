# Phase 11 work order 03: code-reviewer report (verbatim)

Copied by the orchestrator on 2026-11-26. Verdict: **REQUEST_CHANGES**.

---

STATUS: COMPLETE

OWNER: code-reviewer

WORK ORDER: /Users/abdulswork/Desktop/scholarchain/docs/agent-runs/phase-11/03-review-work-order.md. I reviewed the full repository at base 54fc436 plus the untracked Phase 11 diff.

FILES CREATED: None
FILES MODIFIED: None
COMMANDS RUN: None. I have no shell. I used only Read, Grep and Glob.

TEST RESULTS: I did not run any tests. I checked the test-engineer's claims against /Users/abdulswork/Desktop/scholarchain/docs/agent-runs/phase-11/02-command-output/sbt-check-wo00-test.txt:
- Line 4: `exit=1 status=FAILED seq=450 ... head=54fc436`.
- Line 736: `Failed: Total 104, Failed 5, Errors 0, Passed 99`.
- The other projects show 12/13/68/8/12/68/24/90/70/66/19/57 with 0 failed, plus six projects with Total 0. This matches the report.
- The five `==> X` lines (476, 533, 612, 706, 718) are the five tests named in the report, at the reported file:line locations.

VALIDATION RESULTS

Verdict: REQUEST_CHANGES.
- The Phase 11 test diff is sound and can be kept as written, apart from two nits (N1, N2).
- REQUEST_CHANGES applies to the repository: D1 to D5 are real production defects, and I found one more cross-module contract drift (F1).

Ownership check:
- Every new path is under `tests/**` (`tests/src/test/scala/**` and `tests/fixtures/pending-spark/**`). These belong to test-engineer.
- `docs/agent-runs/phase-11/**` belongs to the orchestrator.
- No production file, build file or ledger file changed. No field-ownership issue.

Verdicts on D1 to D5 (each defect is confirmed in the code, and each test is correct):

D1. CONFIRMED. Severity: minor. Owner: storage-engineer.
- Code: /Users/abdulswork/Desktop/scholarchain/modules/storage/src/main/scala/scholarchain/storage/aws/AwsSupport.scala:28-34. `retryable` covers throttling, 429, status >= 500 and 409 ConditionalRequestConflict only. A 408 `RequestTimeoutException` is not retried. The adapter turns off SDK retries (line 90), so nothing else retries it either.
- Path: S3VectorsStore.scala:36 sends the batch through `AwsCall.run`. The failure input is one 408, after which the call would succeed.
- Impact: a whole batch is reported `WRITE_FAILED` on one transient timeout. No data is lost, because the records are kept as rejected.
- Test: StorageFaultsSuite.scala:228-233 is correct.
- Fix caution: `retryable` is also the default for DynamoDB and Neptune calls. Allow 408 only for calls that are safe to repeat (PutVectors, reads), not globally.

D2. CONFIRMED. Severity: minor. Owner: rag-engineer.
- Code: Chunking.scala:52-58 and :91. `Fmt.clean` (Templates.scala:131-132) strips only `\p{Cntrl}`, U+2028 and U+2029, then splits on ASCII space. So U+00A0, U+3000, U+200B and U+2060 survive as non-empty tokens.
- Impact: a contentless abstract chunk is created and embedded.
- Test: SemanticAdversarialSuite.scala:67-77 is correct. Its first and last inputs already pass; the middle three fail.
- Fix note: Chunking.scala:25-26 requires a `chunk-policy` version bump for any tokenization change.

D3. CONFIRMED. Severity: minor (defense in depth; it needs poisoned vector metadata).
- Owner: rag-engineer.
- Code: SemanticContext.scala:375-386. Only `excerpt` goes through the `<`/`>` neutralization. `vectorKey`, `docType`, `s3Ref`, `modelVersion` and `runId` are copied raw.
- The JSON writer escapes `\n`, so the forged marker cannot appear on a line of its own. It still appears literally inside the item line, which can mislead an LLM reading the block.
- The format doc (lines 341-342) only promises excerpt neutralization, so this is a gap in that contract.
- Test: :133-142 is correct and stricter than a line-based check. That is appropriate here.

D4. CONFIRMED, with a severity caveat. Severity: minor as a data leak, but it needs a human policy decision.
- Owner: service-engineer.
- Code: AppServices.scala:271-280 (`EvidenceService.get` takes no principal) and Wire.scala:135 (puts `queryId` in the response).
- Phase 10 already disclosed this as a known risk: /Users/abdulswork/Desktop/scholarchain/docs/agent-runs/phase-10/01-service-agent-report.md:139, "Evidence is readable by any read-scoped key".
- Additional verified detail: evidence ids are content-addressed (rag Evidence.scala:49-51). `InMemoryQueryStore.put` (Ports.scala:131) overwrites `ev(id)` with the latest query. So when two principals ask the same question, the evidence endpoint returns the second principal's queryId, even to the first principal.
- Impact: other principals learn query ids and can tell that someone queried a given piece of evidence. Explain and jobs stay owner-scoped, so the leaked id does not unlock the answer.
- Test: ApiAdversarialSuite.scala:88-99 is correct. It accepts either a 404 or a response without the query id.

D5. CONFIRMED. Severity: minor in practice (rare characters), but the fix is costly.
- Owner: domain-engineer.
- Code: StableHash.scala:59-66. NFKC does not remove U+00AD, U+200B, U+200D, U+FEFF or U+2060, and the `TokenV2` regex treats them as separators.
- Input: "Hans Mül­ler" normalizes to "hans mül ler".
- Spread: the same function feeds entity-resolution `Text.key` (entity-resolution normalize/Text.scala:68) and Hadoop blocking.
- Fix: this needs `normalizeTextV3`, with the `normalizeText` alias moved to it and a migration note (invariants 1 and 2). `normalizeTextV1` must not change.
- Test: ConfigAndUnicodeSuite.scala:122-132 is correct, but see N1.

Parked Spark suite:
- File: /Users/abdulswork/Desktop/scholarchain/tests/fixtures/pending-spark/GraphKnownCasesSuite.scala.pending
- The block is real:
  - Dependencies.scala:24-27 declares spark-sql as `Provided`.
  - `testsDeps` (line 47) is only munit.
  - `Provided` dependencies do not pass through `dependsOn(sparkAnalytics % "test->compile;test->test")` (build.sbt:195).
  - BLOCKED-ON build-engineer is correct. The proposed edge (`sparkProvided` in Test scope for `tests`) keeps the module DAG intact.
- The helpers the suite uses (`SparkSuite`, `df`, `strings`, `nodes`, `edges`, `byId`) exist in modules/spark/src/test/scala/scholarchain/spark/SparkSuite.scala.
- I checked these hand-computed answers:
  - k-core: K4 = 3, triangle = 2, pendant = 1, isolated = 0.
  - Participation coefficient of c: 1 - (4/9 + 1/9) = 4/9.
  - Path and diamond lexicographic paths.
  - 40-author team: 780 edges.
- UNVERIFIED: the suite has never been compiled or run, so whether it compiles and whether the two conflict tests fail is unknown.
- N2 applies to this file.

Findings:

F1. Severity: major. Contract drift against architecture invariants 1 and 2.
- Code:
  - /Users/abdulswork/Desktop/scholarchain/modules/rag/src/main/scala/scholarchain/rag/workflow/Evidence.scala:10-18 defines its own `EvidenceId` scheme (`ev:[gs]:<32 hex>`, domains `evidence-graph:v1` and `evidence-semantic:v1`).
  - Core already defines the stable id `EvidenceId` (`evidence:sc:v1:...`, core Ids.scala:161-181) and the versioned `EvidenceBundle`, `AnswerClaim` and `AnswerResponse` contracts (core Records.scala:185-240).
  - The rag module also declares its own `EvidenceBundle`, and the services wire format uses the rag scheme.
  - No production code outside core uses core's EvidenceId or Answer records (grep found no hits under `modules/**/main`).
- The rag-engineer knew about the overlap: phase-09/07-rag-agent-report.md:42 says "Name clash fix: core already defines ... EvidenceBundle, EvidenceId, AnswerClaim". The fix was to avoid the name clash, not to resolve the duplication.
- Failure input: an evidence id cited in a Graph-RAG answer (for example `ev:g:...`) cannot be parsed by core `EvidenceId.parse`. It cannot be joined to `GraphEdge.evidenceIds` (core format) built by the graph pipeline.
- Impact:
  - A runtime evidence path cannot be traced back through the core serialization contract to graph edges.
  - Two identifier schemes for one concept.
  - Answers sent over the API do not follow the versioned core contract.
- Owners: domain-engineer (core contract and versioning) and rag-engineer (adopting it). service-engineer follows for the wire format. The fix spans modules, so the human should decide the target scheme.

N1. Severity: nit. Owner: test-engineer.
- Code: tests/src/test/scala/scholarchain/tests/core/ConfigAndUnicodeSuite.scala:124.
- The invisible characters are literal raw characters in the source. SemanticAdversarialSuite:69 uses `\uXXXX` escapes instead.
- Risk: an editor or tool that strips them would silently turn this into `"Hans Müller" == "Hans Müller"`, so the test would pass with the defect still present. Use escapes.

N2. Severity: nit. Owner: test-engineer.
- Code: GraphKnownCasesSuite.scala.pending:205 and :216.
- The test title says "three joint works with one coauthor is C=1, W=3", but it asserts a's `distinctCoauthorCount` = 2 and `weightedDegree` = 4, which are correct because w3 adds c.
- The comment says the duplicate w1 row is "from a second source", but both rows use `dblp-sample`.
- Fix the title and comment before restoring the suite.

Weak-test check (review item 10):
- The log-redaction test asserts that at least one log line was captured (ApiAdversarialSuite.scala:281), so it cannot pass vacuously if the reflective capture fails.
- The concurrency test checks how many workflow queries ran (:229), so it would catch a double run.
- The "two runtimes colliding" test (StorageFaultsSuite:150-169) depends on the test-only `SequentialIds` (Ports.scala:162; Harness.scala:44). Production uses `RandomIds` (Runtime.scala:83), so the collision observed there is not a production defect. The test checks fail-closed behavior, which is a fair thing to test.

ASSUMPTIONS:
- I rate D4 as minor because the evidence content is shared graph data and leaked query ids cannot unlock answers. If principals are meant to be isolated tenants, it is major.
- I took the severities of D1 to D5 from how likely and how severe each failure is, not from the test-engineer's ratings.

RISKS:
- Fixing D5 changes blocking and match keys downstream. It needs a coordinated new version and migration note.
- Fixing D1 globally could retry DynamoDB conditional writes or Neptune loader calls.
- `sbt check` stays red until D1 to D5 are fixed or the human decides to move those tests.

MANUAL ACTION REQUIRED:
- The human decides whether evidence should be owner-scoped (D4).
- The human decides the target evidence-id and bundle contract (F1).
- The human decides whether to route D1 to D5 now.

BLOCKED-ON OWNER: None for this review. The Spark suite is blocked on build-engineer, as the test-engineer reported.

BLOCKED-ON EVIDENCE: None. The parked Spark suite's runtime behavior is UNVERIFIED (never compiled).

NEXT GATE: The orchestrator routes:
- D1 to storage-engineer.
- D2 and D3 to rag-engineer (with a chunk-policy and semantic-context version bump).
- D4 to service-engineer, after the human's policy decision.
- D5 to domain-engineer (V3 normalization and migration note).
- F1 to domain-engineer and rag-engineer, after a human decision.
- The Spark Test edge to build-engineer.

After that, test-engineer fixes N1 and N2, restores the Spark suite and reruns `.claude/hooks/run-sbt-check.sh`, and then code-reviewer re-reviews.
