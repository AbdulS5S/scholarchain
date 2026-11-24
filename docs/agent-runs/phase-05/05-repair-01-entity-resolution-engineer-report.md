# Phase 5 repair 01: entity-resolution-engineer report (verbatim)

STATUS: COMPLETE

OWNER: entity-resolution-engineer

WORK ORDER: Phase 5 repair 01, a code change only. It fixes MAJOR-1 (candidate IDs now come from core `CandidateId.derive`), MAJOR-2 (a blind queue plus a separate sidecar, with the evaluator joining labels to the sidecar) and the test breakage caused by the larger samples. I wrote no labels and changed no policy weights or thresholds.

FILES CREATED:
- /Users/abdulswork/Desktop/scholarchain/modules/entity-resolution/gold/review-queue-v2.jsonl (the blind labelling file, 532 lines)
- /Users/abdulswork/Desktop/scholarchain/modules/entity-resolution/gold/review-queue-v2.meta.jsonl (the analysis sidecar, 532 lines)

FILES MODIFIED:
- /Users/abdulswork/Desktop/scholarchain/modules/entity-resolution/src/main/scala/scholarchain/er/review/ReviewQueue.scala
  - `CandidateBuilder.candidateId` now delegates to `scholarchain.core.CandidateId.derive`.
  - The queue version is now `review-queue-v2`.
  - New pieces: `BlindKeys`, `mandatory`, `hadoopJoin`, `order`, a reject floor, the sidecar writer, and the `Generated` result type.
- /Users/abdulswork/Desktop/scholarchain/modules/entity-resolution/src/main/scala/scholarchain/er/eval/Evaluator.scala: adds `GoldFile.join(labelLines, sidecarLines)`. `kind` and `split` are taken only from the sidecar. These are reported as errors: an unknown ID, a duplicate, a kind mismatch, and a sidecar ID with no label line.
- /Users/abdulswork/Desktop/scholarchain/modules/entity-resolution/src/main/scala/scholarchain/er/eval/EvalMain.scala: the defaults are now `gold/gold-v2.jsonl` plus the v2 sidecar (this also fixes NIT-4).
- /Users/abdulswork/Desktop/scholarchain/modules/entity-resolution/src/test/scala/scholarchain/er/ReviewQueueSuite.scala: rewritten (details under TEST RESULTS).
- /Users/abdulswork/Desktop/scholarchain/modules/entity-resolution/src/test/scala/scholarchain/er/EvaluatorSuite.scala: one test added for the blind join, including tampered-split and error cases.
- /Users/abdulswork/Desktop/scholarchain/modules/entity-resolution/gold/README.md: covers the v2 files, the blind protocol, both schemas, the selection rule, the seed and the sample-size note.
- Deleted: modules/entity-resolution/gold/review-queue-v1.jsonl. I chose removal because it was unlabeled, superseded, and used `ercand:v1:` IDs that cannot join Hadoop. The README records the removal.

COMMANDS RUN:
- `sbt -batch "entityResolution/runMain scholarchain.er.review.ReviewQueueMain"`, run twice in a row. `shasum -a 256` of both files matched across the two runs ("IDENTICAL"). The output was "wrote 532 of 766 pairs (target 200)".
- `sbt -batch entityResolution/test`
- `sbt -batch "entityResolution/runMain scholarchain.er.eval.EvalMain"`
- `sbt -batch entityResolution/scalafmtAll entityResolution/Test/scalafmt`. My first check failed on formatting alone ("scalafmt: 3 files must be formatted"), so I ran this and then the check again.
- `JAVA_HOME=... .claude/hooks/run-sbt-check.sh`

TEST RESULTS:
- `entityResolution/test`: `[info] Passed: Total 62, Failed 0, Errors 0, Passed 62`
- Final `run-sbt-check.sh`: `run-sbt-check: sbt check PASSED; result recorded at .claude/state/sbt-check-last`, with state line `exit=0 status=PASSED seq=186 time=2026-11-24T08:03:15Z head=396a76c source=run-sbt-check.sh`. Nothing failed, including PipelineIntegrationSuite on the tree as it stood then.
- New and updated ReviewQueueSuite tests:
  - Determinism: the committed blind file and the sidecar each equal a regenerated copy.
  - Candidate ID: every queue ID equals the Hadoop formula restated in the test (`"cand:hd:v1:" + digest("match-candidate:v1",[kind,min,max])`) and also equals `CandidateId.derive` with the members reversed. Both joinable kinds are present, and non-joinable pairs carry a reason.
  - Blind file: its keys are exactly the 7 allowed ones, it contains none of the forbidden fields, and every line is unlabeled and traceable.
  - Sidecar: it covers exactly the blind candidate IDs in the same order, positions run 0..n-1, and the seed is recorded.
  - Ordering: it equals `order(ids, seed)`, which takes only the IDs and the seed, and it is not sorted. Three checks show it is not round-robin: the first k positions are not k distinct strata, adjacent positions repeat a stratum, and each stratum with 20 or more pairs has a mean position within 15% of the middle of the queue.
  - Selection: 766 total pairs, 365 researcher and 167 work selected, 482 mandatory and 50 filler. All filler pairs are category rejected in the reject band, and a different seed changes the filler set.

