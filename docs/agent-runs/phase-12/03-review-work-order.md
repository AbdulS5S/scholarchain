# Phase 12 work order 03: code-reviewer (infrastructure diff)

Date: 2026-11-26. Routed by: orchestrator. Agent: `code-reviewer`. Base commit: `fe463f3` (changes uncommitted in working tree).
Inputs: `docs/agent-runs/phase-12/prompt.md`, `00-infra-work-order.md`, `01-infra-agent-report.md`, `02-command-output/`.

## Scope
Every file under `infra/**` and `.github/workflows/infra-ci.yml`, plus the deletion of `infra/terraform/.gitkeep`
and `infra/scripts/.gitkeep`.

## Check against the gate (prompt.md "Gate")
1. No path that could cause unexplained destroy/replacement of stateful resources; verify plan.sh/deploy.sh stateful
   destroy detection actually works (read the jq/grep logic).
2. IAM scoped to actual resources and actions; list every `Resource = "*"` and every service wildcard (`kms:*`, `s3:*`)
   and judge whether each is justified (AWS-unscopable action, key-policy root delegation, Deny-only).
3. No public buckets or databases (public access block, bucket policies, Neptune/OpenSearch not publicly accessible,
   ALB internal by default or justified).
4. Bounded default capacity (EMR total <= 10, Neptune NCU, Fargate desired counts, NAT count).
5. No secret values in source; no `aws_secretsmanager_secret_version`; nothing that would put a secret in plan output.
6. Scripts: strict mode, no interactive prompts, dirty-tree refusal before deploy, image tags by Git SHA, greppable
   markers, deployed-revision verification, plan output not hidden, cleanup lists resources before deletion and
   requires explicit human approval input.
7. Ownership: only infra-engineer paths written; script names match guard bindings in `.claude/hooks/guard-dangerous.sh`.
8. Correctness of Terraform as far as statically checkable (terraform is NOT installed, so fmt/validate/plan were not
   run): obvious invalid arguments, wrong references between modules, S3 Vectors resource names vs the pinned provider.
   Mark anything you cannot verify as UNVERIFIED rather than guessing.
9. Evidence: the agent report's claims match the files (spot-check counts, role scopes, defaults).

## Output
Verdict APPROVE / CHANGES-REQUESTED / BLOCKED, then findings ranked by severity with file:line, failure scenario, and
owning agent. Note explicitly that fmt/validate/plan/scans did not run and what that leaves unverified.
