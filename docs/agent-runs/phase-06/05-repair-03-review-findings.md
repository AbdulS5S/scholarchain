# Phase 6 repair 03 — code-reviewer re-review (verbatim)

Verdict: **CHANGES-REQUESTED**

---

STATUS: COMPLETE
OWNER: code-reviewer
WORK ORDER: Re-review of Phase 6 after repair 03 (/Users/abdulswork/Desktop/scholarchain/docs/agent-runs/phase-06/05-repair-03-work-order.md, which repairs 03-review-findings.md findings 1-13)
FILES CREATED: None
FILES MODIFIED: None
COMMANDS RUN: None (I only used Read, Grep and Glob)

TEST RESULTS (read directly, not taken from the reports)
- `/Users/abdulswork/Desktop/scholarchain/.claude/state/sbt-check-last` reads `exit=0 status=PASSED seq=271 time=2026-11-24T13:37:43Z head=a3f281c source=run-sbt-check.sh`.
- `/Users/abdulswork/Desktop/scholarchain/.claude/.last-test-run` reads `result=PASSED projects=9 suites=31 passed=258 failed=0 skipped=0`, run_id 2b0a1d73-…, at 13:37:42Z.
- These match the spark-engineer report.
- UNVERIFIED: whether any source changed after seq=271. I have no mtimes or diff; the Stop hook is the control here.
- Sample run: `/Users/abdulswork/Desktop/scholarchain/modules/spark/target/sample-run-final/_run-manifest.json` exists. Its counts match the reported table exactly (nodes 13, authored 12, coauthor_edges 4, rejected 0, window_filter_counts 0, institutions/affiliated_with 0, converged=1 for CC and LPA in both windows, every invariant 0).
- `_stage-metrics.json` matches the report: stagesObserved 596, tasks 790, shuffle read 127409 B / 1410 records, shuffle write 114548 B / 1256 records.
- The 73 s runtime is UNVERIFIED. No raw log for that run is filed under docs/agent-runs/phase-06/02-command-output/.

VALIDATION RESULTS

Verdict: CHANGES-REQUESTED. One narrow test gap (finding 10). Everything else is fixed or acceptable.

Checks that came back clean:
- **Ownership:** changed paths are `modules/spark/**` (spark-engineer) and `modules/core/.../Ids.scala` plus `LabelIdContractSuite.scala` (domain-engineer). The ER files are untouched since repair 02. Nothing is outside those territories, and no build or ledger files changed.
- **Module DAG:** no spark import of hadoop, storage, rag, services or the AWS SDK.
- **No full-graph driver collection:** main code has only the distinct-years `.collect()` (`CollaborationJob.scala:302`), the one-row `.head()` (`GraphAlgorithms.scala:59`) and `count()` calls. `Analytics.scala:164` is a Scala Seq `take`, not a Spark action.
- **Core IDs** (`Ids.scala:243-330`):
  - Purely additive at the end of the file, reusing the existing `IdSupport.hashed`/`codec`. Prefixes `institution:`, `venue:`, `topic:` are distinct from each other and from the existing prefixes (work, researcher, coedge, chunk, profile, evidence, gedge, run, cand, mention).
  - Authoritative IDs are preferred when valid: ROR, ISSN with mod-11 checksum, and external topic IDs (namespace `sc` refused).
  - `LabelIdContractSuite.scala:7-80` covers determinism, normalization, prefix separation, cross-label parse rejection, authoritative preference with fallback, and JSON round-trip.
  - I checked by hand that 2434-561X has a valid check digit.
  - "Existing types byte-identical" is UNVERIFIED (no diff supplied), but StableIdContractSuite's golden tests pass in seq=271.

