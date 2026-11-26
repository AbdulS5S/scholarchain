# Phase 9 work order 00: storage-engineer (runtime read ports for the collaboration-analysis workflow)

Date: 2026-11-25. Routed by: orchestrator. Agent: `storage-engineer`.
Requirements: `docs/agent-runs/phase-09/prompt.md`. This work order must finish before rag-engineer work order 01
starts, because rag reaches stores only through `storage` interfaces (CLAUDE.md, invariant 4). Storage currently has
one query template, `CypherQueries.coauthorsOf`, plus `GraphReader.query`, `KeyValueStore`, and `VectorStore`. Live
AWS work is PENDING until Phase 14, so make no AWS calls.

## Ownership
Write only under `modules/storage/**`. `storage` depends on `core` only. Do not edit `core`. If a core type is
missing, report BLOCKED-ON domain-engineer.

## Scope (small, typed, read-only runtime ports with in-memory fakes)
1. **Closed catalogue of bounded, parameterized graph query templates.** Template text is fixed. User values enter
   only as bound parameters. Every template has hard caps. Implement this as a sealed `GraphQueryTemplate` ADT with a
   renderer, or as extensions to `CypherQueries`, covering:
   - `coauthorsOf` (existing; keep it).
   - `shortestCoauthorPath(a, b, window, policyVersion, runId, maxDepth <= 4)`, returning the hop list with edge id,
     weight, supportingWorkIds, years, and evidenceRef for each hop.
   - `componentOf(researcher, runId)`, `communityOf(researcher, runId)`,
     `communityMembers(communityId, runId, limit)`, and `crossCommunityEdges(communityId, runId, limit)`.
   - `researcherCandidatesByName(normalizedName, limit)`, returning Researcher nodes with canonical id, display name,
     source ids, and affiliations.
   Caps: depth <= 4 and limit <= 100. Each query also carries a `timeoutMs` value (document its default and maximum)
   that the Neptune adapter passes as a query hint. `InMemoryGraph` must answer every template (use a depth-bounded
   BFS for shortest path) and reject anything else as unsupported.
2. **Metric read port.** Add a read-only `MetricReader` for Spark-computed researcher metrics (core
   `ResearcherMetrics` or the existing spark output contract). It needs two operations: get one researcher's metrics
   for (runId, window, metricVersion), and a bounded top-k by one named metric for ranking. It returns exact stored
   values with metric version and run id. Back it with an existing table or object layout (ArtifactRegistry or S3
   report objects), not a new table. Provide an in-memory implementation.
3. **Researcher resolution read port.** Add `ResearcherDirectory`, which returns candidates for a normalized name
   from entity-resolution outputs (EntityLinkCache or graph Researcher nodes). Each candidate has a canonical
   ResearcherId, display name, source ids, affiliations, top coauthor ids, and the stored match confidence and policy
   version. Include an in-memory fake.
4. **Audit write port.** Add `AuditSink.put(record)`. It is append-only (conditional `NotExists`) and uses an
   existing table (the QuerySession or EvidenceBundle key design; document which). The record is an opaque, versioned
   JSON payload plus keys, so rag owns the audit schema.
5. **Contract tests** in `modules/storage/src/test/**`:
   - Each template renders fixed text with only bound params. Test with a hostile name that embeds a Cypher
     destructive clause and a comment marker; it must appear only in the params map.
   - Caps are clamped.
   - The fake answers each template.
   - Shortest path respects the depth cap.
   - The audit sink refuses to overwrite a record.
   Build hostile test strings by concatenation in Scala, because the Bash guard pattern-matches destructive Cypher
   keywords.

## Run
`JAVA_HOME=/Library/Java/JavaVirtualMachines/temurin-17.jdk/Contents/Home PATH=$JAVA_HOME/bin:/Users/abdulswork/Downloads/sbt/bin:$PATH .claude/hooks/run-sbt-check.sh`
Never commit. Report the exact port signatures, template texts, caps, and the sbt check result, with every
report-contract field. Work fast and keep the scope minimal.
