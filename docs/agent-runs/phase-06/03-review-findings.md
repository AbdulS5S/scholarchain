# Phase 6 — code-reviewer findings (verbatim)

Verdict: **CHANGES-REQUESTED**

---

STATUS: COMPLETE
OWNER: code-reviewer
WORK ORDER: Phase 6 review of the uncommitted modules/spark/** and the ER batch entrypoint (prompt.md, 00-work-order.md, 05-repair-01/02 work orders)
FILES CREATED: None
FILES MODIFIED: None
COMMANDS RUN: None (I only read files with Read, Grep and Glob)

TEST RESULTS:
- I read `/Users/abdulswork/Desktop/scholarchain/.claude/state/sbt-check-last` myself. It says `exit=0 status=PASSED seq=238 time=2026-11-24T12:07:21Z head=a3f281c`, which matches the spark-engineer report. Suite counts (251 passed, 30 suites) are UNVERIFIED because I did not read `.last-test-run`.
- `docs/agent-runs/phase-06/02-command-output/sbt-check.md` records seq=215 at 11:24Z. That predates the final code, so it is stale evidence and should be replaced with the seq=238 result.
- The ER `_summary.json` matches the reported counts exactly: 30 resolutions, researcher 18 accepted and 3 unresolved, work 9 accepted, 0 adjudicator calls.
- The final sample run did NOT complete in the evidence. `02-command-output/final-sample-run.txt` stops mid-job (ResultStage 729 at 06:20:16 local, about 12 minutes after it started at 06:08, and still growing while I read it). There is no `runId=` line, and `modules/spark/target/sample-run-final/_run-manifest.json` does not exist. So there are no sample-run counts, stage metrics or distributions yet.

VALIDATION RESULTS

Verdict: CHANGES-REQUESTED

Verified clean:
- **Ownership:** every new path is under `modules/spark/**` (spark-engineer) or `modules/entity-resolution/**` (entity-resolution-engineer). The git status snapshot shows no modified tracked files, so no gold sets, thresholds or policies changed.
- **Module boundaries:** spark imports only `scholarchain.core`, `scholarchain.er.*` and Spark. Nothing imports hadoop, storage, rag or services.
- **No full-graph driver collection:** main code contains only `.collect()` of distinct years (`CollaborationJob.scala:293-300`), `.head()` of one aggregate row (`GraphAlgorithms.scala:57`), and `count()` calls.
- **Algorithms read and hand-checked:**
  - Pair canonicalization uses `least`/`greatest`, which matches the core `CanonicalPair` String order for ASCII IDs.
  - Weight is `countDistinct(workId)`. Self-pairs are rejected with a reason code.
  - C_r is the degree of the aggregated edge table.
  - Connected components (min-label), LPA (weighted, self-vote, smallest-label tie-break), k-core peeling and bounded BFS (lexicographically smallest shortest path, never all-pairs) are correct.
  - Path-length sampling uses `xxhash64(id, seed)`; the seed is recorded per row and in the manifest.
  - Participation coefficient, cross-community degree and adjacent foreign communities are defined, with their limits stated in both the code and the README.
- **Hand-checkable tests exist for each of these:**
  - GraphAlgorithmsSuite: connected components, LPA, bridges, two k-core graphs, BFS.
  - CollaborationPipelineSuite: P/C/T/A/M/W, edges, rejections.
  - AnalyticsSuite: hops, path length, community summary, deltas.
  - CollaborationJobSuite: end to end.
- **Time windows** appear as `windowStart`/`windowEnd` columns, a `windows` table with an `inclusionRule`, and the manifest.
- **The README** documents partitioning, shuffle boundaries, checkpointing and the driver-collection policy.
- **ER entrypoint:** `ReviewQueue.config` uses `AdjudicationConfig.Disabled`, the adjudicator is `None` and the cache is empty, so no LLM calls are made. Output is deterministic and tested for byte identity. Missing members are kept with a reason code.

Findings, by severity:

1. **MAJOR. Output cannot be written to S3, so the EMR gate cannot pass as written.**
   - `CollaborationJob.scala:530-541` and `618-620` write `_plans`, `_schema.json`, `_run-manifest.json`, `_stage-metrics.json` and `_load-manifests` with `java.nio.Files` through `localPath` (`:626`).
   - `readSmall` (`:566`) and `contentHash` (`:728-742`) also read local files.
   - `Paths.get(URI.create("s3://..."))` throws FileSystemNotFoundException, so `--out s3://…` fails after the Parquet writes, and `--hadoop s3://…` fails at the manifest read.
   - Fix: use the Hadoop FileSystem API.

2. **MAJOR. Invalid IDs produce coauthor edges with null `edgeId` and no rejection record.**
   - `Support.scala:40-41` says an invalid ORCID checksum "yields a null edge ID and a rejection".
   - In practice, `Authorship.scala:47,54` checks only the regex shape, and `Coauthorship.scala:51-80` never filters or rejects rows with a null `edgeId`.
   - Those rows go into `coauthor_edges` and the Neptune load manifest (`idColumn edgeId`, `CollaborationJob.scala:674`).
   - Fix: add a `invalid_edge_id` rejection and a test for it.

3. **MAJOR. Per-row provenance does not carry the run ID or stage/version.**
   - `Support.StageName` and `Support.StageVersion` (`Support.scala:14-15`) are defined but never used.
   - No output table has `runId`, `stage` or `stageVersion` columns. Metrics, components, communities, bridges and summaries link to their source only through the sibling `_run-manifest.json` and the load manifests.
   - That link is lost once rows are loaded into DynamoDB or Neptune unless the loaders stamp it.
   - Fix: add the columns, or record an explicit contract that storage must propagate the load-manifest `runId`.

4. **MINOR. The run ID is not tied to the input content.**
   - `CollaborationJob.scala:566-568` falls back to `hadoop:unknown`.
   - `cfg.canonical` (`:53-56`) excludes the input paths, so two different Hadoop snapshots without a manifest get the same run ID. This happens in CollaborationJobSuite.
   - The ER input is content-hashed (`:569`); the Hadoop input should be too.

5. **MINOR. The rejected table is inflated per window.**
   - `Coauthorship.scala:35` rejects every out-of-year pair as `outside_window_or_missing_year` in every yearly window, and unresolved endpoints repeat once per window. `CollaborationJob.scala:472-491` unions all of them.
   - As a result, "rejected integrity violations" mixes real violations with window filtering, and the count grows with years × pairs.

6. **MINOR. Iteration-cap hits are not flagged.**
   - Connected components (`GraphAlgorithms.scala:20,25`, maxIter 100) and LPA stop silently at the cap. The manifest records iteration counts but has no `converged` flag or invariant, so a non-converged result on a long chain is not marked.

7. **MINOR. The determinism test is weak.**
   - `CollaborationJobSuite.scala:223-226` compares only the run ID and the row counts, not table content.

8. **MINOR. An undocumented limit on team sizes.**
   - `ResearcherStats.scala:33` computes team size only from canonical, resolved authors, so unresolved mentions lower T_r, A_r and M_r.
   - Only the giant-team limit is documented (`:18-19`, README:99-100).

9. **MINOR. Path pairs are not benchmark queries.**
   - `CollaborationJob.scala:316-321` selects the first N researcher IDs and all pairs among them. There is no input for benchmark query pairs, and the prompt asks for "path evidence for benchmark queries".

10. **MINOR. Researcher-profile sources ignore the window.**
    - `Analytics.scala:216` takes the `researcher_profile` sourceIds from `authored` without filtering to the window. With the default 1900-2100 full window this has no effect; with a narrower `--start`/`--end` it would cite works outside the window.

11. **MINOR. Venue and Topic node IDs are raw text, not core identifiers.**
    - `CollaborationJob.scala:374-405` uses the `venueId` free text (for example "Journal of Fictional Examples") and the topic strings directly as node IDs. These are not core stable identifiers (architecture invariant 1), and IDs could collide across labels in Neptune.

12. **NIT. ER input hashing does not hash the file bytes.**
    - `SampleResolve.scala:72-73` decodes each file as ISO-8859-1 and hashes the resulting String, so it is not "SHA-256 of every input part file" as reported. It is deterministic, but the description is inaccurate.
    - `Files.list` streams at `:52` and `:64` are never closed.

13. **NIT. Sample-run performance risk.**
    - The local sample run took more than 12 minutes, including a stall of about 3 minutes. Every window reruns connected components, LPA and k-core, with many `count()` jobs, and the plans are deep. This conflicts with the five-minute budget and is a scaling risk on EMR.

Gate items not met (gaps, separate from the defects above):
- Betweenness or approximate betweenness is not implemented. The local bridge measures are defined with their limits, so that gate line is met, but the stated limitation stands.
- There are no Institution nodes: core has no institution ID, so only a mention-level `affiliations` table exists. This needs domain-engineer.
- Abstracts (WorkDetailV1) are not read, and Topic nodes are probably 0 on the sample (UNVERIFIED).
- The final local sample run is incomplete, so graph, component and community counts, metric distributions, path-test results, stage DAGs, partition counts and shuffle metrics from real data are all missing.
- The EMR Spark run has not been done; it needs human approval through /run-pipeline and is blocked by finding 1.
- The code-review APPROVE gate is not met.

ASSUMPTIONS:
- The orchestrator supplied no `git diff`. I took the changed-path list from the session's git status snapshot.
- I treated the growing final-sample-run log as an in-progress run, not a crash.

RISKS:
- EMR will fail on S3 output (finding 1).
- Null edge IDs reach graph loading (finding 2).
- Provenance is lost at load time (finding 3).
- Sample-run duration (finding 13).

MANUAL ACTION REQUIRED:
- The human decides whether Institution nodes and betweenness are required for this phase.
- Replace `02-command-output/sbt-check.md` with the seq=238 result.

BLOCKED-ON OWNER: None
BLOCKED-ON EVIDENCE: The completed final sample run output (`modules/spark/target/sample-run-final/_run-manifest.json`, `_stage-metrics.json`) is needed before any APPROVE on the sample-run gate items.

NEXT GATE:
1. spark-engineer fixes findings 1-3, and preferably 4-7, with tests.
2. A fresh `.claude/hooks/run-sbt-check.sh` run.
3. The orchestrator completes and records the final sample run.
4. Re-review.
5. The human approves the EMR run.

---

Orchestrator note: per the reviewer, `02-command-output/sbt-check-final.md`
records the seq=238 result. `sbt-check.md` is kept unchanged (append-only rule)
and is superseded by it.
