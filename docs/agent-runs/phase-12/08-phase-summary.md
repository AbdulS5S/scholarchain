# Phase 12 summary (orchestrator)

Date: 2026-11-26. Base commit `fe463f3`; all changes uncommitted in the working tree. Nothing applied, planned, or
deployed. No AWS calls made.

## Status: BLOCKED-ON human (tooling, decisions), code review APPROVE on repairs

| Gate (prompt.md) | Result | Evidence |
|---|---|---|
| terraform fmt -check | NOT RUN: terraform not installed | `02-command-output/tool-availability.txt` |
| terraform validate | NOT RUN: terraform not installed | same |
| Non-destructive plan | NOT RUN: no terraform, no state backend (`envs/dev/backend.hcl` absent), no credentials | `01-infra-agent-report.md` |
| Shell syntax (`bash -n`) | PASS 7/7 | `02-command-output/bash-n-after-repair-01.txt` |
| shellcheck / security scan | NOT RUN: shellcheck, checkov, tfsec, trivy, tflint not installed | `tool-availability.txt` |
| No unexplained stateful destroy/replace | Cannot be shown without a plan; detection gate in plan.sh/deploy.sh fails closed (M1 fixed) | `07-rereview-findings.md` §1 |
| IAM scoped | PASS (review): every `Resource="*"` is an AWS-unscopable action or conditioned | `04-review-findings.md` Gate 2 |
| No public buckets/databases | PASS (review) | `04` Gate 3 |
| Bounded default capacity | PASS (review) | `04` Gate 4 |
| No secrets in source | PASS (review); plan output not yet produced | `04` Gate 5 |
| Code reviewer approves | APPROVE for repairs 01/02 (not an apply approval) | `07-rereview-findings.md` |
| Human signs plan | PENDING: no plan exists | — |

## Plan summary
add/change/destroy: **not available** (no plan was run). Source-derived inventory (hand-counted, not plan output):
114 resource blocks in the stack, about 169 instances for dev defaults, plus 9 in `bootstrap/`. First plan for a new
environment is expected to be create-only; unconfirmed.

## Cost exposure (defaults; no pricing source recorded, estimates UNVERIFIED)
- Always on: Neptune Serverless (min 1 NCU, max 2.5 dev / 8 prod), 1 NAT gateway + EIP, ALB (internal), 3 KMS keys,
  2 secrets, alarms + dashboard, VPC flow logs.
- Per use: transient EMR per pipeline run (max 5 nodes dev, 10 prod; terminated on success/failure, 4 h hard timeout),
  Fargate (0 tasks by default), DynamoDB on-demand, S3 / S3 Vectors, Bedrock.
- Off by default: OpenSearch, interface endpoints, spot task nodes.
- Budget alerts: 50 USD/month dev, 300 prod (thresholds, not estimates). Reviewer m8: always-on items may exceed 50.

## Stateful resources
DynamoDB ×5, Neptune cluster/instance, S3 ×4 + state bucket, S3 Vectors bucket + 5 indexes, secrets, KMS keys, ECR,
log groups, SQS. Deletion protection / PITR / final snapshot / force_destroy=false in prod; dev is cleanup-mode capable.
S3 Vectors has no deletion protection.

## Open items requiring the human
1. Install or approve Terraform >= 1.10, shellcheck, and a scanner; then re-run the gate.
2. M3: accept agent-held admin credentials for `deploy.sh`/`cleanup.sh` apply, or request a scoped apply role.
3. M6: `plan.sh` bypasses the plan-only-by-infra-engineer guard; fixing needs factory-engineer + ratification.
4. Bootstrap the state bucket (`infra/terraform/bootstrap`), create `envs/<env>/backend.hcl`.
5. Review always-on cost (m8).
6. Commit the Phase 12 diff yourself.

## Optional follow-ups (reviewer MINOR, not yet routed)
m-a (treat absent `resource_changes` as empty after a valid show), m-b (README claim), m-c (deploy.sh desired count vs
autoscaling), m-d (Neptune trust first-run check), m-e (temp plan JSON cleanup on failure), n1, n2.
Upstream code gaps: service-engineer (AWS runtime mode fails fast; loader entrypoint; metrics), hadoop-engineer
(S3-capable EMR entrypoint).

## Files in this phase
`prompt.md`, `00-infra-work-order.md`, `01-infra-agent-report.md`, `02-command-output/`, `03-review-work-order.md`,
`04-review-findings.md`, `05-repair-01-infra-*`, `05-repair-02-build-*`, `06-rereview-work-order.md`,
`07-rereview-findings.md`, this file. The human decision record is not yet written (human only; suggested name `09-human-decision.md`).
