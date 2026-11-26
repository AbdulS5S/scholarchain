# Phase 9 review of work order 00 (storage-engineer) — code-reviewer report (verbatim)

Review request (orchestrator → code-reviewer): review the uncommitted storage diff (RuntimePorts.scala, RuntimePortsSuite.scala,
Storage.scala, Neptune.scala, AwsAdapterSuite.scala) against `00-storage-work-order.md`, `00-storage-agent-report.md`, and
`02-command-output/sbt-check-wo00-storage.txt`. Checks: ownership and DAG, no user text in query text, caps, timeout hint,
shortest-path tie-break, append-only audit, metric exactness, test proof, no AWS SDK outside storage/aws, evidence vs report.

---

STATUS: COMPLETE

OWNER: code-reviewer

WORK ORDER: Review of Phase 9 work order 00 (storage-engineer), /Users/abdulswork/Desktop/scholarchain/docs/agent-runs/phase-09/00-storage-work-order.md, against agent report /Users/abdulswork/Desktop/scholarchain/docs/agent-runs/phase-09/00-storage-agent-report.md and recorded check /Users/abdulswork/Desktop/scholarchain/docs/agent-runs/phase-09/02-command-output/sbt-check-wo00-storage.txt

FILES CREATED: None

FILES MODIFIED: None

COMMANDS RUN: None (no shell). Read, Grep and Glob only.

TEST RESULTS: None run by me. The recorded log matches the report: RuntimePortsSuite 7/7, StorageContractSuite 13/13, AwsAdapterSuite 19/19, `Passed: Total 70` is present, and `markTestRun: wrote ... (suites=42, passed=349)`. sbt-check-last: `exit=0 status=PASSED seq=362 head=72dd93f`.

VALIDATION RESULTS:

VERDICT: REQUEST-CHANGES. There is one MAJOR finding (1). The rest are MINOR or NIT and can be fixed now or tracked. Fixing finding 1, with a test, is enough for me to approve.

What I verified:
- Ownership. Every changed source path is under `modules/storage/**`, which storage-engineer owns. The git status snapshot shows only these 5 paths plus `docs/agent-runs/phase-09/` (orchestrator).
- Module DAG. `RuntimePorts.scala` imports only `scholarchain.core.*` and uses `ujson`. AWS SDK imports exist only under `storage/aws/**`: AwsSupport, DynamoKeyValueStore, Neptune, S3ObjectStore, S3VectorsStore. No AWS SDK use was added outside `storage/aws`.
- Bound parameters. Every `GraphQueryTemplate.render` (RuntimePorts.scala:138-230) takes its text from the constants in `CypherTexts`. User strings go only into `params`. Ints go into `intParams`, as do depth (which selects a text) and timeout (a field). P9-T1 (RuntimePortsSuite.scala:103-120) proves the hostile value appears only in `params` and that hostile and benign values render the same text. It also proves every catalogue text passes `readOnly` and that the catalogue has exactly 11 entries. The hostile string is built by concatenation (lines 20-21).
- The fake refuses non-catalogue text. It matches exact text through `CypherTexts.identify` (RuntimePorts.scala:395-396). P9-T3 tests both arbitrary text and a catalogue text with a suffix appended (RuntimePortsSuite.scala:182-184).
- Caps. Depth is clamped to 1..4, limit to 1..100, timeout to 100..30000 with a default of 5000 (RuntimePorts.scala:30-32). Strings over 256 characters or blank are refused in `validate`, which `GraphReader.run` calls (Storage.scala:432-433). P9-T2 covers 500→100, -3→1, depth 9→4, depth 0→1, timeout 1e6→30000, 1→100, a 257-character name, a blank id, and a==b.
- Timeout-hint prefix. `withTimeoutHint` (Neptune.scala:57-58) builds the prefix from an Int it clamps itself. `readOnly` checks `q.text`, and the prefix contains no guarded keyword. AwsAdapterSuite.scala:487-490 checks the exact sent text at the default 5000. P9-T2 checks that 9 is clamped to 100.
- Shortest path. The BFS runs from `b` and stops at `d >= depth`. The walk from `a` then takes the smallest-ID neighbour whose distance is one less (RuntimePorts.scala:546-579). This yields the shortest path whose node-ID sequence is lexicographically smallest, which is the same as Cypher `ORDER BY length(p), ids LIMIT 1` (RuntimePorts.scala:53). Both are undirected and both filter edges on window, policy and run. Parallel edges cannot tie after that filter, because the coauthor `~id` is derived from (pair, window, policy). P9-T4 covers:
  - a 4-hop path at depth 4, and Nil at depth 3;
  - depth 9 clamped to 4;
  - Nil for an isolated node and for another run;
  - per-hop evidence;
  - a real tie between r0→{r1|r5}→r2, where the assertion would fail if the larger ID won.
