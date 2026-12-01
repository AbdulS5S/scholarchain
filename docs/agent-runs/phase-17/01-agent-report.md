# WO-17-01 agent report (documentation-engineer), copied by the orchestrator

STATUS: COMPLETE. Tasks 1 and 2 are done. Task 3 was read-only; the list of corrections is below. Task 4 is a list only. Several claims in the draft have no record in the repo. I kept those only with an explicit **Unverified (not archived)** label and list them all below.

OWNER: documentation-engineer

WORK ORDER: WO-17-01 (Phase 17). It relies on this ownership row in docs/agents.md: documentation-engineer owns `README.md` and `docs/**` except `docs/agents.md`, `docs/agent-runs/**`, and `docs/incidents/**`. `reports/final-report.md` is unowned and was only read.

FILES CREATED: None. `docs/evaluation.md` already existed untracked; I rewrote it in place.

FILES MODIFIED:
- README.md: added the section `## Reproducing the agentic workflow` right before `## Reproduction and automation (Phase 13)`. Subsections: Agents and ownership; Hooks (a table of event, hook, and what it enforces); Human-only commands; How a phase runs; Where the evidence lives; Commands to reproduce the checks. I did not change the Phase 13 sections.
- docs/evaluation.md: rewritten from the human's draft, with corrections (table below).

COMMANDS RUN:
- Read-only `ls`, `cat`, `grep`, `jq`, `shasum` over the repo. I read the main checkout's `.claude/state/sbt-check-last`, `.claude/state/seq` and `.claude/.last-test-run` without writing them.
- `.claude/hooks/validate-agent-files.sh` (replayed): exit 0, `RESULT: 0 failure(s)`, 218 PASS lines.
- `infra/scripts/check.sh --help` (replayed): exit 0.
- Link check: a shell loop that resolves every relative markdown link in README.md and docs/evaluation.md. Result: 61 unique links, 0 broken. The anchor `docs/agents.md#post-ratification-probes` matches the heading at line 306.
- Not replayed, and the README says so: `.claude/hooks/run-sbt-check.sh`, `sbt check`, and the full `infra/scripts/check.sh`. A full sbt run did not fit the time box, and these are docs-only changes.

TEST RESULTS: No source changed, so `sbt check` was not needed. The last recorded result in the main checkout is `exit=0 status=PASSED seq=607 time=2026-11-30T18:24:53Z head=2c8e73b source=run-sbt-check.sh`. `.last-test-run` shows projects=9, suites=70, passed=631, failed=0, skipped=0, git_head=2c8e73b56ea8…, run_id=0929ea4d-….

VALIDATION RESULTS:

A. README section: every path in it exists. 18 files in `.claude/agents/`. 9 files in `.claude/hooks/`; the events come from `.claude/settings.json`. 5 commands; only deploy, rollback and run-pipeline have `disable-model-invocation: true`; experiment and incident do not, and the README says so. 14 phase folders named `phase-NN`, each with a tracked `human-decision.md`. `docs/agent-runs/phase-01/probes/` exists. I removed a sentence that cited the `06-commits.md` files, because all 14 are untracked in the working tree.

B. docs/evaluation.md, claim by claim:

| Claim | Result | Evidence |
|---|---|---|
| Commit 2c8e73b56ea8… | Verified | `git show HEAD` |
| "Draft for docs/evaluation.md" framing | Removed, date kept | n/a |
| Deployment `dev-2c8e73b-001` | Unverifiable: no record under releases/. Marked unverified; latest archived deployment named | releases/deployments/ |
| sbt check 631 tests / 70 suites / seq=607 / 18:24 UTC | Verified. "Clean" is not recorded in the state files, so it now says "at HEAD". Evidence is git-ignored and not archived | main checkout .claude/state/sbt-check-last, .claude/.last-test-run |
| ER P/R/F1 1.0000, identical before and after | Verified. Added: evaluation split only, coverage 0.4625 and 0.9600, 200 human-labeled pairs from synthetic samples | phase-11 18-repair-09 report, er-eval-after-repair09.txt, phase-05/07-gold-eval-report.md |
| Graph known-case coverage | Verified. Corrected the list to degree, shortest paths, components, LPA communities, k-core, bridges | GraphKnownCasesSuite.scala |
| Retrieval 8/8 and 6/8 | Verified (`hits@3=8/8 top1=6/8 mrr=0.8750`). Hash matching verified (HASH_MISMATCH) | phase-08/06-rag-agent-report.md lines 94, 111 |
| Answer quality (fixture answer, unsupported-claim handling) | Verified | phase-10 sbt-check-wo00-service.txt; phase-09 22-phase-summary-final.md |
| "Completed Hadoop and Spark in 1,162 seconds" | Corrected: 1162 s is the whole Step Functions execution elapsed, including EMR provisioning; per-step timings were not recorded | dev-sample-1g-…-succeeded.md; exp-a manifest hypothesis |
| 20 records / 20 tables | Verified (4 files, 12,680 bytes; 20 table prefixes) | succeeded.md, outputs.md, sample-1g json |
| Loader retry: 120 Neptune / 130 DynamoDB, 0 rejects | Unverifiable. The only archived loader run FAILED (written 0, rejected 120 WRITE_FAILED). Marked unverified | dev-loader-sample-1g-…-failed.md |
| Smoke 23/24, revision 10, one running task, 0 healthy targets | Unverifiable for dev-2c8e73b-001; marked unverified. Added the archived dev-43d14bf-001 smoke: 22 PASS, 2 FAIL, 1 SKIPPED | dev-43d14bf-001-smoke.json |
| 52,528,217 bytes, SHA-256 0546…c036, first 100,000, CC0, 2026-11-01 | Verified | datasets/dataset-manifest.yaml |
| XML and DTD validation | Verified | manifest `subset_validation` |
| Repeat build gave the same hash | Unverifiable; marked | manifest `creation_command` |
| Full-archive checksum pending | Verified (`source_md5_verified: false`) | manifest |
| 69,369 accepted / 30,631 `unsupported_record_type` | Type split verified; reason code exists. Parser run output not archived, so the run is marked unverified | manifest subset_types; modules/hadoop/.../Model.scala:70 |
| Repeatability, Java heap error, 4.3 GB, 2.7 M pairs | Unverifiable; marked unverified | none |
| Links to experiment manifest, collector, summary script, subset builder | Verified to exist. Added the manifest's status `PREPARED, NOT APPROVED, NOT RUN` | experiments/** |
| "Local Hadoop and parser reports" | Not in the repo; stated as such | none |
| Experiment A AWS result | Kept as **AWS run result pending**; experiments/results/raw/ is empty | experiments/results/raw/ |
| Reject-fix review story | Review records unarchived; marked. Regression test verified | XmlRecordScannerSuite.scala line 106 |
| Saved plan plus human approval for dev-2c8e73b-001 | Unverified; marked. dev-43d14bf-001.yaml cited as an archived example | releases/records/dev-43d14bf-001.yaml |
| V1 self-check 35/7/7/7, 56 rows | Kept as orchestrator-verified; CSV not archived in the repo | orchestrator |
| 200-row queue "has no labels" limit | Corrected. gold-v2-200.jsonl has 200 human-checked labels (sha256 40caf99b…, matches). Real limit: synthetic samples, evaluation split only | phase-05/07-gold-eval-report.md; modules/entity-resolution/gold/README.md |
| "Heavily weighted toward book chapters and dataset entries" | Verified (incollection 44,798, data 30,631) | manifest |

