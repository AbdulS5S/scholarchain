# Phase 11 repair 03: domain-engineer final report (verbatim)

Copied by the orchestrator on 2026-11-26. Check log: `02-command-output/sbt-check-repair03-domain.txt` (copied from the agent's scratchpad log `check2.log`).

---

STATUS: BLOCKED-ON. The core work for D5 and the core side of F1 is finished, and all 82 core tests pass. `sbt check` FAILED. Three of the 4 failures are the expected rag and services defect tests. The 4th is new: a tracked adversarial test in `tests/` breaks because the `normalizeText` alias moved. It contradicts the test this repair was asked to make pass, so someone has to decide which contract is right before `sbt check` can pass.

OWNER: domain-engineer

WORK ORDER: /Users/abdulswork/Desktop/scholarchain/docs/agent-runs/phase-11/07-repair-03-domain-work-order.md (D5 normalization V3; F1 core evidence contract)

FILES CREATED:
- /Users/abdulswork/Desktop/scholarchain/modules/core/src/test/scala/scholarchain/core/EvidenceIdV2ContractSuite.scala (9 tests)

FILES MODIFIED:
- /Users/abdulswork/Desktop/scholarchain/modules/core/src/main/scala/scholarchain/core/StableHash.scala
  - Adds `normalizeTextV3`, which strips every `\p{Cf}` character and then applies V2 unchanged.
  - `normalizeText` now points to V3.
  - V1 and V2 function bodies are byte-for-byte unchanged.
  - Adds the v2 -> v3 migration note.
- /Users/abdulswork/Desktop/scholarchain/modules/core/src/main/scala/scholarchain/core/Ids.scala
  - Adds the `EvidenceFact` case class.
  - Adds evidence-id scheme v2 (graph and semantic): `deriveGraph`, `deriveSemantic`, `isGraph`, `isSemantic`, `isSource`, and the prefix constants.
  - `parse` accepts v1 and v2.
  - Adds a migration note.
- /Users/abdulswork/Desktop/scholarchain/modules/core/src/main/scala/scholarchain/core/Enums.scala
  - Adds `EvidenceType.GraphFact` ("graph_fact"), `EvidenceType.SemanticContext` ("semantic_context") and `EvidenceType#isSemantic`.
- /Users/abdulswork/Desktop/scholarchain/modules/core/src/test/scala/scholarchain/core/TextNormalizationContractSuite.scala
  - Adds 5 tests: V3, the alias, V2 frozen, V3 == V2 without format characters, and id derivations keeping their pinned versions.
  - One existing assertion changed. `normalizeText("Wei<U+200B>Wang") == "wei wang"` was the old V2-alias contract; it now uses U+3000 (ideographic space). The U+200B behaviour is now asserted on `normalizeTextV2`.

COMMANDS RUN:
- `sbt -batch core/test`: Passed, Total 82, Failed 0.
- `.claude/hooks/run-sbt-check.sh` (1st run): FAILED, exit 1. Only scalafmtCheck failed, because Bash-written files had not been formatted.
- `sbt -batch core/scalafmtAll core/Test/scalafmtAll`: reformatted 1 file.
- `.claude/hooks/run-sbt-check.sh` (2nd and final run): FAILED, exit 1, "run-sbt-check: sbt check FAILED with exit 1".

TEST RESULTS (final check, from recorded output):
- Every module-level suite passed. Module totals were 12, 13, 82, 8, 12, 82, 24, 90, 70, 68, 19, 57, plus 6 projects with 0 tests. core is 82, and no hadoop, entity-resolution or spark module test failed.
- The `tests` project: Total 104, Failed 4, Passed 100. The failing suites:
  1. `scholarchain.tests.hadoop.UnicodeAndMissingFieldsSuite` "fullwidth forms and emoji do not change the key; emoji-only names give no key", line 56. `Names.normalize("Wei<U+200B>Wang")` returns "weiwang"; the test expects "wei wang". This is the new one, caused by the alias move.
  2. `scholarchain.tests.rag.SemanticAdversarialSuite` "an abstract of only Unicode spaces (NBSP, ideographic, zero-width) is EMPTY_TEXT", line 75. Expected rag defect.
  3. `scholarchain.tests.rag.SemanticAdversarialSuite` "poisoned vector metadata (docType, key) cannot close the semantic context block", line 141. Expected rag defect.
  4. `scholarchain.tests.services.ApiAdversarialSuite` "evidence fetched by another principal never reveals the owner's query id", line 98. Expected services defect.
- The D5 target test, `scholarchain.tests.core.ConfigAndUnicodeSuite` "invisible format characters ... do not split name tokens", now passes.

VALIDATION RESULTS:
- Contract tests for V3 and for evidence scheme v2 pass.
- Every existing id derivation keeps its pinned version: `WorkId` uses V1; `InstitutionId`, `VenueId` and `TopicId` use V2. A test checks this with soft-hyphenated input.

D5 decision and migration:
- No identifier version changes. Nothing that calls `*Id.derive` or `fromName` uses the alias.
- Keys built through the alias change, but only for text that contains a `\p{Cf}` character (soft hyphen, ZWSP, ZWNJ, ZWJ, WJ, BOM, LRM/RLM, and so on). These are hadoop `Keys.scala` (lines 102, 134, 146, 175: blocking keys, affiliation and venue keys) and entity-resolution `Text.key` (`Text.scala:68`). For every other text V3 equals V2, so existing V2 outputs stay valid. The one exception is rows containing such characters, which may block or match differently after a re-run.
- Direct `normalizeTextV2` callers are not affected: storage `RuntimePorts.scala:906`, rag `EmbeddingModels.scala:197` and spark `Support.scala:73`.

F1: the core API rag-engineer must adopt (`scholarchain.core`):
```scala
final case class EvidenceFact(subjectId: String, name: String, value: String, runId: String) derives ReadWriter
EvidenceId.deriveGraph(kind: String, key: String, window: Option[TimeWindow],
                       subjects: Seq[String], facts: Seq[EvidenceFact]): EvidenceId
  // "evidence:sc:v2:graph:<32hex>", domain "evidence:v2:graph", parts
  // [kind, key, "start-end"|"", nSubjects, subjects (distinct, sorted)..., nFacts,
  //  (subjectId, name, value, runId) per fact (distinct, sorted)...]
EvidenceId.deriveSemantic(index: String, vectorKey: String, textSha256: String, modelVersion: String): EvidenceId
  // "evidence:sc:v2:semantic:<32hex>", domain "evidence:v2:semantic"
EvidenceId.parse(s)                  // accepts v1, v2 graph and v2 semantic; rejects "ev:g:"/"ev:s:"
id.isGraph / id.isSemantic / id.isSource / id.value
EvidenceId.GraphV2Prefix, EvidenceId.SemanticV2Prefix
EvidenceType.GraphFact ("graph_fact"), EvidenceType.SemanticContext ("semantic_context"), EvidenceType#isSemantic
```
- In `Evidence.scala`, rag should delete its own `EvidenceId`. `GraphEvidence.apply` should call `EvidenceId.deriveGraph(kind.toString, key, window, subjects, facts.map(f => EvidenceFact(f.subjectId, f.name, f.value, f.runId)))`. `SemanticEvidence.of` should call `EvidenceId.deriveSemantic(item.index, item.vectorKey, item.textSha256, item.modelVersion)`. It should use `isSemantic` from core.
- The digests are new. v2 frames the subject and fact counts explicitly, which the rag scheme did not, so rag subject/fact lists could collide. Rewriting an `ev:g:` / `ev:s:` id by prefix therefore does not work; persisted rag ids must be re-derived from their content.
- No record wire shape changed, so no record schema version was bumped. The new `EvidenceType` values are additive; readers built before this change will reject the two new values.

ASSUMPTIONS:
- "Remove default-ignorable format characters" means all of `\p{Cf}`, so ZWNJ and the bidi marks are removed too.
- The F1 evidence `kind` is a caller-supplied string; core does not take over rag's `GraphEvidenceKind` enum.

RISKS:
- **New regression with a contract conflict:** `tests/src/test/scala/scholarchain/tests/hadoop/UnicodeAndMissingFieldsSuite.scala:56` is tracked and owned by test-engineer. It requires U+200B to separate "Wei" and "Wang", while the D5 target test at `tests/core/ConfigAndUnicodeSuite.scala:122-132` requires U+200B not to split "Mül" and "ler". Both cannot hold. To keep D5 as specified, test-engineer should update line 56, for example to expect "weiwang" or to use a real space character such as U+3000. The other choice is to exempt U+200B from V3, which would also require changing the D5 test. I did not edit either file.
- Downstream consumers, not edited: hadoop `Keys.scala` (alias), entity-resolution `Text.scala:68` (alias), rag `workflow/Evidence.scala` (F1 adoption), services `Wire.scala` and `AppServices.scala` (these use rag's `EvidenceId`, so the id format they expose changes once rag adopts core's), and storage `Storage.scala:302` (`EvidenceId.parse` now also accepts v2, which only widens it). The hadoop, entity-resolution and spark module tests and gold-set tests all passed.

MANUAL ACTION REQUIRED: A decision through the orchestrator on the U+200B conflict described above.

BLOCKED-ON OWNER: test-engineer, to update `UnicodeAndMissingFieldsSuite.scala:56`, or the orchestrator/human if U+200B should be exempt from V3.

BLOCKED-ON EVIDENCE: Final `run-sbt-check.sh` output: "==> X scholarchain.tests.hadoop.UnicodeAndMissingFieldsSuite.fullwidth forms and emoji do not change the key; emoji-only names give no key ... UnicodeAndMissingFieldsSuite.scala:56 ... Obtained weiwang", and "[error] Failed: Total 104, Failed 4, Errors 0, Passed 100". Log: /private/tmp/claude-503/-Users-abdulswork-Desktop-scholarchain/a91bf82c-a0de-4ac7-996d-f96096759695/scratchpad/check2.log

NEXT GATE: The rag-engineer F1 adoption work order, the test-engineer decision on `UnicodeAndMissingFieldsSuite.scala:56`, then a code review of the core diff and a full `sbt check`.
