# Repair 02 — Crossref addition, formatting, first real `sbt check` (verbatim)

Triggered by human prompt 2 (prompt.md). sbt was found at
`~/Downloads/sbt/bin/sbt`, which is not on Claude Code's PATH, so every sbt and
hook call is prefixed with `PATH="$HOME/Downloads/sbt/bin:$PATH"`.

## Crossref source verification (orchestrator → web-fetch, two requests)

Request 1:

```
Verify the license and access terms for Crossref's bulk metadata. Fetch https://www.crossref.org/documentation/retrieve-metadata/rest-api/rest-api-metadata-license-information/ and https://www.crossref.org/learning/public-data-file/ (or the current public data file page it links to). Answer concisely with exact quotes and the URLs where each is stated: (1) what license or terms govern Crossref metadata (e.g. facts/no copyright, CC0, abstracts excepted?), (2) how the annual public data file is distributed (torrent, Requester Pays S3, etc.), the latest year/release name and its approximate size if stated, (3) format (JSON / JSONL, gz), and (4) any exceptions such as abstracts or references. Also say whether the REST API endpoint https://api.crossref.org/works is documented there, and any polite-pool or rate-limit guidance.
```

Request 2 (follow-up, because the license page in request 1 returned only a pointer):

```
Please fetch https://www.crossref.org/documentation/retrieve-metadata/rest-api/rest-api-metadata-license-information/ again (follow the redirect if it is one), plus https://www.crossref.org/documentation/retrieve-metadata/ to find the metadata license page, and https://www.crossref.org/documentation/retrieve-metadata/rest-api/tips-for-using-public-data-files-and-plus-snapshots/. Answer with exact quotes and URLs: what terms govern Crossref metadata reuse (facts/no copyright, CC0?), are abstracts an exception, and what polite-pool or rate-limit guidance is given for api.crossref.org.
```

The fetch reports are in `05-repair-02-agent-report.md`.

## DS-P3-03 (orchestrator → dataset-engineer)

```
Work order DS-P3-03 (orchestrator → dataset-engineer). Under 4 minutes. Write only under datasets/**.

sbt is installed at ~/Downloads/sbt/bin but is NOT on PATH. Prefix every sbt or hook call with `PATH="$HOME/Downloads/sbt/bin:$PATH"`. A domain-engineer work order is running sbt in modules/core at the same time; if sbt waits on a lock, let it wait.

1. Add Crossref as the third enrichment dataset: a manifest entry in datasets/dataset-manifest.yaml, datasets/licenses/crossref.md, datasets/schemas/crossref.md, and a small synthetic JSONL sample at datasets/samples/crossref/crossref-works-sample.jsonl. The sample must be in REST API works-message format: DOI with the 10.5555 prefix, title array, author with given/family and ORCID set to the fictional https://orcid.org/0000-0002-1825-0097, container-title, issued date-parts, and reference. Mark it synthetic and add its real sha256 and byte size. Update tests or make-samples.sh only if they enumerate datasets.
   Use ONLY these facts, verified by the orchestrator through web fetch on 2026-11-23 (cite each URL in the license record):
   - https://www.crossref.org/documentation/retrieve-metadata/ ("Licensing" section):
     - "Almost all of the metadata we hold is reusable without restriction, with the exception of abstracts which are subject to publisher or author copyright."
     - "The majority of metadata is considered to be 'facts' which are not copyrightable and are thus in the public domain (CC0)."
     - Crossref-generated data is CC0, and bibliographic metadata including references is "Facts, not subject to copyright".
     - License field: "Facts / public domain (CC0 for Crossref-generated data); abstracts excluded: publisher or author copyright". The subset rule must drop the `abstract` field.
   - Bulk distribution (https://www.crossref.org/documentation/retrieve-metadata/bulk-downloads/ and https://www.crossref.org/services/metadata-retrieval/public-data-file/):
     - An annual public data file in JSON-lines inside a tar/.tar.gz archive, distributed through Academic Torrents (DOI https://doi.org/10.13003/nggf-vt1j).
     - Also on AWS Requester Pays, bucket `api-snapshots-reqpays-crossref`, which requires `--request-payer requester`.
     - Latest is the "2026 Public data file" (release notes https://doi.org/10.64000/7s70g-drz77). The page states "208 GB and contains metadata for 180 million records". Record this as the source's stated figure, not an estimate.
   - REST API: https://api.crossref.org/v1/works (polite pool: identify with an email in a request parameter or agent header). The script must not hardcode any email: take it from an env var, or leave it UNVERIFIED-to-configure. Rate limits are UNVERIFIED.
   - Full-snapshot checksum: UNVERIFIED-to-be-recorded-on-download. Note "metadata is supplied by members; completeness varies".
   download.sh must support `--dataset crossref` as a dry run by default, require `--url`, and keep the single-curl structure the test checks.
2. Run `PATH="$HOME/Downloads/sbt/bin:$PATH" sbt -batch datasets/scalafmtAll` (or `scalafmtAll` scoped to the datasets project), then `PATH="$HOME/Downloads/sbt/bin:$PATH" sbt -batch datasets/test`, and fix failures in your tree.
3. Finish with `PATH="$HOME/Downloads/sbt/bin:$PATH" .claude/hooks/run-sbt-check.sh`. If it fails only in modules/core, say so; that tree is not yours. Report the exact result and the files changed.
```

