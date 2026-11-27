# Phase 12 review 07: code-reviewer re-review findings (verbatim)

Copied by the orchestrator from the agent's final hand-back, 2026-11-26.

**Verdict: APPROVE for repairs 01 and 02** (not an apply approval; apply gate remains BLOCKED-ON M3, M6, and real terraform/scan output).

---

STATUS: COMPLETE

OWNER: code-reviewer

WORK ORDER: /Users/abdulswork/Desktop/scholarchain/docs/agent-runs/phase-12/06-rereview-work-order.md (re-review after repair 01, infra-engineer, and repair 02, build-engineer)

FILES CREATED: None
FILES MODIFIED: None

COMMANDS RUN: None. I have no shell and used only Read, Grep and Glob. I relied on two supplied files:
- `02-command-output/bash-n-after-repair-01.txt`: 7/7 scripts exit=0, and `grep "< <("` exit=1 (no matches).
- `02-command-output/gitignore-diff.txt`

TEST RESULTS:
- `bash -n` passed for all 7 scripts (supplied evidence). That covers syntax only.
- The infra-engineer's stubbed `sc_tf` harness results are UNVERIFIED by me. The harness lives in the scratchpad and is not recorded under `docs/agent-runs`.
- The build-engineer's `git check-ignore` output is quoted in its report but not supplied as a raw file, so it is UNVERIFIED. The `.gitignore` content matches it on reading.
- `sbt check` does not apply because no build source changed.

VALIDATION RESULTS

**Verdict: APPROVE for repairs 01 and 02.** Every finding marked FIXED is fixed in the files. The repairs introduced no BLOCKER or MAJOR regression. I found five MINOR issues and two NITs, listed below. They can go in a follow-up repair before the first real plan.

This verdict does not approve an apply. That gate is still BLOCKED-ON: the M3 decision (human), M6 (factory-engineer, human ratification), and real terraform fmt, validate, plan and scan output.

## 1. Verification of the fixes

**M1 (stateful-destroy gate fails open): FIXED.**
- `infra/scripts/lib.sh:117-131` `sc_plan_json`: a failed `show -json` triggers `sc_fail`, and so does `jq -e '(.resource_changes | type) == "array"'`.
- `lib.sh:139-143` and `:149-166`: jq writes to files and its exit status is checked.
- `lib.sh:199`: an unknown action fails.
- Callers use `json="$(sc_plan_json ...)"` with `local` declared separately (`lib.sh:179`, `:181`), so a failure inside the subshell reaches `set -e` and the ERR trap.
- No process substitution remains (supplied grep, exit=1).
- `cleanup.sh:54-70` also reads from files now.

**M2 (plan artifacts and backend.hcl not ignored): FIXED.**
- `/Users/abdulswork/Desktop/scholarchain/.gitignore:38-46` adds `*.tfplan.txt`, `*.tfplan.show.txt`, `*.tfplan.sha256`, `infra/plans/` and `infra/terraform/envs/*/backend.hcl`.
- These match the exemptions in `lib.sh:70` and the output paths in `plan.sh:44-74`.
- `.terraform.lock.hcl` and `*.example` are not ignored.
- Ownership is correct: build-engineer owns `.gitignore`.

**M3-doc (README contradicts the apply path): FIXED (documentation only).**
- `iam/main.tf:12-16` and `README.md:63-70` now say that apply runs with the credentials of the deploy-engineer process.
- M3 itself remains an open human decision.

**M4 (Step Functions role missing EMR policy actions): FIXED in code, UNVERIFIED in behaviour.**
- `iam/main.tf:488` adds `PutAutoTerminationPolicy` and `PutManagedScalingPolicy` on `cluster/*`.
- They inherit the `aws:ResourceTag/env` condition (`:490`). Whether that tag is already visible when EMR authorizes these actions during RunJobFlow is UNVERIFIED. If it is not, the first run fails at CreateCluster. That failure is safe (no cluster is created) and is caught at `workflow/main.tf:261`.

**M5 (EMR groups have no egress): FIXED in code, UNVERIFIED in behaviour.** See the regression check in section 2.

