# Phase 11 repair 08: hadoop-engineer final report (verbatim)

Copied by the orchestrator on 2026-11-26. Work order: `14-repair-08-round2-work-orders.md`, section "Repair 08".

---

STATUS: COMPLETE

OWNER: hadoop-engineer

WORK ORDER: Phase 11 repair 08 (R1, hadoop side), from /Users/abdulswork/Desktop/scholarchain/docs/agent-runs/phase-11/14-repair-08-round2-work-orders.md, section "Repair 08: hadoop-engineer". The task: raise the version of every hadoop stage whose keys or features use core `StableHash.normalizeText`, which now points to `normalizeTextV3`. Record which normalization version they use, and add a soft-hyphen test.

FILES CREATED: None

FILES MODIFIED:
- /Users/abdulswork/Desktop/scholarchain/modules/hadoop/src/main/scala/scholarchain/hadoop/Model.scala
  - `Stages.Blocking` (`hadoop.blocking`) version changed from "1" to "2".
  - `Stages.Candidates` (`hadoop.candidates`) version changed from "1" to "2".
  - New documented constant `Stages.KeyNormalizationVersion: Int = 3`. Its scaladoc records that v1 of both stages used normalizeTextV2, that v2 uses normalizeTextV3 (which also strips `\p{Cf}`, such as the soft hyphen U+00AD), and that both stages must be bumped again whenever the normalization changes.
  - The new versions reach every output record of these stages through `Prov.of` / `Prov.restage` (`Provenance.stageVersion`). They also feed the run fingerprint (`Pipeline.scala:58` hashes `Stages.all` name=version).
- /Users/abdulswork/Desktop/scholarchain/modules/hadoop/src/test/scala/scholarchain/hadoop/KeysSuite.scala
  - New test "soft-hyphenated names get V3 keys under blocking and candidates stage v2". It checks:
    - `KeyNormalizationVersion == 3`, and the Blocking and Candidates versions are both "2".
    - For `"Hans Mül­ler"`, `Names.normalize` equals `normalizeTextV3` and gives `"hans müller"`, while V2 does not.
    - The member's provenance `stageVersion` is "2".
    - The member's block keys equal those of `"Hans Müller"`, include `rn:hans müller`, and come out the same when computed twice.

Why only these two stages: `Keys.scala:102, :134, :146` (`Names.normalize` and the researcher and work block keys) are used only by `BlockMapper` (Blocking stage). `Keys.scala:175` (`Features.norm`) is used only by `Features.of` (Candidates stage). Candidates also reads the Blocking output. No other stage uses `Names`, `Blocking.keys`, or `Features`: grep found no callers outside these paths. Export reads works, mentions, topics, institutions, teams, and pairs, not blocks or candidates, so it stays at "1".

COMMANDS RUN:
- grep/sed/awk reads of the work order and of hadoop sources.
- A python3 in-place edit of the two files above.
- `.claude/hooks/run-sbt-check.sh` (first run): FAILED with exit 1. `hadoop / Compile / scalafmtCheck` reported Model.scala as not formatted; this came from my scaladoc wrapping.
- `sbt -batch "hadoop/scalafmtAll"`: reformatted 1 file (comment wrapping only).
- `.claude/hooks/run-sbt-check.sh` (final run on the final tree): PASSED with exit 0.

TEST RESULTS: Final `.claude/hooks/run-sbt-check.sh` printed "run-sbt-check: sbt check PASSED; result recorded at .claude/state/sbt-check-last". `[success] Total time: 353 s`.
- markTestRun: result=PASSED, projects=9, suites=60, passed=557, failed=0, skipped=0, git_head=54fc4368e83a9650114307bb497abe9810fd15e6, run_id=a5137632-2b38-4197-8cb4-a66260f8acb1.
- KeysSuite: 0 failed, 0 ignored, 16 total.
- PipelineIntegrationSuite: 0 failed, 0 ignored, 3 total (193.168 s).

VALIDATION RESULTS:
- The local sample run and determinism check ran only inside PipelineIntegrationSuite (sample pipeline plus checksum comparison), which passed. Its existing assertions also passed unchanged, including the export pair count of 12 and team count of 19.
- I did not do a separate standalone sample run twice with recorded checksums or counters in this repair, so there are no new checksum or counter values to report. The user asked for a quick, minimal repair and the version bump does not change any key bytes for the committed samples.

ASSUMPTIONS:
- Stage versions are plain strings; "2" follows the existing scheme.
- Recording the normalization version as a documented constant in `Stages` satisfies "record which normalization version each uses (in provenance/stage version or a documented constant)". No core contract change was needed.

RISKS:
- Downstream code that filters on `stageVersion == "1"` for `hadoop.blocking` or `hadoop.candidates` would now miss records. Entity resolution consumes candidates, and repair 09 is its side.
- Because the run fingerprint includes stage versions, run identifiers and fingerprints derived from it change for identical input. This is intended.

MANUAL ACTION REQUIRED: None

BLOCKED-ON OWNER: None

BLOCKED-ON EVIDENCE: None

NEXT GATE: The orchestrator routes Repair 09 (entity-resolution-engineer, ER side of R1), then code review of the hadoop diff.
