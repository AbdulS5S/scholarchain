# Phase 11 repair 12: test-engineer final report (verbatim)

Copied by the orchestrator on 2026-11-26. Check log: `02-command-output/sbt-check-repair12-test.txt`; status:
`02-command-output/sbt-check-repair12-test-status.txt` (`exit=0 status=PASSED seq=494`, suites=60 passed=563 failed=0).
Orchestrator verification: `LC_ALL=C grep -cP '[^\x00-\x7F]'` on ConfigAndUnicodeSuite.scala:126 and on
UnicodeAndMissingFieldsSuite.scala:57,59 printed `0` and `0`; line 126 reads
`val invisibles = List("­", "​", "‍", "﻿", "⁠")`.
(In this copy, the escape sequences in the agent's quoted lines are written as ASCII `\uXXXX`, matching the verified file bytes.)

---

STATUS: COMPLETE

OWNER: test-engineer

WORK ORDER: Phase 11 Repair 12 (R2, R3), from docs/agent-runs/phase-11/14-repair-08-round2-work-orders.md. The raw invisible characters in the two test sources are now six-character ASCII Scala `\uXXXX` escapes, and all suites were rerun once with the check script.

FILES CREATED: None

FILES MODIFIED:
- /Users/abdulswork/Desktop/scholarchain/tests/src/test/scala/scholarchain/tests/core/ConfigAndUnicodeSuite.scala, line 126 only. This file is untracked, so `git diff` does not show it. The line now reads exactly:
  `val invisibles = List("­", "​", "‍", "﻿", "⁠")`
  This makes the comment at :124-125 ("Escaped so the invisible characters cannot be lost silently ...") true. The code-point assertion at :127 is unchanged.
- /Users/abdulswork/Desktop/scholarchain/tests/src/test/scala/scholarchain/tests/hadoop/UnicodeAndMissingFieldsSuite.scala, lines 57 and 59 only:
  - :57 `assertEquals(Names.normalize("Wei​Wang"), "weiwang")`
  - :59 `assertEquals(Names.normalize("Wei　Wang"), "wei wang")`
- What each test checks is unchanged. I made the edits with a `perl -CSD -i` command limited to those line numbers; its replacement built the backslash with sprintf, so the editor could not turn the escapes back into raw characters.

COMMANDS RUN:
1. `perl -CSD -i -pe 'if ($. == 126) {...}'` on ConfigAndUnicodeSuite.scala, and the same restricted to lines 57 and 59 on UnicodeAndMissingFieldsSuite.scala.
2. Byte-level checks. Output quoted exactly:
   - `sed -n 120,130p ConfigAndUnicodeSuite.scala | LC_ALL=C grep -nP '[^\x00-\x7F]'` gave:
     ```
     4:    val plain = "Hans Müller"
     10:      val spoiled = s"Hans Mül${inv}ler"
     exit=0
     ```
     These hits are the visible letter ü on file lines 123 and 129, not invisible characters. Line 126 has no hit.
   - `sed -n 126p ConfigAndUnicodeSuite.scala | od -c` shows the bytes `" \ u 0 0 A D " , " \ u 2 0 0 B " , " \ u 2 0 0 D " , " \ u F E F F " , " \ u 2 0 6 0 "`, all ASCII.
   - `sed -n 55,60p UnicodeAndMissingFieldsSuite.scala | LC_ALL=C grep -nP '[^\x00-\x7F]'` gave:
     ```
     1:    assertEquals(Names.normalize("Wei 😀 Wang 🎉"), "wei wang")
     6:    assertEquals(Blocking.researcherKeys(researcher("😀🎉")), Nil)
     exit=0
     ```
     These hits are visible emoji on the lines next to 57 and 59.
   - `sed -n '57p;59p' UnicodeAndMissingFieldsSuite.scala | LC_ALL=C grep -nP '[^\x00-\x7F]'` gave no output, `exit=1`. Lines 57 and 59 are pure ASCII.
   - Searching both whole files for the raw UTF-8 bytes of U+00AD, U+200B, U+200D, U+FEFF, U+2060 and U+3000 gave no output, `exit=1`.
   - `grep -rnP '[\p{Cf}\x{3000}\x{00A0}]' tests/src` gave no output, `exit=1`. No raw format or special-space characters remain anywhere under tests/src.
3. `.claude/hooks/run-sbt-check.sh`, run once, exit 0. Full log: /private/tmp/claude-503/-Users-abdulswork-Desktop-scholarchain/a91bf82c-a0de-4ac7-996d-f96096759695/scratchpad/check.log

TEST RESULTS:
- Status line: `run-sbt-check: sbt check PASSED; result recorded at .claude/state/sbt-check-last`
- `.claude/state/sbt-check-last`: `exit=0 status=PASSED seq=494 time=2026-11-26T16:48:26Z head=54fc436 source=run-sbt-check.sh`
- `.claude/.last-test-run`: result=PASSED, projects=9, suites=60, passed=563, failed=0, skipped=0, git_head=54fc4368e83a9650114307bb497abe9810fd15e6, run_id=de2682e2-81c6-409e-87d8-6de0d4dcff90
- Tests project: `Passed: Total 119, Failed 0, Errors 0, Passed 119`. Every suite below finished with 0 failed and 0 ignored:

| Suite | Total |
|---|---|
| scholarchain.tests.BuildMarkerSuite | 2 |
| scholarchain.tests.core.ConfigAndUnicodeSuite | 11 |
| scholarchain.tests.hadoop.AdversarialXmlSuite | 9 |
| scholarchain.tests.hadoop.DuplicatesBlocksTeamsSuite | 11 |
| scholarchain.tests.hadoop.MalformedDblpSuite | 5 |
| scholarchain.tests.hadoop.UnicodeAndMissingFieldsSuite | 11 |
| scholarchain.tests.rag.SemanticAdversarialSuite | 11 |
| scholarchain.tests.services.ApiAdversarialSuite | 16 |
| scholarchain.tests.services.LlmGroundingSuite | 10 |
| scholarchain.tests.spark.GraphKnownCasesSuite | 15 |
| scholarchain.tests.storage.GraphStoreEdgeCasesSuite | 6 |
| scholarchain.tests.storage.StorageFaultsSuite | 12 |

- Across all projects: 563 passed, 0 failed, 0 ignored, 0 errored. Nothing failed, so there are no test names to list.

VALIDATION RESULTS: sbt check PASSED (format check, compile with fatal warnings, all tests).

ASSUMPTIONS:
- R2 and R3 cover the invisible and space-like characters at risk of being stripped silently. I left the visible non-ASCII characters as raw characters on purpose, because they are what those tests are about: ü (ConfigAndUnicodeSuite lines 123 and 129) and the fullwidth letters and emoji (UnicodeAndMissingFieldsSuite lines 55, 56 and 60). That is why the 120-130 and 55-60 range greps still report hits. The lines named in the findings (:126, :57, :59) are byte-level ASCII. If you want those ranges fully ASCII as well, that is a further cosmetic edit.

RISKS: None new. The code-point assertion at ConfigAndUnicodeSuite:127 still guards against characters being lost.

MANUAL ACTION REQUIRED: None. The human commits.

BLOCKED-ON OWNER: None

BLOCKED-ON EVIDENCE: None

NEXT GATE: code-reviewer re-review of R2 and R3.
