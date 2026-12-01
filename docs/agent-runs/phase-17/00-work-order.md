# Phase 17 work order WO-17-01 (documentation-engineer)

Date: 2026-11-30. Branch `phase17-docs`, HEAD `2c8e73b56ea80838818d1d411903e2a6b15c2f78`. Sent by the orchestrator.

Ownership rows relied on (`docs/agents.md`): `documentation-engineer` owns `README.md` and
`docs/**` except `docs/agents.md`, `docs/agent-runs/**`, and `docs/incidents/**`.
`reports/final-report.md` matches no ownership row (only `reports/dependency-updates/**` is
owned), so it is unowned and was assigned read-only.

Tasks:

1. Add `## Reproducing the agentic workflow` to `README.md`, citing only files and commands that exist.
2. Verify every claim, number, hash, date, and link in the human's draft `docs/evaluation.md`;
   fix incorrect claims and broken links; keep the Experiment A AWS result pending.
3. Verify `reports/final-report.md` read-only and return an exact correction list.
4. If time remains, list (not create) the missing Phase 17 documents: `docs/architecture.md`,
   `docs/data-lineage.md`, `docs/threat-model.md`, `docs/service-limits.md`, `docs/runbook.md`,
   `docs/demo-script.md`.

Code, infrastructure, hook, or security changes are out of scope and are reported, not made.
Time box: about 15 minutes. No commit or push.
