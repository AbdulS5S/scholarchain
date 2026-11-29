# infra/scripts: the reproducibility interface

These scripts are the authoritative way to validate, package, plan, deploy, smoke-test, run,
experiment on, archive, roll back, and clean up ScholarChain. CI
(`.github/workflows/infra-ci.yml`) only calls `check.sh`. The root `README.md` reproduction
steps and the final demonstration should use these same commands.

The prompt names `scripts/`. The repository uses `infra/scripts/` instead, because a root
`scripts/` directory has no owner in `docs/agents.md`. The prompt's `run-bounded-pipeline.sh`
is `run-pipeline.sh`; that name keeps the executor binding in `.claude/hooks/guard-dangerous.sh`.

## Prerequisites

| Tool | Needed by | Notes |
|---|---|---|
| bash 3.2+, git, jq, perl, shasum or sha256sum | all | macOS has all of these except jq |
| JDK 17, sbt | check, package, deploy | `project/build.properties` pins the sbt version |
| terraform >= 1.10 | check, plan, deploy, smoke, pipeline, rollback, cleanup | Providers are locked by the committed `.terraform.lock.hcl` |
| shellcheck | check (optional) | Reported SKIPPED when missing; `--strict` turns that into a failure |
| tfsec, checkov, or trivy | check (optional) | Same as shellcheck |
| docker | package (images), deploy | `package.sh --skip-images` runs without it and records `image_step=SKIPPED` |
| aws CLI v2 + credentials | plan, deploy, smoke, pipeline, rollback, cleanup, optional archive steps | Use short-lived credentials (SSO or OIDC). Never long-lived keys |
| curl | smoke-test | |
| `infra/terraform/envs/<env>/backend.hcl` | every Terraform-backed script except check | Copy `backend.hcl.example`. The file is git-ignored |

## Commands

| Script | Command line | Cloud? | Who runs it |
|---|---|---|---|
| `check.sh` | `infra/scripts/check.sh [--strict] [--skip-sbt] [--out-dir <dir>]` | no | anyone, CI |
| `package.sh` | `infra/scripts/package.sh [--allow-dirty] [--skip-images] [--out-dir <dir>] [--push-ecr <repo-url>]` | only with `--push-ecr` | anyone (local); `deploy.sh` (push) |
| `stage-spark213.sh` | `infra/scripts/stage-spark213.sh <local\|dev\|prod> [--offline]` | no (HTTPS downloads from Apache and Maven Central; no AWS call) | anyone; `deploy.sh` |
| `verify-spark213-local.sh` | `infra/scripts/verify-spark213-local.sh local [--spark-jar <jar>] [--keep]` | no (MinIO on 127.0.0.1, placeholder credentials) | anyone |
| `plan.sh` | `infra/scripts/plan.sh <dev\|prod> [--destroy]` | read-only (plan) | infra-engineer |
| `deploy.sh` | `infra/scripts/deploy.sh <dev\|prod> --plan <file.tfplan> --release-record <record>` | **mutates** | deploy-engineer only (guard-bound) |
| `smoke-test.sh` | `infra/scripts/smoke-test.sh <dev\|prod> [--expect-sha <sha>] [--api-url <url>] [--api-key-file <path>] [--question "<text>"]` | read-only (+ API queries) | deploy-engineer, incident-responder (guard-bound) |
| `run-pipeline.sh` | `infra/scripts/run-pipeline.sh <dev\|prod> --run-label <label> --input-prefix raw/<...> --max-instances <n> [--wait-seconds <s>]` | **mutates** (EMR run) | deploy-engineer only (guard-bound) |
| `run-experiment.sh` | `infra/scripts/run-experiment.sh experiments/manifests/<id>.json --approved-sha256 <sha> [--dry-run]` | depends on the manifest | experiment-engineer |
| `archive-evidence.sh` | `infra/scripts/archive-evidence.sh <local\|dev\|prod> [--label <l>] [--out-dir <dir>] [--release-record <r>] [--cloudwatch --since <utc>] [--upload <s3-prefix> --confirm-upload <s3-prefix>]` | optional (read; upload writes) | anyone (local); deploy-engineer (upload) |
| `rollback.sh` | `infra/scripts/rollback.sh <dev\|prod> --to-release <record> --confirm <release_id>` | **mutates** (one ECS service) | incident-responder only (guard-bound) |
| `cleanup.sh` | `infra/scripts/cleanup.sh dev --plan <...-destroy.tfplan> --release-record <r> [--list-only \| --confirm-destroy dev --expect-resource-count <n> --evidence-archive <dir>]` | **destroys** | deploy-engineer only (guard-bound) |

