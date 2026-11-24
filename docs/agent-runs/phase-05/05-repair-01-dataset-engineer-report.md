# Phase 5 repair 01: dataset-engineer report (verbatim)

## Phase 5 repair 01 (dataset-engineer): sample extension

**STATUS:** FAILED. The `sbt check` failure is the expected downstream breakage this work order predicted. Two other owners have to update their tests:
- `entity-resolution-engineer`: the committed review queue and the pair counts.
- `hadoop-engineer`: the pinned sample counts.

The dataset validation tests pass, 12 of 12.

**Exact result line** from `JAVA_HOME=/Library/Java/JavaVirtualMachines/temurin-17.jdk/Contents/Home .claude/hooks/run-sbt-check.sh`:
`run-sbt-check: sbt check FAILED with exit 1; report the output above as FAILED.`

Failures:
- `(hadoop / Test / test) sbt.TestsFailedException: Tests unsuccessful`. Hadoop: Total 56, Failed 3, Passed 53.
- `(entityResolution / Test / test) sbt.TestsFailedException: Tests unsuccessful`. Entity resolution: Total 59, Failed 2, Passed 57.
- Datasets: Total 12, Failed 0. One other project: 63 of 63 passed. Another project: 33 of 33 passed.

**OWNER:** dataset-engineer

**WORK ORDER:** Phase 5 repair 01. Extend the committed samples so the review queue has at least 200 pairs, with a realistic mix of hard cases.

### FILES CREATED
None.

### FILES MODIFIED
All under `/Users/abdulswork/Desktop/scholarchain/datasets/`:
- `samples/openalex/openalex-works-sample.jsonl`
- `samples/crossref/crossref-works-sample.jsonl`
- `samples/dblp/dblp-sample.xml`
- `dataset-manifest.yaml`: checksums, byte sizes and record counts, plus a revision-2 header comment.
- `schemas/dblp.md`, `schemas/crossref.md`, `schemas/openalex.md`: one line each on the new variants, marked UNVERIFIED for the real sources.
- `tests/src/test/scala/scholarchain/datasets/DatasetManifestContractSuite.scala`: two new tests.
  - The manifest's `records` and `bytes` must match each committed sample.
  - The original records must stay first, dblp must keep its `</dblp>\n` ending and raw Latin-1 diacritics, and the only ORCID-shaped iD in any sample must be the fictional `0000-0002-1825-0097`.

`orcid/orcid-record-sample.xml` is unchanged. The entity-resolution `SampleLoader` reads only these four fixed files and takes one ORCID record per file. Adding ORCID works would also break the `p.works.single` assertions in hadoop's `ParsersSuite`.

The new records are appended after the original ones, which keep their content and order. That keeps `ParsersSuite` and the dataset tests passing.

### New per-source counts (sha256 / bytes / records)
| Source | sha256 | Bytes | Records |
|---|---|---|---|
| dblp | `156d1460082a5e4c808bb836212acc5eb7c3951456859adc42f40f748a92623d` | 2803 | 9 (was 3): 5 works + 4 `www` |
| openalex | `c0c27ea2990f2d0bd93bba7bd652fe34080b53bb9be3b4a9589389d9a4a3638b` | 3787 | 6 (was 2) |
| crossref | `9c73bb4ce20249e2cadd162890311b33a58119912b9dadba906577db89b21df5` | 4233 | 7 (was 2) |
| orcid (unchanged) | `8083bcd50c99cd76c95f02a0e01fa60be900a94a60a448ceb54a0defc3abb4e6` | 1857 | 1 |

### Expected entity-resolution input
- **Researcher records:** 35, made of 30 author mentions, 4 dblp `www` profiles and 1 ORCID profile. Exhaustive pairing gives 595 pairs.
- **Work records:** 19 (OpenAlex 6, Crossref 7, dblp 5, ORCID 1). Exhaustive pairing gives 171 pairs.
- **Total:** 766 candidate pairs.
- **Queue as generated:** the run hit the existing `ReviewQueue.Target` cap of 200, split 133 researcher and 67 work.
- **Hadoop local run** (`hadoop/run` into the scratchpad): mentions 30, profiles 5, works 19, rejects 0, accounting OK in every job.

