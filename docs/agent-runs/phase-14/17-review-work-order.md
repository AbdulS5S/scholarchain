# Phase 14 work order 17: code-reviewer (Phase 14 diff, all owners except build)

Date: 2026-11-27. Routed by: orchestrator. Agent: `code-reviewer` (read-only). Base commit `bccf3f1`; review
`git diff bccf3f1` plus untracked files under the paths below.

## Scope
- `modules/storage/**` (reports 01, 08a), `modules/hadoop/**` (04), `modules/spark/**` (07),
  `modules/services/**` (10), `infra/**` (15a). All reports are in `docs/agent-runs/phase-14/`.
- Out of scope here: `build.sbt`, `project/**` (build-engineer is still verifying them; a separate review follows).
- Do not run sbt (build-engineer is using it). Read-only `git` and file reads only.

## Check
1. Ownership: every changed path belongs to the agent that reported it (`docs/agents.md`).
2. Module boundaries: no new module edges; `rag`/`services` do not call AWS SDKs except handing storage-built clients
   to storage factories; `spark` and `hadoop` do not depend on `storage`.
3. Correctness of the new behaviour, with special attention to: secret handling (no value in logs, errors, or
   responses), the loader's idempotency and refusal paths, determinism of Hadoop and Spark outputs, S3 URI and
   prefix validation (path traversal, bucket confinement), JSON Lines count checks.
4. Tests: every behaviour change has a test that would fail without it; untagged so `sbt check` runs them; fixtures
   contain no local paths or secrets.
5. Provenance: rejected records kept with reason codes; run ids carried; evidence pointers resolvable.
6. Infra: Terraform changes match what services/hadoop/spark reports require (env var names, main classes,
   `--run-label`); no IAM, KMS, network, or secret weakening; no new always-on resources; validation rules sound.
7. Evidence: numbers in the reports are backed by the command output they cite.

## Output
Verdict APPROVE / CHANGES-REQUESTED with findings (severity, file:line, what fails, owner).
