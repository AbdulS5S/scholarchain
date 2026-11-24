# Phase 4 repair-01 hadoop-engineer report

The verbatim report is in the session transcript. Status: COMPLETE.

Fixed:
- Review findings MAJOR-1, MAJOR-2, MINOR-5, MINOR-6, MINOR-9.
- Adversarial defects 1, 2, 3 and 6.
- Truncated final DBLP record: now rejected with reason `truncated_record`.

The before/after failure was shown by temporary revert for MAJOR-1 and MINOR-6 only. The other tests use new APIs, and adversarial 1, 2, 3 and 6 were already failing before.

- sbt-check-last: exit=0 status=PASSED seq=132 time=2026-11-24T06:19:43Z head=ceff0f1
- .last-test-run: suites=16 passed=159 failed=0 skipped=0
- Per project: datasets 10, core 60, hadoop 56, tests 33 (all passed).
- Pipeline (orchestrator rerun, 02-command-output/local-pipeline-run-repair01.txt):
  - Accounting OK on all 7 jobs.
  - candidates: REDUCE_OUT 30, REDUCE_MERGED 39.
  - Max team size 2; largest pair expansion 1; largest block 6.
  - Rejects: 0.
  - Determinism: IDENTICAL.

Known limits:
- A split that starts inside a comment or CDATA section.
- `</article >` with whitespace before `>` is not recognized.
- The hadoop-stage formats are not yet core contracts.
