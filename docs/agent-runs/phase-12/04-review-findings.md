# Phase 12 review 04: code-reviewer findings (verbatim)

Copied by the orchestrator from the agent's final hand-back, 2026-11-26.
Note: the reviewer ran before `01-infra-agent-report.md` was filed (it was written in parallel), hence gate item 9 BLOCKED-ON.

**Verdict: REQUEST-CHANGES**

---

STATUS: COMPLETE (verdict REQUEST-CHANGES; gate item 9 is BLOCKED-ON the missing agent report)

OWNER: code-reviewer

WORK ORDER: /Users/abdulswork/Desktop/scholarchain/docs/agent-runs/phase-12/03-review-work-order.md (Phase 12 infrastructure diff, base fe463f3, uncommitted)

FILES CREATED: None
FILES MODIFIED: None

COMMANDS RUN: None. I have no shell. I used Read, Grep and Glob only. The evidence supplied to me is 02-command-output/tool-availability.txt, bash-n.txt and file-inventory.txt.

TEST RESULTS:
- `bash -n` exited 0 for all 7 scripts (supplied in bash-n.txt). That covers syntax only.
- terraform fmt, init/validate, plan, shellcheck, tflint, tfsec, checkov and trivy did not run. tool-availability.txt shows `command -v` exit=1 for each of them and for docker.
- So these remain UNVERIFIED: whether the HCL parses, argument names (especially `aws_s3vectors_*`), provider schema compatibility, references between modules, every add/change/destroy count, and the absence of stateful replacements in a real plan. No security scan exists.
- sbt check does not apply: no build source changed.

VALIDATION RESULTS

Verdict: REQUEST-CHANGES. No BLOCKER on the security gates (items 2, 3, 5). There are six MAJOR findings: two weaken the plan and deploy gates, two are likely runtime failures, and two need routing to other owners. Gate item 9 is BLOCKED-ON: /Users/abdulswork/Desktop/scholarchain/docs/agent-runs/phase-12/01-infra-agent-report.md does not exist, so none of the author's claims (counts, role scopes, verified provider version, check results) could be checked.

Gate checklist (priority order: 2, 3, 5, 6, 1, then the rest)

Gate 2, IAM: PASS, with M3 and M4 below. Every `Resource = "*"` and service wildcard, with my judgment:
- iam/main.tf:123-129 `cloudwatch:PutMetricData` on `*`. Justified: the action has no resource scope, and a `cloudwatch:namespace` condition limits it.
- iam/main.tf:146-150 and 536-540 `ecr:GetAuthorizationToken` on `*`. Justified: no resource scope exists.
- iam/main.tf:471-477 `elasticmapreduce:RunJobFlow` on `*`. Justified: it is conditioned on `aws:RequestTag/project` and `aws:RequestTag/env`.
- iam/main.tf:501-507 Step Functions log-delivery actions on `*`. Justified: AWS documents these as having no resource scope.
- iam/main.tf:566-570 `ecs:DescribeTaskDefinition` and `ecs:ListTaskDefinitions` on `*`. Justified: read-only, no resource scope.
- security/main.tf:51-52 and 87-88, bootstrap/main.tf:55-56: `kms:*` on `*` for the account root. This is the standard key-policy root delegation, so justified.
- security/main.tf:61, 95, 105, 113: service-principal statements in key policies. Here `*` means "this key". They carry SourceAccount, SourceArn or encryption-context conditions. The `kms:ReEncrypt*` and `GenerateDataKey*` wildcards follow the AWS CloudWatch Logs documentation pattern. Justified.
- data_lake/main.tf:131 and bootstrap/main.tf:129: `s3:*` appears only in TLS-only Deny statements. Justified.
- s3vectors/main.tf:85-94: Deny-only bucket policy. Justified.
- Managed policy AmazonEMRServicePolicy_v2 (iam/main.tf:339-342): it is tag-conditioned. The subnets and SGs carry the required tag (network/main.tf:64, 98, 264).

The DynamoDB and S3 Vectors actions granted match the actual SDK calls in modules/storage: putItem, getItem, query, putVectors, getVectors, queryVectors. Table names, the TTL attribute, the 5 vector index names and NonFilterable keys match Storage.scala:46-51, 480-484, 583-587 and 623.

