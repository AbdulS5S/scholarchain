# Phase 11 work order 03: code-reviewer (adversarial repository review)

Date: 2026-11-26. Routed by: orchestrator. Agent: `code-reviewer` (read-only; no file writes).
Scope: the complete repository at base `54fc436` plus the full current working-tree diff
(Phase 11 adversarial tests under `tests/**`, see `01-test-agent-report.md`).

## Review order (from `prompt.md`)
1. Correctness and data loss. 2. Contract and schema drift. 3. Artifact ownership violations.
4. Security, secrets, IAM assumptions, injection risks. 5. Hadoop and Spark distribution mistakes.
6. Entity-resolution over-merging and unreported uncertainty. 7. Storage idempotency and provenance.
8. RAG grounding and unsupported claims. 9. API behavior and failure handling.
10. Tests that would pass even if the behavior were broken. 11. Documentation claims not supported by implementation.
12. Cost and cleanup risks.

## Requirements
- Verify every candidate finding against the actual files before reporting it.
- Each finding: id, severity (critical / major / minor / nit), file:line, concrete failure input, expected impact,
  owning agent per `docs/agents.md`.
- Also verify the failing adversarial tests reported by test-engineer: is each a real production defect, and is the
  test itself correct?
- Verdict: APPROVE or REQUEST_CHANGES. Do not edit any file.
