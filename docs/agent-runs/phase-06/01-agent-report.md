# Phase 6 — spark-engineer final report (verbatim)

STATUS: COMPLETE. This covers the first slice (work-order priorities 1-3). Priority 4 and several gate items are not done; they are listed below.
OWNER: spark-engineer
WORK ORDER: /Users/abdulswork/Desktop/scholarchain/docs/agent-runs/phase-06/00-work-order.md

FILES CREATED (all under modules/spark/**):
- /Users/abdulswork/Desktop/scholarchain/modules/spark/src/main/scala/scholarchain/spark/Support.scala: checkpoint helper (reliable checkpoint when a checkpoint dir is set, else localCheckpoint), a UDF wrapping core `CoauthorEdgeId.derive` via `CanonicalPair.of`, the ResearcherId shape check, and edge helpers.
- /Users/abdulswork/Desktop/scholarchain/modules/spark/src/main/scala/scholarchain/spark/Authorship.scala: builds canonical AUTHORED edges from mentions plus ER links. Only outcome="match" (the core MatchOutcome.Match wire value) is accepted. Unresolved mentions are kept with reasonCode `unresolved_mention`. Violations are kept with reason codes `malformed_researcher_id`, `dangling_researcher` and `dangling_work`. Edges are aggregated per (researcher, work) and keep sorted mentionIds, decisionIds and sourceRecords.
- /Users/abdulswork/Desktop/scholarchain/modules/spark/src/main/scala/scholarchain/spark/Coauthorship.scala: maps flattened PairCandidateV1 rows to canonical researchers and canonicalizes order with least/greatest (a<b). It rejects `unresolved_endpoint`, `self_pair_after_resolution` and `outside_window_or_missing_year`. Output columns: jointPublicationCount, first/lastCollaborationYear, supportingWorkIds, sourceRecords, windowStart/windowEnd, policyVersion, and a core CoauthorEdgeId.
- /Users/abdulswork/Desktop/scholarchain/modules/spark/src/main/scala/scholarchain/spark/ResearcherStats.scala: P_r, C_r, T_r, A_r, M_r, W_r and maxTeamWorkIds, each in its own column with explicit window columns. Documented limitation: C_r and W_r come from pair candidates, which Hadoop does not emit for giant teams.
- /Users/abdulswork/Desktop/scholarchain/modules/spark/src/main/scala/scholarchain/spark/GraphAlgorithms.scala:
  - connected components by min-label propagation, with componentSize and a summary (component count, largest size and fraction, singletons);
  - synchronous weighted label propagation (self-vote of weight 1, tie goes to the smallest label, maxIter 20);
  - cross-community edges;
  - bridge measures: degree, crossCommunityDegree, adjacentForeignCommunities, and the Guimera-Amaral participation coefficient, with limitations documented (local only, depends on LPA, not betweenness);
  - k-core by iterative peeling;
  - bounded multi-source BFS for selected pairs only, keeping the lexicographically smallest shortest path, with status found / not_found_within_bound and a maxDepth column.
  Every iteration is checkpointed. Only change counts and summary scalars reach the driver; no node or edge table is collected. Nothing is randomized, so no seed is needed.
- /Users/abdulswork/Desktop/scholarchain/modules/spark/src/test/scala/scholarchain/spark/SparkSuite.scala: shared local[2] SparkSession with a checkpoint dir.
- /Users/abdulswork/Desktop/scholarchain/modules/spark/src/test/scala/scholarchain/spark/GraphAlgorithmsSuite.scala: 6 tests.
- /Users/abdulswork/Desktop/scholarchain/modules/spark/src/test/scala/scholarchain/spark/CollaborationPipelineSuite.scala: 5 tests.
FILES MODIFIED: None

COMMANDS RUN:
- `sbt -batch "sparkAnalytics/test"`
- `.claude/hooks/run-sbt-check.sh`: first run FAILED on a scalafmt check of GraphAlgorithms.scala.
- `sbt -batch "sparkAnalytics/scalafmtAll"`
- `.claude/hooks/run-sbt-check.sh`: second run PASSED.

TEST RESULTS:
- sparkAnalytics: Passed 11, Failed 0 (GraphAlgorithmsSuite 6/6, CollaborationPipelineSuite 5/5).
- Hand-checked fixtures:
  - Two triangles joined by c-d, plus pair g-h and isolated node i:
    - Connected components: {a..f}=a, {g,h}=g, {i}=i; 3 components; largest fraction 6/9; 1 singleton.
    - LPA: {a,b,c}=a, {d,e,f}=d, {g,h}=g; deterministic across two runs; the only cross-community edge among a-f is c-d.
    - Participation coefficient: c and d = 4/9, a and i = 0.
    - Bounded BFS: a->f gives [a,c,d,f] at distance 3; b->e gives [b,c,d,e]; a->h is not_found_within_bound; with maxDepth 2 only a->b is found.
  - K4 plus a pendant path plus an isolated node gives coreness 3/3/3/3/1/1/0. Triangle plus a pendant gives 2/2/2/1.
  - Pipeline fixture:
    - AUTHORED: 7 edges; violations m1d dangling_researcher and m4a dangling_work; unresolved m2d.
    - Mention count reconciles: 8 authored + 1 unresolved + 2 violations = 11 input mentions.
    - Coauthor edges: R1-R2 (2 works, 2020-2021, [W1,W2]), R1-R3 (1) and R2-R3 (1).
    - Pair rejections: unresolved_endpoint 6, self_pair_after_resolution 1, outside_window_or_missing_year 1. 5 accepted + 8 rejected = 13 input pairs.
    - Edge ID matches core CoauthorEdgeId.derive. No duplicate edges, a<b holds, and every endpoint exists.
    - Stats: R1 and R2 = (P2, C2, T3, A1.5, M2, W3, [W1]); R3 = (P1, C2, T2, A2.0, M2, W2, [W1]).
    - Connected components on the built graph: 2 components, 1 singleton, largest fraction 0.75.

VALIDATION RESULTS: `.claude/hooks/run-sbt-check.sh` gave "run-sbt-check: sbt check PASSED; result recorded at .claude/state/sbt-check-last". The state file reads `exit=0 status=PASSED seq=215 time=2026-11-24T11:24:05Z head=a3f281c`, and markTestRun wrote `result=PASSED projects=9 suites=27 passed=244 failed=0 skipped=0`. The only local run is on in-test fixtures. No run on committed dataset samples was done, so there are no sample output counts.

ASSUMPTIONS:
- The input DataFrame column names are as documented in the Scaladoc. These are flattened forms of core AuthorMention, PairCandidateV1 and the ER link/MatchDecision records. The ER link table (mentionId, researcherId, decisionId, outcome) is my assumption; I found no committed ER output that maps mentions to researchers.
- Pairs are windowed by the pair's year; stats are windowed by the work's year.
- AUTHORED edges are de-duplicated per (researcher, work) using the minimum position.
- The ResearcherId regex mirrors the core shapes; the ORCID checksum is enforced by core only at edge-ID derivation, where a null edge ID results.

RISKS:
- Synchronous LPA can still oscillate on some structures. It is capped by maxIter, and the iteration count is returned but not yet persisted.
- k-core does O(maxCore × peel rounds) Spark jobs, which may be slow on a large graph.
- BFS state grows with the sources' maxDepth neighbourhoods; on hub-heavy graphs maxDepth must stay small.
- C_r and W_r undercount for giant-team works; this is documented.

REMAINING / NOT DONE (precise):
1. No job entrypoint or main class that reads Hadoop output files (JSONL/Parquet via core contracts) and wires the stages. No run manifest or RunId recorded per output row (provenance is currently sourceRecords, mentionIds and decisionIds only).
2. No Topic, Institution or Venue tables, no Work node table export, and no GraphNode/GraphEdge/EvidenceItem conversion.
3. Path evidence does not yet attach per-hop supportingWorkIds or edgeIds. There is no sampled average path length or effective-diameter estimate.
4. No community summary table (sizes per community as a table), and LPA iteration counts and parameters are not persisted.
5. Temporal analysis (multi-window or yearly deltas) is not done.
6. Semantic summaries (researcher, community, path, paper/topic) are not done.
7. No partitioned Parquet export and no load manifests for Neptune, DynamoDB, S3 Vectors and S3.
8. Partition, shuffle and stage-DAG documentation exists only as Scaladoc notes. No recorded stage DAGs or shuffle metrics, and no integration run on committed samples (datasets/samples).
9. No EMR run (not requested; it needs human approval).
10. Code review has not been done.

MANUAL ACTION REQUIRED: The human reviews and commits; nothing was committed or pushed. If and when wanted, the human approves the EMR run by invoking /run-pipeline.
BLOCKED-ON OWNER: None
BLOCKED-ON EVIDENCE: None
NEXT GATE: code-reviewer review of the modules/spark diff, then a follow-up spark-engineer work order for remaining items 1-8.
