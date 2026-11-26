# Phase 9 repair 01: storage-engineer (review findings on work order 00)

Date: 2026-11-25. Routed by: orchestrator. Agent: `storage-engineer`.
Source: `docs/agent-runs/phase-09/03-review-storage-findings.md` (verdict REQUEST-CHANGES).

Context: rag-engineer work order 01 is running **at the same time** in this checkout and consumes your public ports.
Keep every public signature listed in `00-storage-agent-report.md` source-compatible. Do not rename or remove
anything that rag uses (`GraphReader.run`, `GraphQueryTemplate.*`, `CollaborationGraph`, `MetricReader`,
`ResearcherDirectory`, `AuditSink`, and their record types). If sbt fails because another sbt instance holds the
server or a lock, wait and retry. Do not delete `target/`.

## Required
1. **Finding 1 (MAJOR).** In `NeptuneGraphReader.query`, refuse any `CypherQuery` whose text is not in
   `CypherTexts.catalogue` (via `CypherTexts.identify`) before `readOnly` and before any client call. Use a fixed
   error message that does not echo the text. Add a test proving that a read-only, non-catalogue text never reaches
   the fake Neptune client. Fix `LiveStorageIntegrationSuite` (it is `aws`-tagged) so it uses a catalogue template or
   a storage-private probe, not an arbitrary text. Do not make `GraphReader.query` private if rag would stop
   compiling. The adapter check is the required control.

## Also fix (small)
2. Finding 2: validate `policyVersion` (blank, length cap, or version regex) in `CoauthorsOf` and
   `ShortestCoauthorPath`.
3. Finding 3: make `InMemoryMetricReader` match `ArtifactRegistryMetricReader`. A missing ranking returns `Left`,
   and an invalid metricVersion returns `Left`. Add a test.
4. Finding 4: sort affiliations deterministically in `GraphResearcherDirectory` decoding. Document that
   `topCoauthorIds` spans all windows.
5. Finding 5: treat a missing `evidenceRef` as a decode failure (`Left`) when decoding rows or artifacts. Do not
   substitute an empty string.
6. Finding 6: wrap `kv.get` in `KeyValueAuditSink.put` so a thrown read error becomes `Left`.
7. Finding 7: add tests for the topK clamp (more than 100 records; `k <= 0`) and the exact 256 and 257 character
   boundary. Apply the 256-character cap in `InMemoryResearcherDirectory`.
8. NIT 8 (optional): ranking ties. If you add a tie flag, add it as a new field with a default value so rag still
   compiles.

## Run
`JAVA_HOME=/Library/Java/JavaVirtualMachines/temurin-17.jdk/Contents/Home PATH=$JAVA_HOME/bin:/Users/abdulswork/Downloads/sbt/bin:$PATH .claude/hooks/run-sbt-check.sh`
If the full check fails only because rag work in progress does not compile, report that exactly, together with your
storage-only result (`sbt storage/test`). Never commit. Report every report-contract field and each finding's
resolution. Work fast.
