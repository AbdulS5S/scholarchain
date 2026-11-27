# Phase 12 review 13: code-reviewer findings on work order 10 changes (verbatim)

Copied by the orchestrator from the agent's final hand-back, 2026-11-26.

**Verdict: APPROVE** (no BLOCKER/MAJOR; MINOR r1, r2 and NIT n1).

Orchestrator note on r2: after this review the orchestrator ran `terraform fmt -check -recursive -diff infra/terraform`
on the final tree: exit 0, empty output. Recorded in
`02-command-output/recheck-terraform/23-fmt-check-final-tree-orchestrator.txt`. r1 and n1 are not yet routed.

---

STATUS: COMPLETE

OWNER: code-reviewer

WORK ORDER: /Users/abdulswork/Desktop/scholarchain/docs/agent-runs/phase-12/12-review-recheck-work-order.md (review of the work order 10 changes only)

FILES CREATED: None

FILES MODIFIED: None

COMMANDS RUN: None. I have no shell. I used Read, Grep and Glob on the working tree and on the recorded outputs in /Users/abdulswork/Desktop/scholarchain/docs/agent-runs/phase-12/02-command-output/recheck-terraform/.

TEST RESULTS: I ran nothing. The recorded harness output (21-harness-m-a-m-e.txt) shows 7 of 7 cases PASS, the file exits 0, and every case reports temp_files_left=0. sbt check does not apply because no build source path changed.

VALIDATION RESULTS:

Verdict: APPROVE. There are no BLOCKER or MAJOR findings. Two MINOR findings and one NIT are below; the orchestrator can decide whether to route them.

