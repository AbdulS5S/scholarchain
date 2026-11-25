# Phase 7 work order 03 — build-engineer (AWS SDK dependencies)

Date: 2026-11-25. Routed by: orchestrator. Agent: `build-engineer`.
Reason: storage-engineer report `01-agent-report.md` BLOCKED-ON build-engineer.
Human request: "Finish what's left ... including the code that connects to AWS" (prompt.md, continuation).

## Scope
1. Add ledger entry `Versions.awsSdk` (initial value: a current, pinned AWS SDK for Java v2 release that includes the `s3vectors` and `neptunedata` modules; verify it resolves from Maven Central — do not guess; record the resolution output).
2. In `project/Dependencies.scala`, add to `storageDeps` (Compile scope): `software.amazon.awssdk` `bom` (if usable from sbt; otherwise pin each module to `Versions.awsSdk`), `s3`, `dynamodb`, `neptunedata`, `s3vectors`, `secretsmanager`, plus an HTTP client if needed (`url-connection-client` or `apache-client`, same version).
3. Add an `it`/integration config or keep live tests under `modules/storage/src/test` with tag `aws` (already excluded from `sbt check`) — keep it simple; no new config needed unless trivial.
4. JDK: `sbt check` must run on Java 17. Do not add JDK-24 workarounds; optionally fail fast or warn if the running JDK is not 17 (only if trivial).
5. Keep the module DAG unchanged (storage -> core only).

## Run
`JAVA_HOME=/Library/Java/JavaVirtualMachines/temurin-17.jdk/Contents/Home PATH=$JAVA_HOME/bin:/Users/abdulswork/Downloads/sbt/bin:$PATH .claude/hooks/run-sbt-check.sh`
Report the exact result. Never commit. Write only paths you own.
