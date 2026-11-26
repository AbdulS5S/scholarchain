# Phase 11 repairs 13-14 (from `23-final-review-findings.md`; its F1-F5 = G1-G5 here)

Date: 2026-11-26. Routed by: orchestrator. Sequential.

## Repair 13: entity-resolution-engineer (G1 major, G3 minor). Write only under `modules/entity-resolution/**`.
- **G1** `er/batch/SampleResolve.scala:77-78, :98` (scaladoc :31-32) hard-code `candidates-v1/candidates` and
  `blocking-v1/blocks`. Repair 08 moved Hadoop outputs to `candidates-v2/` and `blocking-v2/`
  (`modules/hadoop/.../Pipeline.scala:111` lays out `<stage>-v<version>/<subdir>`; `Model.scala:25-26` now "2").
  Fresh Hadoop output makes SampleResolve throw `missing input directory: <snap>/candidates-v1/candidates`.
  Fix: read the v2 directories through one named constant that documents it must match the Hadoop stage version;
  bump `SampleResolve.StageVersion`; update the manifest input labels; change `SampleResolveSuite.scala:53-54` so a
  v1/v2 drift fails. ER must not depend on the hadoop module (DAG); keep it a documented constant.
- **G3** `NormalizationSuite.scala:57-61`: raw U+00AD / U+200B in source; write them as ASCII Scala `­` / `​`
  escape sequences and prove with `LC_ALL=C grep -nP '[^\x00-\x7F]'` on those lines.
- Do not change gold labels, thresholds or policies. Report gold-eval before/after if anything could affect it.
- Gate: `.claude/hooks/run-sbt-check.sh`, exact status and counts.

## Repair 14: test-engineer (cross-module handoff). Write only under `tests/**`.
- Add a cross-module test that runs the Hadoop local pipeline on the committed sample into a temp dir and then the ER
  `SampleResolve` batch on that output, asserting it completes and every candidate is accounted for. This would
  have caught G1. If the `tests` project lacks the needed classpath (Hadoop is Provided-only in `hadoop`), report
  BLOCKED-ON build-engineer with the exact edge instead of working around it.
- Gate: `.claude/hooks/run-sbt-check.sh`, exact status and counts.

## Not routed (recorded as residual for the human)
- G2 (minor): core `StageRecords.FeatureVersion = "hadoop-features-v1"` unchanged although hadoop `Features.norm` now
  uses V3; mitigated because candidate provenance `stageVersion` is "2". Orchestrator accepts as residual.
- G4 (nit): `ReviewQueue.QueueFeatureVersion` pinned at `er-features-v1` (documented, guarded by tests).
- G5 (nit): CoreEvidence cross-product of refs x runs; no production callers (see R5).
