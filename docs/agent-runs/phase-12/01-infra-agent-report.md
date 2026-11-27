# Phase 12 report 01: infra-engineer final report (verbatim)

Copied by the orchestrator from the agent's final hand-back, 2026-11-26.

---

STATUS: BLOCKED-ON

I wrote all of the Terraform and the operational scripts. None of the Terraform has been formatted, validated, planned or security-scanned, because `terraform` and every scanner are missing from this machine. Only the shell syntax checks ran, and they passed. No apply, plan, AWS call or script that touches anything was run.

OWNER: infra-engineer
WORK ORDER: docs/agent-runs/phase-12/00-infra-work-order.md (base commit fe463f3)

FILES CREATED (all absolute, under /Users/abdulswork/Desktop/scholarchain):
- infra/terraform/README.md — remote-state design and bootstrap steps, environment differences, human actions, release-record fields
- infra/terraform/bootstrap/main.tf — one-time, human-run root: state bucket and KMS key (local state); versioned, TLS-only, all public access blocked, prevent_destroy; native S3 lockfile
- infra/terraform/stack/versions.tf — Terraform >= 1.10.0, < 2.0.0; hashicorp/aws >= 6.20.0, < 7.0.0; partial S3 backend; provider default_tags project/env/owner
- infra/terraform/stack/variables.tf — root variables with validations: prod cannot use cleanup_mode, EMR ceiling 3..10, Neptune max NCU <= 16, image_tag must be a 40-hex SHA, an internet-facing ALB needs a certificate
- infra/terraform/stack/main.tf — module wiring and non-secret runtime environment variables
- infra/terraform/stack/outputs.tf — outputs the scripts read (no secrets)
- infra/terraform/envs/{dev,prod}/terraform.tfvars — environment values, no secrets
- infra/terraform/envs/{dev,prod}/backend.hcl.example — placeholder backend config, no real identifiers
- modules/foundation/main.tf — monthly budget filtered on the env tag; optional cost-allocation tag activation
- modules/network/main.tf — VPC over 2 AZs with public/app/data subnets; NAT mode none/single/per_az; free S3 and DynamoDB gateway endpoints; optional interface endpoints; REJECT-only flow logs; default security group emptied; 9 role security groups chained group-to-group
- modules/security/main.tf — KMS keys `data` and `logs` (rotation on); two EMPTY Secrets Manager secrets, `scholarchain/<env>/llm-api-key` and `scholarchain/<env>/api-keys.v1` (no secret version resource)
- modules/data_lake/main.tf — raw, curated, artifacts and logs buckets: all public access blocked, BucketOwnerEnforced, TLS-only, versioning on data buckets, SSE-KMS (logs bucket SSE-S3), lifecycle rules, access logging, force_destroy only in cleanup mode
- modules/dynamodb/main.tf — the 5 `storage.Table` tables, String PK/SK, no secondary indexes, TTL `expiresAt` on entity-link-cache and query-session, on-demand billing, PITR per env, KMS, deletion protection
- modules/neptune/main.tf — Neptune Serverless with subnet and parameter groups (audit log, query timeout), IAM auth, KMS, backups, deletion protection, audit log group, S3 bulk-loader role
- modules/s3vectors/main.tf — vector bucket plus the 5 `storage.VectorIndex` indexes (float32, cosine, dimension 1024, non-filterable `s3Ref, textSha256, sourceRefs, vectorKey`), KMS, a bucket policy that denies Put/DeleteVectors to everyone except the loader role
- modules/opensearch/main.tf — optional domain, count = 0 by default
- modules/emr/main.tf — EMR security configuration (EMRFS SSE-KMS, local disk KMS, IMDSv2) and bootstrap script
- modules/iam/main.tf — all component roles (listed under IAM below)
- modules/compute/main.tf — ECR (IMMUTABLE tags, scan on push, KMS), ECS cluster on Fargate, api and loader task definitions (read-only root filesystem, non-root user, skip_destroy), api service (circuit breaker), ALB, Cloud Map, CPU autoscaling
- modules/workflow/main.tf — pipeline state machine, EventBridge rule, SQS queue and DLQ
- modules/observability/main.tf — SNS topic (KMS), 12 alarms, log metric filter, dashboard
- infra/scripts/lib.sh — shared helpers (sourced only): `SCHOLARCHAIN_*` step markers, failure trap, clean-tree check, release-record parser, plan summary and stateful-destroy detection
- infra/scripts/plan.sh, deploy.sh, rollback.sh, smoke-test.sh, run-pipeline.sh, cleanup.sh (all executable)
- .github/workflows/infra-ci.yml — fmt, validate (with -backend=false), `bash -n`, shellcheck. No credentials and no OIDC; it never plans or applies.

