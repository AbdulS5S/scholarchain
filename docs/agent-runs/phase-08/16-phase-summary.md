# Phase 8 summary — embedding and S3 Vectors ingestion path (code and local tests)

Assembled by: orchestrator, 2026-11-25. Base: HEAD `4ae68ec` (uncommitted working tree).
Scope per human instruction: Phase 8 code, local tests, and required review. **Live AWS ingestion is PENDING
until Phase 14.** No AWS calls were made in this phase.

## Records in this folder

| File | Content |
|---|---|
| `prompt.md` | Verbatim human prompt |
| `00-storage-work-order.md` / `00-storage-agent-report.md` | storage-engineer work order 00 and report |
| `01-rag-work-order.md` / `06-rag-agent-report.md` | rag-engineer work order 01 (with addendum) and report |
| `03-review-storage-work-order.md` / `04-review-storage-findings.md` | Storage review: CHANGES-REQUESTED (1 MAJOR) |
| `05-repair-01-storage-work-order.md` / `10-repair-01-storage-agent-report.md` | Storage repair 01 |
| `07-review-rag-work-order.md` / `08-review-rag-findings.md` | Rag review: APPROVE (MINOR follow-ups) |
| `09-repair-02-rag-work-order.md` / `13-repair-02-rag-agent-report.md` | Rag repair 02 |
| `11-re-review-storage-work-order.md` / `12-re-review-storage-findings.md` | Storage re-review: APPROVE |
| `14-re-review-rag-work-order.md` / `15-re-review-rag-findings.md` | Rag re-review: APPROVE |
| `02-command-output/sbt-check-*.txt` | Full `sbt check` logs and state lines for each run |

(File numbering follows dispatch order in this phase rather than the README's template; nothing is renumbered.)

## Final `sbt check` (combined tree)

`02-command-output/sbt-check-repair02-rag.txt`:
`exit=0 status=PASSED seq=359 time=2026-11-25T21:04:49Z head=4ae68ec source=run-sbt-check.sh`;
`markTestRun: wrote .../.claude/.last-test-run (suites=41, passed=342)`; storage 52/52, rag 31/31;
"Module graph matches CLAUDE.md (10 projects)". `.claude/state/seq` = 359 when this summary was written, so no
recorded source change after that check.

## Gate status

| Gate item | Status | Evidence |
|---|---|---|
| Same vector key cannot silently refer to different text | MET (local) | `KEY_REBIND` in `VectorKeyRegistry`; keys derived from text hash (rag); reviews 04, 12 |
| Embedding model version is stored | MET (local) | metadata `modelVersion`, registry, manifest; rag enforces at query and per hit; reviews 04, 08, 15 |
| Source/profile text fetchable from vector result via S3 pointer | MET (local) | `SemanticText.fetch/fetchAll` with key + SHA-256 verify; rag smoke tests fetch every hit |
| Retrieval smoke tests pass | MET (local, lexical test embedder) | `smoke-summary hits@3=8/8 top1=6/8 mrr=0.8750` |
| Exact counts, shortest paths, components, bridge metrics only from graph/metric stores | MET (by type) | private-constructor `GraphFact` from GraphStore/MetricStore only; context marks similarity as context only |
| Cost and object counts reported | PARTIAL | Formula + object count in `00-storage-agent-report.md`; all prices and S3 Vectors limits UNVERIFIED |
| Bounded AWS ingestion ≥ 10,000 vectors | PENDING Phase 14 | `LiveStorageIntegrationSuite` harness written, `aws`-tagged, `.pending` |

## Requested report items

- **Throughput:** local in-memory harness only: `local-harness vectors=10000 batches=100 seconds=3.445 vectorsPerSecond=2903 objects=10002` (seq 355). Not AWS throughput. AWS: PENDING Phase 14.
- **Rejected records:** local harness 0 of 10,000; smoke ingestion 0 of 20. Rejections persisted under content-addressed keys with reason codes.
- **Duplicate handling:** in-input duplicates → `DUPLICATE_KEY`; rerun under a new run id skipped 10,000/10,000 as unchanged; rebind → `KEY_REBIND`; model bump → re-embed with `previousModelVersion`.
- **Query latency samples:** PENDING Phase 14 (none measured; in-memory latency is not meaningful).
- **Index counts:** five indexes defined (`researcher-profile-v1`, `collaboration-community-v1`, `paper-abstract-v1`, `collaboration-path-v1`, `topic-institution-summary-v1`); live counts PENDING Phase 14.
- **Metadata schema:** schemaVersion 2, table in `00-storage-agent-report.md`.
- **Embedding model version:** production intended `amazon.titan-embed-text-v2:0@dim1024-norm` (UNVERIFIED); test `local-test/hash-bow@v1-seed20261125`.

## Open items routed for later (not done in Phase 8)

1. **infra-engineer:** declare `nonFilterableMetadataKeys = ["s3Ref","textSha256","sourceRefs","vectorKey"]` on all five indexes; IAM `s3vectors:PutVectors`/`GetVectors` (ingestion), `QueryVectors`/`GetVectors` (runtime).
2. **storage-engineer (Phase 14 follow-up):** registry↔index reconciliation pass (review F5); CLAIM_LOST recovery for concurrent different-model runs (re-review 12, finding 1).
3. **rag-engineer (optional NITs):** assert filter content in the filter-ignoring test; add `version=` to the GRAPH_FACTS header; smoke coverage for `paper-abstract-v1` and `collaboration-path-v1`.
4. **Verification with docs access:** S3 Vectors limits, S3 Vectors/DynamoDB/S3 pricing, Bedrock Titan V2 model id and dimension.
5. **service-engineer:** wire `EmbeddingModelRegistry.production` and `SemanticRetriever` in services.

## Human decision

Not recorded. The human writes `human-decision.md` and commits.
