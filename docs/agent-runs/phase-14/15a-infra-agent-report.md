# Phase 14 report 15a: infra-engineer (verbatim final report, resumed run)

STATUS: COMPLETE for the scope the coordinator re-set: items 1, 2, 3, 6, and the source-derived inventory part of item 5. Items 4 and 5's prices were skipped as instructed. Format and validate pass for `stack` and `bootstrap`, and `bash -n` passes on every script. No sbt, no `check.sh`, no `terraform plan`/`apply`/`destroy`, and no `aws` call was run. No IAM change was needed.

OWNER: infra-engineer

WORK ORDER: docs/agent-runs/phase-14/14-infra-work-order.md, as narrowed by the coordinator's resume message. This supersedes my earlier BLOCKED-ON report, which came from a temporary macOS Desktop access block.

FILES CREATED: None

FILES MODIFIED:
- infra/terraform/stack/variables.tf
  - `hadoop_main_class` now defaults to `scholarchain.hadoop.EmrPipeline`, has a non-empty validation, and a corrected description.
  - `spark_main_class` description now lists the args.
  - `api_desired_count` description is no longer stale.
  - New `workflow_run_id`: default `""`. Validation requires the format `^run:sc:v1:[0-9a-f]{32}$`, refuses the all-zero placeholder, and refuses `api_desired_count > 0` while it is empty.
  - New `entity_resolution_policy_version`: default `er-policy-v1`.
  - New `loader_max_bytes_per_file`: default 268435456 (256 MiB), integer between 1 MiB and 512 MiB.
- infra/terraform/stack/main.tf
  - `module.compute` now gets `api_environment`: `SCHOLARCHAIN_ENTITY_RESOLUTION_POLICY_VERSION`, plus `SCHOLARCHAIN_SERVICES_WORKFLOW_RUN_ID` only when it is non-empty.
  - It also gets `loader_environment`: `SCHOLARCHAIN_SERVICES_LOADER_NEPTUNE_LOAD_ROLE_ARN = module.neptune.s3_load_role_arn` and `SCHOLARCHAIN_SERVICES_LOADER_MAX_BYTES_PER_FILE`.
- infra/terraform/stack/outputs.tf: new outputs `neptune_s3_load_role_arn` and `workflow_run_id`.
- infra/terraform/modules/compute/main.tf
  - New inputs `api_environment` and `loader_environment` (default `{}`). Each is merged over `runtime_environment`.
  - The api container uses `api_env_list` and the loader uses `loader_env_list`, so the api gets no loader settings and the reverse.
  - The stale loader comment (old line 332) is replaced with the documented command override `["load","--spark-out","s3://<curated>/graph/spark/v1/run=<name>/","--run-id","run:sc:v1:<32 hex>"]`, its exit codes, and the heap note.
  - Loader cpu and memory are unchanged (1024 / 2048).
- infra/terraform/modules/workflow/main.tf
  - `ValidateInput` now requires `$.runLabel` to be present and a string.
  - The Spark args are now `..., '--out', $.spark.out, '--run-label', $.runLabel)`.
  - The RejectInput cause and a comment are updated.
- infra/scripts/run-pipeline.sh
  - The hadoop args are now `["--input", $hin, "--out", $hout, "--run-label", $label]`. `$label` is the execution name `<label>-<sha12>`, at most 53 characters, which fits `^[a-z0-9][a-z0-9-]{0,63}$`.
  - The refusal message for an empty main class is updated, and a comment documents the loader follow-up.
- infra/scripts/README.md: new section "After a pipeline run: load it, then point the api at it" with the loader run command.
- infra/terraform/README.md: the stale `api_desired_count` paragraph is updated.

