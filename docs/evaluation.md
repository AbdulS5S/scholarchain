# ScholarChain evaluation

November 30, 2026. This report uses the evidence in the repository at commit
`5abfc2c` ("phase-15: archive Experiment A results and dev release records"). The code under
evaluation is commit `2c8e73b56ea80838818d1d411903e2a6b15c2f78`. The latest archived deployment is
`dev-2c8e73b-001` ([release record](../releases/records/dev-2c8e73b-001.yaml),
[deployment report](../releases/deployments/dev-2c8e73b-001.json),
[smoke record](../releases/deployments/dev-2c8e73b-001-smoke.json)). Claims with no record in the
repository are marked **unverified (not archived)**.

## Scope and results

Different parts of the system were evaluated with different inputs:

- Small fixtures, where the expected graph and answer results are easy to check.
- A synthetic AWS sample that ran Hadoop, Spark, and loading into the dev stores.
- A real DBLP slice, run once on AWS as Experiment A. That run **FAILED**: Hadoop completed,
  and Spark was cancelled when the human terminated the cluster (see
  [Experiment A on real DBLP data](#experiment-a-on-real-dblp-data)).

| Evaluation | Observed result | Evidence |
| --- | --- | --- |
| Build and automated tests | `sbt check` passed at HEAD `2c8e73b`: 9 projects, 70 suites, 631 tests passed, 0 failed, 0 skipped. The record is `seq=607`, `2026-11-30T18:24:53Z`, `source=run-sbt-check.sh`. A fresh-clone run is pending. | [Archived seq 607 record](agent-runs/phase-17/02-command-output/sbt-check-seq607.txt), copied by the orchestrator from the main checkout's git-ignored `.claude/state/sbt-check-last` and `.claude/.last-test-run` |
| Entity resolution | On the saved gold-set regression, precision, recall, and F1 were each 1.0000 for researchers and for works. The figures are for the evaluation split and were identical before and after the normalization change. Coverage was 0.4625 for researchers and 0.9600 for works. The gold set has 200 pairs labeled by the human, drawn from the synthetic committed samples. This result holds for that benchmark only. | [Phase 11 entity-resolution report](agent-runs/phase-11/18-repair-09-er-agent-report.md), [saved evaluation output](agent-runs/phase-11/02-command-output/er-eval-after-repair09.txt), [Phase 5 gold evaluation](agent-runs/phase-05/07-gold-eval-report.md) |
| Graph correctness | Known-case tests cover degree, shortest paths, connected components, label-propagation communities, k-core, and bridges. Local tests and the synthetic AWS run support basic functionality. Integrity and provenance rates on real data have not been measured. | [Graph test suite](../tests/src/test/scala/scholarchain/tests/spark/GraphKnownCasesSuite.scala) |
| Retrieval | With the local test embedding model (`local-test/hash-bow@v1-seed20261125`), the smoke run found the expected neighbor in the top three for 8 of 8 queries and ranked it first for 6 of 8 (`hits@3=8/8 top1=6/8 mrr=0.8750`). The smoke tests also checked source-text fetch and hash matching (tampered bytes rejected with `HASH_MISMATCH`). | [Phase 8 retrieval report](agent-runs/phase-08/06-rag-agent-report.md) |
| Answer quality | The local API fixture test produced an evidence-backed answer. The workflow tests exercised the handling of unsupported claims. A live AWS answer and a larger answer-quality evaluation are pending. | [Phase 10 local test log](agent-runs/phase-10/02-command-output/sbt-check-wo00-service.txt), [Phase 9 summary](agent-runs/phase-09/22-phase-summary-final.md) |
| AWS pipeline | `sample-1g` ran on a synthetic input of 4 files and 20 records (12,680 bytes). The Step Functions execution reached SUCCEEDED at `elapsed=1162s`. That time covers the whole execution, including EMR cluster provisioning. The script run record has no per-step timings; an addendum gathered by read-only inspection gives approximate step windows (Hadoop 03:07:31Z to about 03:11:58Z, Spark about 03:12:45Z to about 03:17:46Z). The Spark output has 20 table prefixes. | [Pipeline run record](../releases/pipeline-runs/dev-sample-1g-20261130T030108Z-succeeded.md), [script run record](../releases/pipeline-runs/sample-1g-d5d1c5e7fc91.json), [outputs record](../releases/pipeline-runs/dev-sample-1g-20261130T030108Z-outputs.md) |
| AWS pipeline, real DBLP (Experiment A) | **FAILED / stopped.** Hadoop completed in 522.17 s and read 100,000 records (69,369 accepted, 30,631 rejected as `unsupported_record_type`). Spark was CANCELLED after the human terminated the cluster. The execution FAILED with `PipelineFailed` after 4957.516 s | [RESULTS.md](../experiments/results/derived/exp-a-hadoop-spark-baseline/20261130T222147Z-exp-a-dblp-1-2c8e73b56ea8/RESULTS.md), [pipeline run record](../releases/pipeline-runs/dev-exp-a-dblp-1-20261130T204916Z-failed.md) |
| AWS load | The only archived loader run FAILED. Neptune wrote 0 records and rejected 120 with `WRITE_FAILED`, because the Neptune bulk loader could not reach S3. **Unverified (not archived):** a later retry succeeded and wrote 120 Neptune records and 130 DynamoDB records, with zero rejects. | [Failed loader record](../releases/pipeline-runs/dev-loader-sample-1g-20261130T032554Z-failed.md). No record of the retry exists in the repository |
| AWS API deployment | Latest archived deployment, `dev-2c8e73b-001`: `deploy.sh` exited 0 and the apply succeeded (2 added, 1 changed, 2 destroyed). The api task definition moved from revision 8 to revision 10, with running 1 and desired 1. The smoke run had 23 PASS, 1 FAIL (`api-readyz` with healthy_targets=0), and 1 SKIPPED (the API HTTP query, internal ALB). Outcome `DEPLOYED-SMOKE-FAILED`. Not rolled back. The earlier `dev-43d14bf-001` smoke run had 22 PASS, 2 FAIL (`api-running` with running=0 desired=1, and `api-readyz` with healthy_targets=0), and 1 SKIPPED. | [dev-2c8e73b-001 deployment report](../releases/deployments/dev-2c8e73b-001.json), [dev-2c8e73b-001 smoke record](../releases/deployments/dev-2c8e73b-001-smoke.json), [dev-43d14bf-001 smoke follow-up](../releases/deployments/dev-43d14bf-001-smoke.json) |

## Experiment A on real DBLP data

The input is a 52,528,217-byte XML slice of the dblp monthly release of 2026-11-01 (CC0-1.0).
It contains the first 100,000 top-level elements in document order. The subset SHA-256 is
`05463540fe2b9ed4d8d778c6803bdb47b2dab4cab201a6c8261be08aa956c036`.

- The subset is well-formed and DTD-valid against `dblp-2023-06-28.dtd`.
- The creation command pins the expected hash with `--expect-sha256`.
- The published checksum of the full release archive has not been verified
  (`source_md5_verified: false`).

All of these facts come from the [dataset manifest](../datasets/dataset-manifest.yaml).

| Local measurement | Result | Status |
| --- | --- | --- |
| Element types in the subset | `incollection` 44,798, `data` 30,631, `inproceedings` 19,741, `book` 4,718, `proceedings` 100, `mastersthesis` 6, `article` 3, `phdthesis` 3. The parser reads 69,369 of these record tags; it does not read `data`. | Verified: `subset_types` and `subset_parser_record_tags` in the [dataset manifest](../datasets/dataset-manifest.yaml) |
| Parser check after the reject-handling fix | 100,000 read, 69,369 accepted, 30,631 rejected as `unsupported_record_type` | **Verified on AWS:** the Experiment A Hadoop counters for `hadoop.dblp-extract` record the same three numbers ([`hadoop-counters.tsv`](../experiments/results/derived/exp-a-hadoop-spark-baseline/20261130T222147Z-exp-a-dblp-1-2c8e73b56ea8/hadoop-counters.tsv), read from raw `s3/hadoop/_pipeline.json`). The reason code is defined in `modules/hadoop/src/main/scala/scholarchain/hadoop/Model.scala`. The local parser run output itself is still not archived |
| Repeatability | Two parser checks returned identical counts. A repeat subset build produced the same hash | **Unverified:** the run output is not archived. Experiment A is a single run and says nothing about repeatability |
| Earlier local Hadoop run | The Hadoop jobs finished and repeat outputs matched. The local command exited with a Java heap error in its final output-checksum step | **Unverified:** the run output is not archived |
| Earlier output volume | About 4.3 GB of job output, including about 2.7 million candidate pairs | **Unverified** for the local run: its output is not archived. For comparison only, the AWS Hadoop output was 57 objects and 4,530,998,421 bytes (`hadoop.output_objects` and `hadoop.output_bytes` in [`summary.tsv`](../experiments/results/derived/exp-a-hadoop-spark-baseline/20261130T222147Z-exp-a-dblp-1-2c8e73b56ea8/summary.tsv), summed from raw `s3/hadoop-out-listing.json`), and `hadoop.candidates` recorded `REDUCE_OUT` 2,699,598 ([`hadoop-counters.tsv`](../experiments/results/derived/exp-a-hadoop-spark-baseline/20261130T222147Z-exp-a-dblp-1-2c8e73b56ea8/hadoop-counters.tsv)). Those are a different run on different code, so they do not verify the local figures |

The parser checks were run directly against the parser. The earlier Hadoop runs happened before
the reject-handling fix and ended with a failing exit code. The EMR entry point uses a separate
checksum path. The subset is rebuilt with the
[subset builder](../datasets/scripts/make-dblp-subset.sh). The local Hadoop and parser reports
cited in the draft are not in the repository.

### AWS run `exp-a-dblp-1`: FAILED / stopped

The experiment ran once on AWS, at commit `2c8e73b`, and **failed**. Hadoop completed; Spark did
not finish. Everything in this subsection is read from the generated results note
[`RESULTS.md`](../experiments/results/derived/exp-a-hadoop-spark-baseline/20261130T222147Z-exp-a-dblp-1-2c8e73b56ea8/RESULTS.md)
and its tables, which are derived from the immutable raw results in
[`experiments/results/raw/exp-a-hadoop-spark-baseline/20261130T222147Z-exp-a-dblp-1-2c8e73b56ea8/`](../experiments/results/raw/exp-a-hadoop-spark-baseline/20261130T222147Z-exp-a-dblp-1-2c8e73b56ea8/).
The headline numbers were re-read from the raw files for this document (see the table). A
superseded first collection pass is kept unchanged under
[`20261130T221617Z-exp-a-dblp-1-2c8e73b56ea8/`](../experiments/results/raw/exp-a-hadoop-spark-baseline/20261130T221617Z-exp-a-dblp-1-2c8e73b56ea8/);
`RESULTS.md` says its CloudWatch files are empty because of a time-zone offset in the query
window. The run parameters as executed are in manifest
[revision 2](../experiments/manifests/exp-a-hadoop-spark-baseline-r2-exp-a-dblp-1-collection.yaml)
and the second collection pass in
[revision 3](../experiments/manifests/exp-a-hadoop-spark-baseline-r3-exp-a-dblp-1-collection-pass-2.yaml).
Revision 1 is unchanged and still says `PREPARED, NOT APPROVED, NOT RUN`, because it was the
pre-run manifest.

| Measurement | Result | Evidence (raw file, relative to the raw directory) |
| --- | --- | --- |
| Run command | `run-pipeline.sh dev --run-label exp-a-dblp-1 --input-prefix raw/exp-a-dblp-2026-11-01/ --max-instances 5 --wait-seconds 2700`. Revision 1 planned a 3600 s wait | [Pipeline run record](../releases/pipeline-runs/dev-exp-a-dblp-1-20261130T204916Z-failed.md), revision 2 `deviation_from_revision_1` |
| Input on S3 | 1 object, 52,528,217 bytes; Hadoop recorded the input snapshot `dblp:sha256:05463540…c036`, which is the subset SHA-256 in the dataset manifest | [Wait record](../releases/pipeline-runs/exp-a-dblp-1-2c8e73b56ea8-wait-exceeded.json) `dataset_snapshot`; raw `s3/hadoop/_emr-run.json` `snapshotIds` and `inputFiles` |
| Hadoop step | COMPLETED, 522.17 s (20:55:04.328Z to 21:03:46.498Z) | `emr-list-steps.json` |
| Hadoop input and rejects | `hadoop.dblp-extract`: INPUT 100,000, ACCEPTED 69,369, REJECTED 30,631, all `REJECT_UNSUPPORTED_RECORD_TYPE`. INPUT = ACCEPTED + REJECTED held for all six jobs, and every per-job `_counters.json` agreed with `_pipeline.json` | `s3/hadoop/_pipeline.json`, `s3/hadoop/*/_counters.json`; table [`hadoop-counters.tsv`](../experiments/results/derived/exp-a-hadoop-spark-baseline/20261130T222147Z-exp-a-dblp-1-2c8e73b56ea8/hadoop-counters.tsv) |
| Hadoop output | 57 objects, 4,530,998,421 bytes | `s3/hadoop-out-listing.json`; `summary.tsv` |
| Spark step | CANCELLED ("Cluster terminated"); started 21:08:16.586Z, no end time recorded | `emr-list-steps.json` |
| Spark partial output | 28 objects, 88,406,934 bytes. `_SUCCESS` markers on `nodes`, `work_edges`, `affiliations`, `institutions`, `affiliated_with`. The end-of-job files `_run-manifest.json` and `_stage-metrics.json` are absent | `s3/spark-out-listing.json`; table [`spark-outputs.tsv`](../experiments/results/derived/exp-a-hadoop-spark-baseline/20261130T222147Z-exp-a-dblp-1-2c8e73b56ea8/spark-outputs.tsv) |
| Spark progress | Highest stage ID with a task started on an executor: 52,628. Tasks started 43,703, finished 43,672, 31 in flight at log end. Last executor log line 22:07:57Z | `s3/containers/*/*/stderr.gz`; tables [`spark-executors.tsv`](../experiments/results/derived/exp-a-hadoop-spark-baseline/20261130T222147Z-exp-a-dblp-1-2c8e73b56ea8/spark-executors.tsv), [`spark-progress-per-minute.tsv`](../experiments/results/derived/exp-a-hadoop-spark-baseline/20261130T222147Z-exp-a-dblp-1-2c8e73b56ea8/spark-progress-per-minute.tsv) |
| Spark task failures | 0 task-failure lines in executor logs (Lost task, Exception in task, ERROR Executor, TaskKilled, FetchFailed, OutOfMemoryError) | Executor `stderr.gz` files |
| Spark job IDs and stage names | **Unknown.** The driver log (cluster mode) has no `stderr.gz` or `stdout.gz` in S3, and `spark.eventLog.enabled=false`, so no event log exists | `RESULTS.md`, "Spark (did not finish)" |
| Run script | Exited 1 at 21:34:46Z: wait limit exceeded while the execution was still RUNNING (`elapsed=2710s`, limit 2700 s) | `inputs/exp-a-dblp-1-2c8e73b56ea8.log`; [wait record](../releases/pipeline-runs/exp-a-dblp-1-2c8e73b56ea8-wait-exceeded.json) |
| Cluster end | The human terminated the cluster: TERMINATED, reason `USER_REQUEST` ("Terminated by user request") | `emr-describe-cluster.json` |
| Execution | FAILED, error `PipelineFailed`, 4957.516 s in total, via the TerminateAfterFailure path | `execution.json`, `execution-history.json` |
| Capacity | Maximum 5 instances provisioned (1 primary, 2 core, 2 task), within the approved 5. Revision 1 expected no task fleet; managed scaling created one at 20:59:50Z. No scale-in was observed: every instance ended at termination | `emr-list-instances.json`, `emr-list-instance-fleets.json`, `emr-managed-scaling-policy.json`; table [`capacity-timeline.tsv`](../experiments/results/derived/exp-a-hadoop-spark-baseline/20261130T222147Z-exp-a-dblp-1-2c8e73b56ea8/capacity-timeline.tsv) |
| Estimated EMR compute cost | **1.4812 USD** for 6.1715 instance-hours at 0.240 USD per instance-hour (0.192 EC2 m5.xlarge + 0.048 EMR). The rates are **UNVERIFIED** (not checked against AWS pricing). Excluded: EBS, S3, NAT, Step Functions, CloudWatch. This is an estimate from instance timelines, not a billed amount. EMR reported 80 NormalizedInstanceHours (rounded billing units) | Table [`cost-estimate.tsv`](../experiments/results/derived/exp-a-hadoop-spark-baseline/20261130T222147Z-exp-a-dblp-1-2c8e73b56ea8/cost-estimate.tsv) |

**Hypothesis.** Revision 1 predicted an end-to-end run at minimum capacity with no task
failures, within a 3600 s wait. Because Spark never completed, the hypothesis cannot be evaluated
end to end. For the wait bound it is **refuted**: the execution exceeded both the 2700 s run-script
wait and the 3600 s planned in revision 1.

**Caveats kept from `RESULTS.md`.**

- Single run, no repetition, so there is no variance estimate.
- The record mix is not representative: 30,631 of the 100,000 input records were unsupported
  record types. The slice is the first records of the release, not a random sample of DBLP.
- Spark progress comes from executor logs only. Job IDs, stage names, and per-stage metrics are
  unavailable.
- 17 executor containers logged SIGTERM after finishing their last task. The cause is not
  logged; `RESULTS.md` calls dynamic allocation a possible cause and marks it UNVERIFIED.
- Prices are UNVERIFIED and the cost has the exclusions listed above.
- Node log times are read as UTC; they agree with the EMR API timeline.
- The cause of the long Spark step was not diagnosed
  ([pipeline run record](../releases/pipeline-runs/dev-exp-a-dblp-1-20261130T204916Z-failed.md),
  "Not recorded").

The pipeline run record also holds an earlier orchestrator estimate of "about 1.50 USD (about
6.27 instance-hours)", marked UNVERIFIED; it names the derived figure above as authoritative.

## Agentic workflow and reproducibility

The Hadoop reject fix is meant to show independent review at work. **Its review records are not
archived:** the Phase 15 folder holds only an orchestrator-assembled evidence index, which lists
the missing work orders, agent reports and review findings as a gap
([Phase 15 evidence index](agent-runs/phase-15/00-evidence-index.md), "Gaps" item 3). According
to the unarchived account:

- The first review found a parser crash on a long tag.
- The developer added a test that reproduced the array-bounds exception, fixed the buffer
  handling, and was approved on re-review.
- The clean committed tree then passed `sbt check`.

The repository confirms the regression test:
`modules/hadoop/src/test/scala/scholarchain/hadoop/XmlRecordScannerSuite.scala` contains "a long
foreign name whose child end tag shares its prefix does not overflow pushback".

**Verified:** the `dev-2c8e73b-001` deployment used the saved plan
`dev-2c8e73b56ea8-20261130T174636Z.tfplan` with SHA-256
`6486fcb2b4cd51dba78b44af204a03d73e06d498918ab823e87b0c7754b71ea1`, and the release record holds
the human's approval text naming that plan and checksum
([`releases/records/dev-2c8e73b-001.yaml`](../releases/records/dev-2c8e73b-001.yaml),
`approval_text`, `gate_plan_sha256`). The deployment report keeps the failed API health check
separate from the successful apply and JAR uploads (`outcome: DEPLOYED-SMOKE-FAILED`, with both
JARs confirmed by `head-object`;
[`releases/deployments/dev-2c8e73b-001.json`](../releases/deployments/dev-2c8e73b-001.json)).
Earlier deployments follow the same pattern, for example
[`releases/records/dev-43d14bf-001.yaml`](../releases/records/dev-43d14bf-001.yaml). The
`dev-2c8e73b-001` deploy approval ends "wait for my separate EMR approval"
([`releases/records/dev-2c8e73b-001.yaml`](../releases/records/dev-2c8e73b-001.yaml) line 14).
The separate approval for the Experiment A run is **not archived**. Only the script's intent line
`max_instances=5 approved=5 threshold=10` is recorded
([pipeline run record](../releases/pipeline-runs/dev-exp-a-dblp-1-20261130T204916Z-failed.md)
line 7).

The orchestrator checked the V1 student self-check results against the self-check CSV: 56 rows,
with 35 PASS, 7 FAIL, 7 WARN, and 7 INFO. The CSV is not archived in the repository.

The self-check confirmed the basic project structure, the agent controls, and the test
inventory. Its most actionable findings were:

- missing final documents
- missing phase-to-commit references
- guard coverage that needs manual inspection

Overall acceptance rates, ownership violations, and repair totals have not been counted. To
trace individual decisions, start at the [phase evidence index](agent-runs/README.md). Each phase
folder `agent-runs/phase-NN/` holds its human decision in `human-decision.md`.

## Limits and remaining measurements

- **DBLP slice.** The slice follows file order and is dominated by `incollection` and `data`
  elements (44,798 and 30,631 of 100,000). The accepted count describes parser behavior on this
  slice. It says little about entity-resolution or graph quality in general.
- **Entity resolution.** The 1.0000 figures come from 200 human-labeled pairs drawn from
  synthetic committed samples, scored on the evaluation split only. They do not show performance
  on real data or on a separately verified held-out set. Researcher coverage was 0.4625: 43
  researcher evaluation pairs were left unresolved. Report real-data entity-resolution metrics
  only after their labels, split, confusion matrices, coverage, and per-path metrics are
  archived.
- **Retrieval.** The eight-query retrieval smoke test is a local fixture check. Comparative
  graph-only, vector-only, and fused retrieval metrics, human answer ratings, and live
  claim-support rates have not been measured.
- **Performance.** Experiment A is one stopped run of one configuration. It gives a Hadoop step
  time (522.17 s) and Spark progress up to the termination, but no Spark completion time. It
  observed scale-out by managed scaling and no scale-in. Recovery and load-test percentiles need
  their own recorded observations. The synthetic sample time is not a performance estimate for
  the real slice.
- **Remaining evidence.** A regression test covers the long-tag pushback case. Each of these
  still needs its own evidence: a successful clean-checkout reproduction at the final commit, a
  completed Spark run on the real slice, live API readiness, the loader retry, spend before
  credits, and any live demo. The full list is under [Pending](#pending).

## Evidence from earlier phases

Each phase folder under [`agent-runs/`](agent-runs/README.md) holds the work orders, the agents'
final reports, review findings, recorded command output, and the human's decision. The
`06-commits.md` files list each phase's commits; they were written by the orchestrator in Phase 17
and are untracked in the working tree at the time of writing. Phase 15 has an
orchestrator-assembled evidence index and commit list in
[`agent-runs/phase-15/`](agent-runs/phase-15/), with no work orders, agent reports, reviews, or
human decision. Phase 16 (evaluation) has an orchestrator-assembled PARTIAL evidence index in
[`agent-runs/phase-16/`](agent-runs/phase-16/) ([index](agent-runs/phase-16/00-evidence-index.md)),
with a read-only verification report and no review findings or human decision. The Phase 15 results were archived by commit `5abfc2c` under
[`experiments/results/`](../experiments/results/) and [`releases/`](../releases/). Phase 17
evidence is in [`agent-runs/phase-17/`](agent-runs/phase-17/). Cloud runs from Phase 14 onward
are recorded under [`releases/`](../releases/) rather than in the phase folders.

| Phase | Agent reports | Review findings | Command output | Human decision | Commits |
|---|---|---|---|---|---|
| [01](agent-runs/phase-01/) | [final-report-repair03](agent-runs/phase-01/final-report-repair03.md), [final-report](agent-runs/phase-01/final-report.md) | [code-review-repair03](agent-runs/phase-01/code-review-repair03.md), [code-review](agent-runs/phase-01/code-review.md) | [checks-initial](agent-runs/phase-01/checks-initial/), [checks-repair03](agent-runs/phase-01/checks-repair03/) | [human-decision](agent-runs/phase-01/human-decision.md) | [06-commits](agent-runs/phase-01/06-commits.md) |
| [02](agent-runs/phase-02/) | [01-agent-report](agent-runs/phase-02/01-agent-report.md), [05-repair-01-agent-report](agent-runs/phase-02/05-repair-01-agent-report.md) | [03-review-findings](agent-runs/phase-02/03-review-findings.md), [05-repair-01-review-findings](agent-runs/phase-02/05-repair-01-review-findings.md) | [02-command-output](agent-runs/phase-02/02-command-output/) | [human-decision](agent-runs/phase-02/human-decision.md) | [06-commits](agent-runs/phase-02/06-commits.md) |
| [03](agent-runs/phase-03/) | [01-agent-report](agent-runs/phase-03/01-agent-report.md), [05-repair-01-agent-report](agent-runs/phase-03/05-repair-01-agent-report.md), [05-repair-02-agent-report](agent-runs/phase-03/05-repair-02-agent-report.md), [05-repair-03-agent-report](agent-runs/phase-03/05-repair-03-agent-report.md) | [03-review-findings](agent-runs/phase-03/03-review-findings.md), [05-repair-02-review-findings](agent-runs/phase-03/05-repair-02-review-findings.md), [05-repair-03-review-findings](agent-runs/phase-03/05-repair-03-review-findings.md) | [02-command-output](agent-runs/phase-03/02-command-output/) | [human-decision](agent-runs/phase-03/human-decision.md) | [06-commits](agent-runs/phase-03/06-commits.md) |
| [04](agent-runs/phase-04/) | [01-agent-report](agent-runs/phase-04/01-agent-report.md), [04a-test-engineer-report](agent-runs/phase-04/04a-test-engineer-report.md), [05-repair-01-domain-engineer-report](agent-runs/phase-04/05-repair-01-domain-engineer-report.md), [05-repair-01-hadoop-engineer-report](agent-runs/phase-04/05-repair-01-hadoop-engineer-report.md) | [03-review-findings](agent-runs/phase-04/03-review-findings.md), [05-repair-01-review-findings](agent-runs/phase-04/05-repair-01-review-findings.md) | [02-command-output](agent-runs/phase-04/02-command-output/) | [human-decision](agent-runs/phase-04/human-decision.md) | [06-commits](agent-runs/phase-04/06-commits.md) |
| [05](agent-runs/phase-05/) | [01-agent-report](agent-runs/phase-05/01-agent-report.md), [05-repair-01-dataset-engineer-report](agent-runs/phase-05/05-repair-01-dataset-engineer-report.md), [05-repair-01-domain-engineer-report](agent-runs/phase-05/05-repair-01-domain-engineer-report.md), [05-repair-01-entity-resolution-engineer-report](agent-runs/phase-05/05-repair-01-entity-resolution-engineer-report.md), [05-repair-01-hadoop-engineer-report](agent-runs/phase-05/05-repair-01-hadoop-engineer-report.md), [06-repair-02-entity-resolution-engineer-report](agent-runs/phase-05/06-repair-02-entity-resolution-engineer-report.md), [07-gold-eval-report](agent-runs/phase-05/07-gold-eval-report.md) | [03-review-findings](agent-runs/phase-05/03-review-findings.md), [05-repair-01-review-findings](agent-runs/phase-05/05-repair-01-review-findings.md) | [02-command-output](agent-runs/phase-05/02-command-output/) | [human-decision](agent-runs/phase-05/human-decision.md) | [06-commits](agent-runs/phase-05/06-commits.md) |
| [06](agent-runs/phase-06/) | [01-agent-report](agent-runs/phase-06/01-agent-report.md), [05-repair-01-agent-report](agent-runs/phase-06/05-repair-01-agent-report.md), [05-repair-02-entity-resolution-engineer-report](agent-runs/phase-06/05-repair-02-entity-resolution-engineer-report.md), [05-repair-02-spark-engineer-report](agent-runs/phase-06/05-repair-02-spark-engineer-report.md), [05-repair-03-domain-engineer-report](agent-runs/phase-06/05-repair-03-domain-engineer-report.md), [05-repair-03-spark-engineer-report](agent-runs/phase-06/05-repair-03-spark-engineer-report.md), [05-repair-04-agent-report](agent-runs/phase-06/05-repair-04-agent-report.md) | [03-review-findings](agent-runs/phase-06/03-review-findings.md), [05-repair-03-review-findings](agent-runs/phase-06/05-repair-03-review-findings.md), [05-repair-04-review-findings](agent-runs/phase-06/05-repair-04-review-findings.md) | [02-command-output](agent-runs/phase-06/02-command-output/) | [human-decision](agent-runs/phase-06/human-decision.md) | [06-commits](agent-runs/phase-06/06-commits.md) |
| [07](agent-runs/phase-07/) | [01-agent-report](agent-runs/phase-07/01-agent-report.md), [03-build-agent-report](agent-runs/phase-07/03-build-agent-report.md), [04-storage-agent-report](agent-runs/phase-07/04-storage-agent-report.md), [07-repair-01-agent-report](agent-runs/phase-07/07-repair-01-agent-report.md) | [05-review-findings](agent-runs/phase-07/05-review-findings.md), [08-repair-01-review](agent-runs/phase-07/08-repair-01-review.md) | [02-command-output](agent-runs/phase-07/02-command-output/) | [human-decision](agent-runs/phase-07/human-decision.md) | [06-commits](agent-runs/phase-07/06-commits.md) |
| [08](agent-runs/phase-08/) | [00-storage-agent-report](agent-runs/phase-08/00-storage-agent-report.md), [06-rag-agent-report](agent-runs/phase-08/06-rag-agent-report.md), [10-repair-01-storage-agent-report](agent-runs/phase-08/10-repair-01-storage-agent-report.md), [13-repair-02-rag-agent-report](agent-runs/phase-08/13-repair-02-rag-agent-report.md) | [04-review-storage-findings](agent-runs/phase-08/04-review-storage-findings.md), [08-review-rag-findings](agent-runs/phase-08/08-review-rag-findings.md), [12-re-review-storage-findings](agent-runs/phase-08/12-re-review-storage-findings.md), [15-re-review-rag-findings](agent-runs/phase-08/15-re-review-rag-findings.md) | [02-command-output](agent-runs/phase-08/02-command-output/) | [human-decision](agent-runs/phase-08/human-decision.md) | [06-commits](agent-runs/phase-08/06-commits.md) |
| [09](agent-runs/phase-09/) | [00-storage-agent-report](agent-runs/phase-09/00-storage-agent-report.md), [05-repair-01-storage-agent-report](agent-runs/phase-09/05-repair-01-storage-agent-report.md), [07-rag-agent-report](agent-runs/phase-09/07-rag-agent-report.md), [10-repair-02-rag-agent-report](agent-runs/phase-09/10-repair-02-rag-agent-report.md), [13-repair-03-rag-agent-report](agent-runs/phase-09/13-repair-03-rag-agent-report.md), [16-repair-04-rag-agent-report](agent-runs/phase-09/16-repair-04-rag-agent-report.md), [20-repair-05-rag-agent-report](agent-runs/phase-09/20-repair-05-rag-agent-report.md) | [03-review-storage-findings](agent-runs/phase-09/03-review-storage-findings.md), [06-re-review-storage-findings](agent-runs/phase-09/06-re-review-storage-findings.md), [08-review-rag-findings](agent-runs/phase-09/08-review-rag-findings.md), [11-re-review-rag-findings](agent-runs/phase-09/11-re-review-rag-findings.md), [14-re-review-2-rag-findings](agent-runs/phase-09/14-re-review-2-rag-findings.md), [17-re-review-3-rag-findings](agent-runs/phase-09/17-re-review-3-rag-findings.md), [21-re-review-4-rag-findings](agent-runs/phase-09/21-re-review-4-rag-findings.md) | [02-command-output](agent-runs/phase-09/02-command-output/) | [human-decision](agent-runs/phase-09/human-decision.md) | [06-commits](agent-runs/phase-09/06-commits.md) |
| [10](agent-runs/phase-10/) | [01-service-agent-report](agent-runs/phase-10/01-service-agent-report.md) | None in the folder | [02-command-output](agent-runs/phase-10/02-command-output/) | [human-decision](agent-runs/phase-10/human-decision.md) | [06-commits](agent-runs/phase-10/06-commits.md) |
| [11](agent-runs/phase-11/) | [01-test-agent-report](agent-runs/phase-11/01-test-agent-report.md), [05-repair-01-build-agent-report](agent-runs/phase-11/05-repair-01-build-agent-report.md), [06-repair-02-storage-agent-report](agent-runs/phase-11/06-repair-02-storage-agent-report.md), [07-repair-03-domain-agent-report](agent-runs/phase-11/07-repair-03-domain-agent-report.md), [08-repair-04-rag-agent-report](agent-runs/phase-11/08-repair-04-rag-agent-report.md), [09-repair-05-service-agent-report](agent-runs/phase-11/09-repair-05-service-agent-report.md), [10-repair-06-test-agent-report](agent-runs/phase-11/10-repair-06-test-agent-report.md), [11-repair-07-spark-agent-report](agent-runs/phase-11/11-repair-07-spark-agent-report.md), [17-repair-08-hadoop-agent-report](agent-runs/phase-11/17-repair-08-hadoop-agent-report.md), [18-repair-09-er-agent-report](agent-runs/phase-11/18-repair-09-er-agent-report.md), [19-repair-10-rag-agent-report](agent-runs/phase-11/19-repair-10-rag-agent-report.md), [20-repair-11-service-agent-report](agent-runs/phase-11/20-repair-11-service-agent-report.md), [21-repair-12-test-agent-report](agent-runs/phase-11/21-repair-12-test-agent-report.md), [25-repair-13-er-agent-report](agent-runs/phase-11/25-repair-13-er-agent-report.md), [26-repair-14-test-agent-report](agent-runs/phase-11/26-repair-14-test-agent-report.md) | [04-review-findings](agent-runs/phase-11/04-review-findings.md), [13-re-review-findings](agent-runs/phase-11/13-re-review-findings.md), [16-review-spark-findings](agent-runs/phase-11/16-review-spark-findings.md), [23-final-review-findings](agent-runs/phase-11/23-final-review-findings.md), [27-final-re-review-findings](agent-runs/phase-11/27-final-re-review-findings.md) | [02-command-output](agent-runs/phase-11/02-command-output/) | [human-decision](agent-runs/phase-11/human-decision.md) | [06-commits](agent-runs/phase-11/06-commits.md) |
| [12](agent-runs/phase-12/) | [01-infra-agent-report](agent-runs/phase-12/01-infra-agent-report.md), [05-repair-01-infra-agent-report](agent-runs/phase-12/05-repair-01-infra-agent-report.md), [05-repair-02-build-agent-report](agent-runs/phase-12/05-repair-02-build-agent-report.md), [11-recheck-infra-agent-report](agent-runs/phase-12/11-recheck-infra-agent-report.md) | [04-review-findings](agent-runs/phase-12/04-review-findings.md), [07-rereview-findings](agent-runs/phase-12/07-rereview-findings.md), [13-review-recheck-findings](agent-runs/phase-12/13-review-recheck-findings.md) | [02-command-output](agent-runs/phase-12/02-command-output/) | [human-decision](agent-runs/phase-12/human-decision.md) | [06-commits](agent-runs/phase-12/06-commits.md) |
| [13](agent-runs/phase-13/) | [01-infra-agent-report](agent-runs/phase-13/01-infra-agent-report.md), [10-readme-docs-agent-report](agent-runs/phase-13/10-readme-docs-agent-report.md), [14-readme-clean-checkout-agent-report](agent-runs/phase-13/14-readme-clean-checkout-agent-report.md) | None in the folder | [02-command-output](agent-runs/phase-13/02-command-output/) | [human-decision](agent-runs/phase-13/human-decision.md) | [06-commits](agent-runs/phase-13/06-commits.md) |
| [14](agent-runs/phase-14/) | [01-storage-agent-report](agent-runs/phase-14/01-storage-agent-report.md), [04-hadoop-agent-report](agent-runs/phase-14/04-hadoop-agent-report.md), [07-spark-agent-report](agent-runs/phase-14/07-spark-agent-report.md), [08a-storage-followup-agent-report](agent-runs/phase-14/08a-storage-followup-agent-report.md), [10-services-agent-report](agent-runs/phase-14/10-services-agent-report.md), [13-build-agent-report-unverified](agent-runs/phase-14/13-build-agent-report-unverified.md), [13a-build-agent-report](agent-runs/phase-14/13a-build-agent-report.md), [15-infra-agent-report-blocked](agent-runs/phase-14/15-infra-agent-report-blocked.md), [15a-infra-agent-report](agent-runs/phase-14/15a-infra-agent-report.md), [19-repair-01-infra-agent-report](agent-runs/phase-14/19-repair-01-infra-agent-report.md), [20-build-agent-report](agent-runs/phase-14/20-build-agent-report.md), [21-repair-02-storage-agent-report](agent-runs/phase-14/21-repair-02-storage-agent-report.md), [31-build-agent-report](agent-runs/phase-14/31-build-agent-report.md), [39-infra-agent-report](agent-runs/phase-14/39-infra-agent-report.md), [45-spark213-infra-agent-report](agent-runs/phase-14/45-spark213-infra-agent-report.md) | [18-review-findings](agent-runs/phase-14/18-review-findings.md), [23-rereview-findings](agent-runs/phase-14/23-rereview-findings.md), [35-review-findings](agent-runs/phase-14/35-review-findings.md), [43-review-findings](agent-runs/phase-14/43-review-findings.md), [48-spark213-review-findings](agent-runs/phase-14/48-spark213-review-findings.md) | [02-command-output](agent-runs/phase-14/02-command-output/) | [human-decision](agent-runs/phase-14/human-decision.md) | [06-commits](agent-runs/phase-14/06-commits.md) |
| [15](agent-runs/phase-15/) | None (not archived); see [00-evidence-index](agent-runs/phase-15/00-evidence-index.md) | None (not archived) | None (not archived) | None (no human decision) | [06-commits](agent-runs/phase-15/06-commits.md) |
| [16](agent-runs/phase-16/) | [02-agent-report](agent-runs/phase-16/02-agent-report.md); see [00-evidence-index](agent-runs/phase-16/00-evidence-index.md) (PARTIAL) | None in the folder | None (no new commands run; figures checked against saved evidence) | None (no human decision) | None |

Phase 01 uses its own file names and keeps probe output in
[`agent-runs/phase-01/probes/`](agent-runs/phase-01/probes/). Phases 10 and 13 have no review
findings file in their folders.

## Pending

Consolidated list of everything this evaluation does not yet show. Nothing below may be reported
as a result until its evidence is archived.

1. **Live vector (S3 Vectors) retrieval on AWS: not tested.** The records agree:
   - Phase 8 marked bounded AWS ingestion of at least 10,000 vectors as "PENDING Phase 14"; its
     throughput figure is a local in-memory harness, "Not AWS throughput"
     ([Phase 8 summary](agent-runs/phase-08/16-phase-summary.md) lines 42 and 46).
   - Phase 9 made no AWS calls ("Live AWS work is PENDING until Phase 14",
     [Phase 9 storage work order](agent-runs/phase-09/00-storage-work-order.md) lines 6 to 7).
   - Phase 14 deferred semantic vector loading
     ([decision 02](agent-runs/phase-14/02-orchestrator-decision-parquet.md);
     [Phase 14 summary](agent-runs/phase-14/08-phase-summary.md) line 29), and the services report
     says semantic retrieval and vector loading are not wired
     ([report](agent-runs/phase-14/10-services-agent-report.md) line 154).
   - At HEAD, both live tests in
     [`LiveStorageIntegrationSuite.scala`](../modules/storage/src/test/scala/scholarchain/storage/LiveStorageIntegrationSuite.scala)
     (lines 40 and 176) are tagged `aws` and marked `.pending("Phase 14")`.
   - The only AWS evidence is infrastructure: the smoke run found the vector bucket and five
     indexes with dimension 1024
     ([dev-43d14bf-001 smoke record](../releases/deployments/dev-43d14bf-001-smoke.json); again in
     the [dev-2c8e73b-001 smoke record](../releases/deployments/dev-2c8e73b-001-smoke.json)). No
     vector was written or queried on AWS on record.
2. **AWS API demo: pending.** The latest archived smoke run, for `dev-2c8e73b-001`, had the api
   task running (1 of 1) but 0 healthy targets, and the API HTTP query SKIPPED
   ([smoke record](../releases/deployments/dev-2c8e73b-001-smoke.json)). The cause is
   UNVERIFIED: the smoke record says target-health reasons, task stop reasons, and container logs
   were not read. Not rolled back; `/incident` or `/rollback` (target `dev-846afd8-001`) is a
   pending human decision
   ([pipeline run record](../releases/pipeline-runs/dev-exp-a-dblp-1-20261130T204916Z-failed.md),
   "Release context"). See [demo script](demo-script.md), Part B.
3. **Spark completion on the real DBLP slice: not achieved.** Experiment A's Spark step was
   CANCELLED after the human terminated the cluster, with no end-of-job files, no job IDs, and no
   event log ([RESULTS.md](../experiments/results/derived/exp-a-hadoop-spark-baseline/20261130T222147Z-exp-a-dblp-1-2c8e73b56ea8/RESULTS.md)).
   Graph integrity, analytics, and provenance rates on real data, a Spark completion time, and
   the cause of the long Spark step are all still unmeasured. A further run needs its own human
   approval.
4. **Claims without a repository record (from WO-17-01,
   [report](agent-runs/phase-17/01-agent-report.md)), re-checked against commit `5abfc2c`:**
   - **Now verified:** the `dev-2c8e73b-001` deployment, its saved plan name and SHA-256, its
     human approval, and its smoke result (23 PASS of 24 checks run, 1 SKIPPED; api revision 10;
     one running task; 0 healthy targets):
     [release record](../releases/records/dev-2c8e73b-001.yaml),
     [deployment report](../releases/deployments/dev-2c8e73b-001.json),
     [smoke record](../releases/deployments/dev-2c8e73b-001-smoke.json).
   - **Now verified:** the real DBLP slice and the compiled jobs reached S3 (input snapshot of
     1 object and 52,528,217 bytes in the
     [wait record](../releases/pipeline-runs/exp-a-dblp-1-2c8e73b56ea8-wait-exceeded.json); both
     JARs confirmed by `head-object` in the
     [deployment report](../releases/deployments/dev-2c8e73b-001.json); Hadoop read 100,000
     records from that input in Experiment A).
   - **Now verified on AWS:** 100,000 read, 69,369 accepted, 30,631 rejected as
     `unsupported_record_type`, by the Experiment A Hadoop counters
     ([`hadoop-counters.tsv`](../experiments/results/derived/exp-a-hadoop-spark-baseline/20261130T222147Z-exp-a-dblp-1-2c8e73b56ea8/hadoop-counters.tsv)).
     The local parser run output and its repeatability remain unverified.
   - **Still unverified:** the loader retry (120 Neptune and 130 DynamoDB records, zero
     rejects); no record of it is in `releases/pipeline-runs/`.
   - **Still unverified:** the repeat subset build giving the same hash.
   - **Still unverified:** the earlier local Hadoop run, its Java heap error, and its output
     volume (about 4.3 GB, about 2.7 million candidate pairs). The AWS run's own figures are in
     [Experiment A](#experiment-a-on-real-dblp-data); they come from a different run.
   - **Still unverified:** the review records of the Hadoop reject fix.
   - **Still unverified:** the human's separate EMR approval for the Experiment A run. The
     `dev-2c8e73b-001` deploy approval ends "wait for my separate EMR approval"
     ([release record](../releases/records/dev-2c8e73b-001.yaml) line 14), but that separate
     approval is not archived; only the script intent line `max_instances=5 approved=5
     threshold=10` is recorded
     ([pipeline run record](../releases/pipeline-runs/dev-exp-a-dblp-1-20261130T204916Z-failed.md)
     line 7).
   - **Still unverified:** the V1 self-check CSV (56 rows: 35 PASS, 7 FAIL, 7 WARN, 7 INFO).
   - **Still unverified:** the statement that a readiness check showed the graph dependency down
     (the archived `/readyz` evidence shows a `runtime` check down,
     [Phase 14 services report](agent-runs/phase-14/10-services-agent-report.md) line 30). The
     `dev-2c8e73b-001` smoke record does not show readiness check details.
5. **Fresh-clone `sbt check` at the final commit: pending.** The last fresh-clone run is Phase 13
   at `2b58c79` ([README](../README.md#recorded-phase-13-results)). The seq 607 result at
   `2c8e73b` was recorded in the main checkout, not a fresh clone.
6. **Cumulative spend: not recorded.** No billing or Cost Explorer output is archived.
   Experiment A has a derived EMR compute estimate of 1.4812 USD with UNVERIFIED rates and listed
   exclusions; it is not a billed amount. The dev budget of 20 USD is an alert threshold
   ([service limits](service-limits.md)).
7. **Cleanup of the current dev stack: pending.** `dev-cleanup-001` destroyed an earlier stack on
   2026-11-29 ([record](../releases/records/dev-cleanup-001.yaml)); dev was redeployed afterwards.
   No cleanup record exists after the latest deployment, `dev-2c8e73b-001`. The Experiment A EMR
   cluster was terminated ([RESULTS.md](../experiments/results/derived/exp-a-hadoop-spark-baseline/20261130T222147Z-exp-a-dblp-1-2c8e73b56ea8/RESULTS.md)).
8. **CloudWatch log remediation: pending human decision.** The loader log stream contains the
   task role's temporary session token; whether to rotate or revoke the session and whether to
   delete or restrict the stream is the human's decision
   ([failed loader record](../releases/pipeline-runs/dev-loader-sample-1g-20261130T032554Z-failed.md);
   [threat model](threat-model.md)).
9. **Successful load on AWS:** no archived loader run succeeded (item 4 covers the reported
   retry). No load of the Experiment A output was attempted
   ([pipeline run record](../releases/pipeline-runs/dev-exp-a-dblp-1-20261130T204916Z-failed.md),
   "No retry, no second run, no loader").
10. **Output checksums for a cloud run:** not collected for `sample-1g`
    ([record](../releases/pipeline-runs/dev-sample-1g-20261130T030108Z-succeeded.md)) or for
    Experiment A. Hadoop counters and reject counts are now collected for Experiment A (see
    above); `sample-1g` still has none. Hadoop failed-task counts are not in the collected
    counters ([RESULTS.md](../experiments/results/derived/exp-a-hadoop-spark-baseline/20261130T222147Z-exp-a-dblp-1-2c8e73b56ea8/RESULTS.md), "Failures").
