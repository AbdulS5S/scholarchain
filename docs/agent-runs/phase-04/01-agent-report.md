# Phase 4 hadoop-engineer report (status BLOCKED-ON)

The verbatim final report was returned to the orchestrator in the session transcript. Its key fields:

- STATUS: BLOCKED-ON. OWNER: hadoop-engineer.
- Seven jobs written under modules/hadoop/src/main/scala/scholarchain/hadoop/ (Model, Keys, Parsers, InputFormats, Mr, Logic, Jobs, Pipeline, LocalPipeline), with tests in modules/hadoop/src/test/scala/scholarchain/hadoop/.
- `sbt check`: PASSED (seq=109, head=ceff0f1). Hadoop project: Total 39, Passed 37, Skipped 2.
- The 2 skipped tests are the LocalJobRunner integration tests. Hadoop 3.4.1 `UserGroupInformation.getCurrentUser` calls `Subject.getSubject`, which throws `UnsupportedOperationException` on JDK 23+. The only JDK installed is 24.0.2.
- No MapReduce job has executed, so no counters, rejects, maxima, or determinism checksums were observed.
- Follow-ups: a JDK 17 install (human); a JDK pin for Test and run, or a runMain classpath fix (build-engineer, optional); promoting the hadoop-stage V1 records and a MentionId derivation into core (domain-engineer); the EMR entry point and script (hadoop-engineer and infra-engineer).
