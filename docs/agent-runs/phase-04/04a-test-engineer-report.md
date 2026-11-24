# Phase 4 test-engineer adversarial report (round 1)

The verbatim report is in the session transcript. Status: FAILED, as intended: the tests expose production defects.

- Files: tests/src/test/scala/scholarchain/tests/hadoop/{AdversarialXmlSuite,UnicodeAndMissingFieldsSuite,DuplicatesBlocksTeamsSuite}.scala
- tests project: Total 33, Failed 6, Passed 27. Hadoop 39/39, core 52/52, datasets 10/10.
- sbt-check-last: exit=1 status=FAILED seq=122 time=2026-11-24T05:59:41Z head=ceff0f1

Defects:
1. A CDATA section containing `</article>` truncates the record (XmlRecordScanner). Owner: hadoop-engineer.
2. A commented-out record is emitted. Owner: hadoop-engineer.
3. A self-closing `<article .../>` swallows the next record. Owner: hadoop-engineer.
4. Devanagari names are split into fragments because core StableHash.normalizeText drops \p{M}. Owner: domain-engineer.
5. Turkish dotted İ produces an extra token (same root cause). Owner: domain-engineer.
6. A bare dblp `doi:` ee sets WorkRecord.doi but emits no DOI identifier. Owner: hadoop-engineer.

Also noted: a truncated final DBLP record is neither emitted nor counted (follow-up); and no-year and empty-author records are kept, per the core Validator.
