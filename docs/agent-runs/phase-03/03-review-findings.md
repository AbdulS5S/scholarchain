# Phase 3 review 1 — code-reviewer (verbatim)

Verdict: **REQUEST-CHANGES** (also BLOCKED-ON `sbt check` evidence; sbt was not installed).
Repairs: `05-repair-01-*` (M3), `05-repair-02-*` (M1, m3, m4, plus Crossref).

On M2 (golden-value provenance), the authors' reports (01-agent-report.md) state:
the golden IDs were computed with an independent Python re-implementation of the
hash framing, and the sample sha256 values with `shasum -a 256` on the actual
files. The first real `sbt check` (02-command-output/sbt-check-final.txt) shows
every frozen value matching the actual output.

```
STATUS: COMPLETE (review done; the gate verdict depends on `sbt check` evidence that does not exist yet)

OWNER: code-reviewer

WORK ORDER: Review of DS-P3-01 (dataset-engineer, datasets/**) and DM-P3-01 (domain-engineer, modules/core/**), uncommitted against HEAD 0e59571

FILES CREATED: None
FILES MODIFIED: None
COMMANDS RUN: None (no Bash). I used Read, Grep and Glob only.

TEST RESULTS: None. `sbt check` is BLOCKED because sbt is not installed. Nothing has been compiled, formatted or tested. Every compile, format and test outcome below is a prediction from reading the code and is UNVERIFIED.

VALIDATION RESULTS

Verdict: REQUEST-CHANGES. It is also BLOCKED-ON `sbt check` evidence.

Ownership: every changed path is under datasets/** (dataset-engineer) or modules/core/** (domain-engineer). The deleted `.gitkeep` files are also in owned trees. Nothing outside those trees changed. `modules/core/target/` and `datasets/tests/target/` exist but are gitignored output. The streams logs I checked are empty, so they show no compile.

Module boundaries: core depends only on upickle and munit (project/Dependencies.scala:29). There is no AWS SDK, HTTP, Hadoop or Spark code in core. OK.

Secrets: none found. reference.conf holds only placeholders, the secret field is a Secrets Manager name or `local-placeholder-not-a-secret`, and the manifest S3 prefixes use `${SCHOLARCHAIN_RAW_BUCKET}`. OK.

MAJOR

M1. `scalafmtCheckAll` will almost certainly fail. `.scalafmt.conf:3` sets `maxColumn = 100`, and many lines are longer and not string literals scalafmt would leave alone, so the check fails on the first step of `sbt check`. Examples:
- modules/core/src/main/scala/scholarchain/core/Validation.scala:32, :154, :159
- modules/core/src/main/scala/scholarchain/core/Ids.scala:110
- modules/core/src/main/scala/scholarchain/core/config/ScholarChainConfig.scala:73, :97, :168
- modules/core/src/main/scala/scholarchain/core/config/ConfParser.scala:17
- modules/core/src/test/scala/scholarchain/core/Fixtures.scala:21, 37, 39, 40, 50, 68, 107
- modules/core/src/test/scala/scholarchain/core/StableIdContractSuite.scala:28, 30
- datasets/tests/src/test/scala/scholarchain/datasets/DatasetManifestContractSuite.scala:52, 53, 58, 110, 125

Each owner must run `sbt scalafmtAll` once sbt is available.

M2. The golden values have no recorded source. Because sbt never ran, nothing shows where these came from:
- the hard-coded derived IDs in StableIdContractSuite.scala:15-20 and the frozen JSON in SerializationContractSuite.scala:37-57 (for example `run:sc:v1:aafd70f0878e4745a32dfd7067cce016`, `work:sc:v1:6733e070...`, `gedge:sc:v1:373f29fb...`)
- the sample sha256 and byte counts in datasets/dataset-manifest.yaml:18-19, :42-43, :66-67

CLAUDE.md says reported numbers must come from recorded output. The authors must say how each value was computed. If they were not computed by running the code, the tests will fail. Status: UNVERIFIED. The frozen JSON also assumes upickle 4.4.3 writes `None` as `null` and doubles as `0.4` or `0.85`. That is plausible but UNVERIFIED.

M3. datasets/scripts/download.sh:48 can save a broken file and report OK. The line is `curl ... | head -c "$MAX_BYTES" > "$TMP" || true`. The `|| true` hides every curl failure (network drop mid-stream, `--fail` exits), not just the SIGPIPE from `head`. Without `--sha256`, a partial download is moved to the canonical name (for example `datasets/raw/dblp/dblp.xml.gz`) and reported "OK". The truncation note at line 56 only appears when SIZE >= MAX_BYTES. Even an intended capped fetch is stored under the full-snapshot filename with no marker on disk. Fix: capture curl's exit status separately (allow only 23 or SIGPIPE when truncation is intended), and give truncated files a distinct name or a sidecar marker.

MINOR

m1. The manifest path differs from the constitution. docs/agents.md names `datasets/manifest.yaml`, and the build.sbt:209 comment says the same. The file is `datasets/dataset-manifest.yaml`. It is still owned by dataset-engineer, but either it is renamed or the docs are amended through the orchestrator (factory-engineer and build-engineer).

m2. Placeholder config passes validation, so it does not fail fast. ScholarChainConfig.scala:169 accepts `000000000000` as an account ID, :172-173 accept `http://localhost` endpoints, and :183 accepts the local secret placeholder in any environment. A deployment missing its overrides would start on placeholders. Consider an `environment` key that rejects placeholders outside local.

