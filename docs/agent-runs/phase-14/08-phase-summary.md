# Phase 14 summary (orchestrator)

Date: 2026-11-27. Base commit `bccf3f1`; all changes uncommitted. No AWS call, plan, apply, or deploy.

## Status: code COMPLETE except build verification; BLOCKED-ON human (macOS access to ~/Downloads, EMR runtime decision, AWS sign-in); code review NOT YET RUN

| Work order | Owner | Result | Last check |
|---|---|---|---|
| 00 AWS secrets + runtime ports | storage-engineer | COMPLETE | PASSED seq 513 |
| 03 S3-capable EMR entrypoint | hadoop-engineer | COMPLETE | PASSED seq 519 |
| 06 Spark on EMR + JSON Lines copies | spark-engineer | COMPLETE | PASSED seq 536 |
| 08 JSON Lines source + evidence copies | storage-engineer | COMPLETE | PASSED seq 543 |
| 09 AWS mode + loader entrypoint | service-engineer | COMPLETE | PASSED seq 559 (616 tests) |
| 12 entrypoint pins | build-engineer | FAILED: sbt unreadable (macOS) | FAILED exit 126 seq 564 |
| 14 Terraform wiring + inventory | infra-engineer | COMPLETE (fmt/validate/bash -n pass; no IAM change) | n/a |
| 16 cost estimate + EMR facts | orchestrator | see `16-orchestrator-cost-estimate.md` | n/a |

## Update after the human moved sbt (2026-11-27)
- build-engineer Done gate COMPLETE (report 20): seq 565 PASSED; job jar Main-Class EmrPipeline / CollaborationJob;
  staged image entrypoint `scholarchain.services.Main`.
- Review 18 (BLOCKED-ON evidence + 4 MINOR) → repairs 19 (infra window) and 21 (storage) → final check
  **seq 568 PASSED, 619 tests** → re-review 23 **APPROVE** for the whole Phase 14 diff.
- Not deployed; no AWS calls. Human decision record and commit pending (human only).

## Open decisions for the human
1. EMR Spark runtime: the Spark job needs Scala 2.13; EMR 7.x Spark is Scala 2.12 (AWS docs, record 16).
2. Idle dev cost ≈ 179 USD/month against a 50 USD budget (record 16).
3. Who runs the loader ECS task (no approved script exists; infra report 15a RISKS 2).
4. Semantic (vector) retrieval and real-dump staging are deferred (decision 02; hadoop report RISKS 4).
