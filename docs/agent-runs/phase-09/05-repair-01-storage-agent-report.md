# Phase 9 repair 01: storage-engineer final report (verbatim)

STATUS: FAILED. Storage is done, but the full `sbt check` fails, and only because rag's in-progress work does not compile.

The full check (`.claude/hooks/run-sbt-check.sh` on Java 17) recorded `exit=1 status=FAILED seq=374 time=2026-11-25T23:25:55Z head=72dd93f source=run-sbt-check.sh`. All 14 compile errors are in rag-engineer's in-progress code, and none touch storage. The storage-only run passed.

OWNER: storage-engineer

WORK ORDER: /Users/abdulswork/Desktop/scholarchain/docs/agent-runs/phase-09/04-repair-01-storage-work-order.md, which repairs the findings in /Users/abdulswork/Desktop/scholarchain/docs/agent-runs/phase-09/03-review-storage-findings.md.

FILES CREATED: None

FILES MODIFIED:
- /Users/abdulswork/Desktop/scholarchain/modules/storage/src/main/scala/scholarchain/storage/aws/Neptune.scala
- /Users/abdulswork/Desktop/scholarchain/modules/storage/src/main/scala/scholarchain/storage/RuntimePorts.scala
- /Users/abdulswork/Desktop/scholarchain/modules/storage/src/main/scala/scholarchain/storage/Storage.scala (doc comment only)
- /Users/abdulswork/Desktop/scholarchain/modules/storage/src/test/scala/scholarchain/storage/aws/AwsAdapterSuite.scala
- /Users/abdulswork/Desktop/scholarchain/modules/storage/src/test/scala/scholarchain/storage/RuntimePortsSuite.scala
- /Users/abdulswork/Desktop/scholarchain/modules/storage/src/test/scala/scholarchain/storage/LiveStorageIntegrationSuite.scala

COMMANDS RUN:
1. `sbt -batch storage/scalafmtAll storage/Test/scalafmtAll storage/test` on Java 17. This failed in scalafmt with a parse error at RuntimePorts.scala:293. I had written an indent wrong in the `coauthorsOf` for-comprehension.
2. I fixed that indent and ran the same sbt command again. Formatting and tests passed.
3. `JAVA_HOME=/Library/Java/JavaVirtualMachines/temurin-17.jdk/Contents/Home PATH=$JAVA_HOME/bin:/Users/abdulswork/Downloads/sbt/bin:$PATH .claude/hooks/run-sbt-check.sh` gave FAILED (details under VALIDATION RESULTS).
4. Read-only greps of /Users/abdulswork/Desktop/scholarchain/.claude/state/sbt-check.log to classify the errors.

TEST RESULTS (`storage/test`, run on the final storage tree):
- RuntimePortsSuite: 0 failed, 13 total (7 existing and 6 new R1 tests).
- StorageContractSuite: 0 failed, 13 total.
- AwsAdapterSuite: 0 failed, 20 total (19 existing and 1 new).
- Overall: `[info] Passed: Total 66, Failed 0, Errors 0, Passed 66`.
- I did not run the new tests against the old code, so their failing on that code is not recorded.

VALIDATION RESULTS:
- `.claude/hooks/run-sbt-check.sh` gave `exit=1 status=FAILED seq=374 time=2026-11-25T23:25:55Z head=72dd93f source=run-sbt-check.sh`. The log ends `[error] 14 errors found`.
- All 14 errors are in `modules/rag/src/main/scala/scholarchain/rag/workflow/`:
  - Planner.scala has 13 errors. It uses `QueryPlan.fromJson`, `QueryPlan.MaxNames` and `QueryPlan.MaxK`, none of which exist. It also calls `QueryPlan.apply` with parameters it does not have: `operations`, `names`, `window`, `compareWindow`, `topic`, and others.
  - Resolver.scala:110 has 1 error: `QueryPlan.traverse` does not exist.
- These names belong to the core `QueryPlan`, which `domain-engineer` owns. No error names a storage symbol, and the storage compile and format steps succeeded before rag compiled.
- Storage-only result: PASSED (66/66, above).

Finding resolutions:

1. MAJOR, resolved.
   - `NeptuneGraphReader.query` now runs `NeptuneGraphReader.inCatalogue(q.text)` first. That uses `CypherTexts.identify`, runs before `readOnly`, and runs before any client call.
   - The refusal message is fixed and never echoes the text: `NeptuneGraphReader.NotInCatalogue = "query text is not in the storage Cypher catalogue; refused"`.
   - New AwsAdapterSuite test "Neptune reader: read-only text outside the catalogue never reaches the client". It sends three read-only, off-catalogue texts, one of them a catalogue text with a comment appended. It asserts that each passes `readOnly`, gets `Left(NotInCatalogue)`, and leaves `fake.queries.size == 0`, and that the marker string is not in the error. It also checks that every catalogue text is accepted.
   - LiveStorageIntegrationSuite (`aws`-tagged, not run) now uses `NeptuneGraphReader(np).run(GraphQueryTemplate.ResearcherCandidatesByName(ns, 1))` and asserts `Right(Nil)`.
   - `GraphReader.query` stays public, so rag is not broken. Its doc comment in Storage.scala now states the catalogue rule.