- Audit sink. It writes with conditional `NotExists` (RuntimePorts.scala:985). A different record at the same key returns a fixed message containing pk/sk and no payload (line 994). Validation messages are constants. P9-T7 proves no overwrite: the stored payload and sha are unchanged after a clash, the error does not contain `SENSITIVE`, a changed schemaVersion is refused, malformed, non-object or oversized payloads are refused, and audit rows do not collide with turn rows.
- Metric reader. Values round-trip through `ujson.Num` (Double) exactly. Ordering is (-value, researcherId) and both readers share `MetricArtifacts.rank`. P9-T6 runs both readers on the same assertions: exact record, tie order, ranks and values, and an unknown metric returns Left. No new table was added (ArtifactRegistry and QuerySession are reused, as the Table doc at Storage.scala:469-475 states).

Findings:

1. MAJOR. The closed catalogue is enforced only in the fake, not in the production adapter.
   - Where: Neptune.scala:34-44, Storage.scala:430-431.
   - Problem: `GraphReader.query(q: CypherQuery)` is public, and `NeptuneGraphReader.query` sends any text that passes the `Mutating` regex. A caller in rag or services can build `CypherQuery(<text containing user input>, ...)` and Neptune will run it. `run` is only documented as "the only path `rag` should use", nothing forces it. So "user text can never enter query text" holds for `InMemoryGraph` but not on the live path. The regex limits the damage to reads, but reads can still exfiltrate data or run unbounded expensive queries.
   - No test proves the Neptune adapter refuses off-catalogue text: AwsAdapterSuite.scala:497-498 only tests mutating text.
   - Fix (storage-engineer): add `CypherTexts.identify(q.text).isDefined` to `NeptuneGraphReader.query` before `readOnly`, or narrow `GraphReader.query` to `private[storage]` so only `run` is public. Add a test that a non-catalogue read-only text never reaches the fake client.
   - Side effect: LiveStorageIntegrationSuite.scala:159-160 uses the non-catalogue text `MATCH (n) RETURN count(n) AS c LIMIT 1` and would need a catalogue template or a storage-private probe.

2. MINOR. `policyVersion` has no length cap and no validation.
   - Where: `CoauthorsOf` and `ShortestCoauthorPath`, RuntimePorts.scala:130-165.
   - It is bound as a parameter, so there is no injection risk. But it is a string the caller supplies, and unlike `communityId` and `normalizedName` it is neither length-capped nor blank-checked. Apply `userString` or the version regex.

3. MINOR. The in-memory and ArtifactRegistry metric readers behave differently.
   - Where: RuntimePorts.scala:812-825 versus 845-859.
   - A missing ranking returns `Left("no ranking ...")` from ArtifactRegistry but `Right(empty entries)` from InMemory.
   - An invalid `metricVersion` returns Left from ArtifactRegistry (via `checkVersion`) but Right from InMemory.
   - rag tests written against the fake will not exercise the live error path. Align the two and add a test.

