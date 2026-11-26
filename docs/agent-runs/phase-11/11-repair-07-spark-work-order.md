# Phase 11 repair 07: spark-engineer (S1, S2 conflicting resolution fan-out)

Date: 2026-11-26. Routed by: orchestrator. Agent: `spark-engineer`. Write only under `modules/spark/**`.
Source: `10-repair-06-test-agent-report.md` (defects reported there as N3/N4; renamed S1/S2).
Failing tests: `tests/src/test/scala/scholarchain/tests/spark/GraphKnownCasesSuite.scala:323` and `:338`.

## S1: one mention authored by two researchers silently
- `modules/spark/src/main/scala/scholarchain/spark/Authorship.scala:28-31, :57-62`: accepted links are left-joined on
  `mentionId` and grouped by `(researcherId, workId)`; nothing detects a mention with more than one accepted researcher.
- Input: mention `m-conf` with two accepted `match` links (to r1 via d1, to r2 via d2).
- Observed: 2 AUTHORED edges; nothing in `violations` or `unresolved`.
- Expected: no silent fan-out. The mention is withheld from AUTHORED and recorded (violation / rejected record with
  a reason code, keeping both decision ids so the conflict is explainable), or resolved by a documented deterministic
  rule that is also recorded. Withholding plus a recorded reason is preferred (invariant 3; rejected records are kept).

## S2: one coauthor pair row fans out to several edges
- `modules/spark/src/main/scala/scholarchain/spark/Coauthorship.scala:30`: `pairs.join(mA, ...).join(mB, ...)` fans
  out when a mention maps to several researchers, with no reject reason code.
- Input: mention map `m1->a, m2->b, m2->c`; one pair row `(m1, m2, w1, 2020)`.
- Observed: two edge supports (a-b, a-c), 0 rejects. Expected: the row accounted for exactly once (one support, or
  rejected with a reason code). Use the same conflict rule as S1 so both stages agree.

## Constraints
Deterministic output; keep existing output invariants and module tests passing; if a stage record schema changes,
that is a core contract (BLOCKED-ON domain-engineer); prefer an existing rejected/violation record shape.

## Gate
Module tests in `modules/spark/src/test/**` (fail before, pass after). Run `.claude/hooks/run-sbt-check.sh`; report
exact counts and confirm both GraphKnownCasesSuite tests pass.
