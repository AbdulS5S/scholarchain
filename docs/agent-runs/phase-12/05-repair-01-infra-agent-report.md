# Phase 12 repair 01 report: infra-engineer (verbatim)

Copied by the orchestrator from the agent's final hand-back, 2026-11-26. Orchestrator re-ran `bash -n`:
`02-command-output/bash-n-after-repair-01.txt` (7/7 exit=0; no `< <(` process substitution found).

---

## Phase 12 repair 01: infra-engineer report

All 13 assigned items are FIXED. Every edited script passes `bash -n`, but the Terraform has never been formatted, validated or planned: terraform, shellcheck and every security scanner are missing on this machine. M4, M5 and the Neptune trust condition rest on my knowledge of AWS behaviour and stay UNVERIFIED until the first bounded run.

**STATUS:** COMPLETE (repairs made). The Terraform gate is BLOCKED-ON tool availability.

**OWNER:** infra-engineer

**WORK ORDER:** /Users/abdulswork/Desktop/scholarchain/docs/agent-runs/phase-12/05-repair-01-infra-work-order.md (inputs: 04-review-findings.md)

**FILES CREATED:** None

**FILES MODIFIED:**
- /Users/abdulswork/Desktop/scholarchain/infra/scripts/lib.sh
- /Users/abdulswork/Desktop/scholarchain/infra/scripts/plan.sh
- /Users/abdulswork/Desktop/scholarchain/infra/scripts/deploy.sh
- /Users/abdulswork/Desktop/scholarchain/infra/scripts/cleanup.sh
- /Users/abdulswork/Desktop/scholarchain/infra/scripts/rollback.sh
- /Users/abdulswork/Desktop/scholarchain/infra/scripts/run-pipeline.sh
- /Users/abdulswork/Desktop/scholarchain/infra/terraform/README.md
- /Users/abdulswork/Desktop/scholarchain/infra/terraform/modules/iam/main.tf
- /Users/abdulswork/Desktop/scholarchain/infra/terraform/modules/network/main.tf
- /Users/abdulswork/Desktop/scholarchain/infra/terraform/modules/workflow/main.tf
- /Users/abdulswork/Desktop/scholarchain/infra/terraform/modules/compute/main.tf
- /Users/abdulswork/Desktop/scholarchain/infra/terraform/modules/neptune/main.tf
- /Users/abdulswork/Desktop/scholarchain/infra/terraform/modules/opensearch/main.tf
- /Users/abdulswork/Desktop/scholarchain/infra/terraform/bootstrap/main.tf
- /Users/abdulswork/Desktop/scholarchain/infra/terraform/stack/main.tf
- /Users/abdulswork/Desktop/scholarchain/infra/terraform/stack/versions.tf