COMMANDS RUN:
1. Reads (cat, sed, grep) of the infra sources, `build.sbt` lines 175 to 190, and the services and storage sources listed below. All read-only.
2. A python3 heredoc edit of `run-pipeline.sh` and `workflow/main.tf`. The edit of the stack files through Bash was blocked by `guard-dangerous.sh`: it read the prose "...aws mode exits 2..." inside the heredoc as an AWS CLI call. Nothing was written by that call, and I made the same edits with the Edit tool instead.
3. A gate attempt that used `/tmp/sc-init-$r.log` was refused by the guard (variable write target). I re-ran it with literal paths.
4. Gates, run in the repository root (output below):
   - `terraform version`
   - `terraform fmt -check -recursive -diff infra/terraform`
   - For `stack` and `bootstrap`: `TF_DATA_DIR=/tmp/sc-tf-phase14/<root> terraform -chdir=infra/terraform/<root> init -backend=false -input=false -lockfile=readonly -no-color`, then `validate -no-color`
   - `bash -n` on every `infra/scripts/*.sh`
   - `command -v shellcheck tfsec checkov trivy`
   - `git status --short infra`
   - After the last edit: fmt, stack validate, and `bash -n run-pipeline.sh` again.

TEST RESULTS: None. No sbt, as instructed; build-engineer runs it.

VALIDATION RESULTS (final tree, verbatim):
- `Terraform v1.17.2`
- `fmt_exit=0` (also after the last edit)
- stack: `Success! The configuration is valid.` / `validate_stack=0` (also after the last edit)
- bootstrap: `Success! The configuration is valid.` / `validate_bootstrap=0`
- The `init_<root>=` exit code printed empty (a PIPESTATUS quirk of the shell). Init completed, as the following successful validate shows. `-lockfile=readonly` was used, and `git status` shows no `.terraform.lock.hcl` change.
- `bash -n`: ok for archive-evidence.sh, check.sh, cleanup.sh, deploy.sh, lib.sh, package.sh, plan.sh, rollback.sh, run-experiment.sh, run-pipeline.sh and smoke-test.sh. Re-run on run-pipeline.sh after the last edit: `bash_n_run_pipeline=0`.
- `no shellcheck`, `no tfsec`, `no checkov`, `no trivy`: no shellcheck run and no security scan ran.
- `terraform plan` was not run. There is no backend or credentials, and the work order forbids it.

ITEM 3: LOADER IAM CHECK. Nothing was missing, so nothing was added and IAM is unchanged.
- `modules/iam/main.tf`, `aws_iam_role_policy.loader_task`:
  - `s3:GetObject` and `s3:PutObject` on `<curated>/graph/*`. This covers reading `graph/spark/v1/*`, writing `graph/metrics/v1/*`, `graph/coauthor_edges/v1/*` and `graph/neptune-csv/v1/*`, and HeadObject, which `s3:GetObject` authorises.
  - `s3:ListBucket` with prefix `graph/*`.
  - KMS `Decrypt` and `GenerateDataKey` on the data key.
  - `neptune-db:StartLoaderJob`, `GetLoaderJobStatus`, `ReadDataViaQuery` and `GetQueryStatus`.
  - DynamoDB `GetItem`, `Query` and `PutItem` on run-ledger, artifact-registry, entity-link-cache and evidence-bundle. Metric and ranking items go to `Table.ArtifactRegistry` (`modules/storage/.../SparkLoad.scala:560`).
- The storage SDK calls I grepped (getItem, putItem, query, headObject, putObject, listObjectsV2, the vector calls, startLoaderJob, getLoaderJobStatus) are all covered.
- The grant is the existing `graph/*` grant. It is broader than the four prefixes, and I left it as it is.
- `modules/neptune/main.tf`, `aws_iam_role_policy.s3_load`: `s3:GetObject` on `<curated>/graph/neptune-csv/*`, ListBucket with that prefix, and KMS Decrypt. This covers `graph/neptune-csv/v1/*`.
- Network already has `loader_to_neptune` on 8182 and HTTPS egress for the loader.
- The loader does not need the api-only settings. `AwsMode.loaderConfig` checks only `common` plus the loader config; `workflow.runId` and `policyVersion` are checked only in `apiConfig` (`modules/services/.../AwsMode.scala:118-150`).

