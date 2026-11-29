# ScholarChain infrastructure (Terraform)

Owner: `infra-engineer`. Nothing here is applied by an agent. `terraform apply` runs only
inside `infra/scripts/deploy.sh` and `infra/scripts/cleanup.sh`, on a saved plan whose SHA-256
matches a human-approved release record.

## Layout

| Path | Purpose |
|---|---|
| `bootstrap/` | One-time, human-run root that creates the remote-state bucket and KMS key (local state). |
| `stack/` | The single ScholarChain root. One state per environment. |
| `envs/<env>/terraform.tfvars` | Environment values (no secrets). |
| `envs/<env>/backend.hcl.example` | Backend config template. Copy to `backend.hcl` (not committed). |
| `modules/foundation` | Budget, cost-allocation tags. Required tags come from provider `default_tags`. |
| `modules/network` | VPC (2+ AZs), public/app/data subnets, NAT, gateway and interface endpoints, flow logs, security groups chained by role. |
| `modules/security` | KMS keys (data, logs) and empty Secrets Manager secrets. |
| `modules/iam` | Every component role (runtime, loader, EMR, Step Functions, deployer). |
| `modules/data_lake` | raw, curated, artifacts, logs buckets. |
| `modules/dynamodb` | The five `scholarchain.storage.Table` tables. |
| `modules/neptune` | Neptune Serverless cluster, parameter and subnet groups, bulk-loader role. |
| `modules/s3vectors` | Vector bucket and the five `scholarchain.storage.VectorIndex` indexes. |
| `modules/opensearch` | Optional hot tier, disabled (count 0). |
| `modules/emr` | EMR security configuration and bootstrap scripts for the transient cluster; `spark213/` pins and renders the Apache Spark Scala 2.13 install the Spark step uses (see `infra/scripts/README.md`). |
| `modules/compute` | ECR, ECS cluster, Fargate task definitions, api service, ALB, Cloud Map. |
| `modules/workflow` | Pipeline state machine, SQS queue and DLQ, EventBridge rule. |
| `modules/observability` | Alarms, SNS topic, log metric filter, dashboard. |

## Remote state

- Backend: S3, one bucket per account (`scholarchain-tfstate-<account>`), created by `bootstrap/`.
  The bucket is versioned, SSE-KMS encrypted with its own key, TLS-only, has all public access
  blocked, and is `prevent_destroy`.
- State key per environment: `scholarchain/<env>/stack.state`.
- Locking: the S3 backend's native lockfile (`use_lockfile = true`, Terraform >= 1.10). No
  DynamoDB lock table.
- Bootstrap (human, once per account, with administrator credentials):
  1. `terraform -chdir=infra/terraform/bootstrap init`
  2. `terraform -chdir=infra/terraform/bootstrap plan -out=bootstrap.tfplan -var owner=<alias>`
  3. Review, then `terraform -chdir=infra/terraform/bootstrap apply bootstrap.tfplan`
  4. Copy `envs/<env>/backend.hcl.example` to `envs/<env>/backend.hcl` and fill in the bucket
     and KMS key ARN from the bootstrap outputs. `backend.hcl` must not be committed.
  The bootstrap root keeps its local state in `bootstrap/`. That state holds only the bucket
  and key identifiers, and must not be committed.

## Environments

| | dev (course) | prod (persistent) |
|---|---|---|
| `cleanup_mode` | true: deletion protection off, buckets force-destroy, no final Neptune snapshot, secrets deleted without a recovery window, ALB deletion protection off | false (a validation rejects true) |
| DynamoDB PITR | off | on |
| Neptune backups | 1 day | 7 days, final snapshot on delete |
| Neptune NCU | 1 to 2.5 | 1 to 8 |
| EMR ceiling | 5 instances | 10 instances |
| api tasks | 0 (see below) | 0 (see below) |

`api_desired_count` defaults to 0 in both environments. The api exits 2 at startup until
`workflow_run_id` names a loaded Spark run, and validation refuses `api_desired_count > 0`
while `workflow_run_id` is empty. See `infra/scripts/README.md`, section "After a pipeline run".
Raising the count is a cost change.

## Required human actions before the first apply

1. Run the bootstrap above and create `envs/<env>/backend.hcl`.
2. Decide how Terraform apply is credentialed. `infra/scripts/deploy.sh` and
   `infra/scripts/cleanup.sh` run `terraform apply` with whatever AWS credentials the process
   running them holds. Per `docs/agents.md` that process is the `deploy-engineer` agent, so the
   agent process holds those credentials for the duration of the run (from the environment the
   human launched it with). No role in `modules/iam` can apply Terraform; the `deployer` role
   cannot. A scoped Terraform-apply role is an OPEN HUMAN DECISION (Phase 12 review finding M3)
   and is not defined yet. Until it is decided, assume apply runs with the human's
   administrator-level credentials inside the agent process.
3. Make sure the EMR service-linked cleanup role exists (`AWSServiceRoleForEMRCleanup`).
4. Run `infra/scripts/plan.sh <env>`, review the full plan output, and record the approval in a
   release record (`releases/records/**`, written by `deploy-engineer`) with `plan_sha256`.
5. After apply, set the secret values in Secrets Manager (`scholarchain/<env>/llm-api-key`,
   `scholarchain/<env>/api-keys.v1`). Terraform creates only empty containers.
6. Confirm the SNS alarm email subscriptions if you set any.

## Release record fields read by the scripts

One `key: value` per line, at the start of the line:

```
release_id: <id>
env: <dev|prod>
git_sha: <40-hex commit>
plan_file: <file name of the saved plan>
plan_sha256: <64-hex>
approved_stateful_changes: <comma-separated resource addresses, or none>
```

`approved_stateful_changes` must list every address that the plan summary prints as
`SCHOLARCHAIN_PLAN_STATEFUL_DESTROY` (delete or replace of a stateful type) or
`SCHOLARCHAIN_PLAN_SAFETY_REDUCTION` (deletion protection off, force_destroy on,
skip_final_snapshot on, versioning no longer Enabled, PITR off). `deploy.sh` refuses anything
unlisted. The plan summary fails closed: if `terraform show -json` or `jq` fails, or the
output is not a plan document (not a JSON object, no string `format_version`, or a
`resource_changes` that is present but not an array), the script stops. Only after those
checks is an absent `resource_changes` treated as an empty list. Plan JSON temp files are
removed on normal and failure exits (EXIT trap in `lib.sh`). A file still being written when
the script is interrupted (SIGINT or SIGTERM during `terraform show -json`) can be left in
`$TMPDIR` (mode 600) (review r1).
