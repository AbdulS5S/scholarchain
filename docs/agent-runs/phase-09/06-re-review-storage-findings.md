# Phase 9 re-review of storage repair 01: code-reviewer report (verbatim)

Verdict: **APPROVE** for the storage diff. The full-tree `sbt check` PASSED is still pending until the rag work compiles.

---

STATUS: COMPLETE

OWNER: code-reviewer

WORK ORDER: Re-review of Phase 9 storage-engineer repair 01. Work order: /Users/abdulswork/Desktop/scholarchain/docs/agent-runs/phase-09/04-repair-01-storage-work-order.md. Agent report: /Users/abdulswork/Desktop/scholarchain/docs/agent-runs/phase-09/05-repair-01-storage-agent-report.md. Prior findings: /Users/abdulswork/Desktop/scholarchain/docs/agent-runs/phase-09/03-review-storage-findings.md

FILES CREATED: None

FILES MODIFIED: None

COMMANDS RUN: None. I have no shell; I used Read, Grep and Glob only.

TEST RESULTS: I ran nothing. The agent reports a storage-only run of 66/66 with these suites: RuntimePortsSuite 13, StorageContractSuite 13, AwsAdapterSuite 20.
- The arithmetic is consistent. The earlier recorded log (/Users/abdulswork/Desktop/scholarchain/docs/agent-runs/phase-09/02-command-output/sbt-check-wo00-storage.txt) shows storage at 59: RuntimePorts 7, SparkConformance 5, StorageContract 13, LiveStorage 1, AwsAdapter 19, EmbeddingIngestor 14. Adding the 6 new RuntimePorts tests and the 1 new AwsAdapter test gives 66.
- The test counts in the files match. RuntimePortsSuite has 13 `test(` entries (7 P9 and 6 R1). AwsAdapterSuite has the new test at line 501.
- UNVERIFIED: no raw log of the storage-only run is filed under docs/agent-runs/phase-09/02-command-output/. The 66/66 figure rests on the agent report alone.
- The full-tree check result (seq=374, FAILED, caused by rag workflow compile errors) is the agent's claim. I did not read .claude/state.

VALIDATION RESULTS:

VERDICT: APPROVE for the storage diff on its own merits. The full-tree `sbt check` is still pending: the definition of done is not met until `.claude/hooks/run-sbt-check.sh` records PASSED on the final tree after rag compiles.

