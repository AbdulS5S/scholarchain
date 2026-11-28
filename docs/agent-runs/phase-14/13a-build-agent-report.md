# Phase 14 report 13a: build-engineer, Done gate retry (FAILED: sbt unreadable; summary of verbatim report)

STATUS: FAILED. sbt cannot start: macOS privacy block on `~/Downloads` for the Claude Code process.
`.claude/hooks/run-sbt-check.sh`: `bash: /Users/abdulswork/Downloads/sbt/bin/sbt: Operation not permitted`,
`run-sbt-check: sbt check FAILED with exit 126`, recorded `exit=126 status=FAILED seq=564 time=2026-11-27T12:28:32Z head=bccf3f1`.
Not a compile or test failure. `ls -l` on the launcher succeeds (metadata only); `head -1` and `ls ~/Downloads` fail.
The orchestrator reproduced this:

```
$ head -1 /Users/abdulswork/Downloads/sbt/bin/sbt
head: /Users/abdulswork/Downloads/sbt/bin/sbt: Operation not permitted
$ ls /Users/abdulswork/Downloads
ls: /Users/abdulswork/Downloads: Operation not permitted
```

Files unchanged since report 13 (`project/Entrypoints.scala`, `build.sbt`). The build edits have never been compiled
or format-checked. The Nov 26 hadoop jar in `target/` still says `Main-Class: scholarchain.hadoop.LocalPipeline` and
must not be uploaded for EMR. Loader ECS command override (UNVERIFIED until `services/Docker/stage`):
`["load","--spark-out","s3://<curated>/graph/spark/v1/run=<label>/","--run-id","run:sc:v1:<32 hex>"]`.

MANUAL ACTION REQUIRED (human): grant Files and Folders → Downloads (or Full Disk Access) to the app running Claude
Code and restart it, or move sbt out of `~/Downloads` onto PATH. Then re-run work order 12's Done gate.