VALIDATION RESULTS:
- Gold-set evaluation, the same before and after: no labels exist, so metrics are BLOCKED. Recorded output: `eval: labeled=0 unlabeled=0 label_errors=0` / `eval: BLOCKED - no human labels; metrics not computed`. The sidecar was read with `lines=532`.
- Queue size by kind: researcher 365 of 595 pairs, work 167 of 171 pairs, 532 in total.
- Selection rule (uses no labels):
  - Mandatory: every pair whose category is not `rejected` or whose score band is not `reject`. This covers every conflict, accept and unresolved pair, 482 in total.
  - Filler: `max(200 - mandatory, 50)` pairs taken from the remaining rejected, reject-band pairs. Within each `kind|path|reject` stratum the pairs are sorted by candidate ID and shuffled with `java.util.Random(seed XOR stratumSeed)`, then the strata are taken round-robin.
  - I added the floor of 50 so that rejected pairs, and therefore missed matches, can be measured. The mandatory set alone already exceeds 200, so without the floor no rejected pair would ever be labelled.
  - Blind order: the sorted IDs are shuffled with Fisher-Yates using `java.util.Random(seed XOR digest("er-queue-order:v2","order"))`.
- Seed: 20261124, recorded on every sidecar line.
- Strata in the queue:

| Stratum | Pairs |
|---|---|
| researcher, deterministic-bibliographic, accept | 13 |
| researcher, exact-id, accept | 15 |
| researcher, exact-id, reject | 39 |
| researcher, exact-id, unresolved | 24 |
| researcher, probabilistic, accept | 24 |
| researcher, probabilistic, reject | 108 |
| researcher, probabilistic, unresolved | 142 |
| work, deterministic-bibliographic, unresolved | 1 |
| work, exact-id, accept | 8 |
| work, exact-id, reject | 117 |
| work, exact-id, unresolved | 11 |
| work, probabilistic, accept | 1 |
| work, probabilistic, reject | 25 |
| work, probabilistic, unresolved | 4 |

- Splits: calibration 162, evaluation 370.
- Hadoop joinability: 368 joinable, 164 not joinable.
  - 160 involve a `profile:dblp:` or `profile:orcid:` member (`member-id-not-hadoop`).
  - 4 are researcher mentions on the same work, which Hadoop skips (`same-work-pair`).
- Hard-case coverage, a post-hoc check computed from the committed blind file and not used for selection. The WG1–WG6 groups are not defined in any file I could find under datasets/ or docs/agent-runs/phase-05, so the WG mapping below is my inference and is UNVERIFIED:

| Group | Records | Pairs in queue |
|---|---|---|
| WG1, DOI 0001 cluster plus the dblp extended abstract | 5 | 10 of 10 |
| WG2, DOI 0002 cluster | 3 | 3 of 3 |
| WG3, DOI 0003 cluster (upper-case DOI, markup, year 2022 vs 2023) | 3 | 3 of 3 |
| WG4, DOI 0004 cluster (punctuation, dx.doi) | 3 | 3 of 3 |
| WG5, OpenAlex W0000000005 vs Crossref 10.5555/example.0005 | 2 | 1 of 1 |
| WG6, 0002 vs "Part II" 0007 | 3 | 3 of 3 |
| RG1, shared ORCID 0000-0002-1825-0097 | 9 | 36 of 36 |
| RG2, Mira Fictitia / M. Fictitia | 4 | 6 of 6 |
| RG3, Zoë Exampleström / Zoe Examplestrom | 3 | 3 of 3 |
| RG4, Rhea (Q.) Placeholder | 3 | 3 of 3 |
| RG5, "Invented, Theo" / Theo Invented | 2 | 1 of 1 |
| RG6, Jordan Sample variants | 4 | 6 of 6 |
| RG7, Example Author A/B/C | 19 | 128 of 171 |

  - WG5 is in the queue (sidecar stratum `work|exact-id|unresolved`, category `conflict`).
  - RG6 includes the same-name "Jordan Sample" pair from source records 10.5555/example.0009 and https://openalex.org/W0000000006.
  - In RG7 every same-letter pair is in the queue (A 10 of 10, B 45 of 45, C 6 of 6); 43 cross-letter rejected pairs are not.
- sha256:
  - review-queue-v2.jsonl: 1d37992a1d9d3be89f4844a458a233fe4b62113fff7742fe23dc14456e992b46
  - review-queue-v2.meta.jsonl: 49a46220295422f036add418fe03a25958b7f3931aff9a1a94b6073df7a8fffe

ASSUMPTIONS:
- "Empty" label, reviewer and reviewed_at are written as JSON `null`, as in v1; the evaluator counts `null` as unlabeled.
- The blind file keeps `entity_id`, `work_id` and `coauthors` because they are source content, not predictions.
- `joinable_to_hadoop: true` means the pair uses the same member IDs and the same ID formula as Hadoop. Whether Hadoop's blocking actually co-blocks a given joinable pair is not checked, so some joinable pairs may still appear as missing predictions against Hadoop output.
- Labels go into a copy, `gold/gold-v2.jsonl`, so the committed-queue regeneration test stays valid.

RISKS:
- At 532 pairs the queue is 2.7 times the 200 target, because the rule requires every conflict and non-reject pair. If the human labelling budget is smaller, a different rule (for example capping conflicts per stratum) is an orchestrator decision.
- 117 work conflicts are pairs with different DOIs that are trivially non-matches; they inflate labelling effort.
- 160 profile pairs can never join Hadoop candidates (the profile-ID MINOR is still open).
- MINOR-1 to MINOR-4 and the NITs other than NIT-4 were not addressed, as the work order scoped.

MANUAL ACTION REQUIRED: The human should not open the sidecar before labelling is finished. To label, copy review-queue-v2.jsonl to gold-v2.jsonl and fill in label, reviewer and reviewed_at.

BLOCKED-ON OWNER: None

BLOCKED-ON EVIDENCE: None

NEXT GATE: Match-policy review and a code-reviewer re-review of MAJOR-1 and MAJOR-2; after that, the human gold-labelling gate on review-queue-v2.jsonl.
