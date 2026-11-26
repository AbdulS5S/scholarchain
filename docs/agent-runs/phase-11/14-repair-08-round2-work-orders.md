# Phase 11 repairs 08-12: round-2 work orders (from `13-re-review-findings.md`)

Date: 2026-11-26. Routed by: orchestrator. Each agent receives only its section. Run sequentially (shared sbt
build); each agent runs `.claude/hooks/run-sbt-check.sh` once at the end.

Orchestrator decision on R1 (human-approved D5 already requires a "coordinated new version"): **bump the downstream
version labels**; do not pin callers back to `normalizeTextV2`.

## Repair 08: hadoop-engineer (R1, hadoop side). Write only under `modules/hadoop/**`.
- `modules/hadoop/src/main/scala/scholarchain/hadoop/Keys.scala:102, :134, :146, :175` use core `StableHash.normalizeText`,
  which now points to `normalizeTextV3` (strips `\p{Cf}`; identical to V2 for text without format characters).
- `Model.scala:16-17` still labels `Stages.Blocking` / `Candidates` (and any other stage whose keys use the alias) as
  version `"1"`, so the same label now produces different keys for e.g. `"Hans Mül­ler"` (`hans mül ler` ->
  `hans müller`).
- Bump the version of every stage whose output depends on these keys; record which normalization version each uses
  (in provenance/stage version or a documented constant). Add a module test proving a soft-hyphenated name gets
  the V3 key under the new stage version. Keep output deterministic.

## Repair 09: entity-resolution-engineer (R1, ER side). Write only under `modules/entity-resolution/**`.
- `modules/entity-resolution/src/main/scala/scholarchain/er/normalize/Text.scala:68` (`Text.key`) uses the alias, now V3;
  `Text.Version` (Text.scala:19) is still `"er-normalize-v1"`.
- Bump `Text.Version` and any feature/policy version that embeds it, so match decisions record the normalization that
  produced them (invariant 3). Do NOT change gold-set labels or match thresholds (escalation rule 8). Run gold-set
  evaluation and report before/after numbers verbatim. Add a module test for a soft-hyphen / ZWSP name.

## Repair 10: rag-engineer (R4, R7, R8). Write only under `modules/rag/**`.
- R4 `workflow/CoreEvidence.scala:35, :46, :57`: core `Provenance` gets `"GraphStore"`/`"MetricStore"` or the index
  name as `sourceDatasetId`, the `+`-joined refs (empty for membership facts) as `sourceRecordId`, and the bundle run
  as `runId`. Fill real source dataset / record ids and each fact's own run id (one Provenance per source ref if
  needed); where none exists, mark it explicitly rather than inventing it. Add a provenance assertion test.
- R7 `semantic/Chunking.scala:59`: Java `\p{Cntrl}` is ASCII-only; `"\u0085\u0085"` still yields a contentless chunk.
  Use `\p{Cc}` (and keep `\p{Z}`, `\p{Cf}` handling); bump to `chunk-policy.v3`; add a test.
- R8 `workflow/Verification.scala:133`: comment says `answer-claims.v4`; update to v5.

## Repair 11: service-engineer (R6). Write only under `modules/services/**`.
- `Ports.scala:152-156`: the eviction path of `InMemoryQueryStore` (removing only the evicted query's evidence
  entries) has no test. Add one: `maxQueries=1`, principal A asks, principal B asks the same question; A's evidence
  now 404, B's still 200 with B's queryId. Fix production if the test exposes a defect.

## Repair 12: test-engineer (R2, R3). Write only under `tests/**`.
- R2 `tests/src/test/scala/scholarchain/tests/core/ConfigAndUnicodeSuite.scala:126`: raw invisible characters remain;
  write them as Scala `­`, `​`, `‍`, `﻿`, `⁠` escape sequences (verify with grep that the
  source bytes are ASCII on that line). Make the comment at :124 true.
- R3 `tests/src/test/scala/scholarchain/tests/hadoop/UnicodeAndMissingFieldsSuite.scala:57, :59`: same, `​` and
  `　` as escapes.
- Then rerun all Phase 11 adversarial suites via the check.

## Not routed (recorded as residual for the human)
- R5 (minor): `CoreEvidence` sets `EvidencePath.edgeIds = Nil` and services do not emit core `AnswerClaim`/
  `EvidenceBundle` on the wire; answers' evidence ids parse as core ids but are not joined to `GraphEdgeId`.
  Documented by rag-engineer as design; human to accept or open a follow-up phase.
- R9 (nit): new `EvidenceType` values are rejected by pre-change readers; acceptable while no persisted reader exists.
