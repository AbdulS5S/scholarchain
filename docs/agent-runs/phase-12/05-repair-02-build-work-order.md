# Phase 12 repair 02: build-engineer (.gitignore, review finding M2)

Date: 2026-11-26. Routed by: orchestrator. Agent: `build-engineer`. Input: `04-review-findings.md` M2.

Add ignore rules so Terraform plan artifacts and real backend configs cannot be committed:
- `infra/plans/`
- `*.tfplan.txt`, `*.tfplan.show.txt`, `*.tfplan.sha256` (and `*.tfplan.json` if not covered)
- `infra/terraform/envs/*/backend.hcl` (keep `backend.hcl.example` tracked)
- `.terraform/` and `*.tfstate*` if not already present. Do NOT ignore `.terraform.lock.hcl` (it must be committed).
Check where `infra/scripts/plan.sh` and `infra/scripts/lib.sh` write plan files (read them) and cover those paths.
Edit only `.gitignore`. Verify with `git check-ignore -v` on sample paths and `git status --short`. No `sbt check`
needed (not a build source), but report it explicitly.