Every script prints its usage and contract with `--help`. For scripts that take an environment
argument, `--help` goes in the first position.

`package.sh` image selection: it reads the exact alias `sbt dockerLocal` tags from sbt
(`print services/Docker/dockerAlias`, today `scholarchain-services:<build version>`), runs
`dockerLocal`, and tags that alias's image ID as `scholarchain-services:<git sha>[-dirty]`. Other
local `scholarchain-services:*` tags, their creation times, and the `docker images` order are never
consulted. It fails (exit 1) if the alias is malformed, missing after the build, not
`linux/amd64`, or if the new tag does not resolve to the same image ID.

### Typical flow

```
infra/scripts/check.sh                                   # all non-cloud gates
infra/scripts/package.sh --skip-images                   # local jars + manifest (no Docker)
infra/scripts/plan.sh dev                                # saved plan + sha256 + summary.json
#   human reviews the plan and writes the release record (plan_file, plan_sha256, git_sha ...)
infra/scripts/deploy.sh dev --plan infra/plans/dev/<plan>.tfplan --release-record releases/records/<r>
infra/scripts/smoke-test.sh dev --api-url https://<tunnel> --api-key-file <file> \
  --question "Who are the coauthors of <researcher>?"
infra/scripts/run-pipeline.sh dev --run-label sample-1 --input-prefix raw/<snapshot>/ --max-instances 5
infra/scripts/run-experiment.sh experiments/manifests/<id>.json --approved-sha256 <sha>
infra/scripts/archive-evidence.sh dev --label phase13 --release-record releases/records/<r>
```

### Spark on EMR: the Scala 2.13 distribution

The Spark job jar is Scala 3 compiled against Spark `_2.13`; EMR's own Spark is Scala 2.12, so
the SparkGraph step runs Apache's Scala 2.13 Spark distribution on EMR's YARN instead.

