# Phase 11 repair 01: build-engineer (Spark on the tests Test classpath)

Date: 2026-11-26. Routed by: orchestrator. Agent: `build-engineer`.
Source: `01-test-agent-report.md` (BLOCKED-ON build-engineer) and `04-review-findings.md` ("Parked Spark suite": block confirmed).

## Finding
The cross-module `tests` project cannot compile Spark-based suites: `Dependencies.sparkProvided` (spark-sql, `Provided`)
does not flow through `dependsOn(sparkAnalytics % "test->compile;test->test")` (build.sbt:195), and `testsDeps`
(project/Dependencies.scala:47) is munit only. Compile error: `value spark is not a member of org.apache`.

## Change requested
- Put the Spark Provided libraries on the `tests` project's Test classpath only (for example
  `sparkProvided.map(_ % Test)` added to the `tests` project). Reference versions only through `Versions.*`.
- Make sure any JVM options/forking the `spark` module needs for its tests (for example `--add-opens`, `fork`) apply
  to the `tests` project as well, so a Spark suite there can actually run.
- Keep the module DAG unchanged; `tests` stays test-scope only and is never a production dependency.
- Do not touch `tests/**` (test-engineer restores the parked suite afterwards).

## Gate
Run `.claude/hooks/run-sbt-check.sh`. The 5 known Phase 11 defect tests in `tests` are expected to still fail
(owned by other agents); report the exact status line and per-project counts, and confirm no new failure.