Gate 3, nothing public: PASS.
- All 4 data buckets and the state bucket block public access, use BucketOwnerEnforced, and have TLS-only policies.
- Bucket Allow statements go only to the S3 logging service (with SourceAccount) and the ELB account.
- Neptune: `publicly_accessible = false`, sits in data subnets that have no IGW or NAT route, and uses IAM auth.
- OpenSearch is count 0 and VPC-only when enabled.
- The ALB is internal by default. Internet-facing requires a certificate (variables.tf:112-115), and ingress defaults to the VPC CIDR.
- The default security group has no rules, and public subnets do not assign public IPs.

Gate 5, secrets: PASS.
- No `aws_secretsmanager_secret_version`, secret string, key or token exists anywhere in infra/ (grep).
- Secrets are empty containers (security/main.tf:138-144). The runtime environment passes secret names only (stack/main.tf:190, 194).
- The ECR password is piped to `--password-stdin` and the output is discarded (deploy.sh:99).

Gate 6, scripts: PASS, with M1 below.
- Strict mode: all scripts and lib.sh.
- No interactive prompts: `-input=false`; no `read` from a TTY.
- Dirty-tree refusal: plan.sh:40, deploy.sh:40, run-pipeline.sh:39.
- Images are tagged by the full Git SHA in an IMMUTABLE repository with scan-on-push. Deploy fails on CRITICAL findings.
- Markers use the `SCHOLARCHAIN_` prefix.
- Revision verification: deploy.sh:149-159, rollback.sh:73-76, smoke-test.sh:92.
- Plan output is shown with `tee`, not hidden.
- cleanup.sh is dev-only and requires `--confirm-destroy dev`, a matching `--expect-resource-count` and a record checksum. It prints every SCHOLARCHAIN_CLEANUP_DESTROY line before apply and refuses plans that are not destroy-only.

Gate 1, stateful destroy detection: logic is correct, but it fails open (M1).
- The jq filter is correct. Replacements (`delete+create` and `create+delete`) are caught by `*delete*`.
- deploy.sh blocks any stateful delete or replace not listed in `approved_stateful_changes`. `none` never matches an address, so it correctly blocks.
- plan.sh exits 4 when a stateful delete or replace is present.

Gate 4, capacity: PASS.
- EMR: the ceiling defaults to 5, dev is 5 and prod is 10, with validation of 3..10 (variables.tf:212-220). A precondition at workflow/main.tf:279-284 checks capacity at start. Managed scaling allows at most max-1 core/task units plus the primary. Capacity is never taken from execution input. There is a hard timeout and idle auto-termination. Spot defaults to 0, and core nodes are on-demand.
- Neptune: 1-2.5 NCU in dev, 1-8 in prod, validated at 16 or below.
- Fargate: desired count 0, with caps of 4 for desired and 8 for max.
- One NAT gateway; interface endpoints off; OpenSearch off.

