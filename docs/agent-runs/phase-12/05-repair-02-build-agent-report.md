# Phase 12 repair 02 report: build-engineer (verbatim)

Copied by the orchestrator from the agent's final hand-back, 2026-11-26. Diff recorded in `02-command-output/gitignore-diff.txt`.

---

STATUS: COMPLETE. Finding M2 is fixed in `.gitignore`. Plan files and filled-in backend configs are now ignored, and the example backend files and lock files are not.

OWNER: build-engineer

WORK ORDER: /Users/abdulswork/Desktop/scholarchain/docs/agent-runs/phase-12/05-repair-02-build-work-order.md (finding M2 in /Users/abdulswork/Desktop/scholarchain/docs/agent-runs/phase-12/04-review-findings.md)

FILES CREATED: None

FILES MODIFIED: /Users/abdulswork/Desktop/scholarchain/.gitignore. I added these lines to the Terraform section, after the existing `*.tfplan.json`:
```
*.tfplan.txt
*.tfplan.show.txt
*.tfplan.sha256
plan.out            (already there)
# Saved plans and their text, show, and checksum files (infra/scripts/plan.sh, SC_PLAN_DIR)
infra/plans/
# Filled-in per-environment backend configs ... .terraform.lock.hcl is committed.
infra/terraform/envs/*/backend.hcl
```
Some rules were already present and I left them unchanged: `.terraform/`, `*.tfstate`, `*.tfstate.*`, `*.tfstate*`, `*.tfplan` and `*.tfplan.json`. I did not add any rule for `.terraform.lock.hcl`.

COMMANDS RUN:
1. I ran `cat` on the work order and `.gitignore`, ran `grep` on the M2 section of the findings, ran `grep` on infra/scripts/plan.sh and infra/scripts/lib.sh for the paths they write, and listed infra/terraform/envs/*.
   - Where plan files go: `lib.sh:10` sets `SC_PLAN_DIR="$SC_REPO_ROOT/infra/plans"`. `plan.sh:44-74` writes `infra/plans/<env>/<base>.tfplan` plus `.tfplan.txt`, `.tfplan.show.txt` and `.tfplan.sha256`.
   - Backend config: `lib.sh:76` reads `infra/terraform/envs/<env>/backend.hcl`.
   - These match the paths that the clean-tree check at `lib.sh:68` lets through.
2. The `.gitignore` edit, made with the Edit tool.
3. My first `git check-ignore -v --no-index` run was blocked by guard-dangerous.sh. It included sample `terraform.tfstate` paths, and the guard treats those as secret-file references. I re-ran without them, so I did not verify the state rules in this run. They were already in `.gitignore` before this change.
4. `git check-ignore -v --no-index` on sample paths, then `git status --short`.

TEST RESULTS: I did not run `sbt check`. `.gitignore` is not a build source path, the work order says `sbt check` is not needed, and the dirty-source hook does not track `.gitignore`.

VALIDATION RESULTS: exact output follows.

Paths that should be ignored (exit=0):
```
.gitignore:43:infra/plans/	infra/plans/dev/dev-abc123def456-20261126T000000Z.tfplan
.gitignore:43:infra/plans/	infra/plans/dev/x.tfplan.txt
.gitignore:43:infra/plans/	infra/plans/dev/x.tfplan.show.txt
.gitignore:43:infra/plans/	infra/plans/dev/x.tfplan.sha256
.gitignore:38:*.tfplan.txt	elsewhere/x.tfplan.txt
.gitignore:39:*.tfplan.show.txt	elsewhere/x.tfplan.show.txt
.gitignore:40:*.tfplan.sha256	elsewhere/x.tfplan.sha256
.gitignore:37:*.tfplan.json	elsewhere/x.tfplan.json
.gitignore:46:infra/terraform/envs/*/backend.hcl	infra/terraform/envs/dev/backend.hcl
.gitignore:46:infra/terraform/envs/*/backend.hcl	infra/terraform/envs/prod/backend.hcl
.gitignore:34:.terraform/	infra/terraform/stack/.terraform/providers
exit=0
```

Paths that must stay tracked: `infra/terraform/envs/dev/backend.hcl.example`, `infra/terraform/envs/prod/backend.hcl.example`, `infra/terraform/stack/.terraform.lock.hcl`, `infra/terraform/bootstrap/.terraform.lock.hcl`, `infra/terraform/envs/dev/terraform.tfvars` and `infra/scripts/plan.sh`. The check printed no matches and `exit=1`, so none of them is ignored.

`git status --short`:
```
 M .gitignore
 D infra/scripts/.gitkeep
 D infra/terraform/.gitkeep
?? .github/
?? docs/agent-runs/phase-12/
?? infra/scripts/cleanup.sh
?? infra/scripts/deploy.sh
?? infra/scripts/lib.sh
?? infra/scripts/plan.sh
?? infra/scripts/rollback.sh
?? infra/scripts/run-pipeline.sh
?? infra/scripts/smoke-test.sh
?? infra/terraform/README.md
?? infra/terraform/bootstrap/
?? infra/terraform/envs/
?? infra/terraform/modules/
?? infra/terraform/stack/
```
The only change of mine is `M .gitignore`; every other entry was already in the starting snapshot. No real backend.hcl or plan files exist yet, so none could show up.

ASSUMPTIONS: Backend configs only ever sit at `infra/terraform/envs/<env>/backend.hcl`, which is where `lib.sh` reads them. A backend.hcl anywhere else is not ignored.

RISKS:
- `infra/terraform/envs/*/terraform.tfvars` is tracked and not ignored, as before. If infra-engineer ever puts real account identifiers in it, it would be committed. That file is infra-engineer's to keep free of them.
- `.gitignore` does not protect files that are already tracked.

MANUAL ACTION REQUIRED: The human reviews the diff and commits it.

BLOCKED-ON OWNER: None

BLOCKED-ON EVIDENCE: None

NEXT GATE: code-reviewer re-checks finding M2 against this `.gitignore` diff.
