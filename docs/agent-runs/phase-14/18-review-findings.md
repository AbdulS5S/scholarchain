# Phase 14 review 18: code-reviewer findings (summary of the verbatim report; scope: storage, hadoop, spark, services, infra)

Verdict: BLOCKED-ON evidence (no PASSED `sbt check` on the final tree: last record seq 564 FAILED exit 126;
`.claude/.last-test-run` RUNNING). No BLOCKER or MAJOR code defect in scope; becomes APPROVE for this scope once the
final-tree check passes with no further source change in these paths.

Gates: ownership PASS; module boundaries PASS; secret handling PASS; loader refusal/idempotency PASS; S3 prefix
confinement PASS (AWS path); JSON Lines counts PASS; determinism PASS by design; tests PASS (counts match, untagged,
fixtures clean); provenance PASS; infra PASS (env names match ConfigLoader.envKey; main classes; `--run-label`; no IAM
change; no new always-on resources).

Findings:
- BLOCKER (evidence): no PASSED final-tree `sbt check`.
- MINOR storage `aws/S3ObjectStore.scala:87-110`: `readRaw` HeadObject size check then unbounded GetObject; use a
  byte range so a replaced object cannot load more than maxBytes.
- MINOR storage `SparkRunLoad.scala:115-118`: missing `jsonLinesFormat` is accepted; report 08a says it is required.
- MINOR storage `SparkRunLoad.scala:32-38, 70-87`: `LocalSparkFiles` decodes `%2e%2e` via `Paths.get(URI)` after the
  literal-segment `within` check (file: URIs only).
- MINOR services/infra: API default window 2000-2024 vs Spark windows (1900-2100, 2019, 2021–2025); no
  `SCHOLARCHAIN_GRAPH_WINDOW_*` set in Terraform → default-window metric answers empty on first AWS run.
- NIT hadoop `EmrPipeline.scala:149-153`, spark `CollaborationJob.scala:977-981`: overlap check is string-based
  (s3 vs s3a).
- NIT loader: document that `--spark-out` must be `s3://`.
- NIT factory (out of scope): guard-files.sh refuses Grep globs containing "Secret".

Risks noted: EMR Scala 2.12 vs 2.13 (human decision); no approved loader runner script; `--shuffle-partitions` not
in canonical config (EMR vs local float aggregates could trip EVIDENCE_CONFLICT, fails safe); JSONL heap cap 256 MiB.

Evidence requested: final PASSED record seq > 564; full `git status --short` (filed:
`02-command-output/18-git-status-short.txt`).
