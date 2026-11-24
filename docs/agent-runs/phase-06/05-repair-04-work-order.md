# Phase 6 repair 04 — work order (spark-engineer)

Date: 2026-11-24. Routed by: orchestrator.
Review being repaired: `05-repair-03-review-findings.md` (CHANGES-REQUESTED).

## Human prompt (verbatim)
> Fix only what's blocking Phase 6 approval. Do it as fast as possible. Run just the tests for those fixes and get them reviewed. Use the saved Spark results and ask me before running EMR.

## Scope: the single MAJOR finding (review finding 1 = original finding 10)
Add a test in `modules/spark/src/test/**` that fails without the window filter
at `Analytics.scala:218` and passes with it: a researcher with one work
inside a narrow window and one work outside it; assert the outside workId is
absent from that researcher's `researcher_profile` sourceIds and the inside one
is present. No production change unless the test exposes a defect.

Not in scope (minor/nit, not blocking): converged=false test, cluster
checkpoint fail-fast, non-coauthor edge IDs, docs nits, finding 12 (ER).

## Commands
Run only the targeted test (`sbt "sparkAnalytics/testOnly <Suite> -- *<test name>*"`).
Do not re-run the sample job; the saved results in
`modules/spark/target/sample-run-final` stand. The project Stop hook still
requires `.claude/hooks/run-sbt-check.sh` after a source change; comply if it
refuses your stop.
No AWS/EMR, no commit/push. Write only under `modules/spark/**`.
