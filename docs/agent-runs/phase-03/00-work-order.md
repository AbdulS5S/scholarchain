# Phase 3 work orders (orchestrator → agents, verbatim)

Ownership rows relied on (docs/agents.md, "Artifact ownership map"):
- `dataset-engineer`: `datasets/**` (manifest, scripts, schemas, licenses, samples, `datasets/tests/**`).
- `domain-engineer`: `modules/core/**` (domain records, stable identifiers, serialization contracts, configuration contracts, and their tests).
- `code-reviewer`: no files; read-only verdict.
- Phase evidence under `docs/agent-runs/**`: orchestrator.

The two work orders below were dispatched in parallel.

## DS-P3-01 (orchestrator → dataset-engineer)

```
Work order DS-P3-01 (orchestrator → dataset-engineer). Time budget is tight (~4 minutes): be concise, prefer small files, don't over-research. Write only under datasets/**.

Deliverables:
1. datasets/dataset-manifest.yaml covering DBLP (primary) and each enrichment dataset you select (e.g. OpenAlex, Crossref, ORCID public data file, Semantic Scholar — include only ones whose license and source you can state from well-established public knowledge; mark anything you are not certain of as `UNVERIFIED` rather than inventing it). Per dataset fields: id, source URL, license (SPDX id or name + license record path), snapshot (date/version or `UNVERIFIED`), format, size_estimate (mark as estimate, cite basis or UNVERIFIED), s3_prefixes (templated with `${SCHOLARCHAIN_RAW_BUCKET}` style placeholders, no real bucket names), checksums (sha256 for committed samples, computed by you from the actual files; for full snapshots `UNVERIFIED-to-be-recorded-on-download`), subset_rule, schema (path to datasets/schemas note), linkage_keys, update_method, limitations, privacy_notes, validation_commands. Also a manifest_version field.
2. datasets/scripts/: bounded download script(s) and sample-generation script (bash, `set -euo pipefail`). Idempotent (skip if file present with matching checksum). Must NOT download a full corpus by default: require an explicit flag like `--full` plus a byte cap (`--max-bytes`, default small) for any network fetch; default mode only operates on committed samples / dry-run printing what would be fetched. Write output only under datasets/raw/ or datasets/work/ (gitignored). Must pass `bash -n`.
3. datasets/samples/: small representative sample files (a few records each) hand-written in each source's real format (e.g. DBLP XML fragment, OpenAlex JSONL work). Use clearly synthetic/fictional titles and author names (e.g. "Example Author A") so nothing implies real records and there are no privacy issues; note "synthetic, format-representative" in the manifest.
4. datasets/schemas/: one short schema note per dataset (fields used, IDs, linkage).
5. datasets/licenses/: one license record per dataset (license name, URL, attribution requirement). Do not invent; mark UNVERIFIED where unsure.
6. Dataset validation tests in datasets/tests/src/test/scala/** (MUnit; upickle available in Test scope; no YAML lib is on the classpath, so validate the manifest with simple line-based parsing or keep the parser minimal). The suite name must end in `ContractSuite` or otherwise be run by `sbt check` (check alias runs `testOnly *ContractSuite` then markTestRun which runs all tests). Tests: manifest has every required field per dataset, every referenced schema/license/sample path exists, sample sha256 matches the manifest, samples are under a size cap (e.g. 64 KiB each), scripts don't contain an unflagged full-download path (e.g. assert default mode has no network fetch without `--full`).

Finish by running `.claude/hooks/run-sbt-check.sh` and report the exact result (note: a concurrent domain-engineer work order is editing modules/core; if failures come only from modules/core, say so). Report: files created, datasets selected, every UNVERIFIED item (known unresolved dataset questions), and the check result.
```

## DM-P3-01 (orchestrator → domain-engineer)

```
Work order DM-P3-01 (orchestrator → domain-engineer). Time budget is tight (~4 minutes): be concise but complete. Write only under modules/core/**. Scala 3, only uPickle + MUnit on the classpath (no HOCON/YAML library and you may not add dependencies — so implement a small, documented, pure-Scala parser for a restricted HOCON subset: `key = value` lines, dotted keys, `#` comments, quoted strings, ints/doubles/booleans; state this limitation in your report as a BLOCKED-ON build-engineer follow-up if a real library is wanted).