Gate 7, ownership: PASS.
- Every changed path is under infra/** or .github/workflows/**, both owned by infra-engineer. This includes the deleted infra/terraform/.gitkeep and infra/scripts/.gitkeep.
- docs/agent-runs/phase-12 belongs to the orchestrator.
- Script names match the guard bindings (guard-dangerous.sh:351-353). run-bounded-pipeline.sh is correctly implemented as run-pipeline.sh.

Gate 8, static Terraform correctness: partly checkable. Details under M4 and M5 and the UNVERIFIED list.
- No cycle is visible at resource level: module.s3vectors and module.iam reference each other only through role ARN and policy ARN, and the same holds for opensearch and iam.

Findings

MAJOR

M1. The stateful-destroy gate fails open.
- Location: infra/scripts/lib.sh:112-114 and 125-150 (`done < <(sc_plan_changes "$plan")`), used by deploy.sh:63-70 and plan.sh:71-82.
- Cause: `set -e`, `pipefail` and the ERR trap do not see a failure inside process substitution.
- Failure scenario: if `terraform show -json` or jq fails, the summary prints add=0 change=0 destroy=0 stateful=0. plan.sh then exits 0, and deploy.sh goes on to `terraform apply` without checking stateful changes. cleanup.sh fails closed only by accident, because it requires a count above zero.
- Fix: write the JSON to a temp file with a checked exit, then parse it. Also fail if `.resource_changes` is missing.
- Owner: infra-engineer.

M2. Generated plan artifacts and the filled-in backend config are not git-ignored.
- Location: .gitignore covers `*.tfplan` but not `*.tfplan.txt`, `*.tfplan.show.txt`, `*.tfplan.sha256` or `infra/terraform/envs/*/backend.hcl`. lib.sh:63-65 says these "must also be git-ignored", and sc_require_clean_tree hides them from the dirty check.
- Failure scenario: the human runs `git add .` and commits the full plan text (account ID, ARNs, every attribute) and the real state bucket and KMS ARN. The work order forbids real account identifiers in git.
- Owner: build-engineer (.gitignore). Route through the orchestrator.

M3. Deployment execution is not least-privilege.
- Location: iam/main.tf:12 says apply "runs with the human's administrator credentials". infra/terraform/README.md:63 says "Agents never hold them". But deploy.sh:125 and cleanup.sh:73 run `terraform apply` and are executed by the deploy-engineer agent, so that agent process holds admin credentials.
- The deployer role (iam/main.tf:514-585) cannot apply Terraform. The prompt's least-privilege "deployment execution" role is therefore not provided for the actual apply path, and the README contradicts the scripts.
- Needs either a scoped Terraform-apply role or an explicit human decision accepting this.
- Owner: infra-engineer, plus a human security decision.

M4. The Step Functions role likely cannot create the cluster it defines (UNVERIFIED).
- Location: workflow/main.tf:138 sets AutoTerminationPolicy and :179-187 sets ManagedScalingPolicy. The role at iam/main.tf:470-484 grants RunJobFlow, AddTags and similar, but not `elasticmapreduce:PutAutoTerminationPolicy` or `elasticmapreduce:PutManagedScalingPolicy`. To my knowledge, EMR checks both when these policies are passed at create time.
- Failure scenario: every pipeline execution fails at CreateCluster with AccessDenied. It fails safe (no cluster), but the bounded run never works.
- Verify against the EMR IAM docs and on the first sample run.
- Owner: infra-engineer.

M5. EMR managed security groups probably have no general egress (UNVERIFIED).
- Location: network/main.tf:258-265 has no egress blocks. Terraform removes AWS's default allow-all egress on new VPC security groups. The only egress added for emr_primary and emr_core is 443 to the endpoints SG (:278-279).
- Failure scenario: unless EMR re-adds outbound rules to SGs you supply yourself, nodes cannot reach the S3 gateway endpoint (raw input, jars, logs) or NAT, and cluster provisioning or the steps fail.
- Related: the emr_ec2 role (iam/main.tf:385-444) has no access to AWS-owned EMR buckets, if the release needs it.
- Fix: add explicit egress (443 to the S3 prefix list, or 0.0.0.0/0 on 443), or record evidence that EMR adds it.
- Owner: infra-engineer.

M6. plan.sh bypasses the "terraform plan only by infra-engineer" control.
- plan.sh runs `terraform plan` internally, but it is not in guard-dangerous.sh's executor binding and not in `permissions.ask` (settings.json:40-51 lists only the 5 approved scripts and `terraform plan:*`).
- Any agent with Bash, for example deploy-engineer, can run a plan through the script without the identity check.
- This is a guard weakening, so it is a constitutional and security escalation.
- Owner: factory-engineer (bind plan.sh to infra-engineer and add it to ask), with human ratification.

MINOR

- m1. infra/scripts/lib.sh:13: SC_STATEFUL_TYPES omits `aws_cloudwatch_log_group` (Neptune audit and flow logs) and `aws_sqs_queue` (DLQ evidence). Updates that reduce safety are not flagged either: `deletion_protection` going true to false, `force_destroy`, versioning set to Suspended, PITR turned off. Owner: infra-engineer.
- m2. stack/versions.tf:3-9, 21 and bootstrap/main.tf:16:
  - The AWS provider has a range constraint (>= 6.20, < 7), not a pin.
  - No .terraform.lock.hcl is committed.
  - The required registry check for the first provider version with S3 Vectors resources was not done (the file says so).
  - CI will resolve whatever 6.x is latest.
  - Owner: infra-engineer.
- m3. compute/main.tf:355-399:
  - The ECS service has autoscaling but no `lifecycle { ignore_changes = [desired_count] }`, so every apply resets the count that autoscaling set.
  - After a rollback, Terraform drift on `task_definition` means the next routine apply silently rolls forward. This is documented in rollback.sh:11-12.
  - Owner: infra-engineer.
- m4. No `prevent_destroy` on prod stateful resources in the stack. Protection relies on deletion_protection, force_destroy=false, KMS and secret recovery windows, and the M1 gate. Owner: infra-engineer.
- m5. workflow/main.tf:220-243: the jar, main class and Spark arguments come from execution input. Any principal with `states:StartExecution` (the deployer role) can run arbitrary commands on EMR as emr_ec2. The blast radius is bounded by that role's scope. Owner: infra-engineer.
- m6. deploy.sh:49 and 65-70: `approved_stateful_changes` is read from a release record written by deploy-engineer, the same agent that executes it. The human must read the record contents at the permission prompt. Owner: human gate; noted for the orchestrator.
- m7. rollback.sh:56: `--max-items 50 --output text` may add a NextToken token to the loop input when results are truncated (UNVERIFIED). Owner: infra-engineer.
- m8. Cost risk (UNVERIFIED; no pricing source was recorded): Neptune at min_ncu=1 runs all the time, plus one NAT gateway and one ALB per hour. Together they may exceed the dev `budget_limit_usd = 50` (envs/dev/terraform.tfvars:9). The human should check pricing before apply.
- m9. .github/workflows/infra-ci.yml:25, 28, 47: actions use major-version tags, not commit SHAs (the file acknowledges this). Owner: infra-engineer.

NIT

- Hardcoded `arn:aws` partition at opensearch/main.tf:126 and bootstrap/main.tf:54. The rest of the stack uses data.aws_partition.
- Trust policies without `aws:SourceAccount`: flow-logs role (network/main.tf:204-215) and Neptune s3_load role (neptune/main.tf:93-103).
- neptune/main.tf:202-204: the output `s3_load_role_arn` returns the `iam_roles` set, not an ARN.
- iam/main.tf:3-4 and :193: comments mention "audit records", but no audit table exists. Only query-session and evidence-bundle are writable.

UNVERIFIED (not checkable without terraform, the registry or AWS)
- S3 Vectors resource and argument names: s3vectors/main.tf:53-96, including `force_destroy`, `vector_bucket_arn`, the shape of `metadata_configuration`, and `encryption_configuration` on the index.
- The KMS principal `indexing.s3vectors.amazonaws.com`.
- Neptune engine 1.4.5.0 with family neptune1.4.
- emr-7.9.0.
- The EMR security configuration's InstanceMetadataServiceConfiguration key.
- Whether EMR accepts a TASK fleet with zero target capacity.
- `data.aws_region.current.region`, which needs provider 6.x.
- smoke-test's `index.dimension` query path.
- Whether `terraform output -raw` on an empty state behaves as deploy.sh:113 expects.
- All plan counts. No plan exists, so the gate condition "plan contains no unexplained destroy or replacement" cannot be shown yet. For a first create, deletes are not expected.

ASSUMPTIONS
- The working tree equals the supplied file inventory. I did not diff against fe463f3. All of infra/terraform/** and infra/scripts/*.sh are new; infra/policies/.gitkeep was already there.
- The EMR IAM and security-group behavior in M4 and M5 comes from my knowledge of AWS documentation, not from a recorded source. Both are marked UNVERIFIED.

RISKS
- Approving without M1 leaves the stateful-destroy gate dependent on `terraform show -json` never failing silently.
- Without M2, a routine `git add .` commits the account ID and the full plan text.
- M4 and M5 will probably surface only on the first bounded EMR run. They fail safe: no cluster, or the cluster is terminated by the Catch path.

MANUAL ACTION REQUIRED
- Human: decide on M3 (agent-held admin credentials for apply, or a scoped deploy role) and review the m8 cost risk.
- Human: install terraform, shellcheck and a scanner, or approve their installation, so fmt, validate, plan and the scans can run. Then re-review the real plan output and sign it before any apply.

BLOCKED-ON OWNER
- infra-engineer: M1, M3, M4, M5, and m1-m5, m7, m9.
- build-engineer: M2 (.gitignore).
- factory-engineer: M6 (guard binding and permissions.ask for plan.sh).
- Orchestrator: file the agent report.

BLOCKED-ON EVIDENCE
- /Users/abdulswork/Desktop/scholarchain/docs/agent-runs/phase-12/01-infra-agent-report.md (missing; gate item 9).
- Recorded output of terraform fmt -check, init -backend=false plus validate for stack and bootstrap, a saved dev plan with its add/change/destroy counts, and shellcheck and security-scan output.

NEXT GATE
- Orchestrator routes M1-M5 to infra-engineer, M2 to build-engineer and M6 to factory-engineer.
- Then re-review with the agent report and real fmt, validate, plan and scan output.
- Human signs the plan. No apply before that.
