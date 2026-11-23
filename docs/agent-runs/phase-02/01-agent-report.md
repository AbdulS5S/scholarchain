# Phase 2 agent reports

Assembled by the orchestrator. The build-engineer, test-engineer and factory-engineer reports are condensed here to their report-contract fields; the agents' full final messages are in the session transcript. Every command result quoted below matches the recorded hook state (`.claude/state/sbt-check-last`).

## build-engineer: STATUS COMPLETE

**Files created**
- `build.sbt`
- `project/build.properties`
- `project/plugins.sbt`
- `project/Versions.scala`
- `project/Dependencies.scala`
- `project/ModuleGraph.scala` (the module DAG as data, plus the `checkModuleGraph` task)
- `.scalafmt.conf`
- `.gitignore`

**Not created**
- No compose file. No emulator is needed yet, because the `aws` and `emulator` test tags are excluded.
- No `packaging/**`. sbt-native-packager generates the Dockerfile under `target/`.

**Commands run**
- sbt is not installed on this machine. The official sbt 1.13.1 launcher was downloaded to `$TMPDIR/scholarchain-sbt`, and its SHA-256 matched the published checksum. Runs used Oracle JDK 24.0.2.
- `sbt -batch Test/compile`: the first run failed on a ScopeFilter-in-macro error, which was fixed. The rerun ended with `[success] Total time: 33 s`.
- `.claude/hooks/run-sbt-check.sh`, three runs:
  1. FAILED on unformatted `ModuleGraph.scala`. Fixed with `sbt fmt`.
  2. FAILED because `checkModuleGraph` was too strict about the `tests` project. Fixed.
  3. PASSED with 0 tests. `markTestRun` wrote suites=0.
- `sbt packageJobs`: success. The Hadoop jar is 8,726,379 bytes and the Spark jar is 8,726,378 bytes. Neither contains Hadoop or Spark classes.
- `sbt dockerLocal`: NOT RUN, because Docker is not installed.

**Version ledger**
- `project/Versions.scala`:
  - scala3 3.3.9
  - javaRelease 17
  - spark 3.5.10
  - hadoop 3.4.1
  - upickle 4.4.3
  - munit 1.3.6
  - slf4j 2.0.20
  - logback 1.5.38
  - runtimeBaseImage `eclipse-temurin:17.0.21_9-jre-noble`, pinned by tag only, no digest
- `sbt.version` 1.13.1
- Plugins: sbt-scalafmt 2.6.2, sbt-assembly 2.5.0, sbt-native-packager 1.13.0, plus the dependency-tree plugin that ships with sbt
- scalafmt 3.11.5, `runner.dialect = scala3`

**Module graph as wired**
- core → none
- hadoop → core
- entityResolution → core
- sparkAnalytics → core, entityResolution
- storage → core
- rag → core, storage
- services → core, storage, rag
- tests → all 7 modules, through `test->compile;test->test`
- datasets → none
- root aggregates all of them

**Environment variables:** none.

**Scopes**
- spark-sql, hadoop-client and hadoop-mapreduce-client-core are Provided.
- logback-classic is Runtime, in services.
- munit is Test.
- slf4j-api is Compile.

**Aliases**
- `fmt`
- `check`: scalafmtCheckAll, scalafmtSbtCheck, checkModuleGraph, compile, Test/compile, `testOnly *ContractSuite`, then markTestRun. markTestRun depends on `test` in every aggregated project.
- `contractTest`
- `packageJobs`
- `dockerLocal`: publishes to the local Docker daemon only and never pushes.
- Every test run passes `--exclude-tags=aws,emulator`.
- scalac flags: `-Werror`, `-Wunused:all`, `-Wvalue-discard`, `-deprecation`, `-feature`, `-unchecked`, `-release 17`.

**Container:** non-root user `scholarchain` (uid 10001), `-XX:InitialRAMPercentage=50.0 -XX:MaxRAMPercentage=75.0 -XX:+ExitOnOutOfMemoryError`.