4. MINOR. Affiliation order is deterministic in the fake but not in Cypher.
   - Where: Cypher at RuntimePorts.scala:87, fake at 517-522.
   - The Cypher `collect(DISTINCT id(i))` has no order, while the fake sorts. Live output can differ from the fake and between runs. Sort in `GraphResearcherDirectory` or order before the collect.
   - Related: `topCoauthorIds` aggregates coauthor edges across every window, policy and run, in both the fake and Cypher (lines 88-90 and 523-531). This is consistent but undocumented.

5. MINOR. A missing evidenceRef is silently replaced with "".
   - Where: `CoauthorHit` (RuntimePorts.scala:291), the metric record (768) and the ranking (824).
   - `shortestCoauthorPath` and `crossCommunityEdges` fail without it. Under the provenance rule a missing evidence pointer should be a decode failure (or explicitly optional), not an empty string that rag might cite.

6. MINOR. `KeyValueAuditSink.put` can throw instead of returning Left.
   - Where: RuntimePorts.scala:988 calls `kv.get`, and `DynamoKeyValueStore.get` throws `IllegalStateException` when the read fails (DynamoKeyValueStore.scala:85-88).
   - This only happens on the put-failed branch, and the message carries no payload. But the `Either` contract of `put` is broken there. Wrap the call in `Try`.

7. MINOR. Test gaps.
   - The topK clamp to `MaxTopK = 100` and the clamp of `k <= 0` to 1 are not exercised. RuntimePortsSuite.scala:284-287 has only 4 records, so `k=10000 → 4` does not distinguish clamping from exhaustion.
   - The exact 256-character string boundary is not tested.
   - `InMemoryResearcherDirectory` (RuntimePorts.scala:918-926) has no 256-character cap, so the fake and the graph directory diverge on long names.

8. NIT. Ranks are positional (RuntimePorts.scala:732-738): tied values get ranks 1 and 2, as P9-T6 asserts. rag should not present rank 1 as unique when values tie. Consider exposing a tie flag.

9. NIT. `render` is public, so `reader.query(t.render)` skips `validate` (Storage.scala:432). This is mostly resolved by finding 1.

10. NIT. The non-aws storage package now uses `ujson` through core's transitive `upickle` (Dependencies.scala:40, 44; storageDeps does not declare it). This was already the case in Neptune.scala. Declaring it directly would be a build-engineer item, not this author's.

Not verified:
- The claim that the `coauthorsOf` text is unchanged. I cannot diff against HEAD. StorageContractSuite.scala:120 only checks substrings.
- That seq=362 ran on the final tree. File mtimes are not visible to me. The suite counts in the log (RuntimePortsSuite 7) match the current file.
- The earlier failed compile and test runs listed under COMMANDS RUN in the agent report.
- The Neptune details the report already lists under RISKS: the `USING QUERY:TIMEOUTMILLISECONDS` syntax, `collect(...)[0..$param]`, and `ORDER BY` on a list.

ASSUMPTIONS:
- The git status snapshot at session start reflects the full diff.
- `CypherTexts` constants are the only texts `render` can produce. I confirmed this by reading every `render` in the file.

RISKS:
- The timeout-hint prefix is now applied to every Neptune query, including LiveStorageIntegrationSuite.scala:159. If the hint syntax is wrong, every live graph read fails in Phase 14. This is UNVERIFIED.
- The Researcher node properties that the membership and resolution templates rely on are not emitted by Spark today (report assumption 1). On the live graph these ports will return empty or None until spark-engineer adds them.
- The coauthor edge `~id` does not include runId, so the `e.runId = $run` filter only ever sees the last loaded run's edges. This predates this diff, but these templates rely on it.

MANUAL ACTION REQUIRED: None

BLOCKED-ON OWNER: None

BLOCKED-ON EVIDENCE: None

NEXT GATE: The orchestrator routes finding 1, and optionally findings 2-7, back to storage-engineer as a repair work order. That is followed by a fresh `.claude/hooks/run-sbt-check.sh` result and a re-review, before rag-engineer work order 01 starts.
