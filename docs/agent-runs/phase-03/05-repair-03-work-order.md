# Repair 03 — work orders (verbatim)

Source: review 2 finding MJ1 and nit n1 (05-repair-02-review-findings.md).

## DS-P3-04 (orchestrator → dataset-engineer)

```
Work order DS-P3-04 (orchestrator → dataset-engineer), from re-review. Keep it under 3 minutes. Write only under datasets/**. Prefix sbt and hook calls with `PATH="$HOME/Downloads/sbt/bin:$PATH"`.

MJ1 (major), datasets/scripts/download.sh:79-97: truncation is decided from curl's exit status alone. When a body is larger than the cap but smaller than cap plus the pipe buffer, curl exits 0 after head has already cut the output, so a truncated file gets the canonical name. Fix it:
- Read `head -c $((MAX_BYTES+1))`.
- If SIZE > MAX_BYTES, cut the file to MAX_BYTES (e.g. `head -c "$MAX_BYTES"` into a new temp file, then move it) and set TRUNCATED=1 regardless of curl's exit code.
- Accept curl exit 23 or 141 only when SIZE > MAX_BYTES. Any other non-zero exit fails.
- Update the DatasetManifestContractSuite assertion at about line 172 that matches the literal `head -c "$MAX_BYTES"`, so it checks the new form. It must still check for exactly one curl after the --full guard.

n1: redact the `mailto=` value in printed URLs, e.g. `mailto=<redacted>`.

Verify with `bash -n` and a dry run. Then run `.claude/hooks/run-sbt-check.sh`. Report the exact result and the lines you changed.
```

## Review 3 (orchestrator → code-reviewer)

```
Narrow and fast re-review. Do two things.

1. Verify that MJ1 is fixed in datasets/scripts/download.sh (about lines 54-104) and that the matching assertions in datasets/tests/src/test/scala/scholarchain/datasets/DatasetManifestContractSuite.scala (about lines 171-187) are correct.
   - The fetch is now `head -c $((MAX_BYTES+1))`.
   - If SIZE > MAX_BYTES, the file is cut to MAX_BYTES and TRUNCATED=1 whatever curl's exit code.
   - curl exit 23 or 141 is accepted only when the file was truncated.
   - The `mailto=` value is redacted in printed URLs.
   The author reports `sbt check` PASSED (.claude/state/sbt-check-last seq=85, 64 tests).

2. Close findings m3 and m4 from your previous review using this orchestrator evidence from the web fetch on 2026-11-23:
   - The public-data-file page (https://www.crossref.org/services/metadata-retrieval/public-data-file/) lists "Release notes: https://doi.org/10.64000/7s70g-drz77" and "Public data file: https://doi.org/10.13003/nggf-vt1j".
   - The bulk-downloads page says "Torrent DOI for the most recent file: https://doi.org/10.13003/nggf-vt1j". So the DOI mapping is confirmed.
   - The quotes "Almost all of the metadata we hold is reusable without restriction, with the exception of abstracts which are subject to publisher or author copyright.", "The majority of metadata is considered to be 'facts' which are not copyrightable and are thus in the public domain (CC0).", and the table row "Bibliographic metadata, including references" = "Facts, not subject to copyright" were fetched verbatim from https://www.crossref.org/documentation/retrieve-metadata/.
   Check that datasets/licenses/crossref.md matches.

Return a verdict (APPROVE or REQUEST-CHANGES) with any blocking findings only.
```
