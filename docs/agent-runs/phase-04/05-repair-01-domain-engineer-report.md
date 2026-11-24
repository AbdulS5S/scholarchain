# Phase 4 repair-01 domain-engineer report

The verbatim report is in the session transcript. Status: COMPLETE for core.

- Modified: modules/core/src/main/scala/scholarchain/core/{StableHash,Ids}.scala. Created: modules/core/src/test/scala/scholarchain/core/TextNormalizationContractSuite.scala (8 tests).
- normalizeText now calls normalizeTextV2: NFKC, lowercase with Locale.ROOT, drop U+0307 after i, NFC, and tokens matching [\p{L}\p{N}][\p{L}\p{N}\p{M}]*. The v1 behaviour is frozen as normalizeTextV1. The migration note is in the StableHash scaladoc.
- Stable IDs: WorkId.derive now calls normalizeTextV1, so no WorkId changes. No other ID uses normalizeText.
- Blocking keys change only for text that still contains combining marks after NFKC. Blocking keys are not stable IDs.
- sbt-check-last: exit=1 status=FAILED seq=124 time=2026-11-24T06:05:36Z head=ceff0f1
- Per project: core 60/60, hadoop 39/39, datasets 10/10, tests 29/33. The remaining 4 failures are hadoop-owned adversarial defects 1, 2, 3 and 6. UnicodeAndMissingFieldsSuite: 11/11.