FILES MODIFIED: deleted infra/terraform/.gitkeep and infra/scripts/.gitkeep (those directories now have content).

Names and paths that differ from the prompt:
- The prompt's `scripts/` directory is `infra/scripts/`.
- `run-bounded-pipeline.sh` is named `infra/scripts/run-pipeline.sh` so the guard's binding to deploy-engineer applies.
- `plan.sh` is `infra/scripts/plan.sh` and is not guard-bound.
- `lib.sh` is an extra helper that the other scripts source.

How the prompt's seven runtime roles map to services: `modules/services` is the only container image. Query, graph retrieval, vector retrieval, ranking, answer synthesis and verification all run inside it, so they are one ECS service, `scholarchain-<env>-api`, that scales horizontally as a unit. Batch workers are EMR steps started by the state machine. Storage-load workers use the `loader` task definition, run on demand with its own role. Splitting further would need entrypoints that do not exist in the code.

OpenSearch is off (count = 0) because the code has no OpenSearch adapter and no evaluated hybrid tier; only the config key `endpoints.openSearch` exists.

EMR has no long-running cluster. The state machine creates a transient, tagged cluster for each run (1 primary + 2 on-demand core nodes, task fleet with 0 spot nodes by default, managed-scaling ceiling of 5 in dev and 10 in prod). It terminates the cluster on both the success and the failure path, with a hard timeout of 14400 s and an idle auto-termination of 1800 s. Capacity comes only from Terraform, never from execution input.

COMMANDS RUN (exact results):
1. `command -v terraform tofu tflint tfsec checkov trivy shellcheck docker` (each separately): every one exited 1 with no output, so none is installed.
2. `terraform fmt -check -recursive infra/terraform`: BLOCKED, terraform not installed.
3. `terraform init -backend=false` and `terraform validate` (stack and bootstrap): BLOCKED, terraform not installed.
4. `terraform plan` for dev: BLOCKED. terraform is not installed, `envs/dev/backend.hcl` does not exist (the state bucket has not been bootstrapped), and no credentials were provided. No plan was faked.
5. `bash -n` on cleanup.sh, deploy.sh, lib.sh, plan.sh, rollback.sh, run-pipeline.sh and smoke-test.sh: all exit=0.
6. shellcheck: BLOCKED, not installed.
7. Security scan: checkov, tfsec and trivy are all not installed, so no scanner ran.
8. plan.sh refusal probes:
   - no argument: `SCHOLARCHAIN_FAIL script=plan.sh reason=missing environment argument (dev or prod)`, exit 1
   - `staging`: `reason=unknown environment 'staging' (dev or prod)`, exit 1
   - `prod --destroy`: `reason=destroy plans are only produced for dev ...`, exit 1
   - `dev`: `reason=required tool not found on PATH: terraform`, exit 1
9. I tried a refusal probe on `./smoke-test.sh`; the guard blocked it as expected ("run only by: deploy-engineer or incident-responder"). No other execution script was run.
10. A static Python check I wrote (scratchpad only, not a real scanner):
    - Brackets balanced in every .tf file.
    - No `secret_string`, AWS access-key pattern or `password =` anywhere.
    - No `Action = "*"`.
    - Service wildcards found only as `kms:*` in key policies (account-root delegation in bootstrap and the security module) and `s3:*` inside the Deny statements that enforce TLS.

TEST RESULTS: None. There is no Scala change, so `sbt check` does not apply.

VALIDATION RESULTS: fmt, validate, plan, shellcheck and the security scan are all BLOCKED as above. Only `bash -n` passed.

Plan summary: BLOCKED, so there are no add/change/destroy counts from real output. This is a new environment with no state, so the first plan should contain only creates; that still has to be confirmed by a real plan.

Resource inventory, counted by hand from source (not plan output): 114 resource blocks in the stack. Expanded for dev defaults that is about 169 instances:
- network 58, data_lake 31, iam 14, compute 15, observability 15, workflow 8, s3vectors 7, neptune 7, security 6, dynamodb 5, emr 2, foundation 1, opensearch 0
- plus 9 in the bootstrap root

