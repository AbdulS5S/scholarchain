# Phase 14 work order 14: infra-engineer (wire the new entrypoints; runtime facts; inventory and cost estimate)

Date: 2026-11-27. Routed by: orchestrator. Agent: `infra-engineer`. Requirements: `docs/agent-runs/phase-14/prompt.md`
(the human wants to see what would be set up and what it may cost before anything goes on AWS).

## Ownership and boundaries
- Write only under `infra/**`. Never run `terraform plan` against a real backend (no credentials or `backend.hcl` exist
  on this Mac), `apply`, `destroy`, any guard-bound script, or mutating `aws`. Read-only `mcp__aws-docs` and
  `mcp__terraform` (registry) are allowed.
- **Do not run sbt or `infra/scripts/check.sh` (it runs sbt).** build-engineer is running sbt in the same checkout
  right now. Your gates: `terraform fmt -check -recursive`, `terraform init -backend=false` + `validate` for `stack`
  and `bootstrap` (init artefacts in an ignored path or temp dir, as `check.sh` does), `bash -n` on changed scripts.
- IAM changes are security changes: make them minimal, list each one in the report, and they will go to code review
  and the human.

## Inputs (all in `docs/agent-runs/phase-14/`)
`04-hadoop-agent-report.md`, `07-spark-agent-report.md`, `08a-storage-followup-agent-report.md`,
`10-services-agent-report.md` (each has a section addressed to infra-engineer).

## Work
1. Pipeline wiring: `hadoop_main_class = "scholarchain.hadoop.EmrPipeline"` and
   `spark_main_class = "scholarchain.spark.CollaborationJob"` (envs and variable descriptions); `run-pipeline.sh`
   hadoop args with `--run-label`; spark-submit args with `--run-label` (report 07).
2. Loader and API wiring (report 10): stack output for `module.neptune.s3_load_role_arn`; add
   `SCHOLARCHAIN_SERVICES_LOADER_NEPTUNE_LOAD_ROLE_ARN` (loader), `SCHOLARCHAIN_SERVICES_WORKFLOW_RUN_ID` and
   `SCHOLARCHAIN_ENTITY_RESOLUTION_POLICY_VERSION` (api) as variables with non-secret values; size the loader task or
   set `SCHOLARCHAIN_SERVICES_LOADER_MAX_BYTES_PER_FILE` so a file fits its memory; update stale comments
   (compute `main.tf:332`); document the loader run command (`load --spark-out ... --run-id ...`).
3. Loader IAM (report 08a RISKS 5): read on curated `graph/spark/v1/*`, write on `graph/metrics/v1/*`,
   `graph/coauthor_edges/v1/*`, `graph/neptune-csv/v1/*`; the Neptune bulk-load role can read the CSV prefix. Check
   what exists; add only what is missing, scoped to those prefixes.
4. EMR Spark runtime facts (report 07 RISKS 1): from AWS documentation, the Spark and Scala versions in the
   configured EMR release (`emr-7.9.0`) and any EMR release / EMR Serverless option with Spark on Scala 2.13. Cite the
   doc page for each fact. Do not change the release; list options.
5. Inventory and cost estimate for **dev** with the committed defaults (the human will approve the real plan later):
   - Every resource that would be created, grouped by module, with count (from source; say it is source-derived, not
     plan output), and which are always-on vs per-use.
   - Monthly cost per always-on item and per-use rates (EMR per run at the dev ceiling, Fargate per task-hour, DynamoDB
     on-demand, S3, Neptune per NCU-hour, NAT per hour + per GB, ALB, KMS, Secrets Manager, CloudWatch), in
     `us-east-1` unless tfvars say otherwise. Take prices from AWS pricing/documentation pages and cite each; if a price
     cannot be confirmed, mark it UNVERIFIED rather than guessing. Give a total for: (a) idle with `api_desired_count=0`,
     (b) one api task running all month, (c) plus one bounded sample pipeline run. Compare with the 50 USD dev budget.
   - The cheapest safe ways to cut the idle cost (e.g. Neptune minimum, NAT), without implementing them.
   - The bootstrap root (state bucket + KMS): what it creates and costs.
6. A short ordered list of the human's steps from "signed in to AWS" to "plan ready for approval".

## Done
Gate output pasted in the report. No sbt run. Report the exact files changed.