SECURITY-RELEVANT CHANGES (for review and the human):
- No IAM, KMS, security group or secret change.
- Container environment only. The loader gets a role ARN (not a secret) and a byte cap. The api gets the policy version and, later, a run id. These are non-secret values in task definitions, and both task definitions get new revisions (`skip_destroy`, so old revisions stay).

ITEM 5: DEV INVENTORY. This is derived from the source with `envs/dev/terraform.tfvars` and variable defaults. It is NOT plan output: data sources are excluded, and the count can differ from a real plan.
`api_desired_count=0`, so no autoscaling target or policy. `deployer_principal_arns=[]`, so no deployer role. `enable_opensearch=false`, `nat_mode=single`, `az_count=2`, interface endpoints off, flow logs on, no certificate (internal HTTP listener), no alarm or budget emails, cost allocation tags off.

| Module | Resources (count) | Total | Always-on / per-use |
|---|---|---|---|
| foundation | budget 1 | 1 | free control object |
| security | KMS keys 2 (data, logs; rotation on), aliases 2, Secrets Manager secrets 2 (`scholarchain/dev/llm-api-key`, `scholarchain/dev/api-keys.v1`; values set by the human) | 6 | keys and secrets always-on (monthly per key/secret, plus per request) |
| network | VPC 1, default SG 1, subnets 6 (3 tiers x 2 AZ), IGW 1, EIP 1, NAT gateway 1, route tables 4, routes 3, route table associations 6, gateway endpoints 2 (S3, DynamoDB), interface endpoints 0, flow logs 4 (log group, role, policy, flow log; REJECT only), security groups 9, SG rules 30 (chain 8+8, alb listener 1, https_out 2, emr_s3 2, emr_intra 4, emr primary to service 1, emr_https_nat 2) | 67 | **NAT gateway: always-on hourly plus per GB.** The EIP is attached to the NAT, so it is a public IPv4 address billed hourly. Flow logs are per-use (ingest). The rest is free |
| data_lake | S3 buckets 4 (raw, curated, artifacts: SSE-KMS, versioned, noncurrent versions expire after 30 days; logs: SSE-S3, expiry 90 days in dev), plus 27 bucket sub-resources (public access block, ownership, versioning, SSE x4, lifecycle 3+1, logging 3, policy 3+1) | 31 | storage and requests per use; empty buckets cost about nothing |
| dynamodb | tables 5, PAY_PER_REQUEST, PITR off in dev, SSE with the data KMS key | 5 | on-demand per request plus storage |
| s3vectors | vector bucket 1, indexes 5 (dimension 1024, cosine), bucket policy 1 | 7 | per-use (storage, puts, queries) |
| neptune | serverless cluster 1, `db.serverless` instance 1, min 1 NCU, max 2.5 NCU, subnet group 1, cluster parameter group 1, s3-load role and policy 2, audit log group 1; backup retention 1 day | 7 | **Always-on: at least 1 NCU every hour**, plus storage, I/O and audit log ingest |
| opensearch | none | 0 | none |
| iam | roles 6 (task_execution, api_task, loader_task, emr_service, emr_ec2, state_machine), inline policies 6, managed attachment 1 (`AmazonEMRServicePolicy_v2`), instance profile 1 | 14 | free |
| emr | security configuration 1, bootstrap script object 1 | 2 | free (the cluster is transient, see workflow) |
| compute | ECR repo 1 (KMS, immutable, scan on push) + lifecycle 1, ECS cluster 1 + capacity providers 1, log groups 2 (api, loader), Cloud Map namespace 1 + service 1, ALB 1 (application, internal, in app subnets, access logs to the logs bucket) + target group 1 + HTTP:80 listener 1, task definitions 2, ECS service 1 (desired 0) | 15 | **ALB: always-on hourly plus LCU.** The private DNS namespace (Route 53 hosted zone) is always-on monthly. ECR storage is per GB. Fargate is per task-hour (api 0.5 vCPU / 1 GiB x desired count; loader 1 vCPU / 2 GiB only while a load runs) |
| workflow | Step Functions state machine 1 (STANDARD) + log group 1, SQS queues 2 (events, DLQ; KMS logs key) + policies 2, EventBridge rule 1 + target 1 | 8 | per-use (state transitions, messages); idle is about free |
| observability | SNS topic 1, log metric filter 1, CloudWatch alarms 12 (7 named + 5 DynamoDB throttle), dashboard 1 | 15 | always-on monthly per alarm and per dashboard (free-tier allowances may apply) |
| **Total** | | **178** | |

