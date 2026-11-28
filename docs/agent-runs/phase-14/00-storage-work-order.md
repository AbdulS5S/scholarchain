# Phase 14 work order 00: storage-engineer (AWS runtime adapters for the API and loader)

Date: 2026-11-27. Routed by: orchestrator. Agent: `storage-engineer`. Base commit: `bccf3f1` (clean tree).
Requirements: `docs/agent-runs/phase-14/prompt.md`. Goal of the phase: everything the code needs to run on AWS,
done and tested locally. No AWS calls of any kind (no credentials exist on this machine).

## Ownership and boundaries (docs/agents.md)
- Write only under `modules/storage/**` (main and its tests).
- `storage` depends only on `core`. Do not add module edges. If a new library dependency is needed (for example the
  Secrets Manager SDK client), stop and report `BLOCKED-ON OWNER: build-engineer` naming the exact artifact; do not
  edit `build.sbt` or `project/**`. Check first whether it is already on the classpath.
- `services` is the only module that turns runtime configuration into running components (invariant 5). Storage
  provides typed factories that take already-validated config and SDK clients; it does not read env vars or files.

## Context
`modules/services/src/main/scala/scholarchain/services/Runtime.scala` (`Main`, around line 232) refuses
`services.runtime.mode=aws` with: "needs the storage Secrets Manager adapter and runtime port factory, which are not
available". AWS adapters already exist in `modules/storage/src/main/scala/scholarchain/storage/aws/`
(`Neptune.scala`, `DynamoKeyValueStore.scala`, `S3VectorsStore.scala`, `S3ObjectStore.scala`, `AwsSupport.scala`), and
the ports are in `RuntimePorts.scala`, `Storage.scala`, `Loads.scala` (`BulkFileLoader`). Phase 12 also listed a
missing loader entrypoint (owned by service-engineer, next work order); it will need storage-side loader pieces.

## Work
1. A Secrets Manager adapter implementing the secret-source interface that `services` uses (find `LocalSecretSource`
   and its trait). Never log or return secret values in errors. Secret names come from config
   (`scholarchain/<env>/llm-api-key`, `scholarchain/<env>/api-keys.v1`; see `infra/terraform/modules/security`).
2. An AWS runtime port factory: given typed config (Region, Neptune endpoint, table names, vector bucket and index
   names, bucket names; match the names Terraform creates in `infra/terraform/modules/**` and outputs in
   `infra/terraform/stack/outputs.tf`) build the same ports `ServiceRuntime.localPorts` provides, backed by the AWS
   adapters.
3. Whatever storage-side loader API the loader entrypoint needs: load Spark output manifests (see
   `modules/spark/.../CollaborationJob.scala` around line 800: neptune, dynamodb, s3-vectors, s3 manifests) into
   Neptune (bulk loader), DynamoDB, and S3 Vectors, idempotent and keeping provenance. Reuse `Loads.scala` if it
   already covers this; report what was already there.
4. Feature tests for each behaviour (fake or stubbed SDK clients; no network). Tests tagged `aws` or `emulator` are
   excluded from `sbt check`, so the untagged tests must prove the behaviour.

## Done
`.claude/hooks/run-sbt-check.sh` PASSED on the final tree, exact result in the report. Report the public API that
service-engineer should call (signatures), any config keys it must add, and anything you could not do.