1. Pins: `infra/terraform/modules/emr/spark213/artifacts.json` (Spark release, hadoop-aws matching
   the distribution's Hadoop, the AWS SDK bundle hadoop-aws declares, SHA-512 of each, and the
   publisher's own checksum).
2. `stage-spark213.sh` downloads them into `infra/plans/spark213/<version>/` and verifies them.
3. `deploy.sh` stages them, uploads them to `s3://<artifacts>/<s3_prefix>/` with their SHA-512
   as object metadata, and checks that metadata after the apply. `run-pipeline.sh` refuses to start when an
   object is missing or has the wrong metadata.
4. The EMR bootstrap `emr/bootstrap/node-setup-v2.sh` (modules/emr) copies the files, verifies
   every SHA-512, unpacks Spark to `/opt/spark-2.13`, adds the two jars, and writes
   `/opt/spark-2.13/conf/scholarchain-spark-defaults.conf`. A mismatch fails the cluster.
5. The step runs `/opt/spark-2.13/bin/spark-submit --master yarn --deploy-mode cluster
   --properties-file ...` with `HADOOP_CONF_DIR=/etc/hadoop/conf`. `s3://` stays the scheme and
   is served by S3A with instance-profile credentials, the regional endpoint, and SSE-KMS
   using the data key.
6. `verify-spark213-local.sh local` proves the setup on a laptop. It runs the rendered bootstrap
   in Amazon Linux 2023 with a mock `aws`, checks that a tampered file fails, and runs the job on
   `s3://` (MinIO) and `file:`. It then compares both outputs.

### After a pipeline run: load it, then point the api at it

1. `run-pipeline.sh` passes the execution name `<label>-<sha12>` to both EMR steps as
   `--run-label`. On success it prints `spark_out=s3://<curated>/graph/spark/v1/run=<name>/`.
2. The Spark runId is `runId` in `<spark_out>/_run-manifest.json`.
3. Load the run with one on-demand run of the `scholarchain-<env>-loader` task definition. Use
   cluster `scholarchain-<env>`, the app subnets, the `scholarchain-<env>-loader` security group,
   and no public IP. The container override is
   `{"name":"loader","command":["load","--spark-out","<spark_out>","--run-id","<runId>"]}`.
   The load report is the JSON Lines output in log group `/scholarchain/<env>/loader`. Exit codes:
   0 loaded, 1 failed or refused, 2 usage or configuration. No approved script runs the loader
   yet. Starting the task is a live change, so it needs a human decision on who runs it and how.
4. Set `workflow_run_id = "<runId>"` in `envs/<env>/terraform.tfvars`. Also set
   `entity_resolution_policy_version` if Spark ran with a non-default `--policy`, and
   `graph_window_start_year` / `graph_window_end_year` (default 1900 / 2100, the Spark
   `--start` / `--end` defaults) if the api's default window must be another window that run
   wrote. Only then set
   `api_desired_count = 1`. These go through `plan.sh`, review, and `deploy.sh`.

## Environment variables (by name; none is a secret)

| Variable | Default | Used by |
|---|---|---|
| `AWS_PROFILE`, `AWS_REGION` and the standard AWS credential chain | none | cloud scripts. `plan.sh` and `deploy.sh` take the Region from `terraform.tfvars` |
| `SCHOLARCHAIN_OUT_DIR` | `infra/plans` | every script's local output root (git-ignored) |
| `SCHOLARCHAIN_AWS_TIMEOUT` | 120 s | each AWS CLI call |
| `SCHOLARCHAIN_AWS_WAIT_TIMEOUT` | 1800 s | `aws ... wait`, docker push, s3 cp |
| `SCHOLARCHAIN_TF_TIMEOUT` | 1800 s | terraform init, validate, plan, show, and output. **Never** apply (see below) |
| `SCHOLARCHAIN_CHECK_SBT_TIMEOUT`, `SCHOLARCHAIN_CHECK_TF_TIMEOUT` | 3600 s, 600 s | check.sh |
| `SCHOLARCHAIN_PACKAGE_SBT_TIMEOUT` | 3600 s | package.sh |
| `SCHOLARCHAIN_SMOKE_HTTP_TIMEOUT` | 30 s (queries 60 s) | smoke-test.sh |
| `SCHOLARCHAIN_MAX_EMR_INSTANCES` | 10 | run-pipeline.sh, run-experiment.sh |
| `SC_EXPERIMENT_MANIFEST_ROOT` | unset | run-experiment.sh. Honored **only** with `--dry-run`, for testing the script |

The API key used by `smoke-test.sh` is read from a file that the human creates from Secrets
Manager. It is sent with `curl -H @file` and is never put in arguments, environment variables,
or output.

## Step markers and exit codes

Every script prints greppable lines:

```
SCHOLARCHAIN_STEP script=<s> step=<name> phase=begin time=<utc>
SCHOLARCHAIN_STEP script=<s> step=<name> phase=end status=ok|failed exit=<n> time=<utc>
SCHOLARCHAIN_EXIT script=<s> code=<n> time=<utc>
SCHOLARCHAIN_FAIL | SCHOLARCHAIN_REFUSED | SCHOLARCHAIN_USAGE | SCHOLARCHAIN_TIMEOUT | SCHOLARCHAIN_RETRY
SCHOLARCHAIN_GATE gate=<g> result=PASS|FAIL|SKIPPED          (check.sh)
SCHOLARCHAIN_SMOKE check=<c> result=PASS|FAIL|SKIPPED        (smoke-test.sh)
```

| Code | Meaning |
|---|---|
| 0 | success |
| 1 | a gate or command failed |
| 2 | usage error (missing or invalid arguments) |
| 3 | partial: `check.sh --skip-sbt`, or `smoke-test.sh` when the API checks could not run. **A partial result never passes a gate** |
| 4 | `plan.sh`: the plan was saved, but it destroys, replaces, or weakens a stateful resource and needs `approved_stateful_changes` |
| 5 | refused by a precondition: dirty tree, missing approval, checksum mismatch, unapproved manifest, missing backend config, or a bound was exceeded |
| 124 | a bounded operation timed out |

`run-experiment.sh` exits with the experiment command's own exit code when that command fails.

## Timeouts and retries

- `lib.sh` `sc_with_timeout` uses `timeout` or `gtimeout` when one is installed. Otherwise it
  uses a perl watchdog that sends SIGTERM at the bound, then SIGKILL 10 s later, and exits 124.
  A plain `alarm` is not enough, because Go binaries such as terraform ignore SIGALRM.
- `sc_aws_read`: read-only calls. Each is bounded and retried up to 3 times, with CLI connect
  and read timeouts.
- `sc_aws_mutate`: mutating calls. Each is bounded and sent once: there is no script retry,
  and `AWS_MAX_ATTEMPTS=1` turns off SDK retries.
- Bounded retries also cover `s3 cp` of identical bytes to the same key (jars, evidence),
  because that copy is idempotent.
- `terraform apply` is never killed by a timeout: an interrupted apply leaves a held state lock
  and partial changes. Apply uses `-lock-timeout=5m` and relies on provider timeouts.

## Human approval points

| Point | Mechanism |
|---|---|
| Plan review | The human reads the `plan.sh` output and `<plan>.summary.json` (counts, IAM/security addresses, stateful addresses), then writes the release record: `env`, `git_sha`, `plan_file`, `plan_sha256`, `release_id`, and optional `approved_stateful_changes` |
| Deploy | `deploy.sh` refuses unless the tree is clean, HEAD equals the record's `git_sha`, and the plan's name and sha256 equal the record. The guard lets only deploy-engineer run it, and the permission prompt approves the exact command |
| Pipeline run | The human approves the environment and the `--max-instances` bound. The script refuses when the configured EMR ceiling is above either bound |
| Experiment | The human writes the manifest's `approval` object, which includes `manifest_sha256` = `jq -S -c 'del(.approval)' <manifest> \| shasum -a 256`, and passes the same checksum as `--approved-sha256`. Any edit after approval breaks the match. Agents never write `approval` |
| Evidence upload | `--confirm-upload` must repeat the `--upload` prefix, and the prefix must contain `/evidence/` |
| Rollback | The human approves the target release. `--confirm` must equal that record's `release_id`. The guard lets only incident-responder run it |
| Cleanup | The human approval names `dev` and lists every resource, taken from the `cleanup.sh --list-only` output. The run needs `--confirm-destroy dev`, an exact `--expect-resource-count`, and a verified `--evidence-archive`. The guard lets only deploy-engineer run it |

## Evidence outputs (all under `infra/plans/`, git-ignored)

| Path | Written by | Content |
|---|---|---|
| `check/<utc>-<sha12>/summary.txt`, `<gate>.log` | check.sh | Per-gate PASS/FAIL/SKIPPED and full logs |
| `package/<tag>/manifest.json`, `SHA256SUMS`, jars | package.sh | `package-manifest.v1`: git SHA, tag, dirty flag, jar sha256, image id, source alias, platform, and digest |
| `<env>/<plan>.tfplan{,.txt,.show.txt,.sha256,.summary.json}` | plan.sh | Saved plan, full output, checksum, and `plan-summary.v1` (account, Region, counts, IAM and stateful actions) |
| `<env>/deployments/<release_id>.json` | deploy.sh | `deployment-record.v1`: image digest, task-definition revision, jar sums, Spark Scala 2.13 pins and S3 prefix, plan checksum |
| `spark213/<spark_version>/` files, `SHA512SUMS` | stage-spark213.sh | The pinned Spark Scala 2.13 distribution, hadoop-aws and AWS SDK bundle (pins: `infra/terraform/modules/emr/spark213/artifacts.json`) |
| `verify-spark213/<utc>-<sha12>/logs/*.log`, `summary.json` | verify-spark213-local.sh | `verify-spark213-local.v1`: bootstrap, tampered-checksum, s3:// and file: runs, comparisons, SSE-KMS |
| `<env>/pipeline-runs/<execution>.json` | run-pipeline.sh | `pipeline-run.v1`: dataset snapshot, execution ARN, EMR cluster id, config, outputs |
| `experiments/<id>/<run_id>.json`, `.raw.sha256` | run-experiment.sh | `experiment-run.v1`: commit, limits, start and end, Region, metrics, raw-result checksums |
| `evidence/<env>-<label>-<utc>-<sha12>/` | archive-evidence.sh | All of the above plus test reports, release records, optional CloudWatch export, `index.json`, `SHA256SUMS` |

Raw experiment results go to `experiments/results/raw/<id>/<run_id>/`. That directory must be
new; the script checksums the results and makes them read-only. deploy-engineer copies
deployment and pipeline records into `releases/**`.

## Rollback behavior

- `rollback.sh` changes exactly one thing: it points the api ECS service at an existing ACTIVE
  task-definition revision whose image is `<repo>:<target git_sha>`. It runs no Terraform,
  deletes no data, and leaves tables, buckets, the graph, vectors, and the pipeline alone.
  Afterwards, Terraform shows drift on the service until a forward release (`plan.sh`, then
  `deploy.sh`) reconciles it.
- `deploy.sh` does not roll back by itself. If verification or the smoke test fails, it stops
  and reports. The human then decides whether to invoke `/rollback`.
- A failed pipeline run leaves no cluster behind, because the state machine terminates it on
  every path. The script records the failure evidence and stops.

## What the root README should say (documentation-engineer)

1. Prerequisites: the table above.
2. Validate: `infra/scripts/check.sh`, which is the definition of a clean checkout.
3. Package: `infra/scripts/package.sh --skip-images`, or with Docker installed, without the flag.
4. Cloud steps in order (`plan.sh`, release record, `deploy.sh`, `smoke-test.sh`,
   `run-pipeline.sh`, `run-experiment.sh`, `archive-evidence.sh`), each with its approval
   point.
5. Teardown: `cleanup.sh --list-only`, then approval, then `cleanup.sh`.
6. Exit codes and markers: link to this file.