Sizing facts a price needs (dev):
- Region: us-east-1.
- Neptune serverless: min 1 NCU, max 2.5 NCU, 1 instance, backup retention 1 day, audit log export on.
- NAT: 1 gateway (single) plus 1 EIP. 2 AZs. Gateway endpoints for S3 and DynamoDB (S3 and DynamoDB traffic skips the NAT). Interface endpoints: 0.
- ALB: 1 application load balancer, internal, HTTP:80, access logs to S3.
- Fargate (X86_64, Linux): api 512 CPU / 1024 MiB, desired 0, autoscaling max 2 (target only when desired > 0); loader 1024 CPU / 2048 MiB, on demand.
- EMR (transient per run, release `emr-7.9.0`, apps Hadoop and Spark), all on-demand m5.xlarge:
  - Start: primary 1 + core 2 + spot task 0 = 3 instances.
  - Managed-scaling ceiling `emr_max_instances = 5` in total (max 4 units beyond the primary; core capped at 2).
  - Idle auto-termination 1800 s; state machine hard timeout 14400 s.
  - EBS uses the default volume per instance type (none configured; size UNVERIFIED). Local disk and S3 encryption use KMS.
  - Worst-case ceiling for one run: 5 x m5.xlarge for up to 4 h. EC2 + EMR uplift + EBS + NAT data apply.
- CloudWatch log groups: 5 (api, loader, VPC flow, Neptune audit, state machine), retention 14 days, KMS logs key.
- Alarms 12, dashboard 1, metric filter 1. Container Insights off.
- KMS: 2 customer-managed keys in the stack plus 1 in bootstrap = 3.
- Secrets Manager: 2 secrets.
- DynamoDB: 5 on-demand tables, PITR off. S3: 4 buckets. S3 Vectors: 1 bucket, 5 indexes.
- Budget: 50 USD per month, with no notification emails.

Cheapest safe ways to cut idle cost (none implemented):
- Neptune: there is no lower serverless floor in the config than 1 NCU; whether the service allows less is UNVERIFIED. The next options would be: removing Neptune between uses (cleanup.sh, data loss unless snapshotted), or a stop/start of the cluster if serverless supports it (UNVERIFIED).
- NAT: `nat_mode = "none"` plus `enable_interface_endpoints = true` swaps NAT hourly and per-GB charges for interface-endpoint hourly charges per AZ (7 services x 2 AZ). That is probably not cheaper, so verify prices first. `nat_mode = "none"` without endpoints breaks ECR pulls, logs, STS and Secrets Manager.
- ALB: no switch exists to drop it while the api is at 0. Adding one would be a code change.
- Alarms and dashboard: small, but fixed monthly.
- cleanup.sh between sessions removes all always-on items. Data is lost unless backed up, so that needs a human decision.

Bootstrap root (`infra/terraform/bootstrap`, run once per account by the human, local state), 9 resources: KMS key 1 (rotation on) + alias 1; S3 state bucket `scholarchain-tfstate-<account>` 1 with public access block, ownership controls, versioning (Enabled), SSE-KMS, lifecycle (noncurrent versions expire after 90 days, multipart aborted after 7 days), and bucket policy. Cost drivers: 1 KMS key per month plus requests, and a few KB of S3 storage.

