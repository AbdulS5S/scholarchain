# Phase 8 repair 02 — rag-engineer final report (verbatim)

Filed by: orchestrator, 2026-11-25. Recorded check (final combined tree):
`02-command-output/sbt-check-repair02-rag.txt` (`exit=0 status=PASSED seq=359 time=2026-11-25T21:04:49Z head=4ae68ec`).
The agent's scratch files `/tmp/rag_patch1.py` and `/tmp/rag-repair02-check.txt` are outside the repo and not evidence.

---

STATUS: COMPLETE

OWNER: rag-engineer

WORK ORDER: /Users/abdulswork/Desktop/scholarchain/docs/agent-runs/phase-08/09-repair-02-rag-work-order.md. The findings came from /Users/abdulswork/Desktop/scholarchain/docs/agent-runs/phase-08/08-review-rag-findings.md. Every path I wrote is under modules/rag/**.

FILES CREATED: None in the repo. The scratch files /tmp/rag_patch1.py and /tmp/rag-repair02-check.txt are outside the repo.

FILES MODIFIED:
- /Users/abdulswork/Desktop/scholarchain/modules/rag/src/main/scala/scholarchain/rag/semantic/SemanticContext.scala
  - Finding 1, rendering safety:
    - `SynthesisContext` now takes `maxFacts` (default 64) and `maxFactChars` (default 8000), and has a new `renderFacts` method.
    - Each fact field is passed through `SynthesisContext.safe` before rendering: subjectId, name, value, runId and every sourceRef. `safe` runs `Fmt.clean`, replaces `<` and `>` with ‹ and ›, and caps the field at 240 characters without splitting a surrogate pair.
    - Facts are kept in sorted order up to whichever bound is hit first.
    - The header is now `<<GRAPH_FACTS count=N omitted=M>>`, and the end marker is `SynthesisContext.EndFactsMarker`. I labelled this format `graph-facts.v1` in `SynthesisContext.FactsVersion`.
  - Finding 1, id validation:
    - `fromCommunity` now returns `Either`. It validates `communityId` with `Ids.plain` and rejects negative counts.
  - Finding 3, path check:
    - `fromPath` now returns `Either`. It validates with `Templates.checkPath`: plain pathId, at least one hop, hops + 1 researchers, and every hop connecting consecutive researchers.
- /Users/abdulswork/Desktop/scholarchain/modules/rag/src/main/scala/scholarchain/rag/semantic/Templates.scala: I pulled the path validation out into `private[rag] def checkPath(p: PathFacts): Either[String, Unit]`. `collaborationPath` uses it and behaves as before; TemplateSuite still passes.
- /Users/abdulswork/Desktop/scholarchain/modules/rag/src/test/scala/scholarchain/rag/semantic/SemanticContextSuite.scala
  - Finding 2: the private-constructor test now checks the error text.
    - The apply case expects "object GraphFact ... does not take parameters", because Scala 3 makes the synthesized apply private as well.
    - A new `new GraphFact(...)` case expects "private constructor GraphFact can only be accessed from class GraphFact".
    - A new `copy` case expects "private method copy can only be accessed from class GraphFact".
  - Existing `fromPath`/`fromCommunity` assertions are updated to the `Either` return types.
  - New tests:
    - "prompt injection: forged markers in pathId, communityId, or sourceRecordId cannot forge lines" (finding 1):
      - A forged pathId returns `Left("invalid pathId")`, and a forged communityId returns `Left("invalid communityId")`.
      - Forged newline and marker text in a sourceRecordId or sourceDatasetId still renders as exactly count + 2 lines. There is one begin and one end marker, no `<` or `>` on any fact line, and no forged "- evil" line.
    - "graph facts block is bounded in count and size; omitted facts are counted" (finding 1).
    - "fromPath rejects hops that do not connect consecutive researchers" (finding 3). It also covers the hop-count mismatch and empty-path cases.
- /Users/abdulswork/Desktop/scholarchain/modules/rag/src/test/scala/scholarchain/rag/semantic/RetrievalSmokeSuite.scala: new test "hit-level model check: a store that ignores filters still cannot surface an alien vector" (finding 5). It wraps the in-memory store in a `VectorStore with VectorMetadataReader` that drops the filter. It checks four things:
  - The retriever still sends the model filter.
  - The alien vector is not returned as a hit.
  - It is rejected with reasonCode MODEL_VERSION_MISMATCH.
  - Every returned hit carries the bound model version.

COMMANDS RUN (all from /Users/abdulswork/Desktop/scholarchain, with JAVA_HOME set to temurin-17 and sbt on PATH):
1. `sbt -batch rag/test`: baseline before the change.
2. `sbt -batch "rag/testOnly *SemanticContextSuite"`, twice. The first run failed to compile: an unused local, which fatal warnings reject. The second run printed the real compile-error texts so the assertions could match them.
3. `sbt -batch rag/scalafmt rag/Test/scalafmt rag/test`, twice. The first run had 1 failure because my copy test took `.head` of the metric facts and that was not degree. I fixed the test. The second run passed 31/31.
4. `.claude/hooks/run-sbt-check.sh`.

TEST RESULTS:
- `.claude/hooks/run-sbt-check.sh` exited 0 and printed "run-sbt-check: sbt check PASSED; result recorded at .claude/state/sbt-check-last".
- sbt reported "[success] Total time: 331 s (0:05:31.0), completed Nov 25, 2026, 3:04:49 PM".
- markTestRun printed "markTestRun: wrote /Users/abdulswork/Desktop/scholarchain/.claude/.last-test-run (suites=41, passed=342)".
- "Module graph matches CLAUDE.md (10 projects)".
- The rag project reported "Passed: Total 31, Failed 0, Errors 0, Passed 31", up from 26 before.
- Fail-before: the new tests do not compile against the old code, because `fromPath`/`fromCommunity` returned a `List` and `renderFacts`, `maxFacts` and `EndFactsMarker` did not exist. Under the old renderer, the raw sourceRecordId would also have produced the forged extra lines.

VALIDATION RESULTS (retrieval smoke run, local-test/hash-bow@v1-seed20261125, topK=3, smoke corpus in SemanticFixtures; this is a smoke set, not a declared evaluation set):
- Before: "smoke-summary hits@3=8/8 top1=6/8 mrr=0.8750"
- After: "smoke-summary hits@3=8/8 top1=6/8 mrr=0.8750"
- The per-query ranks are identical before and after: 1,1,1,2,2,1,1,1. Retrieval and ranking are unchanged; the change only affects how graph facts are validated and rendered.
- No groundedness or unsupported-claim-rate numbers exist yet, because there is no claim verifier or answer synthesis in rag at this phase.
- No prompt files exist (prompts/ holds only .gitkeep), so no prompt version was bumped.

Finding 4, the sourceVersion-in-key dedup trade-off (documented here, no code change):
- sourceVersion is part of every ProfileId and ChunkId derivation (Templates.scala, Chunking.scala). Text that has not changed therefore gets a new key under a new graph snapshot and is embedded again. Storage's unchanged-text skip only dedups within one snapshot.
- Benefit: a key is never rebound to text from a different snapshot, and every vector traces to exactly one source version.
- Cost: one embedding call and one vector write per document per snapshot, even when the text did not change.
- S3 text objects are content-addressed by textSha256, so unchanged text is not stored twice in S3.
- Possible later change, if embedding cost matters: dedup on textSha256 plus modelVersion across snapshots, with an explicit key-alias record. That would be a new key policy version.

Finding 6 (NIT, smoke coverage of paper-abstract-v1 and collaboration-path-v1) was not in the work order, so I left it alone.

ASSUMPTIONS:
- Storage ports are unchanged after storage repair 01, as the orchestrator said. The rag code compiled and passed against the current storage tree.
- The new `graph-facts.v1` label and the header change (`omitted=` added) are acceptable without a separate migration note. No consumer of `SynthesisContext.render` exists outside rag yet; I grepped modules/rag only.

RISKS:
- `SynthesisContext.exactFact` still searches every fact, including ones the render left out. A later synthesis step must cite only rendered facts, or raise `maxFacts`.
- `safe` changes how values containing `<` or `>` look, but numeric values and plain ids are unaffected.
- The sbt check result applies to the tree as of the run that completed at 3:04:49 PM. The code-reviewer was reading storage concurrently, read-only.

MANUAL ACTION REQUIRED: None. The human commits; I did not commit.

BLOCKED-ON OWNER: None

BLOCKED-ON EVIDENCE: None

NEXT GATE: The orchestrator files this report and routes the repair diff (modules/rag/** only) to code-reviewer. The Phase 8 human decision follows on the combined tree, whose sbt check has passed.
