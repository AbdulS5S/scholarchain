# Phase 8 work order 14 — code-reviewer re-review of rag repair 02 (verbatim)

Filed by: orchestrator, 2026-11-25. Verdict: **APPROVE**. NITs carried as optional rag follow-ups.

---

STATUS: COMPLETE
OWNER: code-reviewer
WORK ORDER: /Users/abdulswork/Desktop/scholarchain/docs/agent-runs/phase-08/14-re-review-rag-work-order.md (re-review of rag repair 02 against /Users/abdulswork/Desktop/scholarchain/docs/agent-runs/phase-08/08-review-rag-findings.md)
FILES CREATED: None
FILES MODIFIED: None
COMMANDS RUN: None. I have no shell; I used Read and Grep only.
TEST RESULTS: None run by me. In /Users/abdulswork/Desktop/scholarchain/docs/agent-runs/phase-08/02-command-output/sbt-check-repair02-rag.txt the result is `exit=0 status=PASSED seq=359 time=2026-11-25T21:04:49Z head=4ae68ec`. rag shows "Passed: Total 31, Failed 0". That is SemanticContextSuite 9 + RetrievalSmokeSuite 5 + ChunkingSuite 5 + TemplateSuite 8 + EmbeddingModelSuite 4 = 31, which matches the 9 SemanticContextSuite tests and the extra RetrievalSmokeSuite test I counted in the source. The log shows "Module graph matches CLAUDE.md (10 projects)" and markTestRun reports suites=41, passed=342. The smoke summary "hits@3=8/8 top1=6/8 mrr=0.8750" and ranks 1,1,1,2,2,1,1,1 (log lines 114-122) match the report.

VALIDATION RESULTS

Verdict: APPROVE. All four findings routed for repair are resolved, finding 4 is documented, and I found no regressions and no BLOCKER or MAJOR issues.

Ownership: every changed path is under modules/rag/** and is owned by rag-engineer. GraphFact.fromPath, GraphFact.fromCommunity and SynthesisContext are used only inside modules/rag, so the change of return type to Either breaks no caller elsewhere. modules/rag is untracked (`??`), so I could not isolate the changed lines and reviewed the four files in full.

Finding by finding:
1. Finding 1 (unbounded, unescaped fact rendering) is RESOLVED.
   - SemanticContext.scala:148-167, renderFacts: every field is passed through `safe`: subjectId, name, value, runId and each sourceRef. `source` is a closed enum.
   - SemanticContext.scala:179-186, `safe`: it runs Fmt.clean (Templates.scala:131-132 turns control characters and U+2028/U+2029 into spaces), replaces `<` and `>`, and caps each field at 240 characters without splitting a surrogate pair.
   - Facts are capped by maxFacts and maxFactChars, and the header reports count= and omitted=.
   - fromCommunity validates communityId with Ids.plain and rejects negative counts. fromPath validates pathId through checkPath.
   - Tests: SemanticContextSuite:164-189 covers the forged pathId, communityId, sourceRecordId and dataset id. SemanticContextSuite:191-206 covers the count and size bounds and the field cap. The old renderer printed raw fields, so the sourceRecordId case would have failed against it.
2. Finding 2 (weak private-constructor test) is RESOLVED.
   - SemanticContextSuite:102-111 now asserts the actual error text for both apply and `new`.
   - SemanticContextSuite:149-158 adds a `copy` case that checks "private method copy can only be accessed from class GraphFact".
3. Finding 3 (fromPath does not check hop connectivity) is RESOLVED.
   - Templates.scala:293-303, checkPath requires a plain pathId, a non-empty hop list, researchers = hops + 1, and every hop connecting consecutive researchers.
   - The size check runs before `connects`, and the for-comprehension stops at the first failure, so there is no index-out-of-bounds risk.
   - collaborationPath (Templates.scala:309) applies the same checks in the same order as before, and TemplateSuite still passes (8/8).
   - Test: SemanticContextSuite:208-221.
4. Finding 4 (sourceVersion-in-key trade-off) is RESOLVED as documentation: the cost and benefit are written up in report 13 with no code change, as the work order asked.
5. Finding 5 (NIT, hit-level model check never reached end to end) is RESOLVED.
   - RetrievalSmokeSuite:150-172 wraps the store so it drops the filter and queries with the alien vector itself, so the alien record is the top raw result.
   - The test asserts the reason code is MODEL_VERSION_MISMATCH, not HASH_MISMATCH. That proves checkHit runs before the S3 fetch-back.

New findings (none block):
- NIT, RetrievalSmokeSuite.scala:167. `seen.headOption.flatten.nonEmpty` only proves that some filter was sent, not that it is the `modelVersion == bound` filter. Assert on the filter's content.
- NIT, SemanticContext.scala:158 and 172. `FactsVersion = "graph-facts.v1"` is defined but never appears in the rendered `<<GRAPH_FACTS ...>>` header, unlike `semantic-context.v1`. Add `version=` to the header so consumers can detect the format.
- NIT, SemanticContext.scala:161-166. fit stops at the first line that does not fit. With 10 listed sources at 240 characters each, one fact line can exceed a small maxFactChars, and then no later facts are rendered. The omitted count stays correct, so this is acceptable as documented ("whichever bound is hit first").
- Carried risk (the author already flagged it): exactFact (SemanticContext.scala:145-146) searches facts that render left out. A later claim verifier must cite only facts that were rendered.

ASSUMPTIONS: I took the recorded sbt output as faithful to the tree I read. The storage ports are taken as reviewed under the storage work orders. I did not verify the fail-before claim by running the old code; I inferred it from the code (the old return types and the raw rendering), so it is UNVERIFIED by execution.
RISKS: The sbt result applies to the tree at seq 359. Any later edit needs a new `sbt check`. The Titan model id and dimension are still UNVERIFIED, as before.
MANUAL ACTION REQUIRED: None for this review. The human commits.
BLOCKED-ON OWNER: None
BLOCKED-ON EVIDENCE: None
NEXT GATE: The orchestrator files this re-review under docs/agent-runs/phase-08/. The Phase 8 human decision on the combined tree follows. The NITs above are optional rag-engineer follow-ups.
