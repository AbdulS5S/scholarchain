# 54 — Spark 2.13: fresh download check (D3) and readiness for the AWS preview

Date: 2026-11-29. Orchestrator record, local only (no AWS call, no `terraform plan`).
Refers to `48-spark213-review-findings.md` (conditions D1 to D3, MINOR-5, MINOR-6) and `52`.

## Commit check

The human committed the change as `d9a8ba7 Fix Spark compatibility on AWS` (parent 28e4731,
25 files). The orchestrator checked that the commit is what was tested and reviewed:

- The 8 modified tracked files: `git diff 28e4731 d9a8ba7` equals the reviewed diff
  `02-command-output/44-spark213-diff.txt` line for line (0 differing lines, `index` lines ignored).
- The new files under `infra/` (stage-spark213.sh, verify-spark213-local.sh,
  modules/emr/spark213/*) are unchanged between the commit and the working tree the review read.
- Working tree clean after the commit.

## D3 — fresh download from an empty directory: MET

Evidence: `02-command-output/53-stage-spark213-fresh.txt`.

`SCHOLARCHAIN_OUT_DIR=<new empty dir under infra/plans/> infra/scripts/stage-spark213.sh dev`,
exit 0, 27 s. All three files downloaded fresh and verified against the pinned size, the
pinned SHA-512, and the publisher's checksum fetched live:

- `spark-3.5.10-bin-hadoop3-scala2.13.tgz`: 410397761 bytes, sha512 OK, publisher_sha512 OK
- `hadoop-aws-3.3.4.jar`: 962685 bytes, sha512 OK, publisher_sha1 OK
- `aws-java-sdk-bundle-1.12.262.jar`: 280645251 bytes, sha512 OK, publisher_sha1 OK

The resulting SHA512SUMS is identical to the cached staging directory the local S3 verification
(`46`) used. This closes MINOR-5: the publisher SHA-1 values of the two Maven jars are now in
recorded evidence. No PGP signatures were checked (gpg not installed).

## Still open before the AWS preview (`plan.sh dev`)

| Item | Owner | Status |
|---|---|---|
| D1: deployer role grant (`s3:PutObject`, `s3:GetObject` on `<artifacts>/emr/spark-2.13/*`) or a record that deploy uses other credentials | Human decision; infra-engineer work order if approved | OPEN. Needed before deploy, not before the plan. If approved, make the IAM change first so one plan covers it |
| D2a: `check.sh` on the committed tree (MINOR-6: fmt and validate predate the final tree) | infra-engineer | OPEN. Run as part of the plan work order. shellcheck and trivy are not installed natively, so check.sh will report them SKIPPED; their Docker output is filed in `49`–`51` |
| D2b: fresh `plan.sh dev` (the 16:28 plan is stale and must not be applied); expected 1 add (`aws_s3_object.bootstrap_v2`), 1 in-place (state machine), no IAM, KMS or network change | infra-engineer, prompts at each run; plan summary to code-reviewer | OPEN. This is the preview itself |
| D3: fresh download check | orchestrator | MET (this record) |
| Human decision for this change (`human-decision.md` or a new decision record) | Human only | OPEN. Not a gate for the plan |

After deploy, the first bounded `/run-pipeline` sample run is the only test of the items left
UNVERIFIED in `45` and `48` (EMR YARN interop, IMDSv2 credentials, real KMS and IAM, AM
placement, CopyObject tagging).
