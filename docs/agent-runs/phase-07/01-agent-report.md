# Phase 7 agent report — storage-engineer (verbatim final report, filed by orchestrator)

Date: 2026-11-25. Code review: NOT YET RUN.

STATUS: FAILED (storage tests pass; `sbt check` FAILED on 15 sparkAnalytics tests, all `java.lang.UnsupportedOperationException: getSubject is not supported` on default JDK 24.0.2).

FILES CREATED:
- modules/storage/src/main/scala/scholarchain/storage/Storage.scala
- modules/storage/src/test/scala/scholarchain/storage/StorageContractSuite.scala
- modules/storage/src/test/scala/scholarchain/storage/LiveStorageIntegrationSuite.scala

COMMANDS / RESULTS:
- `.claude/hooks/run-sbt-check.sh` (default PATH) → BLOCKED: sbt not on PATH.
- `PATH=/Users/abdulswork/Downloads/sbt/bin:$PATH sbt -batch "storage/scalafmtAll" "storage/test"` → `Passed: Total 7, Failed 0, Errors 0, Passed 7, Ignored 1` (ignored = pending live suite).
- `PATH=/Users/abdulswork/Downloads/sbt/bin:$PATH .claude/hooks/run-sbt-check.sh` → `exit=1 status=FAILED seq=284 time=2026-11-25T18:13:55Z head=a3d400d source=run-sbt-check.sh`
  - `[error] Failed: Total 15, Failed 15, Errors 0, Passed 0` in GraphAlgorithmsSuite, CollaborationPipelineSuite, AnalyticsSuite, CollaborationJobSuite; `(sparkAnalytics / Test / test) sbt.TestsFailedException`.
  - Other projects passed: 12, 7 (+1 ignored), 68, 70, 57 (6 skipped), 33.

DESIGN (as reported; all service limits UNVERIFIED — mcp__aws-docs not consulted):
- S3 `ObjectStore`: zones raw, curated, graph, semantic-context, reports, logs. Keys `<zone>/<dataset>/v<schemaVersion>/run=<runHash>/<name>`, segments `[a-z0-9][a-z0-9._-]*`. Run manifests `reports/runs/<runHash>.json` (core `RecordedRunManifest`, upickle JSON). `ObjectMeta(key, contentSha256, runId, sourceRefs)`. `putIfAbsent`: same content → Unchanged, different → Conflict, hash mismatch refused.
- Neptune: nodes Researcher, Work, Venue, Institution, Topic, validated against core ID types. Edges AUTHORED, COAUTHORED_WITH, PUBLISHED_IN, AFFILIATED_WITH, HAS_TOPIC, RESOLVES_TO, DERIVED_FROM, SUPPORTED_BY; `~id` = core `GraphEdgeId`. COAUTHORED_WITH requires canonical ResearcherId endpoints (a<b), `coauthorEdgeId`, `startYear<=endYear`, `policyVersion`, non-empty `;`-separated `evidenceIds` (valid EvidenceIds). Gremlin bulk-load CSV, sorted, typed, escaped. `BulkLoadManifest` (csv, MEDIUM, failOnError=true). Parameterized `CypherQuery(text, params)`; `coauthorsOf` limit clamped 1..100; read-only `GraphReader` port. Upsert by `~id`; reject codes INVALID_NODE_ID, INVALID_EDGE, DANGLING_ENDPOINT.
- DynamoDB `KeyValueStore`:
  | Table | PK / SK | TTL |
  |---|---|---|
  | run-ledger | `RUN#<runId>` / `STAGE#<stage>` | none |
  | entity-link-cache | `MENTION#<m>` / `POLICY#<v>` | `expiresAt` |
  | query-session | `SESSION#<id>` / `TURN#%06d` | `expiresAt` |
  | evidence-bundle | `BUNDLE#<id>` / `EVIDENCE#<evidenceId>` | none |
  | artifact-registry | `RUN#<runId>` / `ARTIFACT#<key>` | none |
  Non-TTL tables refuse `expiresAt`. Writes conditional: `NotExists` or `VersionIs(v)` (new = v+1); failure → `Left("ConditionalCheckFailed ...")`. ResearcherMetricCache not built.
- S3 Vectors `VectorStore`: indexes researcher-profile-v1, collaboration-community-v1, paper-abstract-v1, collaboration-path-v1, topic-institution-summary-v1. Keys = core ChunkId/ProfileId. Required metadata entityId, entityType, runId, schemaVersion, s3Ref (`semantic-context/` prefix). Guards: value >256 chars → METADATA_TOO_LONG; total >2048 bytes → METADATA_TOO_LARGE (local, conservative). Other codes INVALID_KEY, DIMENSION_MISMATCH, NON_FINITE, MISSING_METADATA, MALFORMED_METADATA, DUPLICATE_KEY (first kept). Batch size 100 default. Exact-match filters, key tie-break.
- Retry: 5 attempts, base 100 ms, max 5000 ms, delay min(max, base×2^(n-1)), injected sleep; exhaustion → `Left("exhausted N attempts: ...")`.
- Idempotency: keyed on core stable IDs / versioned keys; put-if-absent + hash, upsert by ID, conditional writes; reload tests show identical counts and rejections.
- Cleanup: no delete ops in ports; fakes test-scoped. Live cleanup not designed.
- Live suite: `LiveStorageIntegrationSuite` tagged `aws`, ≤10 records / 60 s, `.pending("Phase 14: adapters pending")`, skips unless `SCHOLARCHAIN_STORAGE_IT_PROFILE` set.

RISKS / ASSUMPTIONS: names and size guards are design choices, not wired to core config; graph row types renamed GraphNodeRow/GraphEdgeRow (core GraphNode/GraphEdge not reused); Spark output conformance not verified; InMemoryGraph.query supports only the coauthor shape.

BLOCKED-ON OWNER: build-engineer — AWS SDK v2 (s3, dynamodb, neptunedata, s3vectors, secretsmanager, bom) ledger entries and storageDeps; JDK pin or Spark test fork options for JDK 23+.

NOT DONE: real adapters; service limits from docs; emulator load test in src/it; checkpointed batch resume; config wiring; Spark conformance check; live suite (Phase 14); code review.