What will cost money (sizes are the defaults; no pricing source was checked, so any cost is an unverified estimate):
- **Always-on:**
  - Neptune Serverless, 1 instance, min 1 NCU (max 2.5 in dev, 8 in prod). It does not scale to zero, so expect the largest continuous charge here (unverified).
  - One NAT gateway plus its public IP.
  - The ALB, which runs even with 0 tasks.
  - 2 KMS keys in the stack plus 1 in bootstrap.
  - 2 secrets.
  - 12 CloudWatch alarms and 1 dashboard.
  - VPC flow logs ingestion.
  - Container Insights, prod only.
- **Per use:**
  - EMR, only during a pipeline run: up to 5 m5.xlarge nodes in dev, 10 in prod.
  - Fargate: 0 tasks by default (an api task is 0.5 vCPU / 1 GiB).
  - DynamoDB on-demand.
  - S3 and S3 Vectors storage and queries.
  - Bedrock invocations.
- **Off by default:** interface endpoints (hourly per AZ), OpenSearch, spot task nodes, Container Insights in dev.
- Budgets: 50 USD per month in dev, 300 in prod. These are alert thresholds I chose, not estimates.

Stateful resources and how they are protected:
- DynamoDB ×5: deletion_protection on in prod, off in dev; PITR on in prod. Changing the name prefix or KMS key would replace them.
- Neptune cluster and instance: deletion_protection on in prod; prod takes a final snapshot; backups kept 7 days in prod, 1 in dev. Changing the engine version is an in-place upgrade; changing the KMS key or subnet group would replace the cluster.
- S3 ×4: force_destroy is false in prod, versioning on for data buckets, TLS-only, all public access blocked.
- S3 Vectors bucket and 5 indexes: AWS offers no deletion protection for these. Changing the dimension, metric or metadata keys replaces the indexes and loses their vectors.
- Secrets: 30-day recovery window in prod, 0 in dev.
- KMS keys: 30-day deletion window in prod, 7 in dev.
- ECR: force_delete is off in prod.
- `prevent_destroy` cannot be switched by variable, so it is not used in the stack. Instead, `plan.sh` exits 4 and `deploy.sh` refuses any delete or replace of a stateful type unless that address is listed in the release record's `approved_stateful_changes`.

IAM roles (trust principal, then scope):
- **task-execution** (ecs-tasks, SourceAccount/SourceArn conditions): pull from the services ECR repo; write to the api and loader log groups; decrypt with the data key. `ecr:GetAuthorizationToken` uses Resource "*" because AWS gives it no resource scope.
- **api-task**, the runtime reader (ecs-tasks):
  - DynamoDB GetItem and Query on the 5 tables; PutItem only on query-session and evidence-bundle.
  - Neptune ReadDataViaQuery and GetQueryStatus on the cluster.
  - s3vectors QueryVectors and GetVectors on `bucket/index/*`.
  - s3 GetObject on the curated, graph, semantic-context and reports prefixes.
  - KMS Decrypt and GenerateDataKey on the data key.
  - GetSecretValue on the 2 secret ARNs.
  - bedrock InvokeModel on the listed model ARNs.
  - PutMetricData uses Resource "*", limited to the env's namespace.
- **loader-task** (ecs-tasks):
  - DynamoDB Get, Query and Put on run-ledger, artifact-registry, entity-link-cache and evidence-bundle.
  - s3 Get and Put (no Delete) on the 4 curated prefixes, plus a prefix-limited ListBucket.
  - Neptune StartLoaderJob, GetLoaderJobStatus and reads.
  - s3vectors Put, Get and Query.
  - KMS on the data key; Bedrock on the embedding model; PutMetricData limited to the namespace.
- **neptune-s3-load** (rds.amazonaws.com): GetObject and List on `graph/neptune-csv/*`; KMS Decrypt.
- **emr-service** (elasticmapreduce, SourceAccount/SourceArn conditions): the AWS managed policy AmazonEMRServicePolicy_v2 (its EC2 actions are conditioned on a tag); PassRole to the EMR node role only; KMS grants with GrantIsForAWSResource.
- **emr-ec2** instance profile (ec2):
  - Read `raw/*`.
  - Get, Put, Delete and AbortMultipartUpload on the 4 curated prefixes.
  - Read `jars/*` and `emr/*` in artifacts; write `emr/*` in logs.
  - Use the data key.
