# Repair 02 — review 2, code-reviewer (verbatim)

Verdict: **REQUEST-CHANGES** (one MAJOR finding, MJ1). Repaired in `05-repair-03-*`.

On m3 and m4 below: the orchestrator closed them in review 3 using the web-fetch
evidence in `05-repair-02-agent-report.md`.

```
STATUS: COMPLETE
OWNER: code-reviewer
WORK ORDER: Fresh focused re-review of the uncommitted tree vs HEAD 0e59571 under datasets/** and modules/core/**. Covers the Crossref provenance gate, whether M1 and M3 are resolved, and any new issues.
FILES CREATED: None
FILES MODIFIED: None
COMMANDS RUN: None (no Bash). I used Read, Grep and Glob only.

TEST RESULTS:
- The orchestrator's claim checks out against the recorded state. /Users/abdulswork/Desktop/scholarchain/.claude/state/sbt-check-last says `exit=0 status=PASSED seq=83 time=2026-11-23T23:09:18Z head=0e59571 source=run-sbt-check.sh`. /Users/abdulswork/Desktop/scholarchain/.claude/.last-test-run says `result=PASSED suites=6 passed=64 failed=0 skipped=0 git_head=0e59571...`.
- The per-module split (core 52, datasets 10, tests 2) is UNVERIFIED. The marker records only totals. I counted 10 `test(` blocks in DatasetManifestContractSuite.scala, which matches the datasets figure.

VALIDATION RESULTS

Verdict: REQUEST-CHANGES. There is one MAJOR finding (MJ1), a small remaining part of M3. Nothing else blocks.

Gate 1: Crossref provenance. PASS, with two attribution items I could not verify.
- License. Matches the source: facts / public domain (CC0), Crossref-generated data CC0, abstracts excepted under publisher or author copyright. See /Users/abdulswork/Desktop/scholarchain/datasets/dataset-manifest.yaml:81 and /Users/abdulswork/Desktop/scholarchain/datasets/licenses/crossref.md:2-6.
- Distribution. Matches: annual JSONL tar via Academic Torrents, and Requester Pays bucket `api-snapshots-reqpays-crossref`, run by the human and billed to the requester (manifest:84, :98).
- Size. Matches: "2026 Public data file", 208 GB, 180 million records. It is labelled SOURCE-STATED and "not measured by us" (manifest:83, :85).
- DOIs. Both DOIs match the supplied set (manifest:83, licenses/crossref.md:8).
- REST API. `https://api.crossref.org/v1/works` matches (manifest:84, licenses:9).
- No hardcoded email.
  - The polite-pool email comes only from `SCHOLARCHAIN_CROSSREF_MAILTO` (/Users/abdulswork/Desktop/scholarchain/datasets/scripts/download.sh:34-41).
  - An email-pattern grep over datasets/** (excluding target) and modules/core/src found no matches.
  - The suite asserts there is no `mailto=<addr>@` (DatasetManifestContractSuite.scala:158).
- Abstracts dropped.
  - The rule is in subset_rule (manifest:95), licenses:10 and schemas/crossref.md:5.
  - The sample has no `abstract` (I checked both lines of crossref-works-sample.jsonl), and the suite asserts it (Suite:140).
  - Caveat, see m1: nothing in the code enforces the drop yet.
- Sample.
  - It is synthetic, marked with `_synthetic: true`.
  - It uses the 10.5555 test prefix and ORCID's documented fictional iD 0000-0002-1825-0097.
  - Its sha256 and byte count are enforced by Suite:94-100 against manifest:90-91, and that suite passed.
- Schema note. It honestly marks the real file's layout and envelope as UNVERIFIED (schemas/crossref.md:2, :7).
- Core. `SourceType.Crossref` has wire "crossref" (/Users/abdulswork/Desktop/scholarchain/modules/core/src/main/scala/scholarchain/core/Enums.scala:17) and is tested (SerializationContractSuite.scala:79).

Gate 2: M1 and M3.
- M1 (formatting): RESOLVED. `sbt check` includes the format check and is recorded PASSED on head 0e59571.
- M3 (curl exit status, partial naming): MOSTLY RESOLVED, with one remaining issue (MJ1).
  - Fixed: curl and head exit codes are now captured separately via PIPESTATUS (download.sh:78-82).
  - Fixed: curl exit 23 or 141 is accepted only when SIZE equals the cap (:88-97).
  - Fixed: every other non-zero exit code fails and removes the temp file.
  - Fixed: a truncated fetch is stored as `$OUT.partial-$MAX_BYTES`, never under the canonical name (:52, :103-108).
- m4 (config rename): RESOLVED. `modules/core/src/main/resources/scholarchain-reference.conf` exists, and ConfigContractSuite.scala:13-15 asserts the resource name.
- m3 (thresholds): RESOLVED. scholarchain-reference.conf:20 says "UNCALIBRATED PLACEHOLDERS", and ScholarChainConfig.scala:17 references it.

Findings, ranked by severity:

MAJOR
- MJ1. /Users/abdulswork/Desktop/scholarchain/datasets/scripts/download.sh:79-97. The script decides whether a fetch was truncated from curl's exit status alone.
  - Failure case: a file that is larger than the cap but smaller than the cap plus the pipe buffer (about 64 KiB). curl can write the whole body into the pipe and exit 0 before `head` closes it.
  - Result: CURL_RC=0 and TRUNCATED=0, so a truncated file is stored under the canonical name. The sha256 check catches this only when `--sha256` is supplied.
  - A related ambiguity: SIZE == MAX_BYTES with rc 0 can't be told apart from a complete file of exactly that size.
  - Suggested fix: read `head -c $((MAX_BYTES+1))`. If SIZE > MAX_BYTES, cut the file to MAX_BYTES and mark it TRUNCATED, whatever curl's exit code.
  - Suite:172 checks for the literal `head -c "$MAX_BYTES"`, so the test needs updating in the same change.

MINOR
- m1. The abstract drop is policy only (manifest:95, licenses/crossref.md:10). download.sh does not strip `abstract`, so local `datasets/raw/crossref/**` copies keep copyrighted abstracts. These copies are gitignored generated output, not committed. Enforcement has to land downstream: the hadoop-engineer parser, plus a rejected or stripped-field provenance record. The orchestrator should create that hand-off work order. This is a boundary note, not a defect in this diff.
- m2. No behavioral test covers the M3 changes (exit-code handling, partial naming). Suite:161-179 checks only the script text.
  - CLAUDE.md asks for a test that fails before a behavior change and passes after it.
  - `--proto '=https'` prevents a hermetic file:// test. A test seam is needed, such as an overridable fetch command, or a documented waiver. The orchestrator decides which.
- m3. UNVERIFIED: which DOI is which. Manifest:83 and licenses:8 assign 10.13003/nggf-vt1j to Academic Torrents and 10.64000/7s70g-drz77 to the release notes. The verified sources list both DOIs but do not say which is which. Either confirm the mapping or label it UNVERIFIED.
- m4. UNVERIFIED: verbatim quotes. licenses/crossref.md:4-6 presents quoted sentences ("Almost all of the metadata we hold...", "Facts, not subject to copyright"). Their meaning matches the verified summary, but I cannot confirm the exact wording. Either confirm it against the fetched page or turn the quotes into paraphrase.

NIT
- n1. download.sh:55 and :109 print the full URL, including `mailto=<email>`, in dry-run and OK output. It is not a secret, but it is personal data in logs. Consider redacting it.
- n2. download.sh:49-50 strips the query string from the output name, so different api.crossref.org queries all land in `datasets/raw/crossref/works`. Without `--sha256`, a later query silently overwrites an earlier one.
- n3. manifest:84 says "tar/.tar.gz". The verified source says "JSONL tar file", so ".tar.gz" is a hedge that isn't sourced. It's harmless.

Ownership and boundaries:
- Every changed path sits under datasets/** (dataset-engineer) or modules/core/** (domain-engineer). That matches the ownership map, though I could not see the author report to confirm which agent wrote what.
- Deleted `.gitkeep` files are within those owners' areas.
- `datasets/work/**` and `**/target/**` are generated, and they don't appear in git status (ignored).
- Core adds no new module dependencies. The DAG is unaffected.

ASSUMPTIONS:
- The orchestrator's source summary (fetched 2026-11-23) is accurate. I had no web access.
- The git status snapshot is the complete changed set.

RISKS:
- MJ1 could record a truncated raw file as complete, which breaks provenance and checksum integrity for full downloads.
- The abstract drop isn't enforced until the downstream parser exists (m1).

MANUAL ACTION REQUIRED: None. Rerunning `sbt check` after the MJ1 fix is the next gate.
BLOCKED-ON OWNER: None
BLOCKED-ON EVIDENCE: None for the verdict. m3 and m4 need the fetched page text to close.
NEXT GATE: dataset-engineer fixes MJ1 and updates Suite:172, and optionally m2 through m4 and n1. Then `.claude/hooks/run-sbt-check.sh` runs on the final tree, followed by re-review. The orchestrator routes the m1 abstract-stripping hand-off to hadoop-engineer.
```
