# Phase 13 correction to 08-phase-summary.md (orchestrator)

Date: 2026-11-26. Records are append-only, so this note corrects `08-phase-summary.md` without rewriting it.
Source: the documentation-engineer report in `10-readme-docs-agent-report.md`, which I checked against the command output.

1. **The "clean checkout" result isn't from a clean checkout.** The `09-check-sh-clean-clone` run used a clone of
   `9a7a876` with the uncommitted Phase 13 `infra/` and workflow files copied in (`dirty_paths=14`). It shows the
   scripts work outside this working tree. It does not show that a committed clean checkout passes. That gate stays
   PENDING until `check.sh` is re-run on a fresh clone of the commit that contains Phase 13.
2. **`plan.sh dev` stopped at the dirty tree.** `06e` shows it refused at its first check, the dirty tree, so it
   never reached the backend or credentials checks. The missing `backend.hcl` (only `backend.hcl.example` exists)
   and the lack of credentials are still true, but they were not what `plan.sh` reported.
3. **The local evidence archive has no check logs.** `08c` (`check-logs` SKIPPED) ran before the check results were
   written to the default `infra/plans/check/` location. The 65-file count is correct as recorded.
4. **README:** `README.md` was created new, because none existed (work order 09).
