# ScholarChain data lineage

Written 2026-11-30 for commit `2c8e73b`. This document traces data from source datasets to
Graph-RAG answers and names the contract that each hop follows. Every claim cites a file.

## Flow

```mermaid
graph LR
  ds[datasets manifest and samples] --> h[Hadoop stages]
  h --> rej[rejects/ with reason codes]
  h --> er[entity resolution: MatchDecision]
  er --> sp[Spark graph and metrics]
  sp --> ld[loader: Neptune, DynamoDB, S3 evidence copies]
  ld --> rag[rag: evidence bundles and verified claims]
```

Full diagram source: [`diagrams/pipeline.mmd`](diagrams/pipeline.mmd).

## 1. Source datasets

- The dataset manifest is [`datasets/dataset-manifest.yaml`](../datasets/dataset-manifest.yaml).
  It lists DBLP, Crossref, OpenAlex, and ORCID, with license records under
  [`datasets/licenses/`](../datasets/licenses/) and committed samples under
  [`datasets/samples/`](../datasets/samples/).
- The real DBLP slice prepared for Experiment A is a 52,528,217-byte XML file with the first
  100,000 top-level elements of the 2026-11-01 release (CC0-1.0). It is rebuilt with
  [`datasets/scripts/make-dblp-subset.sh`](../datasets/scripts/make-dblp-subset.sh). These facts
  are in the dataset manifest.
- The committed DBLP sample is synthetic (9 records), not real DBLP data
  ([Experiment A manifest](../experiments/manifests/exp-a-hadoop-spark-baseline.yaml) line 45).

## 2. Provenance fields

Every transformed record carries a `Provenance` value, defined in
[`Records.scala`](../modules/core/src/main/scala/scholarchain/core/Records.scala) lines 13 to 19:

| Field | Meaning |
|---|---|
| `sourceDatasetId` | Source dataset identifier |
| `sourceRecordId` | Record identifier inside that dataset |
| `stage` | Transformation stage name (for example `hadoop.dblp-extract`) |
| `stageVersion` | Version of that stage |
| `runId` | Run identifier (`RunId`) |

## 3. Run identifiers

`RunId` is defined in [`Ids.scala`](../modules/core/src/main/scala/scholarchain/core/Ids.scala)
lines 277 to 291. It is timestamp-independent: `run:sc:v1:<digest>` over the pipeline version,
config hash, seed, and the sorted, de-duplicated input snapshot IDs of a `RunManifest`
([`Records.scala`](../modules/core/src/main/scala/scholarchain/core/Records.scala) lines 33 to 41).
The same input and configuration therefore give the same run ID.

Recorded example: the dev run `sample-1g` produced Spark runId
`run:sc:v1:58310ce7e4e5fc8451df93c7172d2896`, the same runId as the local MinIO verification of
the same input ([outputs record](../releases/pipeline-runs/dev-sample-1g-20261130T030108Z-outputs.md)).
The loader checked that runId before loading (`expectedRunId = runId`,
[failed loader record](../releases/pipeline-runs/dev-loader-sample-1g-20261130T032554Z-failed.md) line 13).

## 4. Hadoop stages and rejects

Stages and versions are in [`Model.scala`](../modules/hadoop/src/main/scala/scholarchain/hadoop/Model.scala)
lines 21 to 29: `hadoop.dblp-extract` v1, `hadoop.external-normalize` v1, `hadoop.identifiers` v1,
`hadoop.teams` v1, `hadoop.blocking` v2, `hadoop.candidates` v2, `hadoop.graph-export` v1. The
output layout is `<outRoot>/run=<runId digest>/snapshot=<label>/<stage>-v<version>/...`
([`Pipeline.scala`](../modules/hadoop/src/main/scala/scholarchain/hadoop/Pipeline.scala) line 50).

Rejected input is never dropped. It is written as `RejectRecordV1` (format `hadoop-reject-v1`)
with a reason code, detail, source IDs, an excerpt, and provenance
([`StageRecords.scala`](../modules/core/src/main/scala/scholarchain/core/StageRecords.scala) lines 9 to 24).
Reason codes ([`Model.scala`](../modules/hadoop/src/main/scala/scholarchain/hadoop/Model.scala) lines 65 to 80):

`malformed_xml`, `malformed_json`, `unknown_xml_entity`, `unsupported_record_type`,
`missing_key`, `missing_title`, `missing_author_name`, `schema_failure`, `invalid_identifier`,
`conflicting_duplicate_key`, `missing_work`, `duplicate_author_position`, `block_overflow`,
`truncated_record`.

## 5. Entity resolution