Nothing was written under docs/**.

### Per-finding results

**M1 FIXED.** The stateful-destroy gate now fails closed.
- `infra/scripts/lib.sh:117` `sc_plan_json`:
  - writes `terraform show -json` to a mode-600 temp file and checks the exit code;
  - then runs `jq -e '(.resource_changes | type) == "array"'`;
  - if either fails, the script stops with `sc_fail`.
- `lib.sh:139` `sc_plan_changes_to` writes the jq output to a file and checks jq's exit code.
- `lib.sh:178` `sc_plan_summary` reads that file. An action it does not recognize now stops the script.
- `cleanup.sh:54-70` also reads from the temp file.
- No process substitution is left in any script (grep for `< <(` found nothing).
- I ran a test harness with a stubbed `sc_tf`:
  - Valid JSON: correct counts.
  - Invalid JSON: exit 1.
  - JSON with no `resource_changes`: exit 1.
  - Failing `terraform show`: exit 1.
  - No temp files were left behind.

**M4 FIXED (UNVERIFIED against EMR's IAM behaviour).** `infra/terraform/modules/iam/main.tf:485-488` adds `elasticmapreduce:PutAutoTerminationPolicy` and `elasticmapreduce:PutManagedScalingPolicy` to `OperateOwnClusters`. They use the same tag-conditioned `cluster/*` scope as the other cluster actions.

**M5 FIXED (UNVERIFIED).** New egress rules in `infra/terraform/modules/network/main.tf:340-395`, each with a comment justifying it:
- `emr_s3` (:351): port 443 to the S3 gateway endpoint prefix list.
- `emr_intra` (:363): all protocols, but only between `emr_primary` and `emr_core`, including each group to itself.
- `emr_primary_to_service` (:374): port 9443 to the EMR service-access group.
- `emr_https_nat` (:386): port 443 to 0.0.0.0/0, created only when a NAT path exists.

The reviewer's related point is not addressed: the emr_ec2 role has no access to AWS-owned EMR buckets.

**M3 FIXED (documentation only, as ordered).**
- `infra/terraform/modules/iam/main.tf:11-16` and `infra/terraform/README.md:63-70` now say plainly that `deploy.sh` and `cleanup.sh` run `terraform apply` with whatever credentials the deploy-engineer process holds.
- Both say a scoped Terraform-apply role is an open human decision. No role was added.

**m1 FIXED.**
- `lib.sh:15` adds `aws_cloudwatch_log_group` and `aws_sqs_queue` to the stateful types. It also adds `aws_s3_bucket_versioning`, which the order did not list.
- `lib.sh:149` flags updates that reduce safety:
  - `deletion_protection` going from true to false;
  - `force_destroy` turned on;
  - `skip_final_snapshot` turned on (also not in the order);
  - versioning no longer Enabled;
  - PITR turned off.
- `plan.sh:83-86` exits 4 when any of these appear.
- `deploy.sh:71-76` refuses them unless they are listed in `approved_stateful_changes`.
- `README.md` documents this below the release-record fields.
- The test harness found all 4 safety-reducing changes in the synthetic plan.

**m2 FIXED.**
- `infra/terraform/stack/versions.tf:3-12` keeps the range constraint and states it is not a pin.
- It marks the first provider version with S3 Vectors resources as UNVERIFIED and says 6.20.0 is not a claim about that.
- It asks for `.terraform.lock.hcl` to be committed. `bootstrap/main.tf:11-12` adds the same note.

**m3 FIXED.** `infra/terraform/modules/compute/main.tf:389-396` adds `lifecycle { ignore_changes = [desired_count] }` with a comment. `task_definition` is deliberately not ignored.

**m5 FIXED.** The bound is now validated in the state machine, `infra/terraform/modules/workflow/main.tf`:
- `ValidateInput` (:235) is a Choice state. Both jars must match `s3://<artifacts>/jars/*/scholarchain-{hadoop,spark}-job.jar`, and the output paths must be strings. Anything else goes to the `RejectInput` Fail state before any cluster is created.
- The Hadoop `MainClass` is pinned from a variable (:273).
- The Spark command line is fixed with `States.Array(...)`, using a pinned class (:291).
- Both class variables are validated with a regex (:124-133).
- `stack/main.tf:227-229` wires in `artifacts_bucket` and both class names.
- `run-pipeline.sh:74-84` input now sends `spark: {jar, hadoopOut, out}` and no main classes.

**m7 FIXED.** `infra/scripts/rollback.sh:56-58` now uses `--no-paginate --max-results 50 --query 'taskDefinitionArns[]'`, with a comment.

**NIT partition FIXED.** `data.aws_partition` replaces the hardcoded `arn:aws` at:
- `bootstrap/main.tf:47,56`
- `opensearch/main.tf:62,128`
- the 4 Step Functions integration ARNs in `workflow/main.tf` (data source at :135)

**NIT SourceAccount FIXED.**
- Flow-logs trust (`network/main.tf:216-219`): `aws:SourceAccount` plus `aws:SourceArn` matching `vpc-flow-log/*`.
- Neptune `s3_load` trust (`neptune/main.tf:103-105`): `aws:SourceAccount`. UNVERIFIED that the loader sends it.

**NIT output FIXED.** `neptune/main.tf:207-208`: `s3_load_role_arn` now returns `aws_iam_role.s3_load.arn`. Nothing consumes it.

**NIT "audit records" FIXED.** `iam/main.tf:4` comment corrected, and the Sid at :197 renamed to `WriteSessionsEvidence`.

**Skipped as ordered:** m4, m6, m8, m9.

### Commands run
- `bash -n` on each of the 7 scripts.
- `command -v` for shellcheck, terraform, tfsec, checkov, trivy and tflint.
- The synthetic plan-summary harness: `/private/tmp/claude-503/-Users-abdulswork-Desktop-scholarchain/270f1546-9eb5-453b-a8e6-671d7508951d/scratchpad/t.sh`.
- grep, sed and python3 for edits and inspection.

No terraform, AWS or MCP calls were made.

### Test results
The harness results:
- Valid plan: `add=1 change=4 destroy=1 replace=1 stateful_destroy_or_replace=2 safety_reductions=4`, exit 0.
- Plan with no `resource_changes`: exit 1.
- Invalid JSON: exit 1.
- Failing `terraform show`: exit 1.
- Leftover temp files: 0.

### Validation results

| Script | `bash -n` exit |
|---|---|
| lib.sh | 0 |
| plan.sh | 0 |
| deploy.sh | 0 |
| cleanup.sh | 0 |
| rollback.sh | 0 |
| run-pipeline.sh | 0 |
| smoke-test.sh | 0 |

- All 7 scripts contain `set -euo pipefail`.
- Every tool checked with `command -v` was missing (exit 1): shellcheck, terraform, tfsec, checkov, trivy, tflint. So `terraform fmt -check -recursive`, `terraform validate`, `terraform plan -out`, shellcheck and the security scan were NOT RUN.
- I checked HCL alignment by eye only (and fixed one line in the workflow module).
- `sbt check` does not apply: no build source changed.

### Assumptions
- EMR checks the two Put*Policy actions when they are passed at cluster creation.
- EMR does not add egress rules to security groups we supply.
- Step Functions `StringMatches` with `*` and `States.Array` with JSONPath arguments behave as documented.
- When a CLI call uses `--no-paginate` with a query, no NextToken reaches the output.

### Risks
- **No-change plans now fail.** Terraform's JSON omits `resource_changes` when nothing changes (to my knowledge), so a no-op plan now stops `plan.sh` and `deploy.sh`. This is fail-closed as ordered and is documented in the README.
- **Turning on `cleanup_mode` in dev now needs approval.** The deploy that switches it on lowers safety (force_destroy, deletion protection), so its record must list those addresses in `approved_stateful_changes`. This is intended.
- **`api_desired_count` changes are now ignored on the ECS service.**
  - With the count above 0, the count follows the autoscaling min/max.
  - Going from above 0 back to 0 removes the autoscaling target but leaves the running count unchanged.
- **Run inputs changed shape.** The run-pipeline input shape changed, so any older execution inputs are now rejected by `ValidateInput`.
- **Neptune bulk loads could break.** If the loader does not send `aws:SourceAccount`, bulk loads will fail at assume-role.

### Manual action required
- Human: decide M3, a scoped Terraform-apply role or explicit acceptance of agent-held credentials.
- Human: install terraform, shellcheck and a scanner, or approve their installation, so fmt, validate, plan and the scans can run.
- Still routed elsewhere: M2 to build-engineer (.gitignore) and M6 to factory-engineer.

### BLOCKED-ON owner
- Human: tooling and the M3 decision.
- build-engineer: M2.
- factory-engineer: M6.

### BLOCKED-ON evidence
Recorded output of `terraform fmt -check -recursive`, `init -backend=false` plus `validate` for stack and bootstrap, shellcheck, a security scan, and a saved dev plan with its add/change/destroy counts.

### NEXT GATE
- code-reviewer re-reviews this diff.
- Once the tools are available, infra-engineer runs fmt, validate, the scans and `plan -out` against an approved backend.
- The human approves the plan. No apply before that.
