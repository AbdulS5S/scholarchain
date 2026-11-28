# Phase 14 report 15: infra-engineer, first attempt (BLOCKED-ON; summary of the verbatim report)

STATUS: BLOCKED-ON human (macOS denied file access to `/Users/abdulswork/Desktop` partway through the run:
`ls: /Users/abdulswork/Desktop: Operation not permitted`; `EPERM ... infra/terraform/stack/outputs.tf`;
`fatal: Unable to read current working directory: Operation not permitted`). No files created or modified. No sbt,
check.sh, terraform, or aws command run. `mcp__aws-docs` and `mcp__terraform` were not available in the session.

Findings before the block (not yet acted on), verbatim in substance:
- Item 3, loader IAM: probably no IAM change needed. `aws_iam_role_policy.loader_task` (statement
  `WriteCuratedZonesNoDelete`) already allows `s3:GetObject`/`s3:PutObject` on `<curated>/graph/*`, `s3:ListBucket`
  with prefix `graph/*`, KMS Decrypt/GenerateDataKey on the data key; DynamoDB GetItem/Query/PutItem on run-ledger,
  artifact-registry, entity-link-cache, evidence-bundle; Neptune startLoaderJob/getLoaderJobStatus covered. The
  Neptune bulk-load role already reads `graph/neptune-csv/*`; `modules/neptune` outputs `s3_load_role_arn` (line 207),
  only the stack output is missing. Network has `loader_to_neptune` on 8182.
- Planned edits: `stack/variables.tf` hadoop_main_class default + description; `stack/outputs.tf`
  `neptune_s3_load_role_arn`; `modules/compute/main.tf` per-task env (api: WORKFLOW_RUN_ID, POLICY_VERSION; loader:
  NEPTUNE_LOAD_ROLE_ARN, MAX_BYTES_PER_FILE), stale comment line 332, loader override docs;
  `modules/workflow/main.tf:291` `--run-label`; `infra/scripts/run-pipeline.sh` `--run-label`.
- Items 4 and 5 not done; no versions or prices given (would be unverified guesses).

Orchestrator note (2026-11-27): access was restored shortly after (`ls` and `git status` in the repo succeed). The
aws-docs MCP server needs `uvx`, which is not installed (`00-tool-availability.txt`), which explains its absence.
Re-routed: items 1–3 and 6 plus the source-derived inventory to infra-engineer; EMR version facts and public prices
gathered by the orchestrator from AWS public pages with citations (record 16).