Ownership: every changed path the report lists is under modules/storage/**, which storage-engineer owns. The paths match the git status snapshot. No AWS SDK import was added outside storage/aws. No public signature was removed.

Verified resolutions:

1. Finding 1 (MAJOR): RESOLVED.
   - Neptune.scala:35-46. `query` runs `inCatalogue(q.text)` as the first step of the for-comprehension. That is before `readOnly` (line 38), before the request is built, and before `client.executeOpenCypherQuery` (line 44).
   - Neptune.scala:53-58. `inCatalogue` uses `CypherTexts.identify`, which is an exact `Map.get` against the catalogue (RuntimePorts.scala:100-111; 7 fixed texts plus `shortestPath(1..4)`). The error is the fixed constant `NotInCatalogue = "query text is not in the storage Cypher catalogue; refused"`, which does not echo the text.
   - Test, AwsAdapterSuite.scala:501-523. It sends three read-only, off-catalogue texts:
     - one embedding a marker;
     - the old live-probe text;
     - a catalogue text with `// marker` appended.

     It asserts that each passes `readOnly`, that each returns `Left(NotInCatalogue)`, that `fake.queries.size == 0`, and that the error does not contain the marker. It also checks that every catalogue key is accepted. Without the fix, all three texts would pass `readOnly` and reach the fake (size 3), so the test fails on the old code and proves the control.
   - LiveStorageIntegrationSuite.scala:159-162 now uses `NeptuneGraphReader(np).run(GraphQueryTemplate.ResearcherCandidatesByName(ns, 1))`. It is `aws`-tagged and pending, so it was compiled but not run.
2. Finding 2 (MINOR): RESOLVED. RuntimePorts.scala:138 and 159-161 validate `policyVersion` through `userString` (blank and over-256 refused), with the endpoint check first. The test R1-F2 (RuntimePortsSuite.scala:323-331) shows refusals make zero reader calls and 256 characters is accepted.
3. Finding 3 (MINOR): RESOLVED, with a residual noted in finding 10. RuntimePorts.scala:851-864: `InMemoryMetricReader` validates the key through `recordKey`/`rankingKey` and returns Left for an empty slice. The test R1-F3/F7 (lines 355-399) runs both readers through the same assertions.
4. Finding 4 (MINOR): RESOLVED. RuntimePorts.scala:930 applies `.distinct.sorted`, and the `topCoauthorIds` scope is documented at lines 889-891. Test R1-F4 covers it (lines 420-428).
5. Finding 5 (MINOR): RESOLVED. Missing evidence is now Left in three places:
   - `coauthorsOf` uses `Rows.s` (lines 293 and 368-369), so an empty value is also Left;
   - `decodeRecord` uses `evidence` (lines 762 and 781-783);
   - the registry `topK` uses it too (line 827).

   Test R1-F5 covers it (lines 401-418).
6. Finding 6 (MINOR): RESOLVED. RuntimePorts.scala:1011-1013 wraps `kv.get` in `Try`, and the resulting Left names only pk/sk. Test R1-F6 covers it (lines 430-447).
7. Finding 7 (MINOR): RESOLVED.
   - The clamp test uses 120 records: k=10000 returns 100 entries, last value 21.0, and k of 0 and -5 each return 1 entry (lines 385-393).
   - The 256/257 boundary is tested for CommunityMembers, CrossCommunityEdges and ResearcherCandidatesByName (lines 333-349).
   - `InMemoryResearcherDirectory` now has the cap (RuntimePorts.scala:941-942), tested at lines 350-353.
8. NIT 8: deliberately not done (it was optional). The reason given, not changing `RankedMetric` arity while rag is mid-edit, is acceptable.

New findings (none blocking):

9. NIT. The Left branch of `readOnly` is no longer exercised through `query`.
   - Where: AwsAdapterSuite.scala:497-498.
   - Mutating texts are now refused by `inCatalogue` first, so the `isLeft` assertions pass for a different reason.
   - No test calls `NeptuneGraphReader.readOnly` on a mutating text directly. If the `Mutating` regex regressed, nothing would catch it.
   - Suggested: add `assert(NeptuneGraphReader.readOnly("MATCH (n) DETACH DELETE n").isLeft)`.
10. NIT. A residual metric-reader divergence remains.
   - Where: RuntimePorts.scala:863-864.
   - If the slice is loaded but no record carries the requested metric, `InMemoryMetricReader.topK` returns `Right(empty)`. The registry probably returns Left in that case, since no ranking item is written for that metric (agent assumption 1, which I have not verified against the loader).
   - This is an edge case and is documented as an assumption.
11. NIT. A doc comment states more than the code enforces.
   - Where: Storage.scala:427-431.
   - It says "Every implementation's `query` refuses text that is not an exact catalogue entry". But `GraphReader` is not sealed, and the test double `FixedRows` (RuntimePortsSuite.scala:317-321) does not refuse.
   - The rule holds for both production implementations (`InMemoryGraph`, `NeptuneGraphReader`). Suggested wording: "Every storage implementation".

Not verified:
- The storage-only 66/66 run (no raw log filed). seq=374 and its 14 rag compile errors.
- That the new tests failed on the pre-repair code. The agent states this was not run. By reading the code, I judge that the tests for findings 1, 2, 3, 5, 6 and 7 would fail on the old code.

ASSUMPTIONS:
- The git status snapshot reflects the full storage diff.
- The rag compile failures are independent of storage. No rag file implements `GraphReader`; Grep found no implementations outside storage.

RISKS:
- Live Neptune now fails closed on any hand-built `CypherQuery`. Any rag code that bypasses `run` gets Left on the live path, as it already did in-memory.
- The rag-visible behavior changes listed in the agent report can change rag test outcomes:
  - the in-memory reader returns Left for an unloaded slice or an invalid version;
  - a blank policyVersion is refused;
  - a missing evidenceRef is a decode failure.
- Prior unverified items carry over: the `USING QUERY:TIMEOUTMILLISECONDS` hint syntax, and the Researcher properties that Spark does not yet emit.

MANUAL ACTION REQUIRED: None

BLOCKED-ON OWNER: None for this review. Completing the phase-level check depends on rag-engineer (and possibly domain-engineer for core `QueryPlan` members).

BLOCKED-ON EVIDENCE: None for the verdict. The full-tree `sbt check` PASSED result is still outstanding.

NEXT GATE: Once rag compiles, run a fresh full `.claude/hooks/run-sbt-check.sh` on the final tree. It must record PASSED, and the raw output should be filed under docs/agent-runs/phase-09/02-command-output/. NITs 9-11 can go in a later storage work order or be tracked.