### Hard-case groups (no labels written)
**Works**
- **WG1** "A Synthetic Study of Example Graphs", the original records: OpenAlex W0000000001, Crossref 10.5555/example.0001, dblp `journals/exj/AuthorA24`, ORCID put-code 1.
  - Hard negative: dblp `conf/exconf/AuthorA23ws` "... (Extended Abstract)." (2023, venue ExWS@ExConf, no DOI).
- **WG2** "Fictional Methods for Placeholder Matching", the original records: OpenAlex W0000000002, Crossref example.0002, dblp `conf/exconf/AuthorB24`.
  - Hard negative: Crossref 10.5555/example.0007 "..., Part II" (2025).
- **WG3** "Graph Partitioning for Imaginary Archives":
  - OpenAlex W0000000003: DOI `https://doi.org/10.5555/example.0003`, year 2022.
  - Crossref `10.5555/EXAMPLE.0003`: upper-case DOI, `<i>Imaginary</i>` markup, year 2023, venue "Proceedings of the Fictional Conference on Data Systems".
  - dblp `conf/fcds/FictitiaE23`: no DOI, lower-case title, year 2023, venue acronym "FCDS".
  - The OpenAlex year is one less than the others.
- **WG4** "Placeholder Embeddings Revisited: A Fictional Survey":
  - OpenAlex W0000000004 uses the `https://doi.org/` form.
  - Crossref uses the bare `10.5555/example.0004` and a lower-case title.
  - dblp `journals/exj/PlaceholderB24` uses `https://dx.doi.org/`, a " - " separator in the title, and the abbreviated venue "J. Fict. Ex." against Crossref's "Journal of Fictional Examples".
- **WG5** authoritative-ID conflict: "On the Synthesis of Fictional Benchmarks" (2021) appears with Crossref DOI 10.5555/example.0005 and OpenAlex W0000000005 DOI 10.5555/example.0006. Same title, different DOIs.
- **WG6** unrelated works, for negatives: OpenAlex W0000000006 "Notes on Invented Citation Networks" (example.0008) and Crossref 10.5555/example.0009 "Soil Models for Invented Planets".

**Researchers**
- **RG1** Example Author B shares ORCID `0000-0002-1825-0097` across sources: the original mentions, the ORCID profile, plus new WG4 mentions in Crossref, dblp (with `orcid` attribute) and OpenAlex (initials "E. Author B", OpenAlex author A0000000002).
- **RG2** Mira Fictitia:
  - OpenAlex A0000000010 "Mira Fictitia" (WG3).
  - Crossref given "M." family "Fictitia": initial against the full first name.
  - dblp "Mira Fictitia" (WG3), plus the dblp `www` profile `homepages/00/0002`.
- **RG3** Zoë Exampleström: OpenAlex (UTF-8) and dblp (raw ISO-8859-1 bytes) against Crossref "Zoe Examplestrom" with the diacritics stripped.
- **RG4** Rhea Placeholder: OpenAlex "Rhea Q. Placeholder" with a middle initial, against Crossref and dblp "Rhea Placeholder".
- **RG5** name order: OpenAlex "Invented, Theo" (Last, First) against Crossref "Theo Invented" (WG5, the DOI-conflict pair).
- **RG6** two different people with the same name:
  - OpenAlex "Jordan Sample" (A0000000020, Imaginary Institute of Technology, 2022, citation networks).
  - Crossref "Jordan Sample" (Placeholder Polytechnic, 2019, geoscience).
  - dblp homonym profiles "Jordan Sample 0001" (`homepages/00/0003`) and "Jordan Sample 0002" (`homepages/00/0004`).
- **RG7** near-identical names: "Example Author A", "Example Author B" and "Example Author C" across the original works, the WG1 extended abstract (Author A) and the WG2 Part II (Author C).

### Test changes the orchestrator must route (I did not edit `modules/**`)
Observed values come from the check log, and the new totals from the hadoop local run.

**hadoop-engineer**, `modules/hadoop/src/test/scala/scholarchain/hadoop/PipelineIntegrationSuite.scala`:

Test "full pipeline on the committed samples ...":
- line 46: `(3L, 3L, 0L)` becomes `(9L, 9L, 0L)`. Observed.
- c2 `(5L, 5L)` becomes `(14L, 14L)`. From the run counters.
- `works.size` 7 becomes 19.
- export `pairs` 6 becomes 12.
- export `teams` 7 becomes 19.
- The `doi:10.5555/example.0001` assertion `(4, true, false)` is unchanged.

