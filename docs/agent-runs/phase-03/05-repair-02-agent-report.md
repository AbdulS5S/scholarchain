# Repair 02 — reports (verbatim)

## Web-fetch report 1 (Crossref)

```
Partial result. The license page did not return its content, and the public data file page does not cover license, REST API, or polite-pool terms.

**URLs read**
- https://www.crossref.org/services/metadata-retrieval/public-data-file/ (HTTP 200, read in full)
- Not read: https://www.crossref.org/documentation/retrieve-metadata/rest-api/rest-api-metadata-license-information/. It returned HTTP 200 with only a 57-character body, a bare URL: https://www.crossref.org/documentation/retrieve-metadata/. I did not follow it, because it is a parent index page and not plainly the page you asked for. Tell me if you want it fetched.
- Not read: https://www.crossref.org/learning/public-data-file/. It returned HTTP 200 with a bare URL body pointing to the services page above, which I did read.

**(1) License or terms for Crossref metadata**
- Not determined. The license page was not read, so I cannot confirm facts/no-copyright, CC0, or abstract exceptions from a source.
- The public data file page's footer says: "The content of this site is licensed under a Creative Commons Attribution 4.0 International License." That covers the website content, not explicitly the metadata.

**(2) Distribution and latest release**
- Page section "2026 Public data file" links to:
  - Release notes: https://doi.org/10.64000/7s70g-drz77
  - Public data file: https://doi.org/10.13003/nggf-vt1j
  - Data file sample: https://academictorrents.com/details/f692802461d1277d14551526ecb292a9637af254
- The page says: "this year the file weighs in at 208 GB and contains metadata for 180 million records, or all Crossref records registered up to and including part of March 2026."
- Requester Pays S3 and torrent for the full file are not mentioned. Academic Torrents is linked only for the sample.
- Release name: "2026 Public data file". No exact filename is given.
- Page metadata says "Last updated: 2024-March-07", which conflicts with the 2026 content. Treat the date as unreliable.

**(3) Format**
- "The records are in JSON-lines."
- "Decompressing the .tar.gz files will take you several hours." So the files are .tar.gz archives of JSON-lines.
- The page also lists experimental repackers (Packer for JSON-L, dois2SQLite, a Rust SQLite packer, and a labs data-file API) at https://gitlab.com/crossref/labs.

**(4) Exceptions, REST API, polite pool, rate limits**
- The public data file page says nothing about abstracts or references.
- It says: "Metadata is supplied by our members and, as such, not all records have the same completeness or quality of metadata."
- It does not mention https://api.crossref.org/works, the polite pool, or rate limits. The license page (unread) may cover these.
- A related page linked from the public data file page, not fetched: https://www.crossref.org/documentation/retrieve-metadata/rest-api/tips-for-using-public-data-files-and-plus-snapshots/
```

## Web-fetch report 2 (Crossref follow-up)