**m1 (stateful types and safety-reducing updates): FIXED.**
- `lib.sh:15` adds `aws_cloudwatch_log_group`, `aws_sqs_queue` and `aws_s3_bucket_versioning`.
- `lib.sh:149-166` detects deletion protection being turned off, `force_destroy` or `skip_final_snapshot` being turned on, versioning leaving Enabled, and PITR being turned off.
- `plan.sh:83-86` exits 4 on these, and `deploy.sh:71-76` refuses any that are not listed in the release record.
- The comment at `lib.sh:147` says "KMS key deletion window set", but no such rule exists. See NIT n1.

**m2 (provider pinning): FIXED.** `stack/versions.tf:1-12` states that the constraint is a range, not a pin. It marks the S3 Vectors provider floor as UNVERIFIED and asks for the lock file to be committed.

**m3 (ECS desired count reset by every apply): FIXED.** `compute/main.tf:394-396` adds `ignore_changes = [desired_count]`. This caused a regression; see R3.

**m5 (arbitrary commands via execution input): FIXED.**
- `workflow/main.tf:235-253`: the `ValidateInput` Choice state sends anything that does not match to the `RejectInput` Fail state before any cluster exists.
- The Hadoop main class is pinned at `:273`, and the Spark command line at `:291`.
- Class-name regex validation is at `:119-132`.
- `stack/main.tf:227-229` wires the new values in, and `run-pipeline.sh:72-81` sends the matching input shape.

**m7 (NextToken in rollback.sh loop input): FIXED.** `rollback.sh:58` uses `--no-paginate --max-results 50 --query 'taskDefinitionArns[]'`.

**NIT partition: FIXED.**
- No `arn:aws:` string remains in the Terraform. The only hits are placeholder ARNs in `envs/*/backend.hcl.example:8`.
- Every file that uses `data.aws_partition` now declares it (bootstrap:47, network:62, opensearch:62, workflow:135, stack:5).

**NIT SourceAccount: FIXED.**
- Flow-logs trust, `network/main.tf:217-220`: `SourceAccount` plus `SourceArn` on `vpc-flow-log/*`.
- Neptune trust, `neptune/main.tf:103-105`. See R4.

**NIT output: FIXED.** `neptune/main.tf:207-208` now returns the role ARN.

**NIT "audit records": FIXED.** No match remains in `iam/main.tf`, and the Sid at `:197` is now `WriteSessionsEvidence`.

## 2. Regression checks

