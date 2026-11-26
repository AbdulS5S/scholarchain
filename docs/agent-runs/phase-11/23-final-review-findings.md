# Phase 11 work order 22: code-reviewer final review report (verbatim)

Copied by the orchestrator on 2026-11-26. Verdict: **REQUEST_CHANGES** (F1 major).
Orchestrator note: this report's F1-F5 are referred to as G1-G5 elsewhere, to avoid clashing with the original F1
in `04-review-findings.md`.

---

STATUS: COMPLETE

OWNER: code-reviewer

WORK ORDER: /Users/abdulswork/Desktop/scholarchain/docs/agent-runs/phase-11/22-final-review-work-order.md. This is the Phase 11 final review of the complete diff against 54fc436, with emphasis on round-2 repairs 08-12.

FILES CREATED: None
FILES MODIFIED: None
COMMANDS RUN: None. I have no shell and used only Read, Grep and Glob.

TEST RESULTS: I ran no tests. I checked the claims against /Users/abdulswork/Desktop/scholarchain/docs/agent-runs/phase-11/02-command-output/sbt-check-repair12-test-status.txt and sbt-check-repair12-test.txt:
- The status file shows `exit=0 status=PASSED seq=494 ... head=54fc436`, with result=PASSED, suites=60, passed=563, failed=0.
- The log has no `==> X` lines and no `Failed: Total` lines.
- The markTestRun per-project totals are 12, 82, 28, 103, 72, 68, 58, 119 and 21. They add up to 563, which matches log line 692491 `(suites=60, passed=563)`.
- AWS-tagged tests are excluded, as pending by human decision.

VALIDATION RESULTS

Verdict: **REQUEST_CHANGES**. One major finding (F1) is verified. It comes from repair 08 interacting with code that repair 09 said needed no change.

Status of the earlier findings:
- **R1, hadoop side: version bump FIXED, but it introduced F1.**
  - Model.scala:19 adds `KeyNormalizationVersion = 3` with a version history. Model.scala:25-26 sets Blocking and Candidates to "2".
  - The test is KeysSuite.scala:85-98. It uses an escaped `­`, and the version assertions fail if the change is reverted.
  - The grep matches the report: Names, Blocking.keys and Features are used only by BlockMapper/Logic Blocking and by Logic.scala:370 Candidates.
- **R1, ER side: FIXED.**
  - Text.scala:24 is `er-normalize-v2`, and Text.scala:76 pins `normalizeTextV3`.
  - Features.scala:25-26 adds `NormalizeVersion` and sets `er-features-v2`. Resolver.scala:210 records it on every decision.
  - Tests: NormalizationSuite.scala:55-67 (but see F3).
  - Policy versions and thresholds are unchanged (ScoringPolicy.scala:95, :117), so escalation rule 8 is respected.
  - The before and after gold-eval numbers in the report are identical. I did not re-check them against the raw eval files.
- **The `ReviewQueue.QueueFeatureVersion` pin (ReviewQueue.scala:123-133): acceptable.**
  - It keeps the frozen labeled queue's run_id. No committed artifact contains an `er-features-v*` string (grep).
  - The committed-equals-regenerated tests would fail if the pin were reverted to `Features.Version`. See NIT F4.