m3. reference.conf:20-21 sets defaults of 0.85 (match) and 0.6 (review) in core. Thresholds are entity-resolution-engineer's calibration territory. They are acceptable as labeled placeholders, but they should be marked uncalibrated or required from ER policy, so they never act as silent production thresholds.

m4. ScholarChainConfig.scala:66 loads the classpath resource `reference.conf`. That name belongs to the Typesafe Config convention, and the sbt-assembly default strategy concatenates every `reference.conf` on the classpath. Any future dependency that ships one will break the restricted parser in job jars or services. A unique resource name such as `scholarchain-reference.conf` avoids this.

m5. Validation.scala has several gaps:
- `AuthorMention.orcid` is an unvalidated `Option[String]` (Records.scala:65).
- `GraphEdge.edgeId` is not checked against its derivation, and `evidenceIds` may be empty (:124-127). CoauthorEdge does check its ID.
- `EvidenceBundle.paths` may reference evidence or edge IDs that are not in `items` (:133-136).
- `MatchDecision.features` may be empty, and `outcome` is not checked against score and threshold (:114-118). That weakens invariant 3.
- `RecordedRunManifest` does not check for empty `pipelineVersion` or `configHash` (:157-159).
- String IDs (venueId, institutionId, topicId, mentionId, nodeId) have no format contract (invariant 1).

m6. Some behaviors have no test: GraphEdge identical endpoints, duplicate PublicationTeam IDs, `reviewThreshold > matchThreshold`, a `ConfigLoader.load` read error, and the `--max-bytes`/`--sha256` paths in download.sh.

m7. The schema notes say "Verified against: synthetic sample". That is circular, because the sample was written from the note. datasets/schemas/openalex.md:2 also lacks the "real source UNVERIFIED" caveat that dblp.md:2 has.

m8. download.sh:41 skips a re-run only when `--sha256` is given. Without it, every run fetches again. It is idempotent in result but not in network use. The scripts use `shasum` (download.sh:39, make-samples.sh:10), which minimal Linux images may lack. `sha256sum` is the common fallback.

NIT
- download.sh:12-16: a flag with no value crashes with "unbound variable" (`set -u`). `--max-bytes 0` passes the check, although the message says positive.
- download.sh:30: `basename` of a URL keeps query strings in the filename.
- DatasetManifestContractSuite.scala:60: the test name says "dblp as primary", but `role` is never checked.
- OpenAlex sample IDs (`W0000000001`, `A000000000x`) are probably unallocated, but that is UNVERIFIED.

Priority check results

