# 52 — Orchestrator follow-up on review condition C1 (shellcheck and trivy evidence)

Date: 2026-11-28. Refers to `48-spark213-review-findings.md` (MAJOR-2, condition C1). This
record does not change the review; it files the missing output.

infra-engineer ran shellcheck and trivy through Docker outside `check.sh`, which is why the
`check.sh` summary shows both gates SKIPPED, but it did not save their output. The orchestrator
re-ran both locally from the cached images with `--network none` (no AWS, no network) on the
current working tree, and ran them again on the committed tree (HEAD 28e4731) for comparison:

- `02-command-output/49-shellcheck.txt` — shellcheck v0.10.0 on deploy.sh, lib.sh,
  run-pipeline.sh, stage-spark213.sh, verify-spark213-local.sh. Exit 1: SC2034 warnings
  (`SC_SCRIPT_NAME` appears unused), SC1091 info (`lib.sh` not followed) and SC2016 info.
- `02-command-output/50-trivy-config.txt` — trivy 0.58.1 `config`, HIGH and CRITICAL, on
  `infra/terraform`. Two findings: AVD-AWS-0054 (CRITICAL, ALB listener not HTTPS,
  modules/compute) and AVD-AWS-0138 (HIGH, EMR in-transit encryption off, modules/emr).
- `02-command-output/51-baseline-trivy-shellcheck.txt` — the same commands on the committed tree.

Comparison:

- trivy: the same two findings exist on the committed tree. Nothing new. (The infra-engineer
  report named the ALB finding as AVD-AWS-0053; the recorded ID is AVD-AWS-0054.)
- shellcheck: the new scripts give the same SC2034 and SC1091 pair that deploy.sh and
  run-pipeline.sh already give on the committed tree. Both scripts set `SC_SCRIPT_NAME` and
  then source `lib.sh` through `$(dirname "$0")`, which shellcheck cannot follow, so it does not
  see that `lib.sh` reads the variable (lib.sh:20, 50, 56). This is a false positive of an
  existing pattern, not a new defect. The SC2016 lines in run-pipeline.sh were already there
  (the line number moved from 163 to 172 because of this change).

Result: C1 is met by filed evidence. The claim "nothing new" holds, but "shellcheck found
nothing" is inaccurate: it reports SC2034 warnings, the same false positive the existing scripts
have. Conditions D1 to D3 (before deploy) remain open.
