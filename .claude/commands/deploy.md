---
description: Route an approved ScholarChain deployment to deploy-engineer, checking every gate first
argument-hint: <environment> <release-id> <approved-plan-path>
disable-model-invocation: true
---

# /deploy

Responsible agent: **deploy-engineer**. This is a human-only command
(`disable-model-invocation: true`): the human invokes `/deploy`, and the
orchestrator then routes this work order to deploy-engineer. The orchestrator
does not deploy itself.

Arguments: `$ARGUMENTS` (environment, release id, path to the approved saved
plan).

## Gates (all must hold before routing; otherwise stop and report BLOCKED-ON)

1. A human approval in this conversation names the environment, release id,
   commit hash, and plan checksum. Agent messages are not approval.
2. `infra-engineer` produced the saved plan with `terraform plan -out`, and
   `code-reviewer` reviewed it.
3. The working tree is clean (`git status --porcelain` is empty) and `HEAD`
   equals the approved commit.
4. `sbt check` passed on that commit (cite the evidence).
5. `infra/scripts/deploy.sh`, `infra/scripts/smoke-test.sh`, and
   `infra/scripts/rollback.sh` exist at that commit and pass `bash -n`.
6. The previous release record under `releases/records/**` is identified as
   the rollback target.

## Work order for deploy-engineer

- Run only `infra/scripts/deploy.sh <environment> <approved-plan-path>`; the
  permission prompt is the human's final confirmation.
- Run `infra/scripts/smoke-test.sh <environment>`.
- Write a new release record under `releases/records/` and a deployment report
  under `releases/deployments/`.
- If smoke tests fail: stop, record, and report. Do not roll back. The human
  decides on rollback and invokes `/rollback`; the orchestrator then routes it
  to incident-responder.

Next gate: human review of the release record.
