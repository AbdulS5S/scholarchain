# Phase 14 work order 09: service-engineer (AWS runtime mode and loader entrypoint)

Date: 2026-11-27. Routed by: orchestrator. Agent: `service-engineer`. Requirements: `docs/agent-runs/phase-14/prompt.md`.
No AWS calls; tests use stubs or in-memory ports.

## Ownership and boundaries
- Write only under `modules/services/**`. `services` depends on `core`, `storage`, `rag`. Do not call AWS SDKs
  directly except to hand SDK clients built by `storage` (`AwsClientSet.default`) to `storage` factories
  (invariant 4). New library deps or config contracts in `core` → `BLOCKED-ON OWNER: build-engineer` /
  `domain-engineer` with the exact change.
- Configuration is typed and validated at startup; invalid config fails fast (invariant 6). No secret values in
  logs, errors, or tests.

## Inputs
- Storage API: `docs/agent-runs/phase-14/01-storage-agent-report.md` (PUBLIC API FOR service-engineer, CONFIG KEYS).
- Spark output format: `docs/agent-runs/phase-14/02-orchestrator-decision-parquet.md` and the spark report
  `07-spark-agent-report.md` (JSON Lines staging locations recorded in the load manifests).
- Current refusal: `modules/services/src/main/scala/scholarchain/services/Runtime.scala` `Main`, `RuntimeMode.Aws`.
- The ECS environment Terraform sets: `infra/terraform/modules/compute/main.tf` (api and loader task definitions).
  Use those variable names where they exist; list any new ones infra-engineer must add.

## Work
1. `services.runtime.mode=aws`: build `AwsStorageConfig` from validated config, `AwsRuntimePorts.build`, map them into
   `WorkflowPorts` (as storage report 01 describes), use `SecretsManagerSecretSource` as the `SecretSource`, close
   clients on shutdown. Keep `local` mode unchanged. Health/readiness must not leak secrets and must report a clear
   not-ready state when AWS ports cannot be built. Semantic (vector) retrieval may stay disabled in aws mode for now if
   wiring it needs a rag Embedder that is not available; say so and make answers degrade honestly (no unsupported claims).
2. A loader entrypoint (a `main` in the same image, so the existing `loader` ECS task definition can run it as a
   container command): args for the Spark output prefix (`s3://.../`) and run id; reads the load manifests, uses
   `SparkOutputLoader.loadGraph` and `loadMetrics` with `AwsLoaderPorts`, writes a load report with rejected records
   and reason codes, nonzero exit on failure. Idempotent on rerun.
3. Feature tests: aws-mode config validation (missing/placeholder values fail fast with every error listed), port
   wiring with stub clients, loader entrypoint end to end over in-memory ports and a JSON Lines fixture.

## Added after storage follow-up report 08a
- The loader entrypoint must call `AwsLoaderPorts.loadSparkRun(outputPrefix, metricVersion, limits)` (see
  `08a-storage-followup-agent-report.md`, LOADER-FACING SIGNATURES) and stay a thin composition. Its API test should
  drive `SparkRunLoader.load` over the committed storage fixture or an equivalent fixture in your own test tree
  (storage report 08a RISKS 3). The loader also needs the Neptune load role ARN (`AwsLoaderConfig`); name the env
  var infra-engineer must add.

## Done
`.claude/hooks/run-sbt-check.sh` PASSED, exact result in the report. Report: the loader main class and args, every
env var / config key the api and loader tasks need (name, source, example non-secret value), and what still does not
work on AWS.
