# Phase 11 repair 06: test-engineer (N1, N2, Spark suite restore, U+200B contract, rerun)

Date: 2026-11-26. Routed by: orchestrator. Agent: `test-engineer`. Write only under `tests/**`.
Source: `04-review-findings.md` N1, N2; `05-repair-01-build-agent-report.md` (Spark now on the `tests` Test classpath);
`07-repair-03-domain-agent-report.md` (U+200B conflict).

## Items
1. **N1** `tests/src/test/scala/scholarchain/tests/core/ConfigAndUnicodeSuite.scala:124`: replace raw invisible
   characters with `\uXXXX` escapes so the test cannot silently degrade.
2. **N2** `tests/fixtures/pending-spark/GraphKnownCasesSuite.scala.pending:205, :216`: fix the test title
   (it asserts C=2, W=4) and the "from a second source" comment (both rows use `dblp-sample`).
3. **Restore** the parked suite to `tests/src/test/scala/scholarchain/tests/spark/GraphKnownCasesSuite.scala` and remove
   the `.pending` copy. Fix compile errors in the test only. If a known-graph test fails, decide whether the test or
   production is wrong: if production, leave it failing and report file:line, input, observed vs expected, owner
   (`spark-engineer`). The two conflicting-endpoint tests were predicted to fail; report what actually happens.
4. **U+200B contract** `tests/src/test/scala/scholarchain/tests/hadoop/UnicodeAndMissingFieldsSuite.scala:56`: it asserts
   the pre-V3 alias behaviour (`"Wei​Wang"` -> `"wei wang"`). The orchestrator's decision, applying the human-approved
   D5 (normalization V3 strips all `\p{Cf}`), is that a zero-width space does not separate tokens. Update this assertion
   to the V3 contract (`"weiwang"`) and keep a separate case proving a real Unicode space (e.g. U+3000) still separates.
5. **Triage `LlmGroundingSuite`** (new after repairs 04-05; see `09-repair-05-service-agent-report.md`): tests at
   `tests/src/test/scala/scholarchain/tests/services/LlmGroundingSuite.scala:74` and `:95` now fail (answer ANSWERED,
   0 removed claims). Evidence ids moved from `ev:g:`/`ev:s:` to `evidence:sc:v2:graph:`/`evidence:sc:v2:semantic:`
   (rag repair 04). Likely the scripted fake LLM/fixtures still fabricate legacy `ev:` ids, which are now rejected at
   parse/schema level before verification instead of being counted as removed claims. If so, update the fixtures to
   fabricate well-formed v2 ids that are not in the bundle, keeping the adversarial intent (fabricated ids must never
   be shown or verified). If the cause is in production (rag verification), leave the test failing and report
   file:line and BLOCKED-ON rag-engineer. Do not weaken the assertions.
6. **Rerun** every Phase 11 adversarial suite via `.claude/hooks/run-sbt-check.sh`.

## Gate
Exact status line and per-project counts; list each previously failing test (D1-D5) with its current result; any
new defects with owner.
