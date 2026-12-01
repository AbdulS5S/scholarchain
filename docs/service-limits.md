# ScholarChain service limits and bounds

Written 2026-11-30 for commit `2c8e73b`. Every value below was read from the file and line
shown. Defaults can be overridden (Terraform variables per environment; services settings through
`SCHOLARCHAIN_*` environment variables, per the header of the services reference config). AWS
service quotas themselves (account limits) are not recorded in the repository and are not listed.

## EMR and pipeline

| Bound | Value | Source |
|---|---|---|
| Agent guard threshold on EMR instance counts | `SCHOLARCHAIN_MAX_EMR_INSTANCES`, default 10 | [`.claude/hooks/guard-dangerous.sh`](../.claude/hooks/guard-dangerous.sh) line 34 |
| `run-pipeline.sh` threshold | same variable, default 10; refuses when the configured ceiling is above it | [`infra/scripts/run-pipeline.sh`](../infra/scripts/run-pipeline.sh) lines 54 and 69 |
| `run-experiment.sh` threshold | same variable, default 10; refuses `limits.max_emr_instances` above it | [`infra/scripts/run-experiment.sh`](../infra/scripts/run-experiment.sh) lines 87 and 90 |
| `emr_max_instances` (managed-scaling ceiling) | default 5, allowed 3 to 10 | [`stack/variables.tf`](../infra/terraform/stack/variables.tf) lines 212 to 220 |
| `emr_max_instances` in dev | 5 | [`envs/dev/terraform.tfvars`](../infra/terraform/envs/dev/terraform.tfvars) line 31 |
| Core nodes at start | default 2; dev 2 | `variables.tf` lines 200 to 204; tfvars line 29 |
| Spot task nodes at start | default 0; dev 0 | `variables.tf` lines 206 to 210; tfvars line 30 |
| EMR idle auto-termination | 1800 s | `variables.tf` lines 222 to 226 |
| Pipeline hard timeout (state machine; cluster terminated on every exit path) | 14400 s | `variables.tf` lines 228 to 232 |

## Experiment A bounds (planned in revision 1; one run, FAILED)

Planned bounds, from revision 1,
[`experiments/manifests/exp-a-hadoop-spark-baseline.yaml`](../experiments/manifests/exp-a-hadoop-spark-baseline.yaml):

| Bound | Value | Line |
|---|---|---|
| Records, bytes | 100000 records, 67108864 bytes | 68 to 69 |
| Instances | `--max-instances 5` | 70 |
| Wait bound | 3600 s (only the wait; hard stop is 14400 s) | 71 |
| Runs | exactly 1, no automatic retry | 72 |
| Cost ceiling | 5.00 USD (EMR compute, worst case) | 73 |
| Cost estimate status | "ESTIMATE, not a recorded number"; prices not fetched or verified | 77 to 78 |

As executed (run `exp-a-dblp-1`, from
[revision 2](../experiments/manifests/exp-a-hadoop-spark-baseline-r2-exp-a-dblp-1-collection.yaml),
the [pipeline run record](../releases/pipeline-runs/dev-exp-a-dblp-1-20261130T204916Z-failed.md),
and [`RESULTS.md`](../experiments/results/derived/exp-a-hadoop-spark-baseline/20261130T222147Z-exp-a-dblp-1-2c8e73b56ea8/RESULTS.md)):

| Bound | Planned | Observed |
|---|---|---|
| Records | 100000 | 100,000 read by Hadoop |
| Instances | `--max-instances 5` | At most 5 provisioned (approved 5, guard threshold 10); managed scaling added a task fleet that revision 1 did not expect |
| Wait bound | 3600 s | Run with `--wait-seconds 2700`; the script exited 1 at `elapsed=2710s` |
| Execution | within the 14400 s hard stop | FAILED (`PipelineFailed`) after 4957.516 s, after the human terminated the cluster |
| Runs | exactly 1, no automatic retry | 1 run, no retry |
| Cost | ceiling 5.00 USD (EMR compute) | Estimate 1.4812 USD; rates UNVERIFIED; excludes EBS, S3, NAT, Step Functions, CloudWatch |

## Cost alerts

| Bound | Value | Source |
|---|---|---|
| Monthly budget alert in dev | 20 USD (alert threshold, not a spending cap) | [`envs/dev/terraform.tfvars`](../infra/terraform/envs/dev/terraform.tfvars) lines 9 to 11 |
| Neptune Serverless capacity | min 1 NCU, max 2.5 NCU (dev and default); max above 16 is refused | tfvars lines 22 to 23; `variables.tf` lines 132 to 146 |
| Neptune instances | 1 (allowed 1 or 2) | tfvars line 24; `variables.tf` lines 148 to 156 |