## DM-P3-02 (orchestrator → domain-engineer)

```
Work order DM-P3-02 (orchestrator → domain-engineer). Under 4 minutes. Write only under modules/core/**.

sbt is installed at ~/Downloads/sbt/bin but is NOT on PATH. Prefix every sbt or hook call with `PATH="$HOME/Downloads/sbt/bin:$PATH"`. A dataset-engineer work order may run sbt at the same time; if sbt waits on a lock, let it wait.

Your core contracts from DM-P3-01 have never been compiled. Steps:
1. `sbt -batch core/scalafmtAll` (the review found many lines over maxColumn 100).
2. `sbt -batch core/test`. Fix compile errors and fatal warnings.
   - If frozen JSON or golden IDs differ from the actual output, investigate before changing anything. Only update a frozen value when the code is correct and your earlier hand-computed expectation was wrong, and record each such change (old vs new) in your report. This is the first contract version, so no migration is needed.
3. Optional, if time allows, from review findings:
   - m4: rename the resource reference.conf to scholarchain-reference.conf.
   - m3: label the match thresholds as uncalibrated placeholders in comments.
4. Finish with `PATH="$HOME/Downloads/sbt/bin:$PATH" .claude/hooks/run-sbt-check.sh`, fix and rerun until it passes. If a failure is only in datasets/**, say so; that tree is not yours.

Report: the exact check result, test counts, files changed, and any frozen values that changed.
```

## Review 2 (orchestrator → code-reviewer)

```
Fresh review, kept fast and focused, of the uncommitted working tree vs HEAD 0e59571 under datasets/** and modules/core/**. A previous review returned REQUEST-CHANGES. Since then:
- M1 formatting was applied.
- M3: download.sh now handles curl's exit status and partial-download naming.
- m4: reference.conf was renamed to scholarchain-reference.conf.
- m3: the thresholds are labelled uncalibrated.
- Crossref was added as a third enrichment dataset.

`sbt check` was run by the orchestrator with `PATH="$HOME/Downloads/sbt/bin:$PATH" .claude/hooks/run-sbt-check.sh`. Result: PASSED, 64 tests in 6 suites (core 52, datasets 10, tests 2). The result is recorded in .claude/state/sbt-check-last and .claude/.last-test-run.

Priority:
1. Gate: verify that nothing about Crossref is invented. Check the manifest entry, datasets/licenses/crossref.md, datasets/schemas/crossref.md and the sample against these orchestrator-verified sources (fetched 2026-11-23):
   - https://www.crossref.org/documentation/retrieve-metadata/ (Licensing): metadata are facts / public domain (CC0); Crossref-generated data is CC0; abstracts are excepted (publisher or author copyright).
   - https://www.crossref.org/documentation/retrieve-metadata/bulk-downloads/: an annual JSONL tar file via Academic Torrents; Requester Pays bucket api-snapshots-reqpays-crossref.
   - https://www.crossref.org/services/metadata-retrieval/public-data-file/: "2026 Public data file", 208 GB, 180 million records; DOIs 10.13003/nggf-vt1j and 10.64000/7s70g-drz77.
   - REST API: https://api.crossref.org/v1/works; polite pool uses an email.
   Also confirm that no email is hardcoded and that abstracts are dropped.
2. Confirm M1 and M3 are resolved.
3. Report any new correctness, provenance or boundary issues.

Return the verdict and file:line findings ranked by severity.
```
