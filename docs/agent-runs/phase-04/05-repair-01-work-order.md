# Phase 4 repair-01 work orders (2026-11-24)

hadoop-engineer (modules/hadoop/**):
- Review findings: MAJOR-1, MAJOR-2, MINOR-5, MINOR-6, MINOR-9.
- Adversarial defects 1, 2, 3 and 6.
- Count and reject a truncated final DBLP record.
- Each fix needs a test that fails before it. Finish with sbt check on JDK 17 and the pipeline run twice.

domain-engineer (modules/core/**):
- Adversarial defects 4 and 5: StableHash.normalizeText drops combining marks.
- Contract tests for Devanagari, Turkish İ, and NFC/NFD equivalence.
- Impact on stable IDs: version or migration note per Invariant 2 if any derived ID changes.

Deferred, awaiting a human decision:
- MAJOR-3: promote the hadoop-stage formats and MentionId into core (domain-engineer, before Phase 5).
- MAJOR-4: JDK 17 pin, or count skipped integration tests as not PASSED (build-engineer).
- MINOR-7: block-cap selection bias (entity-resolution policy review).
- MINOR-8, MINOR-10, MINOR-11: follow-ups.
