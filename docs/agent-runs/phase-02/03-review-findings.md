# Phase 2 review findings (code-reviewer)

**Verdict: APPROVE-WITH-FINDINGS.** 0 BLOCKER, 0 MAJOR, 8 MINOR, 4 NIT.

The reviewer is read-only and used only Read, Grep and Glob. It confirmed the latest recorded result, `exit=0 status=PASSED seq=46 head=bf3f219`, and that `.claude/.last-test-run` reads `projects=9 suites=1 passed=2`.

## MINOR

| # | Location | Finding | Owner |
|---|---|---|---|
| M1 | build.sbt:243-268 | The marker cannot be written when a test fails, which matches the seq=18 evidence. But a failing run leaves the earlier PASSED marker in place, and running `sbt markTestRun` alone writes PASSED without the format, graph and compile steps of `check`. Suggested fix: delete the marker at the start of `check`, or record head and a run id in it. | build-engineer |
| M2 | project/Dependencies.scala:30,32 | `slf4j-api` is a Compile dependency in the hadoop and spark modules, so it is bundled into the job jars and may clash with the one EMR provides. It should be Provided there. | build-engineer |
| M3 | build.sbt:273,276 | No `*ContractSuite` exists yet, so the contract step passes with zero tests. Contract tests are selected only by class-name convention. | build-engineer, module owners |
| M4 | tests/src/it/scala/.gitkeep; docs/agents.md:41-42 | build.sbt has no `it` configuration, so nothing under `src/it` is ever compiled or run. Wire it up or document that it is unused. | build-engineer |
| M5 | project/ModuleGraph.scala:62-69 | For production projects the check compares dependency names only, not configuration mappings. An edge like `core % "compile->test"` would pass. The current edges are correct. | build-engineer |
| M6 | project/Versions.scala:30 | The base image is pinned by tag, not by digest. Recommend `tag@sha256:...`. | build-engineer adds the entry; dependency-updater maintains the value |
| M7 | .gitignore:23-28 | Missing `*.tfvars`, `*.auto.tfvars`, `*.p12`, `*.jks`, `id_rsa*` and `credentials`. | build-engineer |
| M8 | build.sbt:47-49 | `ConflictWarning.default(...)` probably changes nothing (UNVERIFIED). Its comment is wrong about evictions either way. | build-engineer |

## NIT

- project/Dependencies.scala:19: `hadoop-mapreduce-client-core` is already pulled in by `hadoop-client`. Owner: build-engineer.
- .gitignore:31-32: these lines are already covered by `*.tfstate*`. Owner: build-engineer.
- docs/agents.md, `.claude/state/**` row: "`.gitignore` is not created yet" is stale. Owner: factory-engineer.
- docs/agents.md, `.claude/.last-test-run` row: "only after all tests pass in `sbt check`" is slightly inaccurate, because `markTestRun` can run outside `check` (see M1). Owner: factory-engineer.

## Confirmed satisfied

- Scala 3.3.9 everywhere.
- Spark through `for3Use2_13` and Hadoop through plain Java artifacts.
- A single ledger with no floating versions, and field-level ownership respected.
- uPickle and MUnit only.
- Scopes: Provided, Test and Runtime as required.
- scalafmt with the scala3 dialect.
- All four aliases are present. `check` covers format, graph, compile with `-Werror`, contract tests and markTestRun, with tests run for all 9 aggregated projects including `datasets`.
- `dockerLocal` never pushes.
- Container: non-root uid 10001 and percentage-based memory.
- No environment variables, secrets, endpoints or deploy steps.
- `aws` and `emulator` tests are excluded.
- The DAG matches CLAUDE.md, with `tests` in test scope only.
- core has no Hadoop, Spark, AWS or HTTP dependency.
- .gitignore covers the generated-output list.
- Each placeholder lies inside its owner's territory.

## Amendment

The docs/agents.md amendment is minimal and correct. It is still pending human ratification.

The reviewer marked `validate-agent-files.sh` on the amended file as UNVERIFIED. factory-engineer's report records that it ran with `RESULT: 0 failure(s)` and exit 0.

## Risks noted

- Typed Spark `Dataset[T]` encoders do not work from Scala 3. Use the DataFrame and Row API, and enforce that in review.
- Whether these versions match the target EMR 7.x release is UNVERIFIED.
- The marker file's write protection rests on review, because hooks do not see JVM writes.
