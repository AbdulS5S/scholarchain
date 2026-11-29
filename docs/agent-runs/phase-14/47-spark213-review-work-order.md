# 47 — Review work order: Spark 2.13 on EMR (orchestrator to code-reviewer)

Date: 2026-11-28. Routed by the orchestrator at the human's request ("quickly look over the
Spark fix and use the test results we already have ... tell me if we need any extra AWS
permissions and if it's good to commit ... keep it on my Mac ... don't connect to AWS or run
another preview yet").

Ownership rows relied on (docs/agents.md): `infra-engineer` owns `infra/**`; `code-reviewer`
writes no files and returns its report; the orchestrator files it under `docs/agent-runs/**`.

Evidence filed for the review (02-command-output/):
- `44-spark213-diff.txt` — `git diff -- infra/` plus the untracked file list, commit 28e4731 (dirty tree).
- `45-sbt-check.txt` — `.claude/hooks/run-sbt-check.sh`, recorded `exit=0 status=PASSED seq=570
  time=2026-11-28T23:55:53Z head=28e4731`. Result lines only; the full 50 MB log stays in
  `.claude/state/sbt-check.log` (path and sha256 recorded in the file).
- `46-verify-spark213-local.txt` — `infra/scripts/verify-spark213-local.sh local` (run by
  infra-engineer), summary.json `result=PASS`, all small logs in full; the two large Spark logs
  are referenced by path and sha256.

Not filed here: the infra-engineer work order and final report for this change (delivered in
the session; can be filed on request).

## Work order as sent

Read-only, local files only, no github MCP or network. Review infra-engineer's uncommitted
change that makes the EMR SparkGraph step run Apache Spark 3.5.10 for Scala 2.13 (installed by
an EMR bootstrap from `s3://<artifacts>/emr/spark-2.13/3.5.10/`) instead of EMR 7.9.0's Scala
2.12 Spark, with `s3://` mapped to S3A + SSE-KMS.

Questions:
1. AWS permissions: does anything need extra IAM/KMS permission (EMR node role, deployer role,
   Step Functions role, bucket and key policies, network) for the bootstrap copy, the S3A jar
   read in YARN cluster mode, S3A read of the Hadoop output and write of the Spark output
   (ListBucket prefixes, PutObject, DeleteObject on rename and directory markers, multipart,
   KMS), deploy.sh uploads and run-pipeline.sh reads? OK / NEEDS PERMISSION / UNVERIFIABLE
   locally for each.
2. Is it good to commit: Terraform correctness, bootstrap safety, deploy.sh and run-pipeline.sh
   guarantees, local-only verify script, pin consistency, ownership, CLAUDE.md invariants.

Output: verdict (APPROVE / APPROVE-WITH-CONDITIONS / CHANGES-REQUESTED), permissions table,
findings ranked BLOCKER / MAJOR / MINOR / NIT with file:line, UNVERIFIED-on-AWS list, and what
must happen before commit vs before deploy.