- **pipeline-sfn** (states, SourceArn = the state machine):
  - RunJobFlow uses Resource "*" (no resource scope exists), conditioned on request tags project and env.
  - Describe, Terminate, AddSteps, DescribeStep, CancelSteps and AddTags on `cluster/*` with the env tag.
  - PassRole on the 2 EMR roles.
  - The 3 rules Step Functions manages for EMR sync.
  - The log-delivery actions use Resource "*" because AWS requires it.
- **deployer**, optional and not created by default (trusted principals from `deployer_principal_arns`):
  - ECR push to the repo; s3 Put and Get on `jars/*`.
  - UpdateService and DescribeServices on the api service; Describe and ListTaskDefinitions use Resource "*".
  - StartExecution on the state machine; Describe, History and Stop on its executions.
  - It cannot read data or apply Terraform.
- **vpc-flow-logs**: write to its own log group only.

There are no wildcard actions on any data store.

ASSUMPTIONS:
- The S3 Vectors resource and argument names, and the provider floor of 6.20, were NOT checked against the registry. The `mcp__terraform` tool was not available in this session.
- The defaults for Neptune engine `1.4.5.0` / family `neptune1.4` and EMR release `emr-7.9.0` are unverified.
- The S3 Vectors KMS service principal `indexing.s3vectors.amazonaws.com` is unverified.
- Whether EMR accepts a task fleet with zero capacity is unverified.
- The minimum allowed Neptune max NCU (2.5) is unverified.
- The vector dimension is 1024, from `EmbeddingModelRegistry.TitanTextV2`, which the code itself marks UNVERIFIED.

RISKS:
1. The api service has 0 tasks because `services.runtime.mode=aws` fails fast in `Runtime.scala`. As a result, smoke-test returns PARTIAL (exit 3).
2. `hadoop_main_class` is empty because `LocalPipeline` is local-only, so `run-pipeline.sh` refuses to start.
3. EMR in-transit encryption is off (it needs a certificate bundle).
4. The EMR node role can DeleteObject on its output prefixes, which the Hadoop and Spark output committers need.
5. The api and loader security groups allow egress on 443 to 0.0.0.0/0, for AWS public endpoints and the LLM provider.
6. The budget sees no cost until the `env` cost-allocation tag is activated.
7. `rollback.sh` leaves known Terraform drift on the api service until the next forward release.
8. The workflow actions are pinned to version tags, not commit SHAs.
9. The S3 Vectors, LLM-usage and application metric widgets stay empty until the application emits those metrics.

MANUAL ACTION REQUIRED (human):
1. Install Terraform >= 1.10 and a scanner (checkov, tfsec or trivy) plus shellcheck, or approve installing them; then re-run this gate.
2. Bootstrap the state bucket with `infra/terraform/bootstrap`, then copy each `envs/<env>/backend.hcl.example` to `backend.hcl` and fill it in.
3. Provide administrator credentials in your own shell for plan and apply.
4. Confirm the `AWSServiceRoleForEMRCleanup` service-linked role exists.
5. Commit the `.terraform.lock.hcl` that the first init generates.
6. After apply, set the two secret values in Secrets Manager.
7. Review and sign the plan by recording `plan_sha256` in a release record.
8. Ask build-engineer to add `infra/plans/` and `infra/terraform/envs/*/backend.hcl` to `.gitignore`. The current `.gitignore` covers `*.tfplan`, but not the `.txt`, `.show.txt` and `.sha256` files plan.sh writes next to it.
9. Approve the always-on cost items above: Neptune, NAT and ALB.

BLOCKED-ON OWNER:
- human (tool installation, state bootstrap and credentials) for fmt, validate, plan and scans
- hadoop-engineer: an S3-capable EMR entrypoint
- service-engineer: the AWS runtime ports, a loader entrypoint and metric emission
- build-engineer: the `.gitignore` entries

BLOCKED-ON EVIDENCE: `command -v` exited 1 for terraform, tofu, tflint, tfsec, checkov, trivy, shellcheck and docker. `plan.sh dev` printed `SCHOLARCHAIN_FAIL script=plan.sh reason=required tool not found on PATH: terraform` and exited 1. `envs/dev/backend.hcl` does not exist.

NEXT GATE: Once the tools and backend exist, infra-engineer re-runs `terraform fmt -check -recursive`, `init -backend=false` plus `validate`, `infra/scripts/plan.sh dev` and a security scan. After that: code-reviewer reviews the infrastructure diff, and the human reviews and signs the plan. No apply happens before then.