```
Follow-up report. The dedicated license page still returns only a pointer, but the metadata retrieval index page has a full Licensing section, so the answer below comes from there.

**URLs read**
- https://www.crossref.org/documentation/retrieve-metadata/rest-api/rest-api-metadata-license-information/ returned HTTP 200 with a 57-character body, a bare URL: https://www.crossref.org/documentation/retrieve-metadata/. This is the same result as before, so this page's content is unknown to me.
- https://www.crossref.org/documentation/retrieve-metadata/ (HTTP 200, read in full, "Last updated: 2025-October-16")
- https://www.crossref.org/documentation/retrieve-metadata/rest-api/tips-for-using-public-data-files-and-plus-snapshots/ returned HTTP 200 with a bare URL body pointing to https://www.crossref.org/documentation/retrieve-metadata/bulk-downloads/. I followed it because it is the same host and the same content, and the index page links to it as "Public data files and snapshots".
- https://www.crossref.org/documentation/retrieve-metadata/bulk-downloads/ (HTTP 200, read in full, "Last updated: 2025-October-20")
- Earlier: https://www.crossref.org/services/metadata-retrieval/public-data-file/ ("Last updated: 2024-March-07" on the page, but it lists the 2026 file)

**(1) Terms governing metadata reuse** (from the index page, "Licensing" section, https://www.crossref.org/documentation/retrieve-metadata/)
- "Almost all of the metadata we hold is reusable without restriction, with the exception of abstracts which are subject to publisher or author copyright."
- "The majority of metadata is considered to be 'facts' which are not copyrightable and are thus in the public domain (CC0)."
- "We release any Crossref-generated data, including aggregations, as public domain material."
- Summary table: "Bibliographic metadata, including references" = "Facts, not subject to copyright"; "Crossref-generated data" = "CC0"; "Open Funder Registry, Retraction Watch database" = "CC0"; "Abstracts" = "Copyright held by publisher or author".
- The site content itself is under CC BY 4.0 (footer of each page).

**(2) Abstracts and references**
- Abstracts are the stated exception (see above). The page says: "The agreement we have with our members permits us to distribute abstracts, but they retain the license under which they were published."
- References are listed under bibliographic metadata as facts, not subject to copyright. The page does not say they are an exception.

**(3) Bulk distribution** (from https://www.crossref.org/documentation/retrieve-metadata/bulk-downloads/ and the public data file page)
- "Once a year we release files that include the metadata for all Crossref-registered DOIs. We typically release this as a `tar` file and distribute it via Academic Torrents, with the metadata in JSONL format."
- AWS Requester Pays: "Since 2023, the public data file has also been available via a 'Requester Pays' option." Bucket: `api-snapshots-reqpays-crossref`. Requires `--request-payer requester`. The page says: "The 2025 file is approximately 200 GB."
- Torrent DOI for the most recent file: https://doi.org/10.13003/nggf-vt1j
- Latest release per the public data file page (https://www.crossref.org/services/metadata-retrieval/public-data-file/): "2026 Public data file", release notes https://doi.org/10.64000/7s70g-drz77. It says "this year the file weighs in at 208 GB and contains metadata for 180 million records". The bulk-downloads page is dated 2025-October-20 and still describes the 2025 file, so it is stale on this point.
- Format: "The records are in JSON-lines." The public data file page also says "Decompressing the .tar.gz files will take you several hours." The bulk-downloads page calls it a `tar` file.
- Monthly Plus snapshots (paid, API token required): JSON as tar.gz at https://api.crossref.org/snapshots/monthly/latest/all.json.tar.gz, using header `crossref-api-key: Bearer [API token]`. The page says "The snapshots are very large (>200GB)."

**(4) REST API and polite pool** (from the index page, "Access and authentication")
- The REST API is documented at https://www.crossref.org/documentation/retrieve-metadata/rest-api/. The index links it, and it is documented on the bulk-downloads page with examples.
- Exact endpoint form in the docs is `https://api.crossref.org/v1/works` (with `filter`, `rows`, and `cursor`), not `api.crossref.org/works` without `/v1`. Example from the page: `https://api.crossref.org/v1/works?filter=from-update-date:2025-01-01,until-update-date:2025-01-31&rows=0`
- Polite pool guidance: "We recommend that you identify yourself by providing an email address. This helps us in the unlikely event that your use of the API causes a problem."
- Access table: "Public | No authentication or identification." / "Polite | Email address in a request parameter or agent header." / "Metadata Plus | API key in the `crossref-api-key` header."
- No rate-limit numbers appear on these pages. The REST API access page (https://www.crossref.org/documentation/retrieve-metadata/rest-api/access-and-authentication/) is the likely place for them, but I have not read it. I can fetch it if you want.
```

## DS-P3-03 — dataset-engineer

```
STATUS: FAILED. Full `sbt check` stopped at the format check because of 1 unformatted file in modules/core, which is not my tree. Everything in the datasets tree passes.

OWNER: dataset-engineer
WORK ORDER: DS-P3-03 (add Crossref as the third enrichment dataset)

FILES CREATED:
- /Users/abdulswork/Desktop/scholarchain/datasets/samples/crossref/crossref-works-sample.jsonl
  - Synthetic, 2 records, 1353 bytes, sha256 4e9477f30d603c98936d35492255b007a2e7e41c55e7d7ba52badb9b171c9cd8.
  - Each line is a REST API works message: `status`, `message-type: work`, `message-version`, `message`, with `_synthetic: true` at the top level.
  - `message` has: `DOI` 10.5555/example.0001 and .0002, `title[]`, `author[]` with `given`/`family` (one author carries ORCID https://orcid.org/0000-0002-1825-0097), `container-title[]`, `issued.date-parts`, and `reference[]` (record 2 cites record 1 by DOI).
  - There is no `abstract` field.
- /Users/abdulswork/Desktop/scholarchain/datasets/licenses/crossref.md: cites all five URLs and both DOIs from the work order, quotes the licensing text, and states the rule that `abstract` is dropped.
- /Users/abdulswork/Desktop/scholarchain/datasets/schemas/crossref.md: checked against the synthetic sample only. Unverified items:
  - the field layout of the real 2026 file;
  - whether public-data-file lines carry the envelope or only the `message` object.
  - It also carries the note "metadata is supplied by members; completeness varies".

FILES MODIFIED:
- /Users/abdulswork/Desktop/scholarchain/datasets/dataset-manifest.yaml: new `crossref` entry (role enrichment).
  - license: the exact string from the work order.
  - snapshot: 2026 Public data file, with the release-notes DOI and the Academic Torrents DOI.
  - size_estimate: "SOURCE-STATED 208 GB, 180 million records", not measured by us.
  - checksums: the sample checksum above, and `full_snapshot: UNVERIFIED-to-be-recorded-on-download`.
  - subset_rule: drop `abstract` from every record; seed n/a.
  - update_method: names the Requester Pays bucket `api-snapshots-reqpays-crossref` with `--request-payer requester`, as a step the human runs.
  - REST API rate limits are marked UNVERIFIED.
- /Users/abdulswork/Desktop/scholarchain/datasets/scripts/download.sh:
  - Adds `--dataset crossref`. It is a dry run by default and exits 2 without `--url`, even in a dry run.
  - The polite-pool email comes only from env `SCHOLARCHAIN_CROSSREF_MAILTO`. It is added as `mailto=` to api.crossref.org URLs. If unset, the script prints a note saying "UNVERIFIED-to-configure". No email is hardcoded.
  - Any `?query` is removed from the output filename.
  - The single guarded curl line is unchanged.
- /Users/abdulswork/Desktop/scholarchain/datasets/tests/src/test/scala/scholarchain/datasets/DatasetManifestContractSuite.scala: 2 new tests.
  - Crossref sample shape: works message, 10.5555 DOIs, title, container-title, date-parts, reference, given/family, only the fictional ORCID, no `abstract`.
  - Manifest and script: the crossref entry's subset_rule and license mention abstracts; download.sh has the crossref case and the `--url` requirement; no hardcoded mailto email.
- make-samples.sh is unchanged. It reads every sample path from the manifest, so it already picks up Crossref.

COMMANDS RUN:
- Dry runs of `download.sh`:
  - crossref without `--url`: rc=2, "--url is required for crossref".
  - crossref with `--url`, with and without the env var: rc=0, dry run only, no network.
  - dblp: still a dry run.
- `bash -n datasets/scripts/download.sh`: OK.
- `PATH="$HOME/Downloads/sbt/bin:$PATH" sbt -batch datasets/scalafmtAll datasets/test`: reformatted 1 file, tests passed.
- `bash datasets/scripts/make-samples.sh`: 3 samples skipped as already staged, crossref staged. Exit 0.
- `PATH="$HOME/Downloads/sbt/bin:$PATH" .claude/hooks/run-sbt-check.sh`: FAILED, exit 1.
- `sbt -batch datasets/scalafmtCheckAll datasets/Test/compile`: success.

TEST RESULTS: `datasets/test` gives Passed: Total 10, Failed 0, Errors 0, Passed 10.

VALIDATION RESULTS:
- `sbt check` failed with `[error] (core / Compile / scalafmtCheck) scalafmt: 1 files must be formatted (/Users/abdulswork/Desktop/scholarchain/modules/core)`.
- That is modules/core only, not my tree. Because the check stopped there, the rest of `check` (including the aggregated tests) did not run under the alias.
- The datasets project passes its format check and its tests separately.

ASSUMPTIONS:
- "REST API works-message format" means the full envelope per line (`status`, `message-type`, `message`).
- Requiring `--url` for crossref also applies to dry runs.

RISKS:
- I did not run the new tests against the tree before the change to watch them fail. They read files that did not exist before, so they could not have passed.
- When `SCHOLARCHAIN_CROSSREF_MAILTO` is set, the dry-run output prints the full URL, which includes that email.
- Real file layout, rate limits, and the full-snapshot checksum are still unverified.

MANUAL ACTION REQUIRED:
- The modules/core formatting failure needs the domain-engineer (`sbt core/scalafmtAll`).
- Any Requester Pays download is billed to the requester and is run by the human.

BLOCKED-ON OWNER: None for the datasets work. The full `sbt check` pass depends on domain-engineer fixing modules/core formatting.
BLOCKED-ON EVIDENCE: The scalafmtCheck error line above.
NEXT GATE: Once the core formatting is fixed, re-run `.claude/hooks/run-sbt-check.sh`, then manifest review.
```

## DM-P3-02 — domain-engineer

```
STATUS: COMPLETE

OWNER: domain-engineer

WORK ORDER: DM-P3-02. Compile, format, and test the DM-P3-01 core contracts. Also did optional items m4 and m3.

FILES CREATED:
- /Users/abdulswork/Desktop/scholarchain/modules/core/src/main/resources/scholarchain-reference.conf (renamed from reference.conf, m4; it now carries the m3 comment)

FILES MODIFIED (none existed before DM-P3-01, so all are still untracked):
- /Users/abdulswork/Desktop/scholarchain/modules/core/src/main/scala/scholarchain/core/config/ScholarChainConfig.scala: added `ConfigLoader.ReferenceResource = "scholarchain-reference.conf"`. It is now used for the classpath lookup, the error message and the parse source label. Updated the scaladoc, and added a scaladoc to `EntityResolutionConfig` saying the 0.85 and 0.6 thresholds are uncalibrated placeholders.
- /Users/abdulswork/Desktop/scholarchain/modules/core/src/test/scala/scholarchain/core/ConfigContractSuite.scala: new test "defaults load from scholarchain-reference.conf, not a generic reference.conf". It would not compile before the rename because `ReferenceResource` did not exist. Two test names now say scholarchain-reference.conf.
- scalafmt reformatted 7 core sources: StableHash, Enums, Validation, Records, Ids, ConfParser, ScholarChainConfig, and the test sources. Formatting only.
- Deleted: /Users/abdulswork/Desktop/scholarchain/modules/core/src/main/resources/reference.conf (by rename).

COMMANDS RUN:
1. `PATH="$HOME/Downloads/sbt/bin:$PATH" sbt -batch core/scalafmtAll core/test`: reformatted 2 main and 5 test sources. Compiled cleanly with fatal warnings and no errors. 51 passed, 0 failed.
2. First `.claude/hooks/run-sbt-check.sh`: FAILED. The only failure was the scalafmt check on ScholarChainConfig.scala after my m3/m4 edits.
3. `sbt -batch core/scalafmtAll`: reformatted 1 source.
4. Second `PATH="$HOME/Downloads/sbt/bin:$PATH" .claude/hooks/run-sbt-check.sh`: "run-sbt-check: sbt check PASSED; result recorded at .claude/state/sbt-check-last".

TEST RESULTS (final check):
- core: 52 passed, 0 failed. SerializationContractSuite 28, ValidationContractSuite 10, ConfigContractSuite 8, StableIdContractSuite 6.
- datasets: DatasetManifestContractSuite 10 passed.
- tests: BuildMarkerSuite 2 passed.
- markTestRun wrote .claude/.last-test-run (suites=6, passed=64).

VALIDATION RESULTS:
- Frozen JSON and golden IDs: no changes needed. All frozen values matched the actual output on the first compile.
- Contract versions: none changed. Serialization and config contracts are still version 1. Only the resource file name changed (first version, not yet consumed), so no migration note is needed.

ASSUMPTIONS:
- The m4 rename is allowed now because nothing outside core reads the resource. I grepped hadoop, spark, storage, rag, services, entity-resolution and tests and found no references to reference.conf.

RISKS:
- Wording in CLAUDE.md Security invariant 1 says approved placeholders live "in `reference.conf` defaults". The file is now scholarchain-reference.conf. I read it as the same kind of defaults file, but factory-engineer may want to adjust the wording. That is a constitutional change; I have not made it.
- Future downstream consumers must load config through `ConfigLoader.load` or `ConfigLoader.ReferenceResource`, not a hard-coded "reference.conf". There are none today.
- The 0.85 and 0.6 thresholds are uncalibrated (now labelled in the code and the conf file). entity-resolution-engineer must supply calibrated values.

MANUAL ACTION REQUIRED: None. The human commits when ready.

BLOCKED-ON OWNER: None

BLOCKED-ON EVIDENCE: None

NEXT GATE: Code review of modules/core/** (DM-P3-01 plus DM-P3-02), then human commit.
```

## Orchestrator `sbt check` after DS-P3-03 and DM-P3-02

Command: `PATH="$HOME/Downloads/sbt/bin:$PATH" .claude/hooks/run-sbt-check.sh` (cwd: repository root, HEAD 0e59571). Tail of output, ANSI codes removed:

```
Test run scholarchain.core.SerializationContractSuite finished: 0 failed, 0 ignored, 28 total 0.169s
Test run scholarchain.core.ValidationContractSuite finished: 0 failed, 0 ignored, 10 total 0.013s
Test run scholarchain.core.ConfigContractSuite finished: 0 failed, 0 ignored, 8 total 0.037s
Test run scholarchain.core.StableIdContractSuite finished: 0 failed, 0 ignored, 6 total 0.013s
[info] Passed: Total 52, Failed 0, Errors 0, Passed 52
Test run scholarchain.tests.BuildMarkerSuite finished: 0 failed, 0 ignored, 2 total 0.107s
[info] Passed: Total 2, Failed 0, Errors 0, Passed 2
[info] markTestRun: wrote /Users/abdulswork/Desktop/scholarchain/.claude/.last-test-run (suites=6, passed=64)
[success] Total time: 1 s, completed Nov 23, 2026, 5:09:18 PM
run-sbt-check: sbt check PASSED; result recorded at .claude/state/sbt-check-last
exit=0
```
