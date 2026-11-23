# Phase 2 work orders: build skeleton

Assembled by the orchestrator on 2026-11-23. Base commit: `bf3f219`.

## Human request (summary of the human's own messages)

1. Create the ScholarChain sbt multi-project build and repository skeleton from scratch using `build-engineer`.
   - Required projects: core, hadoop, entityResolution, sparkAnalytics, storage, rag, services.
   - Required principles: Scala 3; Hadoop and Spark through Java or DataFrame APIs; a single pinned version ledger; uPickle; one test framework; Provided, Test and Runtime scopes; a scala3 scalafmt dialect; `markTestRun` writing `.claude/.last-test-run` only after tests pass; aliases `fmt`, `check`, `packageJobs`, `dockerLocal`; a pinned non-root container with percentage-based memory; documented environment variables only; no secrets, endpoints or deploy steps.
   - Verify with `sbt Test/compile`, then with `sbt check` once the marker test exists.
2. Follow-up: finish the required folders, show the small rule change for the test marker, get the Phase 2 code review, and save the results.

## Ownership rows relied on (docs/agents.md)

- `build-engineer`: `build.sbt`, `project/**`, `.scalafmt.conf`, `compose*`, `packaging/**`, `.gitignore`
- `test-engineer`: `tests/**`
- Module owners: `modules/<m>/**`
- `dataset-engineer`: `datasets/**`
- `infra-engineer`: `infra/**`
- `deploy-engineer`: `releases/**`
- `experiment-engineer`: `experiments/**`, `load-tests/**`
- `dependency-updater`: `reports/dependency-updates/**`
- `documentation-engineer`: `docs/**` except constitutional and evidence paths
- `factory-engineer`: `docs/agents.md` (the constitutional amendment proposal)

## Work orders issued

| # | Agent | Work order |
|---|---|---|
| 1 | build-engineer | Build the full skeleton to the principles above. Includes the module DAG from CLAUDE.md, the ledger in `project/Versions.scala`, MUnit, uPickle, the `markTestRun` gate, the four aliases and the native-packager image. Do not write outside its territory. Report placeholder directories as BLOCKED-ON by owner. Verify with `sbt Test/compile` and `.claude/hooks/run-sbt-check.sh`. |
| 2 | test-engineer | Add `tests/src/test/scala/scholarchain/tests/BuildMarkerSuite.scala` (MUnit, deterministic, no AWS) and `tests/fixtures/.gitkeep`. Run the check. Make the assertion fail on purpose to prove that `check` fails and `.claude/.last-test-run` is not updated, then restore it so the check passes. |
| 3 | factory-engineer | Smallest possible amendment to `docs/agents.md`: list `.claude/.last-test-run` as generated output written only by sbt `markTestRun`, and add a non-agent path row for it. Run `validate-agent-files.sh`. This is a proposal only, pending human ratification. |
| 4-16 | Each directory owner | Create empty `.gitkeep` placeholders in its own territory only. The module and `tests` owners then run `.claude/hooks/run-sbt-check.sh`, serialized through a mkdir lock in `$TMPDIR`. |
| 17 | code-reviewer | Review every uncommitted change against the human's requirements and CLAUDE.md. See `03-review-findings.md`. |