2. Resolved. `CoauthorsOf.validate` and `ShortestCoauthorPath.validate` now check `policyVersion` for blank values and the 256-character cap; the endpoint-equality check still runs first. Test R1-F2: blank, whitespace and 257-character values are refused with zero reader calls, and 256 characters is accepted.
3. Resolved. `InMemoryMetricReader.get` and `topK` now validate the key the same way the registry reader does (metricVersion regex, plus the metric name for `topK`). `topK` returns `Left("no ranking for <metric> in this run")` when the (run, window, metricVersion) slice has no records. Test R1-F3/F7 runs both readers through the same assertions.
4. Resolved. `GraphResearcherDirectory` now returns affiliations distinct and sorted. The `topCoauthorIds` field doc says it spans every window, policy version and run. Test R1-F4 feeds rows in shuffled order with a duplicate.
5. Resolved. A missing or empty `evidenceRef` is now `Left` in three places:
   - `CollaborationGraph.coauthorsOf`, through `Rows.s`;
   - `MetricArtifacts.decodeRecord`, through the new `MetricArtifacts.evidence`;
   - `ArtifactRegistryMetricReader.topK`.

   Test R1-F5 covers the missing and empty cases.
6. Resolved. `KeyValueAuditSink.put` wraps `kv.get` in `Try`. A thrown read becomes a fixed `Left` that names pk/sk and carries no payload. Test R1-F6 uses a store whose `get` throws and checks that no payload leaks into the error.
7. Resolved.
   - The topK clamp is tested on 120 records: k=10000 gives 100 entries, and k=0 and k=-5 each give 1.
   - Tests cover the exact 256 (accepted) and 257 (refused) boundary for CommunityMembers, CrossCommunityEdges and ResearcherCandidatesByName, plus the 257-character case for the graph directory.
   - `InMemoryResearcherDirectory` now enforces the 256-character cap.
8. NIT, not done (it was optional). Adding a tie flag to `RankedMetric` would change its arity, which would break any positional pattern match in rag while rag is mid-edit.

Findings 9 and 10 were not in the work order. Finding 9 is covered by fix 1: `render` plus `query` can only produce catalogue text. Finding 10 belongs to build-engineer.

Every public signature is unchanged. The only additions are the public members `NeptuneGraphReader.NotInCatalogue`, `NeptuneGraphReader.inCatalogue` and `MetricArtifacts.evidence`.

ASSUMPTIONS:
- For the in-memory reader, a slice with no records stands for "no ranking item loaded". The loader writes a ranking item for every numeric metric of a loaded slice, so the registry reader returns an empty ranking only when the slice is loaded but no record has that metric.
- A blank check plus the 256-character cap is enough for `policyVersion`. I chose this over a regex so that rag's existing values keep validating.
- I did not use aws-docs for any of these changes; none depended on AWS API details.

RISKS:
- Live Neptune queries now fail closed on any text outside the catalogue. Any rag code that hand-builds a `CypherQuery` will get `Left` on Neptune, which the in-memory graph already did.
- The rag-side behavior changes:
  - `InMemoryMetricReader` now returns `Left` where it used to return `Right(empty)` for an unloaded slice or an invalid version, so rag tests that relied on the old behavior will change outcome.
  - `ShortestCoauthorPath` and `CoauthorsOf` now refuse a blank `policyVersion`.
  - A row without an `evidenceRef` now fails decoding.
- The earlier unverified items remain: the `USING QUERY:TIMEOUTMILLISECONDS` hint syntax, and the Researcher properties that Spark does not yet emit.
- The live integration change was compiled but not run, because it is `aws`-tagged.

MANUAL ACTION REQUIRED: None. Re-run `.claude/hooks/run-sbt-check.sh` after rag compiles; nothing was committed.

BLOCKED-ON OWNER: rag-engineer, for the in-progress compile errors in `modules/rag/src/main/scala/scholarchain/rag/workflow/`. They may also depend on `domain-engineer`, because the missing `QueryPlan` members are in `modules/core`.

BLOCKED-ON EVIDENCE: `.claude/state/sbt-check-last` reads `exit=1 status=FAILED seq=374 ... head=72dd93f`. Its log has 14 errors, all in rag `workflow/Planner.scala` and `workflow/Resolver.scala`, all against `scholarchain.core.QueryPlan` (`fromJson`, `MaxNames`, `MaxK`, `traverse`, and unknown `apply` parameters).

NEXT GATE: Once rag compiles, a fresh full `.claude/hooks/run-sbt-check.sh` must record PASSED. Then code-reviewer re-reviews this repair.
