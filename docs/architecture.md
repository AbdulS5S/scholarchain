# ScholarChain architecture

Written 2026-11-30 for commit `2c8e73b`. Every statement below cites the file it was read from.
Diagram sources are in [`docs/diagrams/`](diagrams/) (Mermaid; no rendered images are committed).

## Module graph

The sbt build is a directed acyclic graph. The allowed edges are defined in
[`CLAUDE.md`](../CLAUDE.md) ("Module boundaries") and implemented with `dependsOn` in
[`build.sbt`](../build.sbt) (lines 135 to 181). `A --> B` means "A may depend on B".

```mermaid
graph LR
  hadoop --> core
  er[entity-resolution] --> core
  spark --> core
  spark --> er
  storage --> core
  rag --> core
  rag --> storage
  services --> core
  services --> storage
  services --> rag
  tests -. test scope .-> core
```

Source: [`diagrams/module-dag.mmd`](diagrams/module-dag.mmd).

| Module | Path | Role (from `CLAUDE.md`) |
|---|---|---|
| `core` | [`modules/core`](../modules/core/) | Dependency root: domain records, stable identifiers, serialization and configuration contracts. No Hadoop, Spark, AWS SDK, or HTTP dependency |
| `hadoop` | [`modules/hadoop`](../modules/hadoop/) | MapReduce parsing and normalization. Talks to later stages only through files that follow `core` contracts |
| `entity-resolution` | [`modules/entity-resolution`](../modules/entity-resolution/) | Blocking, match features, thresholds, versioned match policy, gold sets |
| `spark` | [`modules/spark`](../modules/spark/) | Graph construction, graph analytics, evidence paths |
| `storage` | [`modules/storage`](../modules/storage/) | Adapters for S3, Neptune, DynamoDB, S3 Vectors, optional OpenSearch |
| `rag` | [`modules/rag`](../modules/rag/) | Query plans, retrieval, evidence bundles, prompts, claim verification |
| `services` | [`modules/services`](../modules/services/) | Composition root: REST API, health checks, runtime wiring, loader entry point |
| `tests` | [`tests`](../tests/) | Cross-module adversarial tests, test scope only |

The build also defines a `checkModuleGraph` task ([`build.sbt`](../build.sbt) line 58). What it
checks is defined in `build.sbt`; this document does not restate it.

## Architecture invariants

Quoted in substance from [`CLAUDE.md`](../CLAUDE.md) ("Architecture invariants"), with the code
that implements each one:

| # | Invariant | Where it lives |
|---|---|---|
| 1 | Stable identifiers are defined in `core` only | [`Ids.scala`](../modules/core/src/main/scala/scholarchain/core/Ids.scala) (`WorkId`, `ResearcherId`, `CoauthorEdgeId`, `EvidenceId`, `GraphEdgeId`, `RunId`, and others) |
| 2 | Stage formats are versioned contracts in `core` | `SchemaVersions` in [`Records.scala`](../modules/core/src/main/scala/scholarchain/core/Records.scala) (lines 5 to 11); `HadoopFormats` in [`StageRecords.scala`](../modules/core/src/main/scala/scholarchain/core/StageRecords.scala) (lines 9 to 12) |
| 3 | Match decisions are records with features, score, threshold, and policy version | `MatchDecision` in [`Records.scala`](../modules/core/src/main/scala/scholarchain/core/Records.scala) (line 152) |
| 4 | `rag` and `services` reach AWS only through `storage` interfaces | AWS adapters are under [`modules/storage/src/main/scala/scholarchain/storage/aws/`](../modules/storage/src/main/scala/scholarchain/storage/aws/) |
| 5 | `services` is the only place configuration becomes running components | [`modules/services/src/main/scala/scholarchain/services/`](../modules/services/src/main/scala/scholarchain/services/) (`Runtime.scala`, `Wire.scala`, `AwsMode.scala`) |
| 6 | Typed configuration, validated at startup, fails fast | [`modules/core/src/main/scala/scholarchain/core/config/`](../modules/core/src/main/scala/scholarchain/core/config/); the services reference config is [`scholarchain-services-reference.conf`](../modules/services/src/main/resources/scholarchain-services-reference.conf) |

## Pipeline stages

| Stage | Code | Entry point on AWS | Output |
|---|---|---|---|
| Normalize (MapReduce) | [`modules/hadoop`](../modules/hadoop/) | `scholarchain.hadoop.EmrPipeline` (EMR step; [`variables.tf`](../infra/terraform/stack/variables.tf) line 237) | `curated/hadoop/v1/run=<label>/`, one `<stage>-v<version>/` directory per job plus `rejects/` |
| Entity resolution | [`modules/entity-resolution`](../modules/entity-resolution/) | Used by the Spark job (`spark` depends on `entity-resolution`); policy version `er-policy-v1` by default ([`variables.tf`](../infra/terraform/stack/variables.tf) line 314) | Match decisions |
| Graph and analytics | [`modules/spark`](../modules/spark/) | `scholarchain.spark.CollaborationJob` (EMR step, Scala 2.13 Spark; [`infra/scripts/README.md`](../infra/scripts/README.md) "Spark on EMR") | `graph/spark/v1/run=<label>/` with `_run-manifest.json`, `_stage-metrics.json`, load manifests |
| Load | [`modules/storage`](../modules/storage/) via the `services` loader | One on-demand ECS task `load --spark-out <uri> --run-id <runId>` ([`infra/scripts/README.md`](../infra/scripts/README.md) "After a pipeline run") | Neptune bulk load, DynamoDB rows, S3 evidence copies |
| Answer | [`modules/rag`](../modules/rag/), [`modules/services`](../modules/services/) | ECS Fargate `api` service behind an internal ALB | Answers with cited evidence |