ITEM 6: HUMAN STEPS FROM "SIGNED IN TO AWS" TO "PLAN READY FOR APPROVAL"
1. In your own terminal, sign in with the profile for the target account (for example `aws sso login --profile <p>`; `export AWS_PROFILE=<p>`). Check it with `aws sts get-caller-identity`. Prerequisites: terraform >= 1.10 (1.17.2 is installed here), jq, AWS CLI v2 and git.
2. Bootstrap, once per account, with admin credentials: `terraform -chdir=infra/terraform/bootstrap init`, then `plan -out=bootstrap.tfplan -var owner=scholarchain-course`, review it, then `apply bootstrap.tfplan`. This is the only apply the human runs directly, per `infra/terraform/README.md`.
3. Copy `infra/terraform/envs/dev/backend.hcl.example` to `envs/dev/backend.hcl` and fill in the bucket and KMS key ARN from the bootstrap outputs. Do not commit it.
4. Optionally set non-secret tfvars: budget or alarm emails, and `deployer_principal_arns`. Leave `workflow_run_id` empty and `api_desired_count = 0` for the first plan.
5. Commit the reviewed Phase 14 changes yourself. `plan.sh` refuses a dirty tree, and agents never commit.
6. Have infra-engineer run `infra/scripts/plan.sh dev` (it prompts each time), or run it yourself. This creates the saved plan, `.sha256` and `summary.json` under `infra/plans/dev/`.
7. Review the plan and summary against this inventory, then write the release record (plan file plus sha256). That is the approval gate before deploy-engineer's `deploy.sh`.
8. Before any api run: set the api-keys secret value in Secrets Manager. Later, after `/run-pipeline` and a loader run, set `workflow_run_id` and `api_desired_count = 1` through a new plan.

ASSUMPTIONS:
1. 256 MiB per file assumes the image's `-XX:MaxRAMPercentage=75.0` (`build.sbt:183`), about 1.5 GiB of heap. One file is held as raw bytes, a decoded String and parsed rows at once. Files over the cap are refused (`OBJECT_TOO_LARGE`), never partly loaded.
2. Policy version `er-policy-v1` is the Spark `--policy` default, per report 10.
3. `workflow_run_id` stays empty until a load reports a runId; while it is empty the api is kept at 0 by validation.
4. The workflow module still accepts an empty `hadoop_main_class`; the stack enforces non-empty.

RISKS:
1. EMR Scala 2.13 versus the `emr-7.9.0` Spark runtime (report 07 RISKS 1) is still open; item 4 was skipped as instructed. It may fail the Spark step on the first run.
2. No approved script runs the loader task. Starting it with `ecs run-task` is a live change, so the executor and gate need a human or factory decision. A `load.sh` is not in the guard-bound script list.
3. The api core window default (2000-2024) versus the Spark windows (report 10 RISKS 3) is not addressed. `SCHOLARCHAIN_GRAPH_WINDOW_*` may be needed later.
4. The inventory is source-derived. Plan output is the authority, and the count may differ.
5. No security scanner or shellcheck is installed, so neither ran.
6. Cost-relevant: no instance count, class or capacity changed. The always-on items (Neptune at 1 NCU minimum, NAT + EIP, ALB, private DNS zone, KMS, secrets, alarms) are unchanged from Phase 12/13 and are escalated with this inventory for pricing.

MANUAL ACTION REQUIRED:
- The orchestrator gathers prices from public AWS pages for the sizing facts above.
- The human follows the item 6 steps.
- The human decides who runs the loader task, and how.

BLOCKED-ON OWNER: None

BLOCKED-ON EVIDENCE: None

NEXT GATE: code-reviewer reviews the infra diff (8 files above; no IAM change). Then the orchestrator adds prices. The human approves the inventory and cost, then completes item 6. Then infra-engineer produces `terraform plan -out` with the approved backend, and the human approves that exact plan.