The suite stops at the first failing assertion in a test, so only line 46 was observed in the check. The other values are from the run output. Other changes in that run: identifiers 33 lines, candidates 79.

Test "dblp extraction with tiny splits ...":
- line 104: `(5L, 3L, 2L)` becomes `(11L, 9L, 2L)`. Observed.
- `tiny.jobs.head.counters(Ctr.Input)` 5L becomes 11L. Derived, not observed.

Test "mappers count and reject a truncated dblp record ...":
- `List(4L, 3L, 1L, 1L)` becomes `List(10L, 9L, 1L, 1L)`. Observed.
- The c2 list `(3,2,1,1,1,1)` should be unchanged because that test copies only ORCID and a synthetic Crossref file. Not observed, since the test stopped at the earlier assertion.

**entity-resolution-engineer**:
- `ReviewQueueSuite.scala:43`: `Map("researcher" -> 91, "work" -> 21)` was observed as `Map("researcher" -> 133, "work" -> 67)`, the 200-pair cap. Line 44, `entries.size < ReviewQueue.Target`, also no longer holds, and the test name ("14 researcher and 7 work records") is now wrong.
- `ReviewQueueSuite.scala:19`: the committed `modules/entity-resolution/gold/review-queue-v1.jsonl` must be regenerated.
- The "Sample-size note" in `modules/entity-resolution/gold/README.md` is out of date.

### COMMANDS RUN
- `python3 -I <scratchpad>/extend.py <repo>`: appends the records.
- `shasum -a 256` and `wc -lc` on the samples.
- `sbt -batch "datasets/test" "hadoop/run --out <scratchpad>/pipe"` (JDK 17). Datasets 12/12 passed. The pipeline run succeeded with zero rejects.
- `JAVA_HOME=... .claude/hooks/run-sbt-check.sh`: FAILED, exit 1, as above.

### TEST RESULTS
- `DatasetManifestContractSuite`: 12 run, 0 failed.
- Hadoop: 56 total, 3 failed, all three in `PipelineIntegrationSuite` because of the pinned counts.
- Entity resolution: 59 total, 2 failed, both in `ReviewQueueSuite`.

### VALIDATION RESULTS
- Every manifest sha256, byte size and record count matches the committed files (checked by the new test).
- All samples are under 5 KB, far below the 64 KiB test limit and the 5 MB rule.
- The only ORCID iD in any sample is the fictional example iD.
- All new DOIs use the Crossref test prefix 10.5555, and all URLs are on example.org.
- All people and works are synthetic.

### ASSUMPTIONS
- Appending to the four fixed files is the only way to grow the entity-resolution input without code changes, because `SampleLoader.Files` is hard-coded.
- The existing licence records still apply unchanged, since the content is synthetic.
- Sampling is hand-written and deterministic, so no seed applies.

### RISKS
- The 200-pair cap means the stratified queue may not include every hard-case group. The entity-resolution reviewer should check coverage against the list above.
- The raw Latin-1 diacritic in dblp is parsed correctly by Hadoop (zero rejects). The dblp schema note records that the real dump uses entity references.

**MANUAL ACTION REQUIRED:** None.

**BLOCKED-ON OWNER:** hadoop-engineer (the `PipelineIntegrationSuite` expectations) and entity-resolution-engineer (`ReviewQueueSuite`, regenerating `review-queue-v1.jsonl`, the README note).

**BLOCKED-ON EVIDENCE:** the full check log is at `/private/tmp/claude-503/-Users-abdulswork-Desktop-scholarchain/40904444-b8f0-4ac0-aea6-f7a9c57a88f9/scratchpad/check.log`. The failing lines are `ReviewQueueSuite.scala:19` and `:43`, and `PipelineIntegrationSuite.scala:46`, `:104`, and the `List(4L, 3L, 1L, 1L)` assertion near line 158.

**NEXT GATE:** after those two work orders, `sbt check` passes on the final tree, followed by manifest review.

---
Orchestrator note: both downstream breakages were fixed in this repair; final check `seq=189` PASSED.
