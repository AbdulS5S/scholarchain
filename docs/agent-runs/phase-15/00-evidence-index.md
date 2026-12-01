# Phase 15 evidence index: Experiment A run and dev release dev-2c8e73b-001

Assembled by the orchestrator on 2026-11-30 during Phase 17 from records committed by the human in
`5abfc2c`. Nothing here is a human decision. The Phase 15 human decision goes in
`human-decision.md`, which only the human writes; it does not exist yet.

The Phase 15 work orders, agent reports and review findings were produced in another session and
are not archived in this folder. The records below are the committed artifacts of that work.
Account IDs, ARNs and instance IDs are deliberately not copied here; see the linked files.

## Human approvals on record (quoted from committed files, not restated)

| What | Recorded approval | Source |
|---|---|---|
| Deploy dev release `dev-2c8e73b-001` | `approval_source: human, own message in the orchestrator conversation, routed via /deploy dev dev-2c8e73b-001`; `approval_text: I approve deploying dev release dev-2c8e73b-001 from commit 2c8e73b56ea80838818d1d411903e2a6b15c2f78 using plan dev-2c8e73b56ea8-20261130T174636Z.tfplan, SHA-256 6486fcb2b4cd51dba78b44af204a03d73e06d498918ab823e87b0c7754b71ea1. Keep the release and deployment reports under /tmp/scholarchain-release/. If the API rollout fails, record it and stop. Confirm whether both JARs reached S3 and wait for my separate EMR approval.` | [`releases/records/dev-2c8e73b-001.yaml`](../../../releases/records/dev-2c8e73b-001.yaml) lines 13-14 |
| Experiment A bounded pipeline run `exp-a-dblp-1` | Only the script's intent line is recorded: `max_instances=5 approved=5 threshold=10 wait_seconds=2700`. **No human approval text for the run is archived.** The deploy approval above ends "wait for my separate EMR approval", so a separate EMR approval was given but is not in the repository, and manifest revision 1 still reads "PREPARED, NOT APPROVED, NOT RUN". | [`releases/pipeline-runs/dev-exp-a-dblp-1-20261130T204916Z-failed.md`](../../../releases/pipeline-runs/dev-exp-a-dblp-1-20261130T204916Z-failed.md) line 7; [`experiments/manifests/exp-a-hadoop-spark-baseline.yaml`](../../../experiments/manifests/exp-a-hadoop-spark-baseline.yaml) line 3 |
| Filing the run, deploy and smoke records | Run record line 3: filed by deploy-engineer "on the human's instruction (\"file the run, deploy, and smoke-test records\")" | [run record](../../../releases/pipeline-runs/dev-exp-a-dblp-1-20261130T204916Z-failed.md) |
| Cluster termination | EMR state reason `USER_REQUEST` "Terminated by user request" | [`experiments/results/derived/exp-a-hadoop-spark-baseline/20261130T222147Z-exp-a-dblp-1-2c8e73b56ea8/RESULTS.md`](../../../experiments/results/derived/exp-a-hadoop-spark-baseline/20261130T222147Z-exp-a-dblp-1-2c8e73b56ea8/RESULTS.md) "What happened" item 2 |

## Records

| Record | Path |
|---|---|
| Release record (plan, SHA-256, approval) | [`releases/records/dev-2c8e73b-001.yaml`](../../../releases/records/dev-2c8e73b-001.yaml) |
| Deployment report (outcome DEPLOYED-SMOKE-FAILED) | [`releases/deployments/dev-2c8e73b-001.json`](../../../releases/deployments/dev-2c8e73b-001.json) |
| Smoke test (23 PASS, 1 FAIL api-readyz healthy_targets=0, 1 SKIPPED) | [`releases/deployments/dev-2c8e73b-001-smoke.json`](../../../releases/deployments/dev-2c8e73b-001-smoke.json) |
| Pipeline run record (FAILED) and verbatim log | [`.md`](../../../releases/pipeline-runs/dev-exp-a-dblp-1-20261130T204916Z-failed.md), [`.log`](../../../releases/pipeline-runs/dev-exp-a-dblp-1-20261130T204916Z-failed.log) |
| Wait-exceeded script record | [`releases/pipeline-runs/exp-a-dblp-1-2c8e73b56ea8-wait-exceeded.json`](../../../releases/pipeline-runs/exp-a-dblp-1-2c8e73b56ea8-wait-exceeded.json) |
| Experiment manifests (revisions 1, 2, 3) | [`experiments/manifests/`](../../../experiments/manifests/) |
| Raw results (immutable; first pass superseded, kept) | [`experiments/results/raw/exp-a-hadoop-spark-baseline/`](../../../experiments/results/raw/exp-a-hadoop-spark-baseline/) |
| Derived results note and tables | [`RESULTS.md`](../../../experiments/results/derived/exp-a-hadoop-spark-baseline/20261130T222147Z-exp-a-dblp-1-2c8e73b56ea8/RESULTS.md), [`DERIVATION.txt`](../../../experiments/results/derived/exp-a-hadoop-spark-baseline/20261130T222147Z-exp-a-dblp-1-2c8e73b56ea8/DERIVATION.txt) |

## Outcome (from RESULTS.md)

Execution FAILED (`PipelineFailed`, 4957.516 s). Hadoop COMPLETED in 522.17 s (100,000 input;
69,369 accepted; 30,631 rejected as `unsupported_record_type`). Spark CANCELLED after the cluster
was terminated by user request. Estimated EMR compute cost 1.4812 USD with UNVERIFIED rates.

## Gaps

1. No `human-decision.md` for Phase 15 (human only).
2. No archived human approval text for the Experiment A run.
3. Work orders, agent reports and code-review findings for Phase 15 are not in this folder.
4. Phase 16 has no evidence folder.
