# Final review (review 3) — code-reviewer (verbatim)

Verdict: **APPROVE**. No blocking findings.

Orchestrator note on the first non-blocking item: "Crossref-generated data" =
"CC0" and "We release any Crossref-generated data, including aggregations, as
public domain material." both appear in web-fetch report 2
(05-repair-02-agent-report.md), fetched from
https://www.crossref.org/documentation/retrieve-metadata/. The reviewer was not
given that quote in the review 3 work order.

```
STATUS: COMPLETE
OWNER: code-reviewer
WORK ORDER: Narrow re-review: MJ1 (download.sh capped fetch, plus the matching suite assertions), and closing m3 and m4 (Crossref license record)
FILES CREATED: None
FILES MODIFIED: None
COMMANDS RUN: None (read-only: Read on the three files below and on .claude/state/sbt-check-last)
TEST RESULTS: /Users/abdulswork/Desktop/scholarchain/.claude/state/sbt-check-last says `exit=0 status=PASSED seq=85 time=2026-11-23T23:12:24Z head=0e59571 source=run-sbt-check.sh`. That matches the author's seq=85 PASSED. The count of 64 tests is UNVERIFIED because that file does not record counts.

VALIDATION RESULTS:
Verdict: APPROVE. There are no blocking findings.

1. MJ1 in /Users/abdulswork/Desktop/scholarchain/datasets/scripts/download.sh is fixed.
   - Line 82: the fetch is `curl ... | head -c "$((MAX_BYTES + 1))" > "$TMP"`. pipefail is turned off around it (lines 81-84), and the exit codes come from PIPESTATUS.
   - Lines 91-96: if SIZE > MAX_BYTES, TRUNCATED is set to 1 and the file is cut to MAX_BYTES with `head -c "$MAX_BYTES" "$TMP" > "$TMP.cut"; mv`. SIZE is then recomputed. This does not depend on curl's exit code, so a curl exit of 0 with an oversized body is also caught.
   - Lines 97-105: curl exit 23 or 141 is accepted only when TRUNCATED is 1, and fails otherwise. Any other non-zero exit fails. A head failure fails at lines 88-90.
   - Line 55: printed URLs redact `mailto=[^&]*` to `mailto=<redacted>`. SHOW_URL is the only URL that is printed (dry run, line 57). The failure messages in full mode do not print the URL.
   - The truncated output goes to `$PARTIAL`, not the canonical name (lines 111-116).

2. The assertions in /Users/abdulswork/Desktop/scholarchain/datasets/tests/src/test/scala/scholarchain/datasets/DatasetManifestContractSuite.scala (lines 172-184) match the script text exactly: line 173 matches script line 82, line 177 matches line 91, line 181 matches line 93, and line 184 matches line 55. Each assertion would fail against the old script.

3. m3 and m4 are closed. /Users/abdulswork/Desktop/scholarchain/datasets/licenses/crossref.md matches the supplied evidence:
   - Lines 4-5 match the two supplied quotes verbatim.
   - Line 6 matches the table row "Facts, not subject to copyright".
   - Line 8 maps the Academic Torrents DOI to 10.13003/nggf-vt1j and the release notes to 10.64000/7s70g-drz77, which matches both fetched pages.

Non-blocking notes:
- crossref.md line 2 ("CC0 for Crossref-generated data") and line 6 ("Crossref-generated data is CC0") are not in any supplied quote, so they are UNVERIFIED against the evidence provided. The "2026" label on the release notes (line 8) is also UNVERIFIED.
- The suite checks script text and does not run the script. It does not assert the rule that curl exit 23 or 141 is accepted only when truncated (script lines 99-103).

ASSUMPTIONS: The orchestrator's web-fetch quotes are accurate. I did not fetch them myself.
RISKS: The script tests only match text, so behavior on a real network fetch has not been exercised.
MANUAL ACTION REQUIRED: None
BLOCKED-ON OWNER: None
BLOCKED-ON EVIDENCE: None
NEXT GATE: The orchestrator files this review under docs/agent-runs/**. The human reviews and commits. Optionally, dataset-engineer sources or rewords the "Crossref-generated data is CC0" claim.
```

## Open follow-ups (orchestrator, not yet routed)

- `hadoop-engineer`: the parser must strip Crossref `abstract` and record the stripped field in provenance (review 2, m1).
- `dataset-engineer`: no behavioral test for download.sh exit-code handling yet; the tests only match script text (review 2, m2).
- `factory-engineer` / `build-engineer`: manifest file name `datasets/dataset-manifest.yaml` vs `datasets/manifest.yaml` in docs/agents.md and build.sbt (review 1, m1), and CLAUDE.md's reference to `reference.conf` (now `scholarchain-reference.conf`).
- `domain-engineer`: review 1 items m2 (placeholders pass validation) and m5 (validation gaps) remain open.
- Environment: sbt is at `~/Downloads/sbt/bin`, which is not on Claude Code's PATH.
