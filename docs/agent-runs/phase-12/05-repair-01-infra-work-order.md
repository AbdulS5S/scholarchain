# Phase 12 repair 01: infra-engineer (review findings)

Date: 2026-11-26. Routed by: orchestrator. Agent: `infra-engineer`. Inputs: `04-review-findings.md`.
Same boundaries as `00-infra-work-order.md` (write only `infra/**`, `.github/workflows/**`; no apply, plan, AWS mutation,
or execution scripts; no tool installation).

## Fix
- M1: make stateful-destroy detection fail closed. Write `terraform show -json` to a temp file with a checked exit;
  fail if jq fails or `.resource_changes` is absent. No process substitution that can hide failures.
- M4: grant the Step Functions role `elasticmapreduce:PutAutoTerminationPolicy` and
  `elasticmapreduce:PutManagedScalingPolicy` scoped like the other cluster actions (tag-conditioned `cluster/*`).
- M5: add explicit, narrow egress for the EMR security groups (443 to the S3 gateway prefix list, intra-cluster as
  needed, NAT path for 443 if the release requires it); justify each rule in a comment.
- M3 (doc only for now; human decision pending): make the README and iam/main.tf comments consistent with the scripts.
  State plainly that `deploy.sh`/`cleanup.sh` run `terraform apply` with whatever credentials the deploy-engineer
  process holds, and that a scoped Terraform-apply role is an open human decision. Do not add a new role yet.
- m1: add `aws_cloudwatch_log_group` and `aws_sqs_queue` to stateful types; flag safety-reducing updates
  (deletion_protection true->false, force_destroy false->true, versioning Suspended, PITR disabled).
- m2: keep the range constraint but note it; do not invent a "first version with S3 Vectors" — mark UNVERIFIED.
- m3: `lifecycle { ignore_changes = [desired_count] }` on the autoscaled ECS service.
- m5: restrict execution-input-controlled jar/main class to the artifacts bucket `jars/` prefix (validate in the state
  machine or document the bound clearly).
- m7: use `--no-paginate` or a query that cannot emit NextToken in rollback.sh.
- NITs: data.aws_partition everywhere; aws:SourceAccount on flow-logs and Neptune s3_load trust; fix the
  `s3_load_role_arn` output; remove the "audit records" comment.
- Skip m4, m6, m8, m9 (human decisions / acknowledged).

## Gate
`bash -n` on every script after edits (record exit codes). Report each finding as FIXED / NOT FIXED with file:line.
