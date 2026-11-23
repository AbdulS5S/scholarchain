# Phase 2 repair 01: markTestRun gate (review finding M1)

**Work order:** sent to build-engineer by the orchestrator at the human's request. The marker may say PASSED only right after the required tests have run and passed in the same invocation. Running `markTestRun` alone must re-run those tests. 0 suites must be refused. The marker must record git HEAD and a run id. A follow-up order moved `clearTestMarker` to the front of the `check` alias.

**Changed:** `build.sbt` only.
- New task `clearTestMarker` resets the marker to `result=RUNNING`.
- `markTestRun` is now `Def.sequential(clearTestMarker, …)`. It runs `test` and `executeTests` across all aggregated projects.
- It writes `result=FAILED` and fails when the result is not Passed or when 0 suites ran.
- The marker records `git_head` and `run_id`.
- The `check` alias (build.sbt:317) is now: `; clearTestMarker ; scalafmtCheckAll ; scalafmtSbtCheck ; checkModuleGraph ; Compile/compile ; Test/compile ; testOnly *ContractSuite ; markTestRun`

**Probes**, run in the disposable copy `$TMPDIR/scholarchain-markerprobe` with the final build.sbt:

| Probe | Command | Exit | Marker after |
|---|---|---|---|
| Failing assertion, fake PASSED marker first | `sbt -batch markTestRun` (alone) | 1 (`Failed: Total 2, Failed 1`) | `result=RUNNING` |
| 0 suites (test deleted) | `sbt -batch markTestRun` (alone) | 1 (`0 test suites ran; refusing to write result=PASSED`) | `result=FAILED suites=0` |
| Formatting broken, fake PASSED marker first | `sbt -batch check` | 1 (`scalafmt: 1 files must be formatted`) | `result=RUNNING` |
| Assertion restored (first pass of the repair) | `sbt -batch markTestRun` (alone) | 0 | `result=PASSED suites=1 passed=2` |

**Real repository:** `.claude/hooks/run-sbt-check.sh`
- Recorded result: `exit=0 status=PASSED seq=51 time=2026-11-23T21:49:17Z head=bf3f219`
- Final line: `run-sbt-check: sbt check PASSED; result recorded at .claude/state/sbt-check-last`
- Marker: `result=PASSED projects=9 suites=1 passed=2 failed=0 skipped=0 git_head=bf3f21985cf1872a32246d454c042b29e7298897 run_id=0b52a37e-1312-496d-8a8d-1ede17984e94`

**Earlier run during the repair:** one FAILED run because build.sbt needed formatting. It was fixed with `sbt fmt`.

**Not done:** code-reviewer has not re-reviewed M1.