Every match is a `MatchDecision` with features, score, threshold, policy version, outcome, and
provenance ([`Records.scala`](../modules/core/src/main/scala/scholarchain/core/Records.scala)
lines 152 to 163), so each merge can be explained and reversed. The policy version deployed by
default is `er-policy-v1` ([`variables.tf`](../infra/terraform/stack/variables.tf) line 314).
Gold sets are under [`modules/entity-resolution/gold/`](../modules/entity-resolution/gold/).

## 6. Spark graph

Spark writes `graph/spark/v1/run=<label>/` with 20 table prefixes, load manifests,
`_run-manifest.json`, and `_stage-metrics.json` for `sample-1g`
([outputs record](../releases/pipeline-runs/dev-sample-1g-20261130T030108Z-outputs.md)).

## 7. Load

The loader reads the Spark output and the runId, and writes Neptune, DynamoDB, and S3 evidence
copies ([`infra/scripts/README.md`](../infra/scripts/README.md), "After a pipeline run"). Records
it cannot write are reported, not dropped:

| Code | Where |
|---|---|
| `WRITE_FAILED` | [`Loads.scala`](../modules/storage/src/main/scala/scholarchain/storage/Loads.scala) line 100, [`SparkLoad.scala`](../modules/storage/src/main/scala/scholarchain/storage/SparkLoad.scala) line 566, [`S3VectorsStore.scala`](../modules/storage/src/main/scala/scholarchain/storage/aws/S3VectorsStore.scala) line 43 |
| `OBJECT_TOO_LARGE` | [`SparkRunLoad.scala`](../modules/storage/src/main/scala/scholarchain/storage/SparkRunLoad.scala) line 88, [`Storage.scala`](../modules/storage/src/main/scala/scholarchain/storage/Storage.scala) line 141 |
| `HASH_MISMATCH` | [`Embedding.scala`](../modules/storage/src/main/scala/scholarchain/storage/Embedding.scala) line 235 (source text whose hash does not match) |

Recorded example: the only archived loader run wrote four evidence-copy tables to S3, then
rejected all 120 Neptune input rows as `WRITE_FAILED` because the bulk loader could not reach S3
([failed loader record](../releases/pipeline-runs/dev-loader-sample-1g-20261130T032554Z-failed.md)).

## 8. Answers

Graph-RAG answers cite evidence: `EvidenceItem`, `EvidencePath`, `EvidenceBundle`, and
`AnswerClaim` are core records
([`Records.scala`](../modules/core/src/main/scala/scholarchain/core/Records.scala) lines 185 to 241),
with `EvidenceId` in [`Ids.scala`](../modules/core/src/main/scala/scholarchain/core/Ids.scala).
Claim checking is in
[`Verification.scala`](../modules/rag/src/main/scala/scholarchain/rag/workflow/Verification.scala).

## Pending / not yet verified

- **Hadoop output checksums for a cloud run.** Not collected for `sample-1g`
  ([succeeded record](../releases/pipeline-runs/dev-sample-1g-20261130T030108Z-succeeded.md)) or
  for Experiment A. Counters and reject counts were collected for Experiment A (below), not for
  `sample-1g`.
- **Real DBLP lineage on AWS: Hadoop verified, Spark incomplete.** In Experiment A, Hadoop
  recorded the input snapshot `dblp:sha256:` plus the subset SHA-256 from the dataset manifest,
  read 100,000 records, accepted 69,369, and rejected 30,631 with reason
  `REJECT_UNSUPPORTED_RECORD_TYPE`; INPUT = ACCEPTED + REJECTED held for all six Hadoop jobs
  ([`hadoop-counters.tsv`](../experiments/results/derived/exp-a-hadoop-spark-baseline/20261130T222147Z-exp-a-dblp-1-2c8e73b56ea8/hadoop-counters.tsv);
  raw `s3/hadoop/_emr-run.json` and `s3/hadoop/_pipeline.json` under
  [`experiments/results/raw/exp-a-hadoop-spark-baseline/`](../experiments/results/raw/exp-a-hadoop-spark-baseline/)).
  Spark was cancelled before writing its `_run-manifest.json`, so the Spark-side lineage on real
  data is not recorded
  ([`RESULTS.md`](../experiments/results/derived/exp-a-hadoop-spark-baseline/20261130T222147Z-exp-a-dblp-1-2c8e73b56ea8/RESULTS.md)).
- **Local DBLP parser run.** The type split (69,369 parsed record tags, 30,631 `data` elements)
  is in the dataset manifest and matches the AWS Hadoop counters above, but the local parser run
  output is not archived ([evaluation](evaluation.md)).
- **A successful load.** No archived loader run succeeded. A later retry is reported but not
  archived ([evaluation](evaluation.md)).
- **Vector lineage.** Semantic vectors are not loaded on AWS
  ([decision 02](agent-runs/phase-14/02-orchestrator-decision-parquet.md)).
