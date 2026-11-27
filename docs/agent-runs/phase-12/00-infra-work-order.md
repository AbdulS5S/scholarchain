# Phase 12 work order 00: infra-engineer (AWS infrastructure and operational scripts)

Date: 2026-11-26. Routed by: orchestrator. Agent: `infra-engineer`. Base commit: `fe463f3`.
Requirements: `docs/agent-runs/phase-12/prompt.md` (sections 1-13, "Required scripts", "Script requirements", "Gate"). Read it in full.

## Ownership and boundaries (docs/agents.md)
- Write only under `infra/**` (`infra/terraform/**`, `infra/scripts/**`, `infra/policies/**`). Optional `.github/workflows/**`.
- Orchestrator resolution of the prompt's "scripts" location: the constitution places operational scripts in
  `infra/scripts/**`. Use `infra/scripts/`, not a root `scripts/` (unowned path).
- Orchestrator resolution of script names: `.claude/hooks/guard-dangerous.sh` binds `deploy.sh`, `run-pipeline.sh`,
  `cleanup.sh` to `deploy-engineer`, `rollback.sh` to `incident-responder`, `smoke-test.sh` to both. The prompt's
  `run-bounded-pipeline.sh` must be implemented as `infra/scripts/run-pipeline.sh` so the guard binding applies.
  Also write `infra/scripts/plan.sh` (runs `terraform plan -out`, shows full plan output; not guard-bound).
  Report the name mapping in your final report.
- Never run `terraform apply`, `destroy`, `import`, `state` mutation, or any approved execution script. Never run
  mutating `aws` commands. Read-only `mcp__aws-api` / `mcp__aws-docs` / `mcp__terraform` lookups are fine.
- No secret values anywhere: Secrets Manager secrets are referenced by ARN or created as empty containers whose values
  the human sets in the console/CLI. No `aws_secretsmanager_secret_version` with a literal value.

## Grounding in the code
- Derive table names, key schemas, indexes, S3 Vectors indexes (dimension, distance metric), Neptune usage, queues,
  and service names from the actual code: `modules/storage/src/main/scala/scholarchain/storage/**`
  (`DynamoKeyValueStore.scala`, `S3VectorsStore.scala`, `Storage.scala`, `RuntimePorts.scala`, `Loads.scala`,
  `Embedding.scala`), `modules/core` configuration contracts, `modules/services` runtime config / `reference.conf`.
  Do not invent resources the code does not use without stating why.
- OpenSearch: deploy only if an implemented and evaluated hot/hybrid tier exists in the code. If not, define it behind a
  variable defaulting to disabled (count = 0) and state why.
- ECS services: a justified consolidation is acceptable if it preserves independent scaling where needed; state the
  mapping from the prompt's seven roles to actual services/images.

## Cost and safety defaults
- Bounded defaults: EMR total instances at or below `SCHOLARCHAIN_MAX_EMR_INSTANCES` (10); prefer EMR not created by
  default or created only by the bounded pipeline run if that is cheaper and justified. Smallest sensible Neptune
  (serverless with low max NCU, or smallest instance), Fargate desired counts small, single NAT or none plus VPC
  endpoints for the course env, DynamoDB on-demand.
- Environments: at least `dev` (course, ephemeral, cleanup mode, deletion protection off with explicit flag) and
  `prod` (persistent, deletion protection on, PITR, backups). Env var files contain no secrets.
- Remote state: S3 backend with native lockfile (or DynamoDB lock), encrypted; document bootstrap. Provide a backend
  config example file, not real account identifiers.
- Pin Terraform core and the AWS provider to a version that supports S3 Vectors resources (`aws_s3vectors_*`);
  verify via `mcp__terraform` registry lookup and record the version you verified.

## Checks to run (record exact command, exit code, full output)
1. `terraform fmt -check -recursive infra/terraform`
2. `terraform init -backend=false` + `terraform validate` for each root/environment
3. Non-destructive `terraform plan` for `dev` (only if credentials and a backend exist; otherwise report BLOCKED with
   the exact reason; never fake a plan). Use `-lock=false` only if justified.
4. `bash -n` on every script; `shellcheck` if installed.
5. Security scan: `checkov`, `tfsec`, or `trivy config` if installed; otherwise record "not installed".
NOTE from orchestrator pre-check at 2026-11-26: on this machine `terraform`, `tofu`, `tflint`, `tfsec`, `checkov`,
`trivy`, `shellcheck`, and `docker` were NOT found on PATH. Re-check; if still absent, record each check as BLOCKED
with the `command -v` output. Do not install tools (host change needs human approval). Do the authoring work anyway.

## Report (final message)
Report-contract fields, plus:
- File tree created, with one line per module.
- Plan summary: add/change/destroy counts (from real output only, else BLOCKED), and a static resource inventory by
  type counted from source (label it as source-derived, not plan output).
- High-cost resources and their default sizing (state AWS pricing as "unverified estimate" unless from a recorded
  source; no invented numbers presented as measured).
- Stateful resources and their deletion protection / replacement risk.
- IAM: every role, its trust principal, and the resources/actions it is scoped to; flag any wildcard.
- Required human actions before apply (bootstrap state bucket, set secrets, credentials, approve plan, etc.).
- Exact result of every check.
