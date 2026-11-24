# Phase 5 repair 02: entity-resolution-engineer report (verbatim)

STATUS: COMPLETE

OWNER: entity-resolution-engineer

WORK ORDER: Phase 5 repair 02. Pick 200 pairs from the 532-pair v2 queue for blind labelling. This is a code change plus generated queue files only. I wrote no labels and did not change weights, thresholds, policies or the resolver.

FILES CREATED:
- /Users/abdulswork/Desktop/scholarchain/modules/entity-resolution/gold/review-queue-v2-200.jsonl, sha256 `87f2aeb9c3ece1ae6f3245b1f2d1eb3ed108c6b1d2a7a70479a4aee1a60f1dd0`
- /Users/abdulswork/Desktop/scholarchain/modules/entity-resolution/gold/review-queue-v2-200.meta.jsonl, sha256 `e31e81536ba3d2b4e7454059f0d45df44020e806ef37327d644959cd5fe0bee8`
- /Users/abdulswork/Desktop/scholarchain/modules/entity-resolution/src/test/scala/scholarchain/er/ReviewQueueSubsetSuite.scala

FILES MODIFIED:
- /Users/abdulswork/Desktop/scholarchain/modules/entity-resolution/src/main/scala/scholarchain/er/review/ReviewQueue.scala: added `subsetQuotas` and `ReviewQueue.subset(g, n = 200, seed)`. `Generated` now carries `runId`. `order` and `toMetaJson` take an optional domain and version, and their defaults give the same output as before. `ReviewQueueMain` now also writes the 200-pair files and prints counts for each stratum and kind.
- /Users/abdulswork/Desktop/scholarchain/modules/entity-resolution/src/main/scala/scholarchain/er/eval/EvalMain.scala: defaults are now `gold/gold-v2-200.jsonl` and `gold/review-queue-v2-200.meta.jsonl`. Two positional paths still choose any other pair of files.
- /Users/abdulswork/Desktop/scholarchain/modules/entity-resolution/gold/README.md: added the three 200-pair files to the table, the labelling steps (open `review-queue-v2-200.jsonl`, copy it to `gold-v2-200.jsonl`, fill the labels, don't open any sidecar until done) and the subset rule.
- I rewrote the v2 532 files by running the generator again; the code that produces them did not change. Their sha256 after the run is `1d37992a1d9d3be89f4844a458a233fe4b62113fff7742fe23dc14456e992b46` (blind) and `49a46220295422f036add418fe03a25958b7f3931aff9a1a94b6073df7a8fffe` (sidecar).

EXACT RULE (no labels or hard-case knowledge used; strata are `kind|path|score_band` from the sidecar; seed 20261124):
1. Kind quota: 200 is split across kinds in proportion to queue size, using largest remainder. That gives researcher 137 and work 63 (365/532 and 167/532 of 200).
2. Stratum capacity: the stratum's size, except reject-band strata are capped at 25.
3. Floor: each stratum gets `min(capacity, 5)`.
4. The rest of each kind's quota is split across its strata in proportion to `capacity - floor`, using largest remainder, with ties broken by stratum name.
5. Within each stratum: sort by candidate_id, Fisher-Yates shuffle with `java.util.Random(seed XOR stratumSeed("er-subset:v1", stratum))`, and take the quota from the front.
6. Blind order: the chosen IDs are sorted and shuffled again with the seed under a new domain, `er-queue-order:v2-200`.
- Blind lines are byte-identical to their v2 lines.
- Sidecar lines keep the same fields in the same order as v2. Only two values change: `queue_version` becomes `review-queue-v2-200`, and `position` becomes the position in the 200-pair file.

PER-STRATUM COUNTS IN THE 200 (v2 size in brackets):
- researcher|deterministic-bibliographic|accept 9 (13)
- researcher|exact-id|accept 9 (15)
- researcher|exact-id|reject 14 (39)
- researcher|exact-id|unresolved 13 (24)
- researcher|probabilistic|accept 13 (24)
- researcher|probabilistic|reject 14 (108)
- researcher|probabilistic|unresolved 65 (142)
- work|deterministic-bibliographic|unresolved 1 (1)
- work|exact-id|accept 7 (8)
- work|exact-id|reject 20 (117)
- work|exact-id|unresolved 10 (11)
- work|probabilistic|accept 1 (1)
- work|probabilistic|reject 20 (25)
- work|probabilistic|unresolved 4 (4)

All 14 strata are present. The easy reject-band pairs total 68 of 200 (34%).

Split by kind: researcher 137, work 63.
Calibration/evaluation split (from the sidecar): evaluation 139, calibration 61.

COMMANDS RUN:
- `sbt -batch "entityResolution/runMain scholarchain.er.review.ReviewQueueMain"`: success. It wrote 532 of 766 pairs plus the 200 subset, with the counts above.
- `sbt -batch entityResolution/test`: the first run failed to compile because of an unused variable in the new test. After the fix: `[info] Passed: Total 68, Failed 0, Errors 0, Passed 68`.
- `.claude/hooks/run-sbt-check.sh`, first run: `run-sbt-check: sbt check FAILED with exit 1` (scalafmt formatting only).
- `sbt -batch entityResolution/scalafmt entityResolution/Test/scalafmt`
- `JAVA_HOME=/Library/Java/JavaVirtualMachines/temurin-17.jdk/Contents/Home .claude/hooks/run-sbt-check.sh` on the final tree: `run-sbt-check: sbt check PASSED; result recorded at .claude/state/sbt-check-last`

TEST RESULTS: entityResolution 68 passed, 0 failed, including the 6 new tests in ReviewQueueSubsetSuite:
- exactly 200 unique IDs, all present in v2
- blind lines byte-identical to v2, with only the 7 blind keys and null label, reviewer and reviewed_at
- sidecar equal to v2 except `queue_version` and `position`
- every stratum present at its floor, the reject cap holds, reject pairs are a minority, and kinds are exactly 137/63
- deterministic, and a different seed gives a different set
- committed 200-pair files equal the regenerated ones

Full `sbt check`: PASSED.

VALIDATION RESULTS: No gold-set evaluation was run. There are no labels yet and no threshold or policy change. The evaluator's default now points at `gold-v2-200.jsonl`, which does not exist until a human creates it.

ASSUMPTIONS:
- In the sidecar, "same fields" means the same keys, with `position` and `queue_version` updated to describe the 200-pair file.
- "Easy" means a reject score band, and the cap of 25 is applied per reject stratum.
- The 532 files stay the same. I did not record a hash before regenerating, and they are untracked in git, so I can't diff them. They match the regenerated output (committed-equals-regenerated test passes), and their generating code did not change.

RISKS:
- researcher|probabilistic|unresolved (65 pairs) dominates, because it is the largest hard stratum.
- In work, every non-reject pair except 2 is included (23 of 25). The other 40 work pairs come from reject strata, because work has only 25 non-reject pairs.

MANUAL ACTION REQUIRED: The human copies `review-queue-v2-200.jsonl` to `gold-v2-200.jsonl`, fills label, reviewer and reviewed_at, and does not open any sidecar until all 200 are labelled.

BLOCKED-ON OWNER: None

BLOCKED-ON EVIDENCE: None

NEXT GATE: Match-policy review of the subset rule and the 200-pair files, then human labelling.
