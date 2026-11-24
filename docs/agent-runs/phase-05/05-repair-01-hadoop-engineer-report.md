# Phase 5 repair 01: hadoop-engineer report (verbatim)

STATUS: COMPLETE

OWNER: hadoop-engineer

WORK ORDER: Phase 5 repair 01. MAJOR-1 makes the candidate ID come from core `CandidateId.derive`. The PipelineIntegrationSuite counts are updated for the expanded dataset samples.

FILES CREATED: None

FILES MODIFIED:
- /Users/abdulswork/Desktop/scholarchain/modules/hadoop/src/main/scala/scholarchain/hadoop/Keys.scala: `Features.candidateId(kind, left, right)` now just returns `CandidateId.derive(kind, left, right)`. Before, it built the ID inline with `"cand:hd:v1:" + StableHash.digest(...)`. The call sites in Logic.scala (~365) and KeysSuite did not change; they go through the delegate.
- /Users/abdulswork/Desktop/scholarchain/modules/hadoop/src/test/scala/scholarchain/hadoop/KeysSuite.scala: added the test "candidate IDs delegate to core CandidateId and keep the Phase 4 values". It checks three things:
  - `Features.candidateId("researcher","m1","m2")` equals the old Phase 4 formula, built literally.
  - It equals `CandidateId.derive(...)`.
  - Swapping the order (m2, m1) gives the same Phase 4 value.
- /Users/abdulswork/Desktop/scholarchain/modules/hadoop/src/test/scala/scholarchain/hadoop/PipelineIntegrationSuite.scala: assertions changed, old to new:
  - L46 dblp job (Input, Accepted, Rejected): (3L,3L,0L) to (9L,9L,0L)
  - L48 c2 (Input, Accepted): (5L,5L) to (14L,14L)
  - L50 works.size: 7 to 19
  - L56 export pairs size: 6 to 12
  - L57 export teams size: 7 to 19
  - L104 (Input, Accepted, Rejected): (5L,3L,2L) to (11L,9L,2L)
  - L109 `tiny.jobs.head.counters(Ctr.Input)`: 5L to 11L
  - L158 (Input, Accepted, Rejected, truncated reason): List(4L,3L,1L,1L) to List(10L,9L,1L,1L)
  - Not changed: the c2 list (3,2,1,1,1,1), the reject-reason lists, `doi1` (4,true,false), and the determinism check (`outputs(a) == outputs(b)`) and the tiny-split vs one-split checksum check. They all pass as they were.

COMMANDS RUN:
1. `sbt -batch "hadoop/testOnly *PipelineIntegrationSuite *KeysSuite"` with the Keys change and the old counts: Failed 3, Passed 15. The 3 failures were the expected ones in PipelineIntegrationSuite (L46, L104, L159). Their obtained values were 9/9, 11/9 and 10/9, which match your reported numbers. KeysSuite passed, including the new test.
2. `sbt -batch hadoop/test` after the count update: "Passed: Total 57, Failed 0, Errors 0, Passed 57". This also confirms every reported count I applied, since each one is now asserted against an actual run.
3. `JAVA_HOME=/Library/Java/JavaVirtualMachines/temurin-17.jdk/Contents/Home .claude/hooks/run-sbt-check.sh`: exit 0, exact line "run-sbt-check: sbt check PASSED; result recorded at .claude/state/sbt-check-last".

TEST RESULTS: hadoop/test 57/57 passed. sbt check PASSED in all modules, with suite totals of 12, 63, 12, 63, 62, 57 and 33, all with 0 failures. That includes entity-resolution, so its concurrent fix did not cause a failure in this run.

VALIDATION RESULTS: Output IDs are unchanged. The new KeysSuite test pins the Phase 4 formula. The pipeline run-twice determinism test passed on the new samples.

ASSUMPTIONS: In the current pipeline, left <= right already holds at the call site, so the canonical ordering in core does not change any emitted ID. The passing tests and the Phase 4 equality test support this.

RISKS: None identified.

MANUAL ACTION REQUIRED: None (the human commits).

BLOCKED-ON OWNER: None

BLOCKED-ON EVIDENCE: None

NEXT GATE: code-reviewer review of the diff.