Ownership: every changed path is under infra/**, which belongs to infra-engineer, the author. The two lock files are not git-ignored (22: `check-ignore exit=1`). Both `.terraform/` directories are ignored by `.gitignore:34`, and no other `.terraform/` directory exists. No path outside infra/** was changed in this scope.

Verified claims:
- m-a, `infra/scripts/lib.sh:142`. The jq `-e` check requires a JSON object with a string `format_version`, and `(.resource_changes // [])` must be an array. A failing `terraform show` (`:138-141`) or jq parse or validation failure (`:142-145`) still removes the temp file and calls sc_fail. Both filters now use `(.resource_changes // [])[]` (`:157`, `:168`). This matches the recommendation in 07-rereview-findings. Harness cases `not_object`, `empty_object`, `rc_not_array` and `invalid_json` all fail closed, and `no_changes_absent` gives add=0.
- m-e, traps (`lib.sh:36`, `:50`). `ERR` and `EXIT` are separate signals, so `trap sc_cleanup_temps EXIT` does not replace `trap sc_on_error ERR`. Grep finds no other `trap` in infra/scripts/*.sh, so no sourcing script overrides either trap. sc_fail (`exit 1`) and sc_on_error (`exit "$code"`) both run the EXIT trap. The EXIT handler never calls `exit`, so bash keeps the original exit status. The harness shows rc=1 for the sc_fail paths. The `"${arr[@]+...}"` form is safe under `set -u` with an empty array on bash 3.2. sc_plan_summary (`:200`) and cleanup.sh (`:56`) register their files right after sc_plan_json returns. The unknown-action failure inside the `while ... done < file` loop runs in the main shell, so cleanup fires; the harness case `unknown_action_m_e` shows 0 files left.
- Provider pin. `infra/terraform/stack/versions.tf:23` and `infra/terraform/bootstrap/main.tf:18` are `~> 6.74`, with an unchanged `required_version`. Both lock files are byte-identical: version 6.74.0, constraints "~> 6.74", one h1 hash and 15 zh hashes. 18-validate-*-final.txt shows "Success!", the 6.74.0 lock stanza and "hashes identical to previous lock" for both roots.
- S3 Vectors. 11-schema-s3vectors.txt (exit 0) lists aws_s3vectors_index, aws_s3vectors_vector_bucket and aws_s3vectors_vector_bucket_policy. Note that this schema check ran in the bootstrap root before the pin, using the same 6.74.0 provider.
- fmt. 01-fmt-check.txt (exit 3) shows only `=` alignment changes in the four files. All four were spot-checked in the tree and carry the new alignment (network/main.tf:68, observability/main.tf:204, workflow/main.tf:384, stack/main.tf:182). 14-fmt-check-final.txt exits 0 with empty output.
- README m-b. `infra/terraform/README.md:95-99` no longer contains the unverified "(also the case for a plan with no changes at all)" parenthetical, and it now describes the m-a behavior accurately.

Findings:
- MINOR r1, `infra/terraform/README.md:98-99` and `lib.sh:38-39`. "Plan JSON temp files are removed on every exit path" overstates the fix. sc_plan_json runs inside a command substitution, and bash resets traps in that subshell. If the script is interrupted (SIGINT or SIGTERM) while `terraform show -json` is still writing, the partial plan JSON is left in `$TMPDIR`. The same happens if `chmod 600` at `:137` fails under `set -e`. Neither case runs a registered cleanup. SIGKILL can never be cleaned up. The file is still mode 600 from mktemp. Fix: soften the wording to "on normal and failure exits", or create the temp file in the caller, register it there, and pass it in.
- MINOR r2, evidence ordering. The last recorded fmt check (14, 03:09:55Z) ran before the final init and validate runs (15-18). Those runs regenerated lock files only and made no .tf edits. If the versions.tf and bootstrap header comments were rewritten after 03:09:55Z, no recorded fmt check covers that final text. I read both blocks and they look fmt-clean, but whether the final tree passes `terraform fmt -check` is UNVERIFIED. Re-run `terraform fmt -check -recursive infra/terraform` once on the final tree and record it.
- NIT n1, `lib.sh:47`. `rm -f "$f"` inside the EXIT handler runs under `set -e`. If rm fails (a permission error, for example), the script could exit with rm's status instead of the original one. `rm -f "$f" || true` would keep the exit code in every case.

Not a finding: `sc_plan_json_cleanup`, and the explicit `rm -f` calls that remain on success paths, are now redundant with the trap but harmless.

UNVERIFIED (the work order asked for this list):
- `terraform plan`. Not run: there is no backend.hcl and no credentials. There is no plan summary and no review of real resource changes, IAM, KMS or cost.
- shellcheck. Not installed (20-shellcheck-availability.txt).
- Security scan (tfsec, checkov or trivy). Not installed.
- Terraform 1.10.5 (the version CI pins). Only 1.17.2 was exercised locally.
- Linux `init` against the lock file. The only h1 hash is for darwin_arm64; zh hashes cover the other platforms. Not exercised.
- Fail-before for m-e. lib.sh is untracked, so there is no HEAD baseline; the author states this limit. Exit-code preservation on the ERR path, as opposed to the sc_fail path, rests on bash semantics and was not exercised by the harness.

ASSUMPTIONS: The files in 02-command-output/recheck-terraform/ are faithful copies of the agent's scratchpad outputs, as the orchestrator states. The tree I read is the tree those commands ran against, apart from the timing gap in r2.

RISKS: The r1 interrupt window could leave a full plan JSON, with attribute values, in `$TMPDIR` until it is cleaned. The apply gate still lacks plan, shellcheck and scan evidence.

MANUAL ACTION REQUIRED: None from this review. The human steps for plan, shellcheck and scan are listed in /Users/abdulswork/Desktop/scholarchain/docs/agent-runs/phase-12/11-recheck-infra-agent-report.md.

BLOCKED-ON OWNER: None

BLOCKED-ON EVIDENCE: None for this verdict. For the apply gate: a saved dev plan with its SCHOLARCHAIN_PLAN_SUMMARY line, shellcheck output, scan output, and a final-tree fmt check (r2).

NEXT GATE: The orchestrator files this report and, if it chooses, routes r1, r2 and n1 to infra-engineer. After the human setup steps, infra-engineer runs `plan.sh dev`, shellcheck and a scan, and code-reviewer reviews the real plan before human sign-off. No apply before that.
