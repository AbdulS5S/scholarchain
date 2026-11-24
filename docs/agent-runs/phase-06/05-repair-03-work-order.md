# Phase 6 repair 03 — work orders (sequential: A then B)

Date: 2026-11-24. Routed by: orchestrator.
Review being repaired: `03-review-findings.md` (CHANGES-REQUESTED).
The interrupted final sample run (`02-command-output/final-sample-run.txt`)
was stopped by the orchestrator: no output after 06:20:17 local, no manifest.

## Human prompt (verbatim)
> Fix the Phase 6 review issues and add the Institution table. Then run the local checks and get the code reviewed again. Keep this round to max five minutes total. If time's up, save your work and tell me what's left. Ask me before running EMR.

## A. domain-engineer (owns `modules/core/**`)
Needed for the Institution table and review finding 11 (architecture
invariant 1: stable identifiers are defined in core).
- Add `InstitutionId`, `VenueId`, `TopicId` opaque types to
  `modules/core/src/main/scala/scholarchain/core/Ids.scala`, each with a
  documented, versioned `derive` that prefers an authoritative identifier
  when present (ROR for institutions, ISSN for venues, an external topic ID
  for topics) and otherwise hashes the normalized name with `StableHash`,
  with distinct prefixes so IDs never collide across labels.
- Contract tests in `modules/core/src/test/**` (determinism, normalization,
  prefix separation, authoritative-ID preference).
- Purely additive; no existing contract changes. Run
  `.claude/hooks/run-sbt-check.sh` once when final.

## B. spark-engineer (owns `modules/spark/**`), after A
Fix review findings with tests:
1. Write all side files (`_plans`, `_schema.json`, `_run-manifest.json`,
   `_stage-metrics.json`, `_load-manifests`) and read inputs/hashes through
   the Hadoop FileSystem API so `s3://` paths work; test with a non-default
   `file:` URI path.
2. Reject coauthor edges with a null `edgeId` as `invalid_edge_id`; test it.
3. Add `runId`, `stage`, `stageVersion` columns to every output table.
4. Content-hash the Hadoop input into the run ID (no `hadoop:unknown`
   collisions); test that different inputs give different run IDs.
5. Record out-of-window filtering separately from integrity violations (do not
   repeat the same rejection per window); `rejected` keeps only real
   violations, with a separate per-window filter-count summary.
6. `converged` flags for connected components and LPA in the manifest and as
   an invariant.
7. Determinism test compares table content (sorted rows), not only counts.
8. Document that unresolved mentions lower T_r/A_r/M_r.
9. Accept a benchmark path-pair file (`--path-pairs`); keep the current
   selection only as a documented fallback.
10. Filter `researcher_profile` sourceIds to the window.
11. Use core `VenueId` / `TopicId` for node IDs.
12. Hash ER input bytes, close `Files.list` streams — the ER file is not
    spark's; report finding 12 as BLOCKED-ON entity-resolution-engineer
    rather than editing it.
13. Performance: reduce per-window cost (e.g. cache shared inputs, skip
    redundant `count()` jobs) so the local sample run finishes in a few
    minutes; report the measured time.
Add an `institutions` node table (label Institution, core `InstitutionId`)
and `AFFILIATED_WITH` researcher->institution edges from the mention
`affiliationRaw` field, each carrying source mention IDs; include both in
the Neptune and S3 load manifests; fixture test with exact counts.
Then run the final local sample run with
`--resolutions modules/entity-resolution/target/sample-resolutions`, output to
`modules/spark/target/sample-run-final`, and report every table's row count,
component/community counts, metric distributions, path results, windows,
rejected counts, stage/partition/shuffle metrics, and output paths from
`_run-manifest.json` and `_stage-metrics.json`.
Run `.claude/hooks/run-sbt-check.sh` once when the code is final.

## Constraints (both)
Write only in your own module. No AWS/EMR, no commit/push. About five minutes:
if short, stop with a compiling tree and list exactly what is left.
