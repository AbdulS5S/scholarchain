# Phase 7 review findings — code-reviewer (filed by orchestrator, verbatim summary)

Date: 2026-11-25. Diff: uncommitted vs HEAD a3d400d (project/Versions.scala, project/Dependencies.scala, modules/storage/**).

VERDICT: REQUEST CHANGES. Gate items 2 (Neptune IDs match Spark) and 3 (COAUTHORED_WITH traceable to work evidence) fail; item "DynamoDB keys support stated access patterns" unverifiable.

MAJOR
- M1 Loads.scala:196 — coauthor edge `~id` is a storage-derived `GraphEdgeId` (gedge:), not Spark's `edgeId` (CoauthorEdgeId, CollaborationJob.scala:761; cited by Analytics.scala:35,272,291). It hashes evidence IDs, so changed sources create duplicate edges; `coauthorsOf` (Storage.scala:215-220) has no window/policy/run filter.
- M2 Loads.scala:162-174 — evidence ID recipe (refId = coauthorEdgeId, content = "<ds>/<rec>") is decided in storage, not core (invariant 1).
- M3 Storage.scala:142-149 — `supportingWorkIds` not required/validated, `jointPublicationCount` not checked against it; evidence IDs not resolvable to source records; non-coauthor edges get no endpoint checks.
- M4 No AWS `GraphLoader`; NeptuneCsv + NeptuneBulkLoader bypass validation and dangling checks. SparkGraphRows maps only `nodes` and `coauthor_edges` (not authored, work_edges, institutions, affiliated_with).
- M5 S3VectorsStore.scala:80,86-97 — only `$eq`/`$and`; all metadata stored as strings, so no year range; filter fields (year, source, topic, institution, community, documentType) not defined.
- M6 Storage.scala:281-306 — access patterns not stated; no query-by-partition-key; `#` not rejected inside key components.

MINOR
- m1 LiveStorageIntegrationSuite.scala:38,54-81 — one Try per service, not per key; failure log omits the it-<uuid> namespace.
- m2 DynamoKeyValueStore.scala:59-66 — lost-response retry reports ConditionalCheckFailed for a write that succeeded; Neptune.scala:117-118 retried startLoaderJob can duplicate a job.
- m3 Neptune.scala:46-50 — read-only enforced only client-side; no read-only runtime IAM role in Terraform follow-ups (infra-engineer).
- m4 Loads.scala:107 — graph file checkpoint fingerprints the name, not content.
- m5 Storage.scala:347-364 — no metadata key allowlist.
- m6 AWS SDK transitive to rag/services/tests; invariant 4 by review only.
- m7 All service limits UNVERIFIED.

NIT: unused `secretsmanager` (Dependencies.scala:34); upickle used transitively; `NeptuneCsv.esc` misses `\r`; numeric node props typed String; `AwsCall.retryable` retries credential failures.

VERIFIED OK: ownership of all changed paths; ledger field ownership (`awsSdk` new entry, no literals); DAG unchanged; no credentials, no resource creation, no prod deletes; error text is class/status/code only; S3 no-overwrite; conditional DynamoDB; WRITE_FAILED records; duplicate keys rejected; bounded polling; checkpoint mismatch halts; AWS tests tagged, pending, gated, bounded, `scholarchain-it-` scoped; vector metadata length guard.

UNVERIFIED by reviewer: `.claude/.last-test-run` contents; AWS SDK 2.59.9 latest status; Gremlin-CSV `(single)` openCypher compatibility.
