# Phase 4 code-reviewer findings, round 1

Verdict: **REQUEST-CHANGES**

The verbatim report is in the session transcript. Findings:

- MAJOR-1: InputFormats.scala:91-93, 119-122. DblpInputFormat treats files with a splittable codec (bz2) as splittable, but the reader ignores the split, so every split reads every record. Silent DUPLICATE inflation and repeated rejects follow.
- MAJOR-2: Parsers.scala:649. ORCID works with no title are dropped without a reject or a counter.
- MAJOR-3: the hadoop-stage V1 formats and the MentionId live in hadoop, not core (Invariants 1 and 2). Non-blocking for this diff; blocking before Phase 5 (domain-engineer).
- MAJOR-4: `sbt check` can pass on JDK 23+ with the LocalJobRunner tests skipped. Needs a JDK 17 pin or treating skips as not PASSED (build-engineer).
- MINOR-5: control characters in untrusted IDs corrupt the key codec (Jobs.scala:23, Mr.scala:65).
- MINOR-6: the candidates REDUCE_OUT counter counts inputs, not outputs (Logic.scala:344).
- MINOR-7: the block cap favours the lexicographically smallest mention IDs (Logic.scala:283). Needs ER policy review.
- MINOR-8: unknown top-level DBLP elements are skipped without a counter (InputFormats.scala:58).
- MINOR-9: XmlRecordScannerSuite.scala is empty.
- MINOR-10: topic and institution export is not exercised end to end.
- MINOR-11: WholeFileInputFormat ignores compression and won't scale to many small ORCID files.
- MINOR-12: phase evidence 01 and environment-jdk.txt predate the JDK 17 run.
