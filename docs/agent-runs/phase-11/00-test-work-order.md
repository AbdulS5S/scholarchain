# Phase 11 work order 00: test-engineer (adversarial tests)

Date: 2026-11-26. Routed by: orchestrator. Agent: `test-engineer`. Base commit: `54fc436`.
Requirements: `docs/agent-runs/phase-11/prompt.md` (the "Required categories" list). Read it.

## Ownership and boundaries
- Write only under `tests/**` (`tests/src/test/**`, `tests/src/it/**`, `tests/fixtures/**`). No production code,
  no module-owned tests, no `build.sbt`. If the `tests` project lacks a module dependency you need, report
  BLOCKED-ON build-engineer with the exact edge; do not work around it.
- Existing suites under `tests/src/test/scala/scholarchain/tests/hadoop/` already cover some Hadoop cases; extend,
  do not duplicate.
- No live AWS, no live LLM, no network beyond loopback. Neptune timeout, DynamoDB conditional conflict and S3 Vectors
  throttling are exercised through storage ports/fakes/in-process adapters available in the code.
- AWS integration tests: human decision for this phase is to leave them PENDING. If you write any, tag them with the
  MUnit `aws` tag so `sbt check` excludes them, and do not run them.
- Fast: the human asked for speed. Prefer one focused suite per category group; keep tests deterministic
  (no sleeps longer than needed, explicit seeds).

## Defects
- A test that exposes a production defect stays in the tree and FAILS. Do not change production code and do not
  weaken the assertion. Report each such defect with: test name, file:line of the production code, concrete input,
  observed vs expected, owning agent (per `docs/agents.md`).
- If a failing test would block `sbt check` for the whole repository, still leave it failing; the orchestrator routes it.

## Gate
- Run `.claude/hooks/run-sbt-check.sh` once on the final tree and report its exact status line and counts.
- Report: suites and tests added (exact counts), pass/fail counts, a coverage table mapping each of the 21 required
  categories to suite + test names (or GAP with reason), defects found with owner, and residual risks.
