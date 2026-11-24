# Phase 6 follow-up 02 (section A) — entity-resolution-engineer final report (verbatim)

Orchestrator note: the FAILED `sbt check` below was caused by spark-engineer's
in-progress, not-yet-formatted file in the parallel section B work order. The
final check on the complete tree is recorded separately.

---

I added the batch entrypoint, generated real ResolutionV1 output for the Hadoop sample (30 lines) and added a test. The one `sbt check` I ran FAILED. The cause is outside my module: spark-engineer's in-progress file is not formatted. The entity-resolution module itself passes its format check and its tests.

- STATUS: FAILED. The code and output are done. `sbt check` failed on this file, which spark-engineer is editing in parallel: `modules/spark/src/main/scala/scholarchain/spark/GraphAlgorithms.scala`. The guard text says to report it as FAILED.
- OWNER: entity-resolution-engineer
- WORK ORDER: section A of `/Users/abdulswork/Desktop/scholarchain/docs/agent-runs/phase-06/05-repair-02-work-order.md`. This is a code change only: no gold-set labels, thresholds or policy versions changed.
- FILES CREATED:
  - `/Users/abdulswork/Desktop/scholarchain/modules/entity-resolution/src/main/scala/scholarchain/er/batch/SampleResolve.scala`
    - Stage `er.sample-resolve`, version `er-sample-resolve-v1`.
    - It reads the `part-*` files in `candidates-v1/candidates` (MatchCandidateV1) and `blocking-v1/blocks` (BlockV1).
    - It builds entity records with `EntityRecord.fromBlockMember`, taking the first member per (kind, memberId) in sorted block-key order.
    - It calls the existing `Resolver.resolveAll` with `ReviewQueue.config` (ResearcherV1 and WorkV1 policies, adjudication disabled), no adjudicator and an empty cache, so there are no LLM calls.
    - Output is sorted by candidate ID. A candidate with a missing block member is written to `unresolvable-inputs.jsonl` with reason `missing-block-member`, not dropped.
    - The run ID comes from a RunManifest: the SHA-256 of every input part file, the policy versions, and seed 0.
  - `/Users/abdulswork/Desktop/scholarchain/modules/entity-resolution/src/test/scala/scholarchain/er/SampleResolveSuite.scala` (2 tests on a synthetic Hadoop-shaped snapshot)
    - Checks sorted output, the format field, no adjudication, researcher accepted, work conflict, and that the missing-member candidate is kept.
    - Checks that two runs give byte-identical `resolutions.jsonl` and that the lines parse back as ResolutionV1.
  - Generated output (under `target/`, not for committing):
    - `/Users/abdulswork/Desktop/scholarchain/modules/entity-resolution/target/sample-resolutions/resolutions.jsonl`
    - `/Users/abdulswork/Desktop/scholarchain/modules/entity-resolution/target/sample-resolutions/unresolvable-inputs.jsonl` (empty)
    - `/Users/abdulswork/Desktop/scholarchain/modules/entity-resolution/target/sample-resolutions/_run-manifest.json`
    - `/Users/abdulswork/Desktop/scholarchain/modules/entity-resolution/target/sample-resolutions/_summary.json`
- FILES MODIFIED: None
- COMMANDS RUN:
  1. `sbt -batch "entityResolution/testOnly scholarchain.er.SampleResolveSuite"`: first a compile error (my `write` method clashed with upickle's `write`; I renamed it `writeOutput`), then "Passed: Total 2, Failed 0, Errors 0, Passed 2".
  2. Regeneration command, run from the repo root: `sbt -batch "entityResolution/runMain scholarchain.er.batch.SampleResolve /Users/abdulswork/Desktop/scholarchain/modules/hadoop/target/pipeline/a/run=0e4523b4642fdf405e76cfab72c13ce3/snapshot=samples /Users/abdulswork/Desktop/scholarchain/modules/entity-resolution/target/sample-resolutions"`
     - It printed `sample-resolve: runId=run:sc:v1:225d43e693efcfebb4313a10da8d8424 resolutions=30 unresolvable=0`.
     - sha256 of `resolutions.jsonl`: a9333638f41e6cabe843a2240f8a2f7248b7bbff558e9be90709c020e6c2640f
  3. `.claude/hooks/run-sbt-check.sh`, run once. Exact result:
     - `[warn] scalafmt: .../modules/spark/src/main/scala/scholarchain/spark/GraphAlgorithms.scala isn't formatted properly!`
     - `[error] (sparkAnalytics / Compile / scalafmtCheck) scalafmt: 1 files must be formatted (.../modules/spark)`
     - `run-sbt-check: sbt check FAILED with exit 1; report the output above as FAILED.`
     - The entity-resolution sources passed scalafmt in the same run.
  4. Inner loop after the check: `sbt -batch entityResolution/scalafmtCheckAll entityResolution/test` gave [success] and "Passed: Total 70, Failed 0, Errors 0, Passed 70".
- TEST RESULTS: entityResolution passed 70 of 70 (2 of them new). `sbt check` FAILED as above, on the spark file.
- VALIDATION RESULTS: counts by kind and outcome from `_summary.json` (30 resolutions, 0 unresolvable inputs, 0 adjudicator calls):

  | Kind | Accepted | Rejected | Unresolved | Conflict |
  |---|---|---|---|---|
  | researcher | 18 | 0 | 3 | 0 |
  | work | 9 | 0 | 0 | 0 |

  - researcher accepted: 10 on exact ORCID agreement, 8 by the deterministic bibliographic rule.
  - researcher unresolved: 3, probabilistic, reasons `score-in-unresolved-band` and `adjudication-disabled`.
  - work accepted: 9 on exact DOI agreement.
  - Rejected and conflict do not occur in this sample. The test covers the conflict path on synthetic data.
  - The 30 resolutions match the 30 Hadoop candidate lines (21 researcher, 9 work).
  - I did not re-run the gold-set evaluation: no thresholds, policies or labels changed, so the baseline still holds.
- ASSUMPTIONS:
  - Entity records built from block members carry only the block-member ID slots (ORCID for researchers, DOI for works). There is no extra position, team-size or references data.
  - Seed 0 is recorded because the stage has no randomness.
- RISKS:
  - `sbt check` cannot pass until spark-engineer formats `GraphAlgorithms.scala`, or finishes its edit.
  - The sample has no rejected or conflict outcomes, so downstream consumers only see accepted and unresolved resolutions on it.
- MANUAL ACTION REQUIRED:
  - After spark-engineer finishes, re-run `.claude/hooks/run-sbt-check.sh` (orchestrator or the next agent) to get a PASSED record on the final tree.
  - The human commits the two new source files. Do not commit anything under `target/`.
- BLOCKED-ON OWNER: spark-engineer (only for the `sbt check` format failure in `modules/spark/**`)
- BLOCKED-ON EVIDENCE: the `scalafmtCheck` error quoted under COMMANDS RUN item 3.
- NEXT GATE: match-policy review of `SampleResolve.scala` and the sample output, then a final `sbt check` once the spark file is formatted.
