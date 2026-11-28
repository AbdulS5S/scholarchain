# Phase 14 report 10: service-engineer (verbatim final report)

STATUS: COMPLETE. AWS mode and the loader entrypoint are wired, and `.claude/hooks/run-sbt-check.sh` PASSED on the final tree (seq 559). No AWS calls were made, and nothing was written outside `modules/services/**` except scratchpad backups and logs.

Read RISKS 1 to 3 before any AWS run. Three things will stop a first run even though this code is done: three environment variables infra-engineer must add (one is the Neptune load role ARN, which the stack does not output yet), the EMR Scala binary question from report 07, and loader IAM permissions nobody has checked.

OWNER: service-engineer

WORK ORDER: docs/agent-runs/phase-14/09-services-work-order.md, items 1 to 3 plus the section added after report 08a. Inputs read: reports 01, 02, 07 and 08a, `Runtime.scala`, and the Terraform task definitions in `infra/terraform/modules/compute/main.tf` and `infra/terraform/stack/main.tf` `runtime_environment`.

FILES CREATED
- modules/services/src/main/scala/scholarchain/services/AwsMode.scala
  - Turns validated config into `AwsStorageConfig` and `AwsLoaderConfig`. Every error is collected and named by its config key, never by value.
  - Builds `AwsRuntimePorts.build` from storage-built clients (`AwsClientSet.default`) and maps them into `WorkflowPorts` as report 01 describes, with `semantic = None`.
  - Uses `SecretsManagerSecretSource` (`ports.secrets`) as the `SecretSource`.
  - `ServiceApp` holds the handler, the ready flag and a `shutdown()` that stops the executors and closes every client.