## API service

| Bound | Value | Source |
|---|---|---|
| Fargate task size | 512 CPU units, 1024 MiB (defaults) | `variables.tf` lines 261 to 271 |
| Desired api tasks | default 0, allowed 0 to 4; dev 1 | `variables.tf` lines 273 to 281; tfvars line 35 |
| Autoscaling ceiling | default 2, allowed 1 to 8; dev 2 | `variables.tf` lines 283 to 291; tfvars line 36 |
| Request body | 16384 bytes (`PayloadTooLarge` above it) | [`scholarchain-services-reference.conf`](../modules/services/src/main/resources/scholarchain-services-reference.conf) line 15; [`Http.scala`](../modules/services/src/main/scala/scholarchain/services/Http.scala) lines 204 to 205 |
| Synchronous query timeout | 15000 ms; a request may lower it to no less than 100 ms | reference conf lines 23 to 24 |
| Query workers, queue | 4 workers, queue capacity 64, 1000 retained results | reference conf lines 25 to 27 |
| Idempotency | TTL 86400000 ms, 10000 entries | reference conf lines 29 to 30 |
| Downstream calls (graph, metrics, audit) | 5000 ms per call, 2 attempts for idempotent reads (writes 1), 50 ms backoff, breaker opens after 5 failures for 30000 ms, 16 threads | reference conf lines 34 to 39 |
| Graph queries | max depth 2, default limit 25, default timeout 2000 ms, max timeout 10000 ms | reference conf lines 41 to 44 |
| AWS graph timeout, secret cache | 5000 ms, 300000 ms | reference conf lines 59 to 60 |
| Vector dimension | 1024 | reference conf line 58 |

## Loader

| Bound | Value | Source |
|---|---|---|
| Neptune bulk-load status polls | 120 polls, 5000 ms apart | reference conf lines 65 to 66 |
| Rows per table | 2000000 | reference conf line 67 |
| Bytes per file (application default) | 1073741824 | reference conf line 68 |
| Bytes per file (loader task, Terraform) | default 268435456, allowed 1 MiB to 512 MiB; larger files are refused with `OBJECT_TOO_LARGE` | `variables.tf` lines 345 to 353 |
| Metric batch size | 25 | reference conf line 69 |

## Scripts

From [`infra/scripts/README.md`](../infra/scripts/README.md) lines 116 to 122 and 159 to 166:

| Bound | Value |
|---|---|
| Each AWS CLI call | 120 s (`SCHOLARCHAIN_AWS_TIMEOUT`) |
| `aws ... wait`, docker push, `s3 cp` | 1800 s |
| terraform init, validate, plan, show, output | 1800 s; **never** applied to `terraform apply` |
| `check.sh` sbt, Terraform gates | 3600 s, 600 s |
| `package.sh` sbt | 3600 s |
| `smoke-test.sh` HTTP | 30 s (queries 60 s) |
| Read-only AWS calls | retried up to 3 times |
| Mutating AWS calls | sent once, `AWS_MAX_ATTEMPTS=1` |
| `terraform apply` lock wait | `-lock-timeout=5m` |

## Logs

CloudWatch Logs retention is 14 days (default and dev):
`variables.tf` lines 391 to 395; tfvars line 39.

## Pending / not yet verified

- **AWS service quotas** (EMR, Fargate, Neptune, S3 Vectors) for the dev account are not recorded.
  S3 Vectors limits are marked UNVERIFIED in the
  [Phase 8 summary](agent-runs/phase-08/16-phase-summary.md) line 41.
- **Behavior at these bounds on AWS** (timeouts, breaker, queue full, loader poll exhaustion) has
  only test evidence; no load test results exist (`load-tests/` has no raw results).
- **Experiment A cost** is a derived estimate (1.4812 USD) from instance timelines with
  UNVERIFIED rates, not a billed amount
  ([`cost-estimate.tsv`](../experiments/results/derived/exp-a-hadoop-spark-baseline/20261130T222147Z-exp-a-dblp-1-2c8e73b56ea8/cost-estimate.tsv)).
- **Scale-in** under managed scaling was not observed in Experiment A: the task fleet stayed at
  its scaled-out size until termination.
- **Cumulative spend** is not recorded anywhere in the repository.
