# WO-16-01 final report (experiment-engineer), copied verbatim by the orchestrator

STATUS: COMPLETE (read-only verification. Every requested figure matches. Three caveats are noted below the table.)
OWNER: experiment-engineer
WORK ORDER: WO-16-01 (read-only check of the docs/evaluation.md figures against saved evidence). HEAD 8488243.

## Checks

| # | Claim in docs/evaluation.md | Verdict | Quoted evidence (path:line) |
|---|---|---|---|
| 1a | ER precision/recall/F1 are 1.0000 for researchers, coverage 0.4625 (evaluation.md:24) | MATCH | docs/agent-runs/phase-11/02-command-output/er-eval-after-repair09.txt:11 `[researcher] overall tp=25 fp=0 fn=0 tn=12 unresolved_match=0 unresolved_non_match=43 unsure=8 precision=1.0000 recall=1.0000 f1=1.0000 coverage=0.4625 unresolved_rate=0.5375`. The same line is at docs/agent-runs/phase-11/18-repair-09-er-agent-report.md:44 |
| 1b | ER P/R/F1 are 1.0000 for works, coverage 0.9600 | MATCH | er-eval-after-repair09.txt:26 `[work] overall tp=12 fp=0 fn=0 tn=36 unresolved_match=0 unresolved_non_match=2 unsure=1 precision=1.0000 recall=1.0000 f1=1.0000 coverage=0.9600 unresolved_rate=0.0400`. The same line is at 18-repair-09-er-agent-report.md:49 |
| 1c | 200 human-labeled gold pairs | MATCH | er-eval-after-repair09.txt:9 `eval: labeled=200 unlabeled=0 label_errors=0`. docs/agent-runs/phase-05/07-gold-eval-report.md:3 `Human instruction: "I checked all 200 labels in gold-v2-200-draft.jsonl. ..."` and :5 `reviewer "Abdul Samad", reviewed_at "2026-11-24" on all 200 lines` |
| 1d | Identical before and after the normalization change | MATCH | 18-repair-09-er-agent-report.md:11 `The gold-set evaluation output is identical before and after.` |
| 1e | "43 researcher evaluation pairs were left unresolved" (evaluation.md:175) | MATCH | er-eval-after-repair09.txt:11 `unresolved_non_match=43`. 07-gold-eval-report.md:20 `(0.4625; 43 of their 80 labeled evaluation pairs were left unresolved)` and :64 `43 pairs labeled non_match were left unresolved on the probabilistic path (path coverage 0.1224)` |
| 2 | GraphKnownCasesSuite covers degree, shortest paths, connected components, LPA communities, k-core, bridges (evaluation.md:25) | MATCH, with a caveat on LPA | tests/src/test/scala/scholarchain/tests/spark/GraphKnownCasesSuite.scala, by topic below |
| 3a | `hits@3=8/8 top1=6/8 mrr=0.8750`, model `local-test/hash-bow@v1-seed20261125` (evaluation.md:26) | MATCH | docs/agent-runs/phase-08/06-rag-agent-report.md:101 `smoke-neighbours model=local-test/hash-bow@v1-seed20261125 topK=3` and :111 `smoke-summary hits@3=8/8 top1=6/8 mrr=0.8750`. Raw Phase 8 output: docs/agent-runs/phase-08/02-command-output/sbt-check-wo01-rag.txt:98 and :124, sbt-check-repair01-storage.txt:112 and :122, sbt-check-repair02-rag.txt:90 and :122, all the same two lines |
| 3b | Tampered bytes rejected with HASH_MISMATCH | MATCH (agent report only) | 06-rag-agent-report.md:94 `- Tampered S3 bytes rejected with HASH_MISMATCH.` The string does not appear in any Phase 8 raw command-output file. Those logs show only suite pass totals |
| 4a | The local API fixture test produced an evidence-backed answer (evaluation.md:27) | MATCH | The test is `test("T1 successful synchronous query returns an evidence-backed answer")` at modules/services/src/test/scala/scholarchain/services/ApiSuite.scala:32 (added in Phase 10 commit f07846d, 16 tests). It asserts `status=ANSWERED` and that every claim has evidenceIds. Pass lines in docs/agent-runs/phase-10/02-command-output/sbt-check-wo00-service.txt: :280 `Test run scholarchain.services.ApiSuite finished: 0 failed, 0 ignored, 16 total`, :81 `request method=POST route=/v1/query status=200 ...`, :5 `exit=0 status=PASSED seq=439 time=2026-11-26T07:04:29Z head=4ad2dd3`, :471 `run-sbt-check: sbt check PASSED`. Caveat: munit prints only suite totals, so T1 is not named in the log. Its mapping to ApiSuite comes from docs/agent-runs/phase-10/01-service-agent-report.md:102-103 (`Required tests and where they are (all in ApiSuite): - T1 sync success`) |
| 4b | Unsupported-claim handling was exercised | MATCH | docs/agent-runs/phase-09/22-phase-summary-final.md:6 `A DESCRIPTIVE claim with uncovered or empty subjects is now UNSUPPORTED. Two new tests (R5-1, R5-2) failed before the fix and pass after it.`; :14 `benchmark-verification verified=123 partially_supported=39 unsupported=1 conflicting=0`; :32 `\| Unsupported claims removed, weakened, or labelled \| PASS \|` |
| 5 | `sbt check` PASSED: 9 projects, 70 suites, 631 tests, seq=607 (evaluation.md:23) | MATCH | docs/agent-runs/phase-17/02-command-output/sbt-check-seq607.txt:3 `exit=0 status=PASSED seq=607 time=2026-11-30T18:24:53Z head=2c8e73b source=run-sbt-check.sh`; :7 `result=PASSED`; :8 `projects=9`; :9 `suites=70`; :10 `passed=631`; :11 `failed=0`; :12 `skipped=0` |
| 6a | Hadoop step 522.17 s | MATCH | experiments/results/derived/exp-a-hadoop-spark-baseline/20261130T222147Z-exp-a-dblp-1-2c8e73b56ea8/RESULTS.md:22 `- Hadoop step duration: 522.17 s`; summary.tsv:95 `hadoop.step_duration_s	522.17` |
| 6b | 100,000 read / 69,369 accepted / 30,631 rejected | MATCH | RESULTS.md:20 `- Input records: **100,000**` and :21 `hadoop.dblp-extract: accepted 69,369, rejected 30,631, of which unsupported_record_type 30,631; accounting OK.`; summary.tsv:97-99 `hadoop.jobs.0.INPUT	100000`, `ACCEPTED	69369`, `REJECTED	30631` |
| 6c | Spark CANCELLED | MATCH | RESULTS.md:15 `Step spark-graph (s-0934138Z1O2LBNSL6XY): CANCELLED ... reason: Cluster terminated`; summary.tsv:85 `steps.1.state	CANCELLED` |
| 6d | Maximum 5 instances | MATCH | RESULTS.md:80 `- Maximum instances provisioned: 5.`; summary.tsv:273 `capacity.max_instances_provisioned	5`; capacity-timeline.tsv:10 and :12 reach `instances_provisioned_after` = 5 and `ready_after` = 5 |
| 6e | No scale-in observed | MATCH | RESULTS.md:80 `Scale-in before termination: not observed (every instance ended at termination).`; summary.tsv:274 `capacity.scale_in_before_termination	False`; capacity-timeline.tsv:13-17 show every `ended` event at the same timestamp, `2026-11-30T22:08:08.920Z` |
| 6f | Cost 1.4812 USD, rates UNVERIFIED | MATCH (rounded) | RESULTS.md:126 `Estimated cost: **1.4812 USD** for 6.1715 instance-hours.`; RESULTS.md:115 `Price source: UNVERIFIED: ...`. summary.tsv:530 holds the unrounded value `estimated_cost_usd.value	1.481171`, and :536 `estimated_cost_usd.price_source	UNVERIFIED: ...`. 1.481171 rounds to 1.4812 |