Findings 1-13 (all cites verified):
1. FIXED. `Fs.writeText`/`readText`/`contentHash` (`Support.scala:103-150`) use the Hadoop FileSystem API, and every side file and input hash goes through them (`CollaborationJob.scala:595-607, 623, 626, 706-712, 812`). Test: the out dir is a `file:` URI (`CollaborationJobSuite.scala:163`).
2. FIXED. `invalid_edge_id` rejection (`Coauthorship.scala:37-48`). Test: `CollaborationPipelineSuite.scala:228-251`. The `invariant.nullEdgeIds` invariant is at `CollaborationJob.scala:650`.
3. FIXED. `runId`/`stage`/`stageVersion` are stamped on every table (`CollaborationJob.scala:617-621`). Test: `CollaborationJobSuite.scala:241-249`.
4. FIXED. The Hadoop content hash is in the snapshot IDs (`CollaborationJob.scala:599-607`). Test: a changed title gives a different run ID (`CollaborationJobSuite.scala:277-287`).
5. FIXED. `rejected` is taken once from the full window, excluding window filtering (`CollaborationJob.scala:520-541`), and the new `window_filter_counts` table is at `:543-549`. Test: exact counts rejected=3 and window_filter_counts=5 (`CollaborationJobSuite.scala:178,192`).
6. FIXED. `converged` flags (`GraphAlgorithms.scala:45,130`), manifest keys and `invariant.notConverged` (`CollaborationJob.scala:642-645`). Tests: `CollaborationJobSuite.scala:266-267` and `GraphAlgorithmsSuite.scala:137-152`.
7. FIXED. Sorted-row content comparison on every table (`CollaborationJobSuite.scala:268-275`).
8. FIXED (docs only). `ResearcherStats.scala:20` and README:136.
9. FIXED. `--path-pairs` CSV with a documented fallback (`CollaborationJob.scala:320-336, 690-692`). Test: a 2-pair file gives path_evidence=2.
10. CODE FIXED, TEST MISSING. The filter is at `Analytics.scala:218`. The only test window is 2020-2021, and both fixture works fall inside it, so nothing exercises the filter. The `size(sourceIds) > 0` check (`CollaborationJobSuite.scala:217-221`) would also pass without the change. The report's claim that all findings are fixed "with tests" is wrong for this one.
11. FIXED. The `NodeIds` UDFs call core `derive` and drop blank names (`Support.scala:68-100`, `CollaborationJob.scala:368-379`). Test: `CollaborationJobSuite.scala:251-261`.
12. STILL OPEN, CORRECTLY ROUTED. `SampleResolve.scala:52,64` still leave `Files.list` streams open, and `:72-73` still hashes ISO-8859-1 strings. Spark did not edit the file and reported BLOCKED-ON entity-resolution-engineer.
13. FIXED. Cause: Spark 3.5 `Dataset.checkpoint` recomputes statistics and constraints. Fix: RDD-level checkpoint (`Support.scala:20-30`) plus `constraintPropagation` turned off (`CollaborationJob.scala:241`). The sample run completed, confirmed by the manifest. The runtime figure is UNVERIFIED, as noted above.

RDD checkpoint and LPA self-vote:
- `Support.checkpoint` is correct. `df.rdd` is the Dataset's lazy val, so the checkpointed RDD is the parent of `createDataFrame(rdd, schema)` and the lineage is truncated. Results are unchanged, because the tests' hand-checked values pass unchanged.
- The self-vote change only affects weighted graphs. The new self-vote weight is the node's heaviest incident edge, defaulting to 1 (`GraphAlgorithms.scala:91-104`). Every existing fixture has weight 1 (GraphAlgorithmsSuite twoTriangles has no weight column, and the job fixture has one work per pair), so the self-vote stays at 1.0 and results are unchanged. The hand-traced a/d/g/i communities at `GraphAlgorithmsSuite.scala:54-58` still pass.
- The fix is also correct for the two-node case: the tie goes to the smaller label, so the pair converges.