C. Corrections for reports/final-report.md (not edited; 0 broken links, all 7 relative targets exist):
1. Remove "Draft for `reports/final-report.md` …" framing when finalized; keep the date.
2. "The local parser accepted 69,369 records and recorded 30,631 unsupported dataset entries with reasons." → "The subset contains 69,369 record tags the parser reads and 30,631 `data` elements, which are rejected as `unsupported_record_type`. The parser run output itself is not archived." Evidence: datasets/dataset-manifest.yaml.
3. "Hadoop and Spark completed the synthetic `sample-1g` run in about 19 minutes." → "The `sample-1g` Step Functions execution (EMR provisioning, Hadoop, Spark) reached SUCCEEDED at elapsed=1162 s (about 19 minutes); per-step timings were not recorded." Evidence: releases/pipeline-runs/dev-sample-1g-20261130T030108Z-succeeded.md.
4. Loader retry (120 Neptune / 130 DynamoDB; "the retry succeeded") → unverified, not archived. Only loader record is FAILED (written 0, rejected 120 WRITE_FAILED): releases/pipeline-runs/dev-loader-sample-1g-20261130T032554Z-failed.md. The `neptune_s3` TCP 443 rule is verified in releases/records/dev-846afd8-001.yaml.
5. "on clean commit `2c8e73b`" → "at HEAD `2c8e73b` (seq=607, 2026-11-30T18:24:53Z)".
6. Dev deployment row for `dev-2c8e73b-001` → unverified. Latest archived: dev-43d14bf-001, smoke 22 PASS, 2 FAIL (api-running, api-readyz healthy_targets=0), 1 SKIPPED.
7. "The real DBLP slice and compiled jobs reached S3." → unverified; manifest status "PREPARED, NOT APPROVED, NOT RUN".
8. 4.3 GB output → unverified, not archived (52.5 MB input verified).
9. "An earlier readiness check identified the graph dependency as down." → unverified; archived /readyz evidence shows a `runtime` check down (phase-14/10-services-agent-report.md line 30).
10. Saved plan name and SHA-256 for dev-2c8e73b → unverified; no release record.
11. "The repository retains the work orders, test outputs, reviews, and deployment records." → true for phases 01–14 and archived deployments; reject-fix review and dev-2c8e73b-001 records not archived.
12. Cleanup: dev-cleanup-001.json is an earlier cleanup (2026-11-29, 178 resources, 7ef88b7 stack); dev was redeployed after, so current cleanup is still pending.
13. Verified as written: manifest datasets; EMR MainClass removal; first loader timeout; dev in us-east-1; Experiment A cost ceiling 5.00 USD and runtime hypothesis.

D. Task 4: all six Phase 17 docs are missing (sources listed in the original report: architecture, data-lineage, threat-model, service-limits, runbook, demo-script; no live demo evidence exists; `docs/demo-script.md` vs `docs/demo/**` path needs confirmation).

ASSUMPTIONS: reading the main checkout's git-ignored state files read-only is allowed; the orchestrator's V1 CSV check is accepted; "1162 s includes EMR provisioning" rests on execution elapsed time and the Experiment A manifest text.

RISKS: seq=607 evidence only in git-ignored state (orchestrator should archive); README Phase 13 "Cloud scripts … None of these has been run" and "Pending" sections are outdated after Phase 14; the 06-commits.md files and phase-17/ were not created by this agent; the final report omits the session-token exposure noted in the failed loader record.

MANUAL ACTION REQUIRED: archive dev-2c8e73b-001 deploy and smoke records, the loader retry record, DBLP parser/repeatability/local Hadoop outputs, reject-fix review records, seq=607 record, V1 CSV. The human applies the final-report corrections (unowned file).

BLOCKED-ON OWNER: None for this work order. Follow-ups: deploy-engineer, orchestrator, human.

BLOCKED-ON EVIDENCE: None for this work order.

NEXT GATE: Evidence review of README.md and docs/evaluation.md, then the human decision and commit.
