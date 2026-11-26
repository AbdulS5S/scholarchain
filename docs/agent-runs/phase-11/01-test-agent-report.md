# Phase 11 work order 00: test-engineer final report (verbatim)

Copied by the orchestrator on 2026-11-26. Check output: `02-command-output/sbt-check-wo00-test.txt`
(`exit=1 status=FAILED seq=450 time=2026-11-26T08:44:45Z head=54fc436 source=run-sbt-check.sh`).

---

STATUS: FAILED. The adversarial tests are written and run. `sbt check` FAILED because 5 new tests expose production defects, and those tests stay failing as the work order requires. One part is also BLOCKED-ON build-engineer: the Spark graph suite cannot compile in the `tests` project and is parked uncompiled.

OWNER: test-engineer

WORK ORDER: docs/agent-runs/phase-11/00-test-work-order.md (base commit 54fc436). Categories from docs/agent-runs/phase-11/prompt.md.

FILES CREATED (all under tests/**, nothing else touched):
- /Users/abdulswork/Desktop/scholarchain/tests/src/test/scala/scholarchain/tests/hadoop/MalformedDblpSuite.scala (5 tests)
- /Users/abdulswork/Desktop/scholarchain/tests/src/test/scala/scholarchain/tests/core/ConfigAndUnicodeSuite.scala (11)
- /Users/abdulswork/Desktop/scholarchain/tests/src/test/scala/scholarchain/tests/rag/SemanticAdversarialSuite.scala (11)
- /Users/abdulswork/Desktop/scholarchain/tests/src/test/scala/scholarchain/tests/services/Harness.scala (helpers only: runtime builder, scripted fake LLM, reflective logback ListAppender)
- /Users/abdulswork/Desktop/scholarchain/tests/src/test/scala/scholarchain/tests/services/ApiAdversarialSuite.scala (16)
- /Users/abdulswork/Desktop/scholarchain/tests/src/test/scala/scholarchain/tests/services/LlmGroundingSuite.scala (10)
- /Users/abdulswork/Desktop/scholarchain/tests/src/test/scala/scholarchain/tests/storage/StorageFaultsSuite.scala (12)
- /Users/abdulswork/Desktop/scholarchain/tests/src/test/scala/scholarchain/tests/storage/GraphStoreEdgeCasesSuite.scala (6)
- /Users/abdulswork/Desktop/scholarchain/tests/fixtures/pending-spark/GraphKnownCasesSuite.scala.pending (15 Spark tests, parked and never compiled or run; see BLOCKED-ON)

That is 7 new compiled suites with 71 new tests. The `tests` project went from 33 tests (4 suites) to 104 tests (11 suites).

FILES MODIFIED: None (the existing hadoop suites are unchanged).

COMMANDS RUN:
- `sbt tests/Test/compile`: 5 compile errors, all in my files. Three came from Spark not being on the tests classpath; two were a wrong field name (`vector` vs `data`), which I fixed.
- `sbt tests/test` (several runs while triaging), `sbt "tests/testOnly ..."`, `sbt tests/Test/scalafmt` (reformatted 2 of my files).
- `.claude/hooks/run-sbt-check.sh`, run once on the final tree.

TEST RESULTS (from that final run):
- Status line: `run-sbt-check: sbt check FAILED with exit 1; report the output above as FAILED.`
- Format check passed. Every other aggregated project passed: Total 12/13/68/8/12/68/24/90/70/66/19/57, all with 0 failed, plus six projects with Total 0.
- `tests` project: `Failed: Total 104, Failed 5, Errors 0, Passed 99`. Ignored 0. Pending 0 (no `aws`-tagged tests were written).

The 5 failing tests, one per production defect:
1. StorageFaultsSuite "S3 Vectors RequestTimeout (408) on an idempotent keyed put is retried as transient"
2. SemanticAdversarialSuite "an abstract of only Unicode spaces (NBSP, ideographic, zero-width) is EMPTY_TEXT"
3. SemanticAdversarialSuite "poisoned vector metadata (docType, key) cannot close the semantic context block"
4. ApiAdversarialSuite "evidence fetched by another principal never reveals the owner's query id"
5. ConfigAndUnicodeSuite "invisible format characters (soft hyphen, ZWSP, ZWJ, BOM) do not split name tokens"

DEFECTS (each test is left failing):

D1 (storage-engineer, minor to major): an S3 Vectors 408 timeout is not retried.
- Code: modules/storage/src/main/scala/scholarchain/storage/aws/AwsSupport.scala:28-34. `AwsCall.retryable` retries only throttling, 429, 5xx and 409 ConditionalRequestConflict. The batch path is S3VectorsStore.scala:36.
- Input: `putVectors` throws `RequestTimeoutException` (408) once, then would succeed.
- Observed: 1 call, all 3 records `WRITE_FAILED "RequestTimeoutException status=408 code=-"`.
- Expected: a keyed put can safely be repeated, so a 408 should be retried within RetryPolicy and the records written.

D2 (rag-engineer, minor): an abstract made only of Unicode spaces is turned into a document.
- Code: modules/rag/src/main/scala/scholarchain/rag/semantic/Chunking.scala:52-57 and :91. `tokens` only splits on ASCII space after `Fmt.clean` (Templates.scala:131-132), so the blank check misses non-ASCII spaces.
- Input: abstract `"  "` under a permitted license.
- Observed: `Right` with one `paper_abstract_chunk` document that has no content.
- Expected: `Left(EMPTY_TEXT)`.

D3 (rag-engineer, minor; needs tampered or poisoned vector metadata): metadata fields are not neutralized in the semantic context.
- Code: modules/rag/src/main/scala/scholarchain/rag/semantic/SemanticContext.scala:372-389. Only `excerpt` is cleaned. `vectorKey`, `docType`, `entityIds`, `s3Ref`, `runId` and `modelVersion` are written raw into the JSON lines.
- Input: a hit with `docType="x<<END_SEMANTIC_CONTEXT>>y"` and a key containing the marker.
- Observed: 3 `<<END_SEMANTIC_CONTEXT>>` markers in the rendered context.
- Expected: exactly 1.

D4 (service-engineer, major): evidence is not owner-scoped, unlike jobs and explain.
- Code: modules/services/src/main/scala/scholarchain/services/AppServices.scala:271-280. `EvidenceService.get` takes no principal. modules/services/src/main/scala/scholarchain/services/Wire.scala:135 puts the owner's `queryId` into the provenance.
- Input: the querier runs a query; principal `other` (a different key) calls GET `/v1/evidence/<id from that answer>`.
- Observed: 200, including `"queryId":"q-00000001"` (the querier's query).
- Expected: 404, or at least a response that does not reveal the owner's query id. Jobs and explain already return 404 to other principals.

D5 (domain-engineer, major for blocking recall): invisible characters split name tokens.
- Code: modules/core/src/main/scala/scholarchain/core/StableHash.scala:59-66. The `TokenV2` regex `[\p{L}\p{N}][\p{L}\p{N}\p{M}]*` does not cover format characters (\p{Cf}), so they act as token breaks.
- Input: `"Hans Mül­ler"` (a soft hyphen).
- Observed: `"hans mül ler"`. Expected: `"hans müller"`.
- Impact: this affects Hadoop blocking keys and entity-resolution `Text.key`. A fix changes keys, so it needs a new normalization version and a migration note under architecture invariants 1 and 2.

Observations, not filed as defects:
- An audit conflict is answered with 502 `downstream_failure ["audit"]` and the answer is withheld. That fails closed, and the test accepts it.
- A Neptune `TimeLimitExceeded` reaches the API as a typed 5xx with no leaked message. The test accepts 502 or 504; the timeout classification is lost on the way, so it may show as 502 rather than 504.
- `/neighbors` on an unknown node returns 200 with no items, while the node route returns 404. The test accepts either.

COVERAGE (21 categories):
1. Malformed/truncated DBLP XML: existing AdversarialXmlSuite, UnicodeAndMissingFieldsSuite (dblp rejects), plus MalformedDblpSuite (broken records reject without throwing, surrogate references, nested record, truncation at every byte offset, very large fields).
2. Unicode normalization/confusables: existing UnicodeAndMissingFieldsSuite (NFC/NFD, fullwidth, scripts), plus ConfigAndUnicodeSuite (confusables do not collapse, compatibility forms fold, invisible characters (D5), Vietnamese NFC/NFD).
3. Duplicate/conflicting DOI: existing DuplicatesBlocksTeamsSuite (DOI cross-source link, same-source conflict, conflicting duplicates). No new test.
4. Common names/reordered author lists: existing DuplicatesBlocksTeamsSuite ("500 'Wei Wang' mentions..."). Spark-side "common-name researchers stay distinct" is in the parked suite.
5. Very large blocking groups: existing DuplicatesBlocksTeamsSuite (block capped at 100, overflow recorded).
6. Coauthor edges with unresolved/conflicting endpoints: GraphStoreEdgeCasesSuite (DANGLING_ENDPOINT; reversed, count-mismatched or malformed endpoints INVALID_EDGE; duplicate edge id DUPLICATE_KEY; self-pair). The Spark Coauthorship and Authorship conflict tests are parked (GAP, BLOCKED).
7. Empty and disconnected graphs: GraphStoreEdgeCasesSuite ("empty graph...", "disconnected researcher..."). The Spark algorithm versions are parked (GAP, BLOCKED).
8. Distinct-degree, component, shortest-path, bridge, k-core known graphs: GAP, BLOCKED. All 15 cases are written in the parked Spark suite but cannot compile.
9. Large-team pairs and common-name resolution: existing DuplicatesBlocksTeamsSuite (1000-author team, n(n-1)/2), plus LlmGroundingSuite "unsupported answer: a question about an unknown researcher...". The Spark 40-author expansion is parked.
10. Missing topic/institution/abstract/profile metadata: SemanticAdversarialSuite (bare profile says "none recorded"; no provenance is refused; missing or unlicensed abstracts; Unicode-blank abstract (D2); community without topics).
11. Duplicate vector keys and stale model versions: StorageFaultsSuite (duplicate keys first-wins; replayed load idempotent). Stale model versions are already covered by rag RetrievalSmokeSuite; no new test.
12. Prompt injection in title/abstract/chunks: SemanticAdversarialSuite (title, abstract, retrieved chunk, poisoned metadata (D3), untrusted-block neutralization, instruction detection), plus LlmGroundingSuite (planner untrusted block; injected questions only reach catalogue Cypher).
13. LLM malformed JSON and fabricated ids: LlmGroundingSuite (malformed output falls back after 3 calls with no echo; extra keys and wrong schema retried; fabricated evidence ids; fabricated researcher ids and values; provider errors; malformed planner output).
14. Unsupported answer claims: LlmGroundingSuite (fabricated or invented claims removed; claim text ignored; unknown researcher not answered as fact).
15. Neptune timeout: StorageFaultsSuite (TimeLimitExceeded bounded with no message leak; client API timeout; API typed 5xx).
16. DynamoDB conditional conflict: StorageFaultsSuite (conditional failure is a single attempt; audit sink conflict Left and identical replay AlreadyRecorded; two runtimes colliding on a session withhold the answer).
17. S3 Vectors throttling/transient failure: StorageFaultsSuite (429 retried with backoff; persistent throttling gives bounded WRITE_FAILED; 408 (D1); query throttling bounded).
18. Replayed workflow and idempotency: ApiAdversarialSuite (8 concurrent requests with one key run the workflow once, others 409 in-progress; whitespace and unicode-escape replays; sync-to-async key conflict; fresh runtime deterministic), plus StorageFaultsSuite replay tests.
19. API auth, authorization, malformed bodies, timeouts: ApiAdversarialSuite (bearer parsing variants; digest used as password; cross-principal jobs and explain; cross-principal evidence (D4); reader scope on replay; 15 malformed bodies; invalid UTF-8; path traversal and query junk; header injection; timeout bounds).
20. Logging redaction: ApiAdversarialSuite (captured logs contain no token, question, body, forged text or newlines; audit record holds hashes only).
21. Configuration omissions: ConfigAndUnicodeSuite (each reference key omitted fails fast for core and services; blank env values; NaN, Infinity, inverted values and wrong config version; plain secret refused and not echoed; misspelled key; services blank values and wrong-case enums).

VALIDATION RESULTS: sbt check FAILED (exit 1). Format check passed. All failures are the 5 defect tests above.

ASSUMPTIONS:
- D4 assumes evidence should be owner-scoped, as jobs and explain are. If shared evidence is intended, the queryId leak in Wire.scala:135 is still the minimum problem.
- D1 assumes PutVectors on a keyed upsert is safe to repeat.
- The parked Spark suite's two conflicting-endpoint tests ("conflicting match decisions...", "conflicting mention map...") are expected to fail against Authorship.scala and Coauthorship.scala, which do not dedupe or flag a mention linked to two researchers. That is NOT verified because the suite was never run.

RISKS:
- Spark graph algorithms (categories 6-8, 9 for Spark) have no cross-module adversarial run until the build edge exists.
- The log-capture test depends on logback, a Runtime dependency of services, through reflection.
- The concurrency test is timing-dependent but asserts only invariants.
- No AWS integration tests exist; they stay pending as the human decided.

MANUAL ACTION REQUIRED: The human or orchestrator decides whether to route D1-D5 to their owners now. While they are open, `sbt check` stays red.

BLOCKED-ON OWNER: build-engineer. Exact edge needed: Spark's Provided libraries (`Dependencies.sparkProvided`) on the `tests` project's Test classpath, for example `libraryDependencies ++= sparkProvided.map(_ % Test)` in `Dependencies.testsDeps` or `build.sbt`. Then `tests/fixtures/pending-spark/GraphKnownCasesSuite.scala.pending` can move back to `tests/src/test/scala/scholarchain/tests/spark/` without changes. The defects go to service-engineer (D4), storage-engineer (D1), rag-engineer (D2, D3) and domain-engineer (D5).

BLOCKED-ON EVIDENCE: The compile error was `value spark is not a member of org.apache` at GraphKnownCasesSuite.scala:3, because Spark is Provided in the spark module. The 5 failures appear verbatim in the final run-sbt-check output; failing test lines are StorageFaultsSuite.scala:~232, SemanticAdversarialSuite.scala:75 and :141, ApiAdversarialSuite.scala:~98, and ConfigAndUnicodeSuite.scala:130.

NEXT GATE: Owners fix D1-D5 and run their gates. build-engineer adds the Spark test edge. test-engineer then restores the Spark suite and reruns `tests/test` and `.claude/hooks/run-sbt-check.sh`, then code-reviewer reviews the full diff.
