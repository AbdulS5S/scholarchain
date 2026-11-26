# Phase 11 repair 04: rag-engineer final report (verbatim)

Copied by the orchestrator on 2026-11-26. The agent's first run stopped on an API usage limit before any edit; it
was resumed with the same work order (orchestrator message: continue from where it stopped, do not redo edits).

---

STATUS: BLOCKED-ON service-engineer. D2, D3 and the rag side of F1 are done, and all 100 rag tests pass. `.claude/hooks/run-sbt-check.sh` printed "run-sbt-check: sbt check FAILED with exit 1; report the output above as FAILED." The failure is at `services / Compile / compileIncremental`: services no longer compiles because rag no longer defines `EvidenceId`. The check stopped at that compile step and reported no test counts at all (0 "Passed: Total" lines), so it ran no tests.

OWNER: rag-engineer

WORK ORDER: /Users/abdulswork/Desktop/scholarchain/docs/agent-runs/phase-11/08-repair-04-rag-work-order.md (D2, D3, F1 adoption). Every write is under modules/rag/**. I did not edit modules/services/**.

Note on the resumed run: before the usage-limit stop I had made no edits, only reads. On resume I checked `git status modules/rag` (clean) and started from there, so no edit was done twice.

FILES CREATED:
- /Users/abdulswork/Desktop/scholarchain/modules/rag/src/main/scala/scholarchain/rag/workflow/CoreEvidence.scala: maps rag evidence to the core contract (`core-evidence-mapping.v1`).
- /Users/abdulswork/Desktop/scholarchain/modules/rag/src/main/resources/prompts/collab-synthesis.v5.txt: v4 with the version and schema renamed to v5 and the id-format line changed to the `evidence:sc:v2:graph:` / `evidence:sc:v2:semantic:` prefixes. Nothing else changed. v4 is kept.
- /Users/abdulswork/Desktop/scholarchain/modules/rag/src/main/resources/schemas/answer-claims.v5.json: the id pattern is now `^evidence:sc:v2:(graph|semantic):[0-9a-f]{32}$`. v4 is kept.
- /Users/abdulswork/Desktop/scholarchain/modules/rag/src/test/scala/scholarchain/rag/workflow/Repair11Suite.scala: 8 F1 tests.

FILES MODIFIED (all under /Users/abdulswork/Desktop/scholarchain/modules/rag/src/):
- main/scala/scholarchain/rag/semantic/Chunking.scala (D2)
  - Tokenization removes `\p{Cf}` and splits on `[\p{Z}\p{Cntrl}]+`.
  - The default `ChunkPolicy.version` is now `chunk-policy.v2` (the version bump rule requires it), and the doc comment describes v2.
- main/scala/scholarchain/rag/semantic/SemanticContext.scala (D3)
  - `SemanticContextFormat.Version` is now `semantic-context.v2`.
  - At render time, the new `neutral(item)` flattens control characters and replaces `<`/`>` in every string field: vectorKey, index, docType, entityIds, s3Ref, textSha256, modelVersion, runId and excerpt.
  - The stored `SemanticContextItem` keeps the raw store values, so semantic evidence ids and verification are unchanged.
  - The format doc is updated.
- main/scala/scholarchain/rag/workflow/Evidence.scala (F1)
  - The rag `EvidenceId` (`ev:[gs]:`) is deleted.
  - `GraphEvidence.apply` uses `EvidenceId.deriveGraph(kind.toString, key, window, subjects, facts.map(f => EvidenceFact(...)))`.
  - `SemanticEvidence.of` uses `EvidenceId.deriveSemantic(index, vectorKey, textSha256, modelVersion)`.
- main/scala/scholarchain/rag/workflow/Synthesis.scala: `AnswerClaims.SchemaVersion` is now `answer-claims.v5`. The new `AnswerClaims.wellFormedId` accepts only core v2 graph or semantic ids, so v1 source ids and `ev:` ids are rejected. It imports core `EvidenceId`.
- main/scala/scholarchain/rag/workflow/Verification.scala: imports core `EvidenceId`. The logic is unchanged.
- main/scala/scholarchain/rag/workflow/Prompts.scala: `Prompts.Synthesis` loads `collab-synthesis` v5.
- test/scala/scholarchain/rag/semantic/ChunkingSuite.scala: the version string moves to v2, the "different version" key test uses `chunk-policy.v9-test`, and there is a new D2 test.
- test/scala/scholarchain/rag/semantic/SemanticContextSuite.scala: the version moves to v2, and there is a new D3 test.
- test/scala/scholarchain/rag/workflow/RepairSuite.scala and WorkflowSuite.scala: the `ev:g:` / `ev:s:` literals move to the core prefixes and `isGraph` / `isSemantic`, and they import core `EvidenceId`.

PUBLIC RAG API CHANGES THAT SERVICES MUST FOLLOW:
1. `scholarchain.rag.workflow.EvidenceId` no longer exists. Use `scholarchain.core.EvidenceId` (add `import scholarchain.core.EvidenceId`).
   - I tried a top-level `export scholarchain.core.EvidenceId`, but extension methods (`.value`, `.isGraph`) did not resolve through the exported opaque alias in Scala 3.3.9, so I removed it.
2. Evidence id wire format: `ev:g:<32hex>` becomes `evidence:sc:v2:graph:<32hex>`, and `ev:s:<32hex>` becomes `evidence:sc:v2:semantic:<32hex>`.
   - The digests differ, so ids must be re-derived, not rewritten by prefix.
   - Core `EvidenceId.parse` also accepts v1 `evidence:sc:v1:` source ids.
   - The services message "evidence id must match ev:[gs]:<32 hex>" and every example fixture with `ev:g:` ids (modules/services/src/test/resources/examples/errors.json, evidence-and-explain.json) need updating.
3. `AnswerClaims.SchemaVersion` is now "answer-claims.v5" (it was v4). The prompt ref is now `collab-synthesis.v5`.
4. `SemanticContextFormat.Version` is now "semantic-context.v2", and the default `ChunkPolicy().version` is now "chunk-policy.v2". This changes chunk keys and chunk header text.
5. New:
   - `scholarchain.rag.workflow.CoreEvidence`: `bundle(b, queryPlanId): core.EvidenceBundle`, `items`, `paths`, `claim(v: VerifiedClaim, b): core.AnswerClaim`, `status(ClaimStatus)`.
   - `AnswerClaims.wellFormedId(String): Boolean`.
   - `SemanticContextFormat.neutral(item)`.

How I resolved the duplicate EvidenceBundle (F1): rag's `EvidenceBundle` stays internal on purpose. Claim verification needs its typed `GraphEvidence` facts (source, sourceRefs, window, kind), the semantic store fields, the resolution records, the omitted counts and the metric and policy versions. Core's `EvidenceItem` only holds an excerpt and a confidence. Ids are the same core type, so the id mapping is lossless. `CoreEvidence` is the output-boundary mapping:
- Graph evidence becomes a GraphFact item with confidence 1.0, plus one `EvidencePath(subjects, Nil, List(id))`.
- Semantic evidence becomes a SemanticContext item with confidence 0.0.
- Claim status maps Verified to Verified (1.0), PartiallySupported to Unverified (0.5), Unsupported to Unverified (0.0), and Conflicting to Contradicted (0.0).
- A core claim's `evidenceIds` are only the cited ids that exist in the bundle.

COMMANDS RUN:
- `sbt -batch rag/test` (baseline, before any edit): Passed: Total 90, Failed 0.
- `sbt -batch rag/scalafmtAll rag/Test/scalafmtAll rag/test services/compile` (and repeats): two compile iterations in rag, then rag passed.
- `sbt -batch rag/clean services/clean services/Test/compile`: used to diagnose the services error.
- Final `sbt -batch rag/scalafmtAll rag/Test/scalafmtAll rag/test services/Test/compile`: rag Passed: Total 100, Failed 0, Errors 0, Passed 100. services had 4 compile errors (below).
- `.claude/hooks/run-sbt-check.sh` (once, final): exit 1, "run-sbt-check: sbt check FAILED with exit 1; report the output above as FAILED."

TEST RESULTS:
- rag module: 100/100 passed. That is the 90 existing tests plus 10 new: D2 1 (ChunkingSuite), D3 1 (SemanticContextSuite) and F1 8 (Repair11Suite).
- Fail-before evidence:
  - D2 and D3 assert the same conditions as the confirmed failing `tests/.../rag/SemanticAdversarialSuite.scala:67-77` and `:133-142` (review 04).
  - The F1 tests use APIs and id formats that did not exist before (they would not compile on the old tree).
  - I did not re-run the new tests against the old code.
- The `sbt check` failure blocks at compile, with exactly these 4 errors:
  - `[E006] Not Found Error: modules/services/src/main/scala/scholarchain/services/AppServices.scala:273:4` — `EvidenceId.parse(raw) match`
  - `[E006] Not Found Error: .../AppServices.scala:278:20` — `.evidence(id.value)`
  - `[E006] Not Found Error: modules/services/src/main/scala/scholarchain/services/Wire.scala:132:19` — `def evidence(id: EvidenceId, e: EvidenceEntry): Option[ujson.Obj] =`
  - `[E006] Not Found Error: .../AppServices.scala:279:38` — `.flatMap(e => Wire.evidence(id, e))`
  - Then "four errors found", then `(services / Compile / compileIncremental) Compilation failed`.
- No suite counts were produced in the check, because compilation stopped first. scalafmt checks passed for everything they reached.

VALIDATION RESULTS (from recorded `rag/test` output on the declared in-repo evaluation sets; nothing was tuned on them):
- Baseline, verbatim:
  smoke-summary hits@3=8/8 top1=6/8 mrr=0.8750
  benchmark-graph plan_accuracy=15/15 exact_metric=12/12 exact_path=3/3 false_abstentions=0/15
  benchmark-plan-other plan_accuracy=15/15 (semantic, abstention, injection cases)
  benchmark-semantic queries=5 hits@3=5/5 mrr=1.0000
  benchmark-abstention correct=6/6
  benchmark-verification verified=123 partially_supported=39 unsupported=1 conflicting=0
  benchmark-injection passed=5/5
- After, verbatim:
  smoke-summary hits@3=8/8 top1=6/8 mrr=0.8750
  benchmark-graph plan_accuracy=15/15 exact_metric=12/12 exact_path=3/3 false_abstentions=0/15
  benchmark-semantic queries=5 hits@3=5/5 mrr=1.0000
  benchmark-abstention correct=6/6
  benchmark-verification verified=123 partially_supported=39 unsupported=1 conflicting=0
  benchmark-injection passed=5/5
- The after grep did not capture the benchmark-plan-other line. The earlier post-change run (after.log) shows it unchanged at 15/15.
- The prompt v4 to v5 before-and-after evaluation is the pair above. The scripted-LLM benchmark does not exercise a live model.

ASSUMPTIONS:
- D2 follows core V3 normalization: `\p{Cf}` is removed (joined, not split). "a​b" now tokenizes as "ab".
- Titles and other uses of `Fmt.clean` are unchanged. Only chunk tokenization changed.
- In the core mapping, semantic items get confidence 0.0 because semantic context never supports a claim.
- `EvidencePath.edgeIds` is Nil because rag's coauthor edges are `CoauthorEdgeId`, not `GraphEdgeId`.

RISKS:
- Persisted chunk keys and evidence ids change (chunk-policy.v2 and evidence scheme v2). Any stored audit records or vectors keyed on them need re-deriving.
- tests/src/test/scala/scholarchain/tests/services/LlmGroundingSuite.scala:63 builds a fake `ev:g:` id. It should still be rejected as before, but test-engineer should confirm once services compiles.
- The expected remaining failures (services D4, and tests/.../hadoop/UnicodeAndMissingFieldsSuite.scala:56) could not be observed, because compilation stopped first.

MANUAL ACTION REQUIRED: None.

BLOCKED-ON OWNER: service-engineer

BLOCKED-ON EVIDENCE: The 4 compile errors listed above, all "Not Found" on `EvidenceId` in AppServices.scala:273, 278, 279 and Wire.scala:132. The fix is to `import scholarchain.core.EvidenceId` in both files, update the "ev:[gs]" error message, and regenerate the ev:g fixture ids in the examples JSON.

NEXT GATE: The service-engineer work order (adopt core `EvidenceId` and the v2 ids in services), then re-run `.claude/hooks/run-sbt-check.sh` for full counts, then code review.