- **R2: FIXED.** ConfigAndUnicodeSuite.scala:126 is now ASCII `­`/`​`/`‍`/`﻿`/`⁠`, so the comment at :124 is true. Raw-codepoint grep: no match under tests/**.
- **R3: FIXED.** UnicodeAndMissingFieldsSuite.scala:57 and :59 use `​` and `　` escapes.
- **R4: FIXED.**
  - CoreEvidence.scala:50-87 builds one Provenance per (ref, run). Real ids come from `storage.SourceRef.parse`. Missing ids are marked with explicit `unresolved` / `rag-evidence:run-unresolved` markers. Version is `core-evidence-mapping.v2`.
  - Tests: Repair11Suite.scala:114 and :153. The exact-Provenance assertion for membership facts would fail under v1.
- **R6: FIXED (test only).**
  - ApiSuite.scala:177-194 (T5d) covers what the work order asked for. Production Ports.scala:139-161 is unchanged and correct.
  - The author admits the test was never red, which is acceptable for an untested existing path.
- **R7: FIXED.**
  - Chunking.scala:59-60 strips `\p{Cf}` and splits on `[\p{Z}\p{Cc}]+`. Version is `chunk-policy.v3`.
  - Test: ChunkingSuite.scala:93-104. It covers U+0085, U+0080 and U+009F, which would fail under `\p{Cntrl}`.
- **R8: FIXED.** Verification.scala:133 now says `(answer-claims.v5)`.
- **R5 and R9:** not routed; they remain residual for the human, as recorded in 14-repair-08-round2-work-orders.md.

New findings:

**F1. Severity: MAJOR. Owner: entity-resolution-engineer.**
- Location:
  - /Users/abdulswork/Desktop/scholarchain/modules/entity-resolution/src/main/scala/scholarchain/er/batch/SampleResolve.scala:77-78 and :98 (also scaladoc :31-32).
  - It interacts with /Users/abdulswork/Desktop/scholarchain/modules/hadoop/src/main/scala/scholarchain/hadoop/Pipeline.scala:111, where `out(s) = root / s"${name.stripPrefix("hadoop.")}-v${version}"`, and with Model.scala:25-26.
- Cause:
  - Repair 08 moved the Hadoop output directories from `blocking-v1/` and `candidates-v1/` to `blocking-v2/` and `candidates-v2/`.
  - SampleResolve still hard-codes `snapshot.resolve("candidates-v1/candidates")` and `"blocking-v1/blocks"`.
- Failure input: run the Hadoop local pipeline on the committed sample into `<snap>`, then run `entityResolution/runMain scholarchain.er.batch.SampleResolve <snap> <out>`. `partLines` throws `IllegalArgumentException: missing input directory: <snap>/candidates-v1/candidates` (SampleResolve.scala:50-51).
- Impact:
  - The Hadoop-to-ER stage handoff is broken: the deterministic ER batch entrypoint cannot consume fresh Hadoop output.
  - The run manifest's input labels (`hadoop:candidates-v1/...`) would also misstate the stage version.
  - No test catches it, because SampleResolveSuite.scala:53-54 builds its fixture with the hard-coded v1 directory names.
  - The repair 09 report's claim that "Hadoop's move to stage version '2' needs no change here" is false.
  - The grep found no other consumer of these directories (infra, spark and docs are clean). Spark reads only `graph-export-v1` and `teams-v1`, which did not change (CollaborationJob.scala:601).
- Fix:
  - Read `candidates-v2` and `blocking-v2` (ideally with a single named constant that matches the Hadoop stage version), and bump `SampleResolve.StageVersion`.
  - Change SampleResolveSuite so that it fails on v1/v2 drift.
  - Optionally, test-engineer could add a cross-module test that runs the hadoop LocalPipeline and then SampleResolve.

**F2. Severity: MINOR. Owner: domain-engineer (core). The orchestrator decides.**
- Location:
  - /Users/abdulswork/Desktop/scholarchain/modules/core/src/main/scala/scholarchain/core/StageRecords.scala:12 still has `FeatureVersion = "hadoop-features-v1"`.
  - Meanwhile Hadoop `Features.norm` (Keys.scala:175, normalizeText, now V3) feeds `MatchCandidateV1.featureVersion` (Logic.scala:371), which ER records as `upstreamFeatureVersion` (Resolver.scala:212).
- Failure input: a venue or affiliation containing U+00AD gives different hadoop features under the same `hadoop-features-v1` label.
- Impact: this is mitigated, because the candidate provenance `stageVersion` is now "2". But the feature-version field itself does not distinguish the two normalizations.

**F3. Severity: MINOR. Owner: entity-resolution-engineer.**
- Location: /Users/abdulswork/Desktop/scholarchain/modules/entity-resolution/src/test/scala/scholarchain/er/NormalizationSuite.scala:57-61. These lines contain raw U+00AD and U+200B characters: the grep for those code points matched, and the grep for `­`/`​` escapes did not.
- Failure input: an editor or formatter strips the invisible characters. Lines 57, 58, 59 and 61 still pass even if V3 handling regresses. This is the same defect class as R2 and R3.
- Fix: use `­` and `​` escapes.
- Separately, core TextNormalizationContractSuite.scala:44 has a raw U+3000. That one would fail loudly if the character were lost, so it is a nit only.

**F4. Severity: NIT. Owner: entity-resolution-engineer.**
- Location: ReviewQueue.scala:128.
- The queue run_id records `er-features-v1` while regeneration runs `er-features-v2` code. This is documented and guarded by the committed-equals-regenerated tests, so I accept it.
- A future queue regeneration must bump it deliberately, as the report states.

**F5. Severity: NIT. Owner: rag-engineer.**
- Location: CoreEvidence.scala:63-68.
- A fact with several refs and a `+`-joined run gets the cross product: each ref is linked to every run, which over-attributes.
- `stageVersion` is `EvidenceBundle.Version`, not `CoreEvidence.Version`.
- There are no production callers (see R5).

Ownership:
- Round-2 changes fall inside each author's territory:
  - hadoop-engineer: modules/hadoop/**
  - entity-resolution-engineer: modules/entity-resolution/** (Text, Features, ReviewQueue, Names/Identifiers docs, NormalizationSuite)
  - rag-engineer: modules/rag/**
  - service-engineer: modules/services/src/test/**
  - test-engineer: tests/**
- The orchestrator's files are only under docs/agent-runs/phase-11/**.
- The module DAG is unchanged: rag uses `storage.SourceRef`, and rag -> storage is an allowed edge.
- Round-1 ownership was verified in 13-re-review-findings.md and is not re-verified here.
- UNVERIFIED:
  - Who actually wrote each uncommitted edit (there is no blame for working-tree changes).
  - The full list of untracked paths (the supplied git status was truncated and I have no shell).
  - The gold-eval before/after equality, beyond the copy in the report.

Gate: not met. F1 is a verified major finding. Every round-2 behaviour change has a test, and all required tests pass under the declared profile.

ASSUMPTIONS:
- The snapshot directory that SampleResolve reads is the Hadoop pipeline output root laid out by Pipeline.scala:111. This follows from the matching `<stage>-v<version>/<subdir>` layout before the change.
- F2 may be accepted by the orchestrator or human because provenance `stageVersion` already records the change.

RISKS:
- Until F1 is fixed, any end-to-end local or EMR pipeline run fails at the ER stage.
- Fixing F1 changes ER `fileIds` labels and therefore the SampleResolve run_id. That is expected and should come with a stage-version bump.

MANUAL ACTION REQUIRED: Decide whether F2 is accepted or routed to domain-engineer, and record acceptance of R5 and R9.

BLOCKED-ON OWNER: None

BLOCKED-ON EVIDENCE: None

NEXT GATE:
- Route F1 (and F3, and optionally F4) to entity-resolution-engineer, plus an optional cross-module handoff test to test-engineer.
- Then run `.claude/hooks/run-sbt-check.sh` on the final tree, and re-review F1 only.