- modules/services/src/main/scala/scholarchain/services/Loader.scala: `LoaderMain`, with a strict argument parser, `run`, the JSON Lines report, and the AWS composition `aws(ports, metricVersion, limits)`, which calls `ports.sparkFiles` and `ports.loadSparkRun(prefix, metricVersion, limits)`.
- modules/services/src/test/scala/scholarchain/services/AwsFakes.scala: hand-written stub SDK clients and a Terraform-shaped environment map.
- modules/services/src/test/scala/scholarchain/services/AwsModeSuite.scala (7 tests)
- modules/services/src/test/scala/scholarchain/services/LoaderSuite.scala (7 tests)
- modules/services/src/test/resources/spark-sample/** (2 manifests and 10 jsonl files, 268 lines). Copied from the storage fixture of report 08a; a shasum diff printed IDENTICAL.

FILES MODIFIED
- modules/services/src/main/scala/scholarchain/services/ServiceConfig.scala
  - New sections `aws: ServiceAwsConfig` and `loader: ServiceLoaderConfig`, range-checked.
  - New `EnvAliases`: `SCHOLARCHAIN_DEPLOY_DYNAMO_TABLE_PREFIX` feeds `services.aws.tablePrefix` and `SCHOLARCHAIN_DEPLOY_VECTOR_BUCKET` feeds `services.aws.vectorBucket`. The canonical `SCHOLARCHAIN_SERVICES_*` variable wins when both are set.
- modules/services/src/main/resources/scholarchain-services-reference.conf: new `services.aws.*` and `services.loader.*` keys. Every default is a placeholder that aws mode refuses.
- modules/services/src/main/scala/scholarchain/services/Http.scala
  - New `trait HttpHandler`; `Router` now extends it.
  - New `NotReadyHandler`: `/healthz` returns 200 `{"status":"ok"}`; `/readyz` returns 503 with a single `runtime` check marked `down`; a non-GET on a health path is 405; every other route is a typed 503 `downstream_unavailable`.
- modules/services/src/main/scala/scholarchain/services/Runtime.scala
  - `JdkHttpServer` now takes an `HttpHandler`.
  - `Main` is rewritten around two testable functions: `startApi(env, coreFile, servicesFile, clients)` and `load(args, env, emit, clients)`.
  - The `aws` refusal is removed. Local mode behaves as before (proved by the existing ApiSuite/ContractSuite plus a new test).

API CONTRACT CHANGE
- No change to any existing route or response in local mode or ready aws mode.
- New: when aws ports or the API-key secret cannot be built, the process serves `NotReadyHandler` (described above). The reason is logged once and never appears in a response.
- New command: `load`, with the report format below.

LOADER MAIN CLASS AND ARGS
- Main class: `scholarchain.services.Main` (image entrypoint `bin/scholarchain-services`), subcommand `load`.
- I did not add a second `main`. With two main classes and no `Compile / mainClass` pinned in build.sbt, sbt would no longer auto-select a main class, which would likely break the image's `bin/scholarchain-services` start script. A separate main class needs build-engineer to pin `Compile / mainClass := Some("scholarchain.services.Main")`.
- ECS container command override: `["load","--spark-out","s3://<curated>/graph/spark/v1/run=<label>/","--run-id","run:sc:v1:<32 hex>"]`
- Optional flags: `[--report-file /tmp/load-report.jsonl] [--core-config <path>] [--services-config <path>]`. A path ending `/_load-manifests` is accepted too.
- The parser refuses unknown, repeated or valueless flags, a malformed run ID, a prefix that is not s3/s3a/file, and relative segments.
- Order of work:
  1. Read the `neptune` manifest and check its runId against `--run-id`. On a mismatch it stops with `RUN_ID_MISMATCH` and loads nothing.
  2. Call `AwsLoaderPorts.loadSparkRun`.
- Report: JSON Lines on stdout (CloudWatch loader log group) and in `--report-file` when given.
  - Line 1: `{"kind":"load-report","schema":"load-report.v1","status":"SUCCEEDED|FAILED","outputPrefix","expectedRunId","runId","error","evidence":{copies[],manifests[]},"graph":{rowsRead,written,rejected,rejectedByReason,skippedTables,checkpoints,error},"metrics":{...}|null}`
  - Then one `{"kind":"rejected","target","key","reasonCode","detail"}` line per rejected record; none are dropped.
- Exit codes: 0 loaded; 1 load failed, refused, or report file unwritable; 2 usage or configuration error (no clients are built).
- Rejected rows alone do not make the exit code nonzero.
- Rerunning is idempotent: storage writes are put-if-absent and checkpointed, and a rerun reports evidence copies as `Unchanged`.

ENV VARS / CONFIG KEYS (name: source; example non-secret value)
Already set by Terraform (`stack/main.tf` `runtime_environment`, shared by api and loader):
- SCHOLARCHAIN_AWS_ACCOUNT_ID (core `aws.accountId`): 123456789012. `000000000000` is refused in aws mode.
- SCHOLARCHAIN_AWS_REGION (`aws.region`): us-east-1
- SCHOLARCHAIN_STORAGE_CURATED_BUCKET (`storage.curatedBucket`): sc-dev-curated-123456789012
- SCHOLARCHAIN_ENDPOINTS_NEPTUNE (`endpoints.neptune`): https://sc-dev-neptune.cluster-abc.us-east-1.neptune.amazonaws.com:8182
- SCHOLARCHAIN_DEPLOY_DYNAMO_TABLE_PREFIX (alias for `services.aws.tablePrefix`): sc-dev-
- SCHOLARCHAIN_DEPLOY_VECTOR_BUCKET (alias for `services.aws.vectorBucket`): sc-dev-vectors-123456789012
- SCHOLARCHAIN_SERVICES_AUTH_API_KEYS_SECRET_NAME: scholarchain/dev/api-keys.v1 (a Secrets Manager name only, never a value)
- SCHOLARCHAIN_SECRETS_LLM_API_KEY_SECRET_NAME: scholarchain/dev/llm-api-key. Added to the allowed names when it is not the placeholder; nothing reads it yet.
- SCHOLARCHAIN_SERVICES_RUNTIME_MODE=aws, SCHOLARCHAIN_SERVICES_HTTP_HOST=0.0.0.0, SCHOLARCHAIN_SERVICES_HTTP_PORT=8080
- SCHOLARCHAIN_RAW_BUCKET, SCHOLARCHAIN_ENDPOINTS_OPEN_SEARCH and SCHOLARCHAIN_MODELS_EMBEDDING_MODEL_ID must still pass core validation but are not used by this wiring.

infra-engineer must add:
- SCHOLARCHAIN_SERVICES_WORKFLOW_RUN_ID (api; required, the all-zero placeholder is refused): run:sc:v1:58310ce7e4e5fc8451df93c7172d2896, meaning the loaded Spark run.
- SCHOLARCHAIN_ENTITY_RESOLUTION_POLICY_VERSION (api; required, the placeholder is refused): er-policy-v1, which is the Spark `--policy` default. Graph queries filter on this value, so the placeholder would return nothing.
- SCHOLARCHAIN_SERVICES_LOADER_NEPTUNE_LOAD_ROLE_ARN (loader; required): arn:aws:iam::123456789012:role/sc-dev-neptune-s3-load. Needs a new stack output of `module.neptune.s3_load_role_arn`.

Optional (defaults in the reference file):
- SCHOLARCHAIN_SERVICES_AWS_VECTOR_DIMENSION=1024
- SCHOLARCHAIN_SERVICES_AWS_GRAPH_TIMEOUT_MS=5000
- SCHOLARCHAIN_SERVICES_AWS_SECRET_CACHE_TTL_MS=300000
- SCHOLARCHAIN_SERVICES_LOADER_MAX_POLLS=120
- SCHOLARCHAIN_SERVICES_LOADER_POLL_INTERVAL_MS=5000
- SCHOLARCHAIN_SERVICES_LOADER_MAX_ROWS_PER_TABLE=2000000
- SCHOLARCHAIN_SERVICES_LOADER_MAX_BYTES_PER_FILE=1073741824
- SCHOLARCHAIN_SERVICES_LOADER_METRIC_BATCH_SIZE=25
- SCHOLARCHAIN_SERVICES_WORKFLOW_METRIC_VERSION=metrics.v1. The loader writes and the API reads this version.

COMMANDS RUN
1. `sbt -batch services/compile`: one type error (`.sorted` on a grouped map), fixed; then `[success]`.
2. Copied the storage fixture with cp, then compared shasum lists: IDENTICAL.
3. `sbt -batch "services/testOnly scholarchain.services.AwsModeSuite scholarchain.services.LoaderSuite"`: `Passed: Total 14, Failed 0, Errors 0, Passed 14`.
4. Mutation check: I made the loader's runId pre-check always true. LoaderSuite then reported `Failed: Total 7, Failed 1` ("wrong expected run id: refused before anything is loaded"). I restored the file from a scratchpad backup; a grep for the mutation text counts 0.
5. `.claude/hooks/run-sbt-check.sh`: FAILED (seq 557), because `scalafmtCheck` found 2 services files unformatted.
6. `sbt -batch services/scalafmtAll services/Test/scalafmt services/scalafmtCheckAll`: reformatted 2 sources, `[success]`.
7. `.claude/hooks/run-sbt-check.sh`: PASSED (seq 559). No source changed after this run.

TEST RESULTS (final run-sbt-check.sh, verbatim tail)
[info] markTestRun: wrote /Users/abdulswork/Desktop/scholarchain/.claude/.last-test-run (suites=69, passed=616)
[success] Total time: 608 s (0:10:08.0), completed Nov 27, 2026, 6:11:28 AM
run-sbt-check: sbt check PASSED; result recorded at .claude/state/sbt-check-last
State: exit=0 status=PASSED seq=559 time=2026-11-27T12:11:28Z head=bccf3f1 source=run-sbt-check.sh
- Per-project totals in that run: 12, 13, 82, 8, 12, 82, 42, 103, 73, 97, 64, 24 and 119 passed, 0 failed each.
- The 14 new tests could not pass before this change: `AwsMode`, `LoaderMain`, `Main.startApi`/`Main.load` and the new config keys did not exist, and aws mode was refused.

VALIDATION RESULTS
AwsModeSuite:
- With reference defaults and mode=aws, exactly 8 errors are listed, one per key: aws.accountId, endpoints.neptune, storage.curatedBucket, services.aws.tablePrefix, services.aws.vectorBucket, services.auth.apiKeysSecretName, services.workflow.runId, entityResolution.policyVersion. The loader check adds services.loader.neptuneLoadRoleArn. No clients are built.
- Empty or out-of-range values are each listed, and values are never echoed.
- The Terraform environment maps onto `AwsStorageConfig` field by field, and a canonical variable overrides its alias.
- With stub clients:
  - The app is ready, and the API-key secret is fetched by name.
  - `/readyz` returns 200 with the checks graph, metrics, audit, query_executor. The probes hit Neptune and `sc-dev-artifact-registry`.
  - POST /v1/query returns 200 and an audit put goes to `sc-dev-query-session`.
  - S3 Vectors is never called.
  - `shutdown` closes all 5 clients.
- When the secret is unreadable:
  - The app is not ready, and the reason contains "api key secret unavailable".
  - The clients are closed.
  - `/healthz` is 200, `/readyz` is 503 `[runtime]`, a query is 503 `downstream_unavailable`, and a POST to `/healthz` is 405.
  - No response body contains the secret names, the keys JSON, a token, the endpoint, the bucket, the account, the region, or exception names.
- When the client factory throws, the app is not ready instead of crashing.
- Local mode never builds clients.

LoaderSuite:
- The strict argument parser is tested with 8 refusal cases.
- End to end over in-memory ports and the fixture, through `SparkRunLoader.load`:
  - Exit 0 and SUCCEEDED, with runId run:sc:v1:58310ce7e4e5fc8451df93c7172d2896.
  - Graph: written 120, rejected 0, rowsRead nodes 50, institutions 2, authored 30, work_edges 12, affiliated_with 2, coauthor_edges 24. The in-memory graph holds 52 nodes and 68 edges.
  - Metrics: metrics, communities and bridges 46 rows read each, rejected 0, skipped `path_evidence`.
  - Evidence: 4 copies, all Written, plus an evidence manifest.
  - The report file is byte-identical to stdout.
- A rerun gives exit 0, every copy `Unchanged`, and the same counts and object keys.
- A wrong `--run-id` gives exit 1 with RUN_ID_MISMATCH, and nothing is loaded.
- A tampered node row produces a `rejected` line with RUN_MISMATCH, and the per-reason counts match the lines.
- A missing dynamodb manifest, or a row limit of 45 (`LOAD_LIMIT`), gives exit 1 and FAILED.
- AWS composition with stub clients:
  - Config or argument errors exit 2 without building clients.
  - A missing manifest gives exit 1 NOT_FOUND after exactly one HeadObject on the curated bucket, and all 5 clients are closed.
  - Another bucket is refused with no S3 call.
  - With the neptune manifest served, the run ID passes and `loadSparkRun` goes on to read the dynamodb manifest.
- No graph load or metric write against AWS fakes was run end to end (see RISKS 5).

ASSUMPTIONS
1. Bad configuration stops startup immediately (exit 2). Problems found after the config is valid (clients cannot be built, ports fail, the secret is missing) start the not-ready handler instead, as the work order asks. The process does not retry building the runtime, so ECS health checks have to replace the task.
2. Semantic (vector) retrieval stays off in aws mode because no rag Embedder is available. Answers fall back the same way they do in local mode: graph and metric evidence only, so no claim is made without evidence.
3. The loader report goes to stdout and an optional file, not to S3. Writing it to S3 would need a storage writer for unprovenanced objects and IAM changes.
4. Rejected rows do not change the exit code; they are reported line by line.

RISKS
1. Without the three new environment variables (WORKFLOW_RUN_ID, POLICY_VERSION, NEPTUNE_LOAD_ROLE_ARN), the api and loader tasks exit 2 at startup by design.
2. Still open from earlier reports:
   - The Scala 2.13 vs EMR runtime mismatch (report 07 RISKS 1).
   - Loader IAM read access on `graph/spark/v1/*` and write access on `graph/metrics/v1/*` and `graph/coauthor_edges/v1/*` are unverified (report 08a RISKS 5).
   - JSON Lines files are held fully in memory. The loader task has 2048 MiB while the default `maxBytesPerFile` is 1 GiB, so lower SCHOLARCHAIN_SERVICES_LOADER_MAX_BYTES_PER_FILE or size the task up.
3. The core window default is 2000-2024, while Spark writes windows such as 1900-2100 and 2019 through 2025. API answers use the core default window unless the request or plan names one. That may need SCHOLARCHAIN_GRAPH_WINDOW_START_YEAR / SCHOLARCHAIN_GRAPH_WINDOW_END_YEAR set to a loaded window.
4. Semantic retrieval and vector loading are not wired (deferred by decision 02).
5. The Neptune bulk load, DynamoDB metric writes and S3 evidence puts through the real adapters are covered only by storage's own tests, not end to end from services.

MANUAL ACTION REQUIRED: None for this work order. Before running on AWS, the human sets the api-keys secret value in Secrets Manager.

BLOCKED-ON OWNER: None. Follow-ups:
- infra-engineer:
  - Add the 3 environment variables.
  - Output `module.neptune.s3_load_role_arn`.
  - Pass the loader command override.
  - Check the loader IAM prefixes.
  - Update the stale `main.tf:332` comment, which says no loader entrypoint exists.
- build-engineer (only if a separate loader main class is wanted): pin `Compile / mainClass`.
- rag-engineer: an Embedder for semantic retrieval in aws mode.

BLOCKED-ON EVIDENCE: None.

NEXT GATE: code-reviewer reviews the services diff, then the infra-engineer work order for the environment variables, role output and loader command.