Institution / AFFILIATED_WITH:
- `CollaborationJob.scala:447-470`: InstitutionId comes from `affiliationRaw`, with sourceMentionIds and workIds.
- Both tables are in the Neptune manifest (`:772-779`) and the S3 manifest (`:810`).
- Exact fixture counts are asserted: institutions=1, affiliated_with=2, affiliations=3, and sourceMentionIds = [alice#0, bob#1] (`CollaborationJobSuite.scala:176-177, 260-265`).
- Both tables are 0 rows on the sample (no `affiliationRaw` data), as reported.

Findings, ranked:
1. MAJOR: finding 10 has no test that fails without the change (CLAUDE.md feature-test rule). Fix: add a unit or job test where a researcher authored a work outside a narrower window and assert that its workId is absent from `researcher_profile` sourceIds. File: `modules/spark/src/test/**`, owner spark-engineer.
2. MINOR: the `converged=false` path is never tested. Run CC or LPA with maxIter=1 on a chain and assert `converged == false` and `invariant.notConverged > 0`.
3. MINOR: on clusters, local checkpointing is the silent default. `Support.checkpoint` falls back to `localCheckpoint` when `--checkpoint` is unset (`Support.scala:26-28`, `CollaborationJob.scala:844`), but the README:62-63 says reliable checkpointing is "required on clusters". On EMR with dynamic allocation, local checkpoint blocks can be lost. Fail fast when not `--local` and there is no checkpoint dir. Reliable checkpointing also recomputes each RDD once more per iteration, because it is not persisted before `count()`.
4. MINOR (new observation): AFFILIATED_WITH, AUTHORED and work_edges have no stable edge ID (no `idColumn`), even though core `GraphEdgeId` exists (`Ids.scala:183-206`). This is not a regression, but it matters for Neptune `~id` and is a storage-contract decision.
5. NIT: `window_filter_counts` also counts `unresolved_endpoint` per window, not just window filtering. The fixture's 5 rows include unresolved rows, so the README:36 phrase "pairs excluded by window filtering (not violations)" is inaccurate.
6. NIT: stale docs. `CollaborationJob.scala:32` still says `rejected` is partitioned by `stage`; the README checkpoint section (:60-64) does not describe the RDD-level checkpoint or the constraint-propagation setting; the README usage line (:10) omits `--path-pairs`.
7. NIT: `NodeIds.venueIdUdf` always calls `derive(None, …)`, so an ISSN-shaped venueId is never promoted to `venue:issn:`. Institutions are built only from mentions that have a researcher link (inner join at `:455`), while `affiliations` keeps every mention.
8. NIT: `run` sets `spark.sql.constraintPropagation.enabled=false` on the caller's session and never restores it.

Open gate items (separate from the findings above):
- Finding 12: BLOCKED-ON entity-resolution-engineer.
- Betweenness is not implemented; this needs a human decision.
- Topic nodes are 0 and Institution/AFFILIATED_WITH are 0 on the sample (no data). Abstracts are still not read.
- Per-column metric distributions for the sample are missing (no Parquet reader available).
- The raw log of the 73 s final sample run is not filed in 02-command-output, so the runtime figure is unevidenced.
- The EMR Spark run is not done; it needs human approval through /run-pipeline.
- Code-review APPROVE is pending the MAJOR finding above.

ASSUMPTIONS: No git diff was supplied. The changed-path list comes from the session git-status snapshot. I took the pre-change self-vote weight to be 1, as the old manifest and prior review described.
RISKS: Local checkpoint loss on EMR (finding 3); edge `~id` for non-coauthor edges at Neptune load (finding 4).
MANUAL ACTION REQUIRED: The orchestrator should file the final sample-run log. The human decides on betweenness.
BLOCKED-ON OWNER: None for this review. Finding 12 belongs to entity-resolution-engineer.
BLOCKED-ON EVIDENCE: None needed for this verdict. The runtime claim stays UNVERIFIED until the log is filed.
NEXT GATE:
1. spark-engineer adds the finding-10 test, and preferably the finding-2 test and the finding-3 fail-fast.
2. A fresh `.claude/hooks/run-sbt-check.sh` run.
3. Focused re-review.
4. entity-resolution-engineer repairs finding 12.
5. The human approves the EMR run.
