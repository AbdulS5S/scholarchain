# Phase 7 work order — storage-engineer

Date: 2026-11-25. Routed by: orchestrator. Agent: `storage-engineer`.
Ownership row relied on: `storage-engineer` owns `modules/storage/**` (docs/agents.md).
Full requirements: `docs/agent-runs/phase-07/prompt.md` (verbatim human prompt).
OpenSearch: skipped by human decision in the prompt.

## Time budget
About five minutes total. Deliver the smallest complete, tested slice first,
then stop and list remaining items precisely.

## Known build constraint
`Dependencies.storageDeps` is `slf4jApi, munit` only: no AWS SDK. Build pure
Scala ports, key/schema/manifest builders, validators, and in-memory fakes
now. Real AWS SDK adapters need a `build-engineer` work order (new ledger
entries) → report `BLOCKED-ON OWNER: build-engineer` with the exact artifacts.

## Scope (priority order)
1. Ports (traits) in `modules/storage/src/main/scala/scholarchain/storage/**`:
   ObjectStore (S3 prefixes raw/curated/graph/semantic-context/reports/logs,
   versioned keys, run manifests, content hashes, source refs), GraphLoader
   (Neptune bulk-load CSV manifests for Researcher/Work/Venue/Institution/Topic
   nodes and AUTHORED, COAUTHORED_WITH, PUBLISHED_IN, AFFILIATED_WITH,
   HAS_TOPIC, RESOLVES_TO, DERIVED_FROM, SUPPORTED_BY edges; coauthor-edge
   properties and evidence pointer; parameterized openCypher read queries;
   read-only runtime port), KeyValue tables (RunLedger, EntityLinkCache,
   QuerySession, EvidenceBundle, ArtifactRegistry; explicit PK/SK; conditional
   put; TTL only for QuerySession/EntityLinkCache if justified), VectorStore
   (bucket/index abstractions, the five `*-v1` indexes, stable vector keys,
   compact filterable metadata with a size guard that rejects long text and
   requires an S3 reference, filters, batching, retry with bounded backoff,
   rejected-vector records).
2. Graph identifiers must reuse `core` stable IDs exactly as Spark emits them;
   read `modules/spark` and `modules/core` but do not edit them.
3. In-memory fakes plus tests in `modules/storage/src/test/scala/**`:
   serialization round-trip, idempotent reload, missing/malformed metadata,
   duplicate vector keys, coauthor-edge endpoint and evidence validation,
   conditional-write behavior.
4. Live AWS integration suite tagged `aws` (excluded from `sbt check`),
   behind an explicit profile env var, bounded, and marked pending until
   Phase 14 (e.g. `.pending` / `assume` skip with reason).
5. In the report: schemas, keys, indexes, metadata fields, batch sizes, retry
   policy, idempotency strategy, service limits (from `mcp__aws-docs` if time
   allows; otherwise mark UNVERIFIED — never invent), cleanup procedures.

## Constraints
- Write only under `modules/storage/**`. Needs elsewhere → `BLOCKED-ON`.
- No AWS calls, no credentials. Deterministic output.
- Finish with `.claude/hooks/run-sbt-check.sh`; report the exact result.
- Never commit or push.