The Hadoop step and the Spark step run on one transient EMR cluster started by a Step Functions
state machine. The cluster is terminated on every exit path
([`infra/scripts/README.md`](../infra/scripts/README.md), "Rollback behavior").

```mermaid
graph TD
  raw[(S3 raw bucket)] -->|EMR step hadoop-normalize| hout[(S3 curated: curated/hadoop/v1/run=...)]
  hout -->|EMR step spark-graph| sout[(S3 curated: graph/spark/v1/run=...)]
  sfn[Step Functions state machine, transient EMR] -.runs.-> raw
  sout -->|ECS loader task| neptune[(Neptune Serverless)]
  sout -->|ECS loader task| ddb[(DynamoDB, 5 tables)]
  sout -->|evidence copies| s3ev[(S3 curated evidence copies)]
  vectors[(S3 Vectors bucket, 5 indexes)] -. not loaded yet .- sout
  api[ECS Fargate api, internal ALB] --> neptune
  api --> ddb
  api -. ports built, semantic retrieval not wired .-> vectors
  api --> sm[Secrets Manager]
```

Source with full labels: [`diagrams/pipeline.mmd`](diagrams/pipeline.mmd).

## AWS components

All AWS resources are Terraform-managed under [`infra/terraform/`](../infra/terraform/README.md),
one root ([`stack/main.tf`](../infra/terraform/stack/main.tf)) per environment. Module purposes
below are from the layout table in [`infra/terraform/README.md`](../infra/terraform/README.md).

| Terraform module | Resources |
|---|---|
| `foundation` | Budget, cost-allocation tags |
| `network` | VPC over 2+ AZs, public/app/data subnets, NAT, endpoints, flow logs, role-chained security groups |
| `security` | KMS keys (data, logs), empty Secrets Manager secrets |
| `iam` | One role per component (runtime, loader, EMR, Step Functions, deployer) |
| `data_lake` | raw, curated, artifacts, logs buckets |
| `dynamodb` | Five tables |
| `neptune` | Neptune Serverless cluster and bulk-loader role |
| `s3vectors` | Vector bucket and five indexes |
| `opensearch` | Optional, disabled (`enable_opensearch = false` in [`envs/dev/terraform.tfvars`](../infra/terraform/envs/dev/terraform.tfvars) line 47) |
| `emr` | EMR security configuration, bootstrap, pinned Spark Scala 2.13 artifacts |
| `compute` | ECR, ECS cluster, Fargate task definitions, api service, ALB, Cloud Map |
| `workflow` | Pipeline state machine, SQS queue and DLQ, EventBridge rule |
| `observability` | Alarms, SNS topic, log metric filter, dashboard |

The archived smoke run for `dev-43d14bf-001` confirms in dev: 5 DynamoDB tables ACTIVE with KMS,
4 buckets with public access blocked and encrypted, the vector bucket and 5 indexes (dimension
1024), Neptune available, encrypted, with IAM auth, and the state machine ACTIVE
([`releases/deployments/dev-43d14bf-001-smoke.json`](../releases/deployments/dev-43d14bf-001-smoke.json)).
The later smoke run for `dev-2c8e73b-001` passed the same infrastructure checks
([`releases/deployments/dev-2c8e73b-001-smoke.json`](../releases/deployments/dev-2c8e73b-001-smoke.json)).
The pipeline state machine ran the real DBLP slice once (Experiment A): the Hadoop stage
completed on EMR and the Spark stage was cancelled when the human terminated the cluster
([`RESULTS.md`](../experiments/results/derived/exp-a-hadoop-spark-baseline/20261130T222147Z-exp-a-dblp-1-2c8e73b56ea8/RESULTS.md);
[evaluation](evaluation.md#experiment-a-on-real-dblp-data)).
The dev environment is in `us-east-1`
([`envs/dev/terraform.tfvars`](../infra/terraform/envs/dev/terraform.tfvars) line 5).

## Pending / not yet verified

- **Semantic (vector) retrieval on AWS.** The AWS runtime builds an S3 Vectors port
  ([`AwsRuntime.scala`](../modules/storage/src/main/scala/scholarchain/storage/aws/AwsRuntime.scala)),
  but vector loading and semantic retrieval are not wired in the deployed path
  ([Phase 14 services report](agent-runs/phase-14/10-services-agent-report.md), line 154;
  [decision 02](agent-runs/phase-14/02-orchestrator-decision-parquet.md)). The live S3 Vectors
  tests are tagged `aws` and marked pending
  ([`LiveStorageIntegrationSuite.scala`](../modules/storage/src/test/scala/scholarchain/storage/LiveStorageIntegrationSuite.scala) lines 40 and 176).
- **Live API.** The latest archived smoke run, for `dev-2c8e73b-001`, had `api-running` PASS
  (running 1, desired 1) but `api-readyz` FAIL with 0 healthy targets
  ([smoke record](../releases/deployments/dev-2c8e73b-001-smoke.json)). The earlier
  `dev-43d14bf-001` run failed both checks
  ([smoke record](../releases/deployments/dev-43d14bf-001-smoke.json)).
- **Spark on real data.** The Spark stage has not completed on the real DBLP slice
  ([evaluation](evaluation.md#experiment-a-on-real-dblp-data)).
- **Current dev stack.** Whether the dev stack is still deployed at the time of reading is not
  recorded after `dev-2c8e73b-001` (see [runbook](runbook.md)).
- OpenSearch is defined but disabled and has never been deployed in dev (tfvars line 47).
