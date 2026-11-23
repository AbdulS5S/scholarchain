# Repair 03 — DS-P3-04 dataset-engineer report (verbatim)

```
- STATUS: COMPLETE
- OWNER: dataset-engineer
- WORK ORDER: DS-P3-04. Fixes MJ1 (a truncated download could get the canonical file name) and n1 (the mailto email showed in printed URLs) in datasets/scripts/download.sh.
- FILES CREATED: None
- FILES MODIFIED:
  - /Users/abdulswork/Desktop/scholarchain/datasets/scripts/download.sh
  - /Users/abdulswork/Desktop/scholarchain/datasets/tests/src/test/scala/scholarchain/datasets/DatasetManifestContractSuite.scala
- LINES CHANGED:
  - download.sh lines 54-55 (new), n1: `SHOW_URL="$(printf '%s' "$URL" | sed -E 's/mailto=[^&]*/mailto=<redacted>/g')"`. Line 57: the dry-run echo now prints `${SHOW_URL:-...}`. This is the only place the script prints a URL. The real `$URL`, with the email in it, is still what curl gets.
  - download.sh lines 78-101, MJ1:
    - Line 82 is the fetch: `curl ... "$URL" | head -c "$((MAX_BYTES + 1))" > "$TMP"`.
    - Lines 91-96: `if [ "$SIZE" -gt "$MAX_BYTES" ]; then TRUNCATED=1; head -c "$MAX_BYTES" "$TMP" > "$TMP.cut"; mv "$TMP.cut" "$TMP"; SIZE=...; fi`. This runs whatever curl's exit code was.
    - Lines 97-104: exit 0 is accepted. Exit 23 or 141 is accepted only when TRUNCATED=1; otherwise it fails with "not above cap". Any other non-zero exit fails.
    - The comment at lines 78-80 explains why the script reads one byte past the cap.
  - DatasetManifestContractSuite.scala lines 172-184: the old literal `head -c "$MAX_BYTES"` assertion on the curl line is replaced by four checks:
    1. the curl line contains `head -c "$((MAX_BYTES + 1))"`
    2. the script contains `if [ "$SIZE" -gt "$MAX_BYTES" ]; then`
    3. the script contains `head -c "$MAX_BYTES" "$TMP" > "$TMP.cut"`
    4. the script contains `mailto=<redacted>`

    The exactly-one-curl assertion (now line 187) and the check that curl comes after the --full guard (line 171) are unchanged.
- COMMANDS RUN:
  - `bash -n datasets/scripts/download.sh`: passed (SYNTAX_OK).
  - Dry run with `SCHOLARCHAIN_CROSSREF_MAILTO=someone@example.org --dataset crossref --url 'https://api.crossref.org/works?rows=2'`: printed `https://api.crossref.org/works?rows=2&mailto=<redacted>`, exit 0.
  - Dry run with `--dataset dblp --max-bytes 100`: exit 0, no network.
  - Offline `--full` simulation with a stub curl in /tmp/ds04stub on PATH (no network), `--max-bytes 100`, URL https://example.invalid/ds04probe.bin:

    | Body bytes | Stub exit | Result |
    |---|---|---|
    | 150 | 0 | stored as `.partial-100`, bytes=100, truncated=1, exit 0. This is the MJ1 case and it is now fixed. |
    | 100 | 0 | canonical name, bytes=100, truncated=0, exit 0 |
    | 50 | 0 | canonical name, bytes=50, truncated=0, exit 0 |
    | 50 | 23 | FAILED "status 23 with 50 bytes (not above cap 100)", exit 1 |
    | 150 | 23 | `.partial-100`, bytes=100, truncated=1, exit 0 |
    | 150 | 7 | FAILED "status 7", exit 1 |

    Afterwards I deleted the probe files under datasets/raw/openalex/ (git-ignored) and the stub.
  - `PATH="$HOME/Downloads/sbt/bin:$PATH" .claude/hooks/run-sbt-check.sh`
- TEST RESULTS: sbt check PASSED. .claude/state/sbt-check-last records `exit=0 status=PASSED seq=85 time=2026-11-23T23:12:24Z head=0e59571 source=run-sbt-check.sh`. DatasetManifestContractSuite: 10 total, 0 failed. Core: 52 passed. tests/BuildMarkerSuite: 2 passed. markTestRun wrote suites=6, passed=64.
- VALIDATION RESULTS: bash -n passed, both dry runs passed, and all six truncation cases behaved as listed above.
- ASSUMPTIONS: curl's `--show-error` messages do not print the request URL, so the only printed URL is the dry-run line, which is now redacted.
- RISKS: Reading one byte past the cap means up to MAX_BYTES+1 bytes are written to the temp file before it is cut. Curl's exit codes 23 and 141 were only simulated with the stub, not seen from a real server.
- MANUAL ACTION REQUIRED: None
- BLOCKED-ON OWNER: None
- BLOCKED-ON EVIDENCE: None
- NEXT GATE: Re-review of download.sh and DatasetManifestContractSuite by code-reviewer.
```
