# Phase 7 repair 01 — storage-engineer

Date: 2026-11-25. Routed by: orchestrator. Source: `05-review-findings.md` (REQUEST CHANGES).
Write only under `modules/storage/**`. Do not edit spark or core.

## Orchestrator rulings (within storage territory; no new identifier recipes)
- M1: Neptune `~id` for coauthor edges = Spark's `edgeId` (core `CoauthorEdgeId`) unchanged. Other edges: use Spark's emitted ID column where one exists; otherwise core `GraphEdgeId.derive` over (label, from, to) only — never over evidence. Label stays `COAUTHORED_WITH` (human prompt); Spark's `COAUTHORED` label is mapped and the mismatch is noted for spark-engineer follow-up.
- M2: storage must NOT derive evidence IDs. Remove `evidenceFor`. The evidence pointer on a COAUTHORED_WITH edge is: `supportingWorkIds` (core WorkIds from Spark), `sourceRefs` (ds/rec pairs from Spark, if emitted), and `evidenceRef` = the versioned S3 key of the Spark `coauthor_edges` output plus `edgeId`. Optional `evidenceIds` accepted only if supplied by upstream and valid.
- M3: require non-empty `supportingWorkIds` (all valid WorkIds), `jointPublicationCount == size`, `firstCollaborationYear <= lastCollaborationYear`, window fields, `evidenceRef`; add endpoint type checks for every edge label (AUTHORED Researcher→Work, PUBLISHED_IN Work→Venue, AFFILIATED_WITH Researcher→Institution, HAS_TOPIC Work→Topic, etc.).
- M4: add `NeptuneGraphLoader` (AWS `GraphLoader`) that validates, rejects dangling endpoints, writes CSV to S3 via ObjectStore, then bulk-loads. Map Spark `authored`, `work_edges`, `institutions`, `affiliated_with` in SparkGraphRows with conformance tests.
- M5: typed metadata (numbers for `year`, `yearStart`, `yearEnd`); define filterable fields researcherId, yearStart, yearEnd, source, topicId, institutionId, communityId, documentType; support `$eq`, `$in`, `$gte`, `$lte`, `$and`; metadata key allowlist (also m5).
- M6: state access patterns in code docs and report; add `query(table, pk, skPrefix, limit)` to KeyValueStore (in-memory + Dynamo Query); reject `#` in key components.
- m1 per-key Try + log namespace; m2 on ConditionalCheckFailed after a retried attempt, read back and return success if item equals intended; m4 fingerprint graph files by content SHA-256; nits: `\r` escape, typed numeric CSV props, do not retry credential-load failures. Leave `secretsmanager` (build-engineer item) — note only.
- m3 (read-only Neptune runtime IAM role) and m7 (limits) are not storage items: just note.

## Run
`JAVA_HOME=/Library/Java/JavaVirtualMachines/temurin-17.jdk/Contents/Home PATH=$JAVA_HOME/bin:/Users/abdulswork/Downloads/sbt/bin:$PATH .claude/hooks/run-sbt-check.sh`
Every fix ships a test that fails before and passes after. Report exact results. Never commit.
