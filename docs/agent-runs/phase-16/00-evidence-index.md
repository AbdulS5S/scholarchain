# Phase 16 evidence index: evaluation (PARTIAL)

**Status: PARTIAL.** Assembled by the orchestrator on 2026-11-30 at HEAD `8488243` from saved
evidence only. No new runs, AWS calls, or sbt runs were made for this note. Nothing here is a
human decision; the Phase 16 human decision goes in `human-decision.md`, which only the human
writes and which does not exist yet.

The full evaluation is [`docs/evaluation.md`](../../evaluation.md). Every figure below was
re-checked against its saved source by `experiment-engineer` in WO-16-01
([work order](01-work-order.md), [report](02-agent-report.md)): 17 checks, 17 MATCH, 0 MISMATCH,
0 NOT FOUND.

## What worked (saved evidence)

| Area | Result | Source |
|---|---|---|
| Build and tests | `sbt check` PASSED: 9 projects, 70 suites, 631 passed, 0 failed, 0 skipped (seq 607, at `2c8e73b`; no build source changed between `2c8e73b` and `8488243`) | [sbt-check-seq607.txt](../phase-17/02-command-output/sbt-check-seq607.txt) lines 3-12 |
| Entity matching | Gold-set regression on 200 human-labeled pairs from the synthetic samples: precision, recall, and F1 each 1.0000 for researchers and works; coverage 0.4625 (researchers, 43 pairs unresolved) and 0.9600 (works) | [er-eval-after-repair09.txt](../phase-11/02-command-output/er-eval-after-repair09.txt) lines 9, 11, 26 |
| Graph | Known-case tests for degree, shortest paths, connected components, k-core, and bridges pass. Label propagation is checked only on an empty graph and on isolated nodes | [GraphKnownCasesSuite.scala](../../../tests/src/test/scala/scholarchain/tests/spark/GraphKnownCasesSuite.scala) |
| Retrieval (local) | Local test embedding model, 8-query smoke: `hits@3=8/8 top1=6/8 mrr=0.8750` | [sbt-check-wo01-rag.txt](../phase-08/02-command-output/sbt-check-wo01-rag.txt) lines 98 and 124 |
| Local API | Older Phase 10 run (seq 439, 2026-11-26, at `4ad2dd3`): `ApiSuite` passed 16 of 16 tests, including the evidence-backed answer test T1. This count is from that run, not from HEAD. Unsupported claims are marked UNSUPPORTED | [sbt-check-wo00-service.txt](../phase-10/02-command-output/sbt-check-wo00-service.txt) line 280; [Phase 9 summary](../phase-09/22-phase-summary-final.md) lines 6 and 32 |
| AWS results (real publication data) | Experiment A, filed under Phase 15, is the only run on real publication data: the first 100,000 records of the dblp release of 2026-11-01 (52,528,217 bytes). Hadoop completed in 522.17 s (100,000 read, 69,369 accepted, 30,631 rejected); Spark was CANCELLED; the run FAILED | [Phase 15 evidence index](../phase-15/00-evidence-index.md), [dataset manifest](../../../datasets/dataset-manifest.yaml), [RESULTS.md](../../../experiments/results/derived/exp-a-hadoop-spark-baseline/20261130T222147Z-exp-a-dblp-1-2c8e73b56ea8/RESULTS.md) |

Caveats: the entity-matching, graph, retrieval, and local API figures come from synthetic
samples and local fixtures. Real publication data (dblp) was used only in Experiment A. The `HASH_MISMATCH` rejection and the T1 test name are recorded only in
agent reports, not in raw command output.

## Not done yet

- **Full retrieval comparison:** no graph-only vs vector-only vs fused retrieval measurement is
  saved.
- **Live AWS API:** no answer was ever served over HTTP on AWS. The latest smoke run had 0
  healthy targets and skipped the API query
  ([smoke record](../../../releases/deployments/dev-2c8e73b-001-smoke.json)).
- **Live vector tests:** nothing was written to or queried from S3 Vectors on AWS. Only the
  bucket and indexes are confirmed to exist.
- **Scale-in:** not observed. Every Experiment A instance ended at cluster termination.
- **Also open:** load tests (`load-tests/results/raw/` is empty), Spark completion on real
  data, and answer-quality ratings. The full list is under
  [Pending](../../evaluation.md#pending).

## Gaps in this folder

1. No `human-decision.md` (human only).
2. No `code-reviewer` findings for this phase.