**Risks**
1. EMR 7 ships Spark built for Scala 2.12, but Scala 3 can only use Spark's 2.13 artifacts. The job cannot run on stock EMR Spark. This needs a human decision with infra-engineer.
2. The jars carry both the Scala 2.13 and Scala 3 standard libraries. These can clash with the scala-library in a Spark 2.13 distribution.
3. Spark resolves jackson 2.15.2, guava 16.0.1 and netty 4.1.96. These must match the EMR release or be shaded.
4. The Provided versions must match the chosen EMR release label.
5. JDK 24 on this machine is unsupported by Spark 3.5 and Hadoop tests. Use JDK 17 or 21.
6. The base image is pinned by tag, not digest.
7. markTestRun accepts 0 suites.

## test-engineer (marker test): STATUS COMPLETE

**Files created**
- `tests/src/test/scala/scholarchain/tests/BuildMarkerSuite.scala`. It has 2 MUnit tests: one loads the classpath runtimes, the other checks that a uPickle round trip is deterministic.
- `tests/fixtures/.gitkeep`

**Check runs**
1. FAILED (seq=13): scalafmt, because the file was written through Bash. Ran `sbt tests/Test/scalafmt`.
2. PASSED (seq=16): `Passed: Total 2, Failed 0, Errors 0, Passed 2`, and `markTestRun ... (suites=1, passed=2)`.
3. Gate proof, with the expected value changed to `[1,2,4]`: FAILED (seq=18). Output was `Failed: Total 2, Failed 1` and `sbt.TestsFailedException: Tests unsuccessful`. `.claude/.last-test-run` was not changed: contents and mtime matched run 2.
4. Assertion restored: PASSED (seq=20), with suites=1 and passed=2.

## factory-engineer (marker rule amendment): STATUS COMPLETE (proposal, pending human ratification)

**Modified:** `docs/agents.md` only. The diff is in `02-command-output/git-status-and-amendment-diff.txt`.
- Rule 4 now lists `.claude/.last-test-run` as generated output, written only by the sbt `markTestRun` task.
- One new row in "Non-agent and human-owned paths".

**Validation:** `.claude/hooks/validate-agent-files.sh` printed `RESULT: 0 failure(s)` and exited 0.

**Hook check:** sbt is not a Bash writer recognized by `lib.sh`, so the guards do not block `sbt check`.

**Noted, not changed:** the `.claude/state/**` row still says "`.gitignore` is not created yet". That wording is now out of date.

## Placeholder owners: all STATUS COMPLETE, no BLOCKED-ON

| Agent | Files (all empty `.gitkeep`) | Check |
|---|---|---|
| domain-engineer | `modules/core/src/{main,test}/scala` | PASSED |
| hadoop-engineer | `modules/hadoop/src/{main,test}/scala` | PASSED |
| entity-resolution-engineer | `modules/entity-resolution/src/{main,test}/scala`, `modules/entity-resolution/gold` | PASSED |
| spark-engineer | `modules/spark/src/{main,test}/scala` | PASSED |
| storage-engineer | `modules/storage/src/{main,test}/scala` | PASSED |
| rag-engineer | `modules/rag/src/{main,test}/scala`, `modules/rag/src/main/resources/prompts` | PASSED |
| service-engineer | `modules/services/src/{main,test}/scala` | PASSED |
| test-engineer | `tests/src/it/scala` | PASSED |
| dataset-engineer | `datasets/tests/src/test/scala`, `datasets/{scripts,schemas,licenses,samples}` | not build source |
| infra-engineer | `infra/{terraform,scripts,policies}` | not build source |
| deploy-engineer | `releases/{deployments,records,pipeline-runs}` | not build source |
| experiment-engineer | `experiments/manifests`, `experiments/results/raw`, `load-tests/results/raw` | not build source. Risk: these files sit in append-only raw directories. |
| dependency-updater | `reports/dependency-updates` | not build source |
| documentation-engineer | `docs/{report,diagrams,demo}` | not build source |

Final orchestrator check after all writes: PASSED, `seq=46`. Output is in `02-command-output/sbt-check-final.txt`.
