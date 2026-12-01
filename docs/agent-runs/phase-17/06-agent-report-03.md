# WO-17-03 agent report (documentation-engineer), condensed copy by the orchestrator

Condensed: field values are summarised, not verbatim.

- STATUS: COMPLETE.
- FILES MODIFIED (earlier edits kept): docs/evaluation.md (Experiment A section "AWS run exp-a-dblp-1: FAILED / stopped"; re-checked claims; rewritten Pending), README.md ("Results: Experiment A on real DBLP data (FAILED / stopped run)"; Phase 17 note extended to dev-2c8e73b-001), docs/architecture.md, data-lineage.md, demo-script.md, service-limits.md, runbook.md, threat-model.md.
- FILES CREATED: /tmp/scholarchain-final-report-ready.md (human-requested path, sha256 4db4e639…8606c0); scratchpad final-report-ready.diff.
- VALIDATION: Experiment A headline numbers re-read from raw files and match RESULTS.md; raw SHA256SUMS verified (0 non-OK). Re-check of WO-17-01 claims: dev-2c8e73b-001 deploy, smoke (23 PASS, 1 FAIL api-readyz, 1 SKIPPED), plan name and SHA-256, DBLP slice in S3, and 69,369/30,631 on AWS are VERIFIED; local 4.3 GB output, loader retry, repeat subset hash, parser repeatability, reject-fix review records, V1 CSV remain UNVERIFIED; "graph dependency down" CORRECTED to a `runtime` check. Link check 0 broken; identifier scan 0 hits.
- Demo command (static check, not replayed; sbt not on PATH): `sbt "services/testOnly scholarchain.services.ApiSuite"`; build.sbt line 180; ApiSuite now defines 20 tests vs 16 in the Phase 10 log.
- RISKS: account ID, instance IDs, internal hostname and ARNs in committed evidence from 5abfc2c (human decision); dev-2c8e73b-001 smoke failure not rolled back or diagnosed (incident-responder, human); Spark event log disabled and no driver stderr in S3; run-pipeline.sh writes no pipeline-run.v1 record on wait-exceeded; collector calls an invalid `emr list-bootstrap-actions`; guard executor-binding gap from WO-17-02.

## Orchestrator verification (2026-11-30)

- Link check over README.md, docs/*.md and the ready report (resolved at reports/): 537 links, 0 broken.
- Identifier scan (12-digit numbers, ARNs, instance and cluster IDs, IPs, ip- hostnames, AWS key IDs) over README.md, docs/*.md, docs/diagrams/*.mmd and the ready report: 0 hits.
- Confirmed: dev-2c8e73b-001 smoke summary (23 PASS, 1 FAIL, 1 SKIPPED); release record plan_sha256 6486fcb2…1ea1 with human approval_text; build.sbt line 180 `services` project; ApiSuite has 20 `test(` definitions; ready report sha256 matches.