1. Dataset gate. Nothing looks invented, and uncertain items are mostly marked UNVERIFIED or ESTIMATE:
- Snapshot, size and checksum fields are marked.
- The dblp and ORCID license statement pages are marked UNVERIFIED.
- The ORCID distribution URL is marked UNVERIFIED (manifest:74).
- Samples are synthetic and say so (manifest:2, `synthetic: true`, XML comments, `_synthetic`).
- DOIs use the 10.5555 example prefix.
- ORCID iD 0000-0002-1825-0097 appears only as ORCID's documented fictional example. It is in all three samples for cross-dataset linkage and is labeled at orcid-record-sample.xml:3 and orcid.md:5.
- The CC0-1.0 licenses for dblp, OpenAlex and the ORCID public data file match my knowledge. I could not fetch the sources, so they are UNVERIFIED by me.
- The OpenAlex and ORCID `source_url` values are not marked UNVERIFIED (manifest:32, :56). That is acceptable but worth confirming.

2. Core provenance and validation. Every top-level record carries `Provenance` or a non-empty `List[Provenance]`. The exception is RunManifest, which is the run root. Validation rejects each required case, and each has a test:
- empty provenance fields or an empty list (Validation.scala:45-53)
- confidence, score and threshold outside [0,1], including NaN (:27-28)
- unsupported schemaVersion (:30-32)
- malformed IDs and bad ORCID checksums at decode (Ids.scala codecs)
- unordered or identical pairs (:39-43, and CanonicalPair.of)
- startYear > endYear (:34-37)

I checked the ORCID MOD 11-2 checksum code by hand. It is correct.

3. Compile risks. Apart from formatting (M1), I found no likely compile errors and no `-Wunused`/`-Wvalue-discard`/`-Werror` problems:
- Imports are all used.
- Context bounds and `using munit.Location` parameters are used.
- Trait SAM givens, `export Validation.given`, opaque-type companion givens and Scala 3 lambda inference in `WireEnum.rw` should all compile.
- ujson reaches the datasets tests transitively through `upickle % Test`.
- LeftProjection `.exists` and `.getOrElse` are not deprecated.

Lowest-confidence spot: the multi-line `if ... then ... else` inside `List(...)` at ScholarChainConfig.scala:183-189. It should compile, but that is UNVERIFIED.

4. Scripts. There is no default full-corpus fetch: the default is a dry run with no network, and `--full` is capped at 1 MiB with HTTPS only. Writes go only to `datasets/raw/**` and `datasets/work/**`, both gitignored (.gitignore:12-13). make-samples.sh has no network access and is deterministic. The problem is M3.

5. Boundaries and hardcoding. The Scala code has no hardcoded buckets, endpoints, model IDs or account IDs. reference.conf holds only labeled placeholders (see m2 and m3). There are no secrets.

ASSUMPTIONS: The orchestrator's statement that sbt is unavailable is accurate. I have no author reports, so I could not check how the golden hashes or sha256 values were produced. upickle 4.4.3 is assumed to write `None` as `null`.

RISKS: The `sbt check` outcome is unknown. M1 makes a failure close to certain until formatting is applied. If M2's values were not computed by the code itself, contract tests will fail.

MANUAL ACTION REQUIRED: The human installs sbt, or provides an environment with it, so that `.claude/hooks/run-sbt-check.sh` can run.

BLOCKED-ON OWNER: domain-engineer (M1, M2 core values, m2-m6 core items) and dataset-engineer (M1, M2 manifest checksums, M3, m1, m7, m8). build-engineer and factory-engineer only if the manifest is not renamed (m1).

BLOCKED-ON EVIDENCE: A PASSED `sbt check` recorded in `.claude/state/sbt-check-last` on the final tree, and each author's account of how the golden IDs, frozen JSON and sample sha256 and byte values were computed.

NEXT GATE: The owners fix M1-M3 (and the MINOR items as they choose), run `sbt scalafmtAll`, then `.claude/hooks/run-sbt-check.sh` returns PASSED, followed by a re-review.
```