Test titles for check 2 (file line numbers):
- **Degree:** :162 `duplicate and reversed edge rows do not inflate degree, coreness or components`; :210 `distinct versus weighted degree: three joint works with b plus one with c is C=2, W=4`
- **Shortest paths:** :73 `shortest path between disconnected components is not_found_within_bound, never a path`; :93 `path graph a-b-c-d-e: distances, lexicographic tie-free path, depth bound respected`; :117 `diamond a-{b,c}-d: equal-length paths pick the lexicographically smallest sequence`
- **Connected components:** :198 `components are deterministic and independent of edge row order`; also :58 and :162
- **Label-propagation communities:** :40 `empty graph: components, summary, LPA, k-core, bridges and BFS are empty, not errors`; :58 `isolated nodes only: every node is its own component with coreness 0 and P = 0`, which asserts `labelPropagation` membership x->x, y->y, z->z at :66-67
- **K-core:** :129 `k-core: K4 plus pendant plus triangle tail has hand-computed coreness`
- **Bridges:** :177 `bridge measures on two triangles joined by c-d with fixed communities are exact`

## Caveats for the Phase 16 note

1. **LPA coverage is thin.** The suite checks label propagation only on an empty graph and on isolated nodes. The bridge test at :177 uses fixed communities, not LPA output. "Covers label-propagation communities" is true only in that limited sense.
2. **The seq 607 check ran at 2c8e73b, not HEAD 8488243.** `git diff --name-only 2c8e73b 8488243` shows changes only under docs/, experiments/, releases/, reports/ and README.md, with no build source changed. The check therefore still applies to the build source at HEAD. I did not run sbt.
3. **Two items are supported only by agent reports, not by raw logs.** The HASH_MISMATCH claim (3b) and the T1 test name (4a) do not appear in any raw command output.