**R1. No-op plans now fail (author's risk): the risk is overstated, and the README states it as fact.**
- To my knowledge (UNVERIFIED, no recorded source), Terraform's JSON plan lists every managed resource instance in `resource_changes`, with `["no-op"]` for unchanged ones. The existing filter at `lib.sh:141` assumes the same.
- So for any environment that already has resources, a no-change plan still has a non-empty array and passes. The array is missing only when config and state both have zero resources, for example a destroy plan against an empty state. In that case cleanup already fails at `cleanup.sh:74`.
- A routine deploy also passes `-var image_tag=$SHA` (`plan.sh:62`), so a new commit always changes the task definition.
- Conclusion: routine no-op deploys are not made impossible.
- Recommendation (MINOR m-a): treat a missing array as empty only after a successful `terraform show` that returned a valid plan document. Keep failing closed on show or jq failure:
  ```
  jq -e '(type=="object") and (.format_version|type=="string") and ((.resource_changes // []) | type=="array")'
  ```
  Then use `(.resource_changes // [])[]` in both filters (`lib.sh:141`, `:152`).
- MINOR m-b: correct or mark UNVERIFIED the parenthetical "(also the case for a plan with no changes at all)" in `README.md:96-97` and in the repair report. As written, it presents an unverified claim as fact.

**R2. `ValidateInput` / `States.Array`: no regression found, with these notes.**
- The jar patterns at `workflow/main.tf:147-148` pin the scheme, the artifacts bucket and the `jars/` prefix. `*` also matches `/`, but S3 keys are not path-normalized, so the jar stays inside the bucket's `jars/` prefix.
- In `States.Array`, the JSONPath values become separate argv elements after the application jar. They cannot inject `spark-submit` options or break quoting.
- `spark_main_class` is regex-limited to `[A-Za-z0-9_.$]`, which contains no quote or brace.
- NIT n2: `$.hadoop.args` is checked only for presence (Choice rules have no IsArray), and `$.runLabel` is not validated. A non-array value fails after cluster creation and goes to TerminateAfterFailure, which is safe but costs one cluster start. A missing runLabel fails in CreateCluster with no cluster created.
- Residual m5 risk: today args reach only the pinned or manifest main class. No code in `modules/hadoop` uses ToolRunner or GenericOptionsParser (grep found no matches), so `-libjars` and `-D` are not interpreted. That stays true only while it stays true.
- UNVERIFIED: whether a Choice `And` short-circuits when a path is missing. If it does not, a malformed input raises a runtime error, which still fails before CreateCluster.

**R3. MINOR m-c (dormant): `deploy.sh` conflicts with autoscaling ownership of the task count.**
- After m3, Application Auto Scaling (`compute/main.tf:401-410`, plus the policy `api_cpu`) owns the running count.
- `deploy.sh:136` still reads `DESIRED` from Terraform output `api_desired_count`, and `:162` requires `RUNNING == DESIRED`. Once autoscaling scales above its minimum, every deploy fails at verify-revision after the apply has already happened.
- Moving from a count above 0 back to 0 removes the scaling target but leaves the tasks running. The repair report acknowledges this cost risk. Deploy then fails at `:162`, and `:150` skips the stability wait.
- This cannot happen yet: `api_desired_count = 0` in both tfvars (dev and prod, line 29).
- Fix before raising the count: read `desiredCount` from `describe-services` as `smoke-test.sh:87` does, and add a documented scale-to-zero path.

**R4. Neptune `s3_load` trust with `aws:SourceAccount` (`neptune/main.tf:103-105`).**
- Security effect: it narrows trust and fails closed.
- Functional risk: it is UNVERIFIED whether Neptune sends `aws:SourceAccount` when it assumes the loader role on `rds.amazonaws.com`. The Neptune loader docs I know show no condition. If the key is missing, every bulk load fails at assume-role.
- The comment flags this. It is acceptable as-is, but it must be checked on the first load. If it fails, the fix is to remove the condition, not to widen trust.
- MINOR m-d: record this as an explicit item in the first-run checklist.

**R5. EMR egress (`network/main.tf:340-394`): no over-broad CIDR beyond the established pattern.**
- `emr_s3` (:351-359): tcp/443 to the S3 gateway prefix list.
- `emr_intra` (:363-369): all protocols, but only between the `emr_primary` and `emr_core` group references.
- `emr_primary_to_service` (:374-381): tcp/9443 to the `emr_service` group.
- `emr_https_nat` (:386-394): the only CIDR rule, 0.0.0.0/0 on tcp/443 only, created only when NAT exists. It matches the accepted api and loader rule (:324-332). Its exfiltration surface is limited by the emr_ec2 role scope. Accepted.
- UNVERIFIED: whether EMR itself adds the reverse 8443 path from `emr_service` and node ingress.
- UNVERIFIED: whether nodes need another egress, such as HTTP/80 for package repositories outside S3.
- Still not addressed (noted by the author): the emr_ec2 role has no read access to AWS-owned EMR buckets.
- NIT: no validation forces interface endpoints when `nat_mode = "none"`, and the endpoint list (`variables.tf:86`) has no EMR endpoint. Both envs use `single` today.

**R6. MINOR m-e: plan JSON temp files leak on failure paths.**
- In `sc_plan_summary`, if `sc_plan_changes_to` or `sc_plan_safety_reductions_to` fails (`lib.sh:184-185`), or an action is unknown (`:199`), `sc_fail` exits without removing `$json`, `.changes` or `.reductions`.
- `$json` holds the full plan, with every attribute value, in `$TMPDIR` (mode 600).
- `cleanup.sh:56` has the same problem.
- Fix: add an EXIT trap that removes registered temp files.
- This contradicts the "no temp files left" claim only on failure paths. The harness tested show or JSON failures, which clean up correctly at `lib.sh:123` and `:127`.

## 3. Gate item 9: spot-check of `01-infra-agent-report.md`

Claims I confirmed against the files:
- Terraform `>= 1.10.0, < 2.0.0`: `bootstrap/main.tf:14`, `stack/versions.tf:19`.
- AWS provider `>= 6.20.0, < 7.0.0`: `versions.tf:24`.
- prod cannot use `cleanup_mode`: `variables.tf:35`.
- `image_tag` must be 40-hex: `variables.tf:252`.
- `api_desired_count` limited to 0..4: `variables.tf:274`.
- ECR uses IMMUTABLE tags: `compute/main.tf:131`.
- The deployer role is created only when principals are given: `iam/main.tf:522`.
- Budgets are 50 and 300: tfvars line 9 in each env.
- `nat_mode = "single"` with interface endpoints off in both envs.
- CI has no OIDC, no `secrets.` reference and no plan or apply: grep over `.github` found no matches.

Not checked:
- The hand-counted 114 resource blocks and roughly 169 instances. These are labelled as counted by hand, not taken from a plan.
- The "12 alarms" claim. Alarms are a single `for_each` resource at `observability/main.tf:126`, so the count is not readable without evaluation.

Note: the 01 report predates repair 01. Its role summary for pipeline-sfn (line 139) no longer lists the two Put*Policy actions. Anything that reuses this report should note that.

## 4. Still open (not re-reviewed, as ordered)
- M3: human decision.
- M6: factory-engineer, then human ratification.
- m4, m6, m8, m9: unchanged.

## 5. UNVERIFIED because terraform fmt, validate, plan and the scanners did not run
- Whether the HCL parses and is formatted, including the new `setproduct` and `for` expressions and the `merge(...)` in `HadoopJarStep`.
- Provider schema compatibility, including `aws_vpc_security_group_egress_rule` with `prefix_list_id`, `ip_protocol = "-1"` without ports, and every `aws_s3vectors_*` argument.
- Whether Step Functions accepts the generated definition (`StringMatches`, `IsPresent`, `IsString`, `States.Array` in `Args.$`).
- Every add, change and destroy count.
- That a real plan contains no stateful replacement.
- No security scan or shellcheck output exists.
- The behaviour behind M4, M5 and R4 can only be confirmed on the first bounded run or load.

ASSUMPTIONS:
- The working tree matches the supplied git status. I read only the paths that repairs 01 and 02 touched, as the work order instructed. Areas passed in 04 were not re-reviewed.
- Ownership is correct: every path is under `infra/**` (infra-engineer) or is `.gitignore` (build-engineer). The repair reports say they did not write under `docs/**`.
- R1 and R4 rest on my knowledge of Terraform and AWS behaviour, not on a recorded source.

RISKS:
- R3 will surface as a failed post-apply verification the first time `api_desired_count` is raised above 0 and autoscaling scales out.
- R4 could block the first Neptune bulk load.
- R6 can leave full plan JSON in `$TMPDIR` after a failed run.

MANUAL ACTION REQUIRED:
- Human: decide M3.
- Human: provide or approve terraform, shellcheck and a scanner so the gate evidence can be recorded.
- Human: review the m8 cost risk.

BLOCKED-ON OWNER:
- infra-engineer (optional follow-up): m-a, m-b, m-c, m-d, m-e, n1, n2.
- factory-engineer: M6.
- human: M3 and tooling.

BLOCKED-ON EVIDENCE (for the apply gate, not for this verdict): recorded output of `terraform fmt -check -recursive`, `init -backend=false` plus `validate` for stack and bootstrap, shellcheck, a security scan, and a saved dev plan with its summary line.

NEXT GATE: The orchestrator files this report. It optionally routes the MINOR items to infra-engineer and routes M6 to factory-engineer. Once the tools exist, infra-engineer records fmt, validate, scan and `plan.sh dev` output, and code-reviewer reviews the real plan. The human signs the plan. No apply before that.
