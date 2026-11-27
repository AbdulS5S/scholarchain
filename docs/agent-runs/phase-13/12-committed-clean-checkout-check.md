# Phase 13: check.sh on a fresh clone of the committed tree (orchestrator)

Date: 2026-11-26 (2026-11-27 UTC). This settles the "clean checkout" gate that was left open in
`11-orchestrator-correction.md` item 1. Local only: no AWS calls, no Terraform plan.

- **Command:** `infra/scripts/check.sh --out-dir <tmp>/check-logs`
- **Working directory:** a fresh `git clone` of the local repository in `$TMPDIR`, checked out at
  `2b58c799bfa2b37abf890ff1bd6b167050f304d0` ("Add Phase 13 scripts and README"). The tree had 0 changed paths and
  `dirty_paths=0`.
- **Run time:** 05:18:23Z to 05:30:48Z.
- **Result:** `SCHOLARCHAIN_CHECK_RESULT=PASS failed=0 skipped=2`, exit 0.

| Gate | Result |
|---|---|
| agent-constitution | PASS |
| json-config | PASS |
| shell-syntax | PASS |
| shellcheck | SKIPPED: shellcheck not installed |
| sbt-check | PASS: markTestRun suites=60, passed=564 |
| terraform-fmt | PASS |
| terraform-validate | PASS |
| terraform-scan | SKIPPED: no tfsec, checkov, or trivy installed |

Evidence: `02-command-output/12-committed-clean-clone/`
- `check-sh-run.txt.gz`: the full output.
- `check-sh-run.excerpt.txt`: an excerpt of it.
- `check-logs/`: one log per gate, plus `summary.txt`. The sbt log is gzipped, with `sbt-check.excerpt.txt` beside it.

The stop hook also needed `.claude/hooks/run-sbt-check.sh` to be run in the main working tree. It flagged the
`git checkout` in the temporary clone as a possible source change. That run PASSED (exit 0, suites=60, passed=564,
545 s). Its output tail is in `02-command-output/13-run-sbt-check-tail.txt`.

The clean-checkout gate is now PASS for non-cloud validation. The two SKIPPED gates stay open until shellcheck and a
scanner are installed and `check.sh --strict` is run.