Experiment A checksums: running `shasum -a 256 -c SHA256SUMS` (read-only) in the derived directory reported OK for every listed file.

## Absences confirmed

I searched experiments/**, load-tests/**, releases/** and docs/agent-runs/**.

- **No graph-only vs vector-only vs fused retrieval comparison.** There are no matches for vector-only, graph-only or fused-retrieval metrics. The only "fusion" hits are ownership descriptions (phase-01) and OpenSearch hybrid-tier notes (phase-12 and phase-07 prompts). Phase 9 reports graph and semantic benchmarks separately (22-phase-summary-final.md:10-12), which is not a three-way comparison.
- **No live AWS API HTTP answer.**
  - releases/deployments/dev-2c8e73b-001-smoke.json:28 `check=api-readyz result=FAIL healthy_targets=0`, :29 `check=api result=SKIPPED reason="needs a reachable endpoint ..."`, :30 `SCHOLARCHAIN_SMOKE_RESULT=FAIL`.
  - The dev-43d14bf-001 smoke test also failed.
  - The only `/v1/query` 200 outside loopback tests is docs/agent-runs/phase-14/10-services-agent-report.md:111, which ran against stub clients (:109 `With stub clients:`).
- **No S3 Vectors write or query on AWS.**
  - Smoke checks show only that the bucket and indexes exist (dev-2c8e73b-001-smoke.json:22-23).
  - phase-14/10-services-agent-report.md:112 says `S3 Vectors is never called`, and :154 says `Semantic retrieval and vector loading are not wired (deferred by decision 02)`.
  - The putVectors/queryVectors mentions are in fake-client tests, reviews and IAM policy text (phases 7, 8, 11, 12).
  - No vector entries appear in releases/pipeline-runs or experiments/results.
- **No observed EMR scale-in.** Every scale-in mention says "not observed" or `False` (RESULTS.md:80 and :140, summary.tsv:274, summary.json:520).
- **No load-test results.** load-tests/ holds only load-tests/results/raw/.gitkeep (0 bytes).

FILES CREATED: None
FILES MODIFIED: None (files written: none; `git status --short` is clean)
COMMANDS RUN: Read-only commands only: git rev-parse, git log, git show, git diff --name-only/--stat, git status, grep, sed -n, cat -n, wc, ls, find, head, and `shasum -a 256 -c SHA256SUMS` in the Experiment A derived directory. No sbt, AWS or network calls.
TEST RESULTS: None (no tests run, as instructed)
VALIDATION RESULTS: 17 claim checks: 17 MATCH, 0 MISMATCH, 0 NOT FOUND, with the caveats above. Experiment A derived SHA256SUMS: OK.
ASSUMPTIONS: Phase 10 log test counts (ApiSuite 16) map to the ApiSuite source committed in f07846d, which also has 16 tests including T1.
RISKS: The LPA coverage claim is weak. HASH_MISMATCH and the T1 test name rest on agent reports, not raw logs.
MANUAL ACTION REQUIRED: None
BLOCKED-ON OWNER: None
BLOCKED-ON EVIDENCE: None
NEXT GATE: The orchestrator writes the PARTIAL Phase 16 note (via documentation-engineer or under docs/agent-runs/**), then human review.