Deliverables in package `scholarchain.core` (split into sensible files):
1. Immutable case classes with uPickle ReadWriters: WorkRecord, AuthorMention, CanonicalResearcher, AuthorshipRecord, PublicationTeam, CoauthorPairCandidate, CoauthorEdge, ResearcherMetrics, Venue, Institution, Topic, Provenance, MatchDecision (features, score, threshold, policyVersion, outcome), GraphNode, GraphEdge, EvidenceItem, EvidenceBundle, QueryPlan, AnswerClaim, AnswerResponse. Every record carries `schemaVersion` and `provenance: Provenance` (Provenance = sourceDatasetId, sourceRecordId, stage, stageVersion, runId) or for aggregate records a non-empty list of provenance links.
2. Enums (with stable wire strings): SourceType, MatchOutcome, EvidenceType, CollaborationMetric, QueryOperation, VerificationStatus.
3. Stable IDs (opaque types with smart constructors validating format, and a hashing helper using SHA-256 hex, truncated length documented):
   - WorkId: `work:<namespace>:<authoritative source id>` when available, else `work:sc:v1:<hash of normalized title+year+venue>`.
   - ResearcherId: canonical external ID when validated (e.g. `orcid:0000-0000-0000-000X` with ORCID checksum validation), otherwise `researcher:sc:v1:<hash>` (versioned ScholarChain identity ID).
   - CoauthorEdgeId: hash of canonical ordered researcher IDs (lexicographic, a < b, a != b) + graph window (startYear-endYear) + policy version.
   - ChunkId/ProfileId: hash of entity ID, source version, document type, optional ordinal, text hash.
   - GraphEdgeId: hash of edge type, canonical endpoints, policy version, source evidence IDs (sorted).
   - EvidenceId and RunId: RunId is timestamp-independent — derived deterministically from a hash of an immutable RunManifest (case class: pipeline version, config hash, input dataset snapshot ids, seed) and stored with it.
   Hash inputs must be joined with an unambiguous separator / length-prefix, documented.
4. Config loader: typed config contracts (e.g. ScholarChainConfig with storage buckets/prefixes, endpoints, ER thresholds, model IDs, AWS account, graph windows, bridge-algorithm params, configVersion). No hardcoded values in code: defaults live in modules/core/src/main/resources/reference.conf (placeholder, clearly non-real values like `local-placeholder-not-a-secret`, example bucket names like `scholarchain-local-placeholder`). Precedence: env vars (`SCHOLARCHAIN_` + upper snake of dotted key) > explicit file > reference.conf. Reject unsupported configVersion. Fail fast with all errors collected. Loader takes env as a Map parameter for testability.
5. Validation (returning Either/collected errors): reject missing/empty provenance, confidence/score outside [0,1], unsupported schema versions, malformed stable IDs, CoauthorPair/edge with unordered or identical endpoints, time windows with startYear > endYear.
6. Tests in modules/core/src/test/scala (suite names ending in `ContractSuite` so `sbt check` runs them): round-trip serialization for every record, frozen JSON wire examples (exact string equality against literal JSON in the test for at least WorkRecord, CoauthorEdge, MatchDecision, EvidenceBundle, AnswerResponse), schema-version rejection, every validation rule (positive and negative), pair ordering canonicalization, ID determinism and format, config precedence.

Do not invent dataset licenses or real identifiers; use obviously fictional sample values. Finish by running `.claude/hooks/run-sbt-check.sh`, fix failures, rerun, and report the exact result (a concurrent dataset-engineer work order is editing datasets/**; if a failure is only there, say so). Report: one sample serialized JSON record for WorkRecord and CoauthorEdge (copied from your frozen tests), stable ID formulas, the pair canonicalization rule, config precedence, schema versions, and the check result.
```

## Review 1 (orchestrator → code-reviewer)

```
Review the uncommitted working-tree changes (vs HEAD 0e59571) under datasets/** (work order DS-P3-01, dataset-engineer) and modules/core/** (DM-P3-01, domain-engineer). Note: sbt is not installed, so nothing has been compiled or tested; `sbt check` is BLOCKED. Be quick and focused (time-limited). Priority checks:
1. Gate: verify no dataset license, identifier, URL, or source is invented. Datasets claimed: dblp (CC0-1.0, https://dblp.org/xml/), OpenAlex (CC0-1.0), ORCID public data file (CC0-1.0). Check that anything uncertain is marked UNVERIFIED, samples are synthetic, and the ORCID iD 0000-0002-1825-0097 is used only as ORCID's documented example.
2. Every core record has provenance; validation rejects missing provenance, confidence outside [0,1], unsupported schema versions, malformed IDs, unordered/identical pairs, startYear > endYear.
3. Likely Scala 3 compile errors or -Werror / unused warnings, especially in the test suites, since nothing has been compiled.
4. Scripts: no default full-corpus fetch, idempotent, write only to gitignored paths.
5. Ownership/module boundaries, no hardcoded buckets/endpoints/thresholds/model IDs/account IDs in code, no secrets.
Return a verdict with file:line findings, ranked by severity.
```

Repair work orders and the later reviews are in the `05-repair-*` and
`03-review-findings*` files.
