# Phase 5 agent report: entity-resolution-engineer (verbatim)

STATUS: COMPLETE. The code work is done and `sbt check` passed. Gold-set evaluation is BLOCKED-ON human labels: no gold labels exist, and I wrote none.

OWNER: entity-resolution-engineer

WORK ORDER: Phase 5 entity resolution. This is a code change: the module was empty before. It creates the first policy versions (thresholds) and writes no gold labels, so labels and thresholds are not changed together.

FILES CREATED (all under /Users/abdulswork/Desktop/scholarchain/modules/entity-resolution/):
- src/main/scala/scholarchain/er/normalize/Text.scala, Names.scala, Identifiers.scala
- src/main/scala/scholarchain/er/model/EntityRecord.scala
- src/main/scala/scholarchain/er/features/Features.scala
- src/main/scala/scholarchain/er/policy/ScoringPolicy.scala
- src/main/scala/scholarchain/er/resolve/Resolver.scala
- src/main/scala/scholarchain/er/adjudication/Adjudication.scala
- src/main/resources/scholarchain/er/prompts/er-adjudication-prompt-v1.txt
- src/main/scala/scholarchain/er/review/SampleLoader.scala, ReviewQueue.scala
- src/main/scala/scholarchain/er/eval/Evaluator.scala, EvalMain.scala (a separate package; no matching package imports it, and a test checks this)
- src/test/scala/scholarchain/er/TestFixtures.scala (synthetic), NormalizationSuite, IdentifierSuite, FeatureSuite, ResolverSuite, AdjudicationSuite, ReviewQueueSuite, EvaluatorSuite
- gold/README.md (queue and label schema; `gold-v1.jsonl` is the empty slot for the human's labels)
- gold/review-queue-v1.jsonl (112 lines, all unlabeled; sha256 37a257dcfbc439683696e3b5bab0fb049d381675aebdfc0e612dba9f09717d8d)

FILES MODIFIED: None (core, hadoop and datasets were not touched).

COMMANDS RUN:
- Baseline: `ls -la modules/entity-resolution/gold` showed only `.gitkeep`. There were no labels and no ER code, so no baseline evaluation was possible.
- `sbt "entityResolution/compile"`, `sbt "entityResolution/test"` and `sbt "entityResolution/scalafmtAll"` in the inner loop.
- `sbt "entityResolution/runMain scholarchain.er.review.ReviewQueueMain"`, run twice. `cmp` printed QUEUE-IDENTICAL.
- `sbt "entityResolution/runMain scholarchain.er.eval.EvalMain"`.
- `JAVA_HOME=/Library/Java/JavaVirtualMachines/temurin-17.jdk/Contents/Home .claude/hooks/run-sbt-check.sh`
  - First run: FAILED, exit 1, because scalafmt found 2 main files and 1 test file unformatted (I had edited them with sed).
  - I ran `entityResolution/scalafmtAll` and re-ran the script. Final run: exit=0, `run-sbt-check: sbt check PASSED; result recorded at .claude/state/sbt-check-last`.

TEST RESULTS:
- entityResolution: `Passed: Total 59, Failed 0, Errors 0, Passed 59`.
- Full check, other suite lines: 10, 62, 10, 62, 33 and 56, all passed. Earlier inner-loop runs had 7 failures; all were fixed, the last with a particle fix in "Last, First" names.
- The tests were written alongside the new code, not strictly before it, because the module was empty.
- Coverage: normalization; each ID rule (DOI, arXiv, ORCID checksum, OpenAlex, S2, repo URL); each feature including the missing case; threshold banding and policy validation; conflict never merges; exact-ID accepts only when no authoritative ID conflicts.
- Coverage, continued: deterministic and probabilistic paths; adjudication band limits and the max-calls budget; schema rejection (extra field, missing field, unknown decision, unknown ID, no evidence, wrong type, malformed JSON); abstain, invalid and throwing adjudicators stay unresolved; the adjudicator gets an immutable view.
- Coverage, continued: cache key is deterministic and changes with each of its 4 parts; a cache hit makes no call; resolver output is deterministic regardless of input order; the queue is deterministic and the committed file equals the regenerated queue; the evaluator is checked on a synthetic fixture.

VALIDATION RESULTS:
- Gold evaluation is BLOCKED-ON human labels. Recorded EvalMain output:
  ```
  eval: gold=modules/entity-resolution/gold/review-queue-v1.jsonl lines=112
  eval: labeled=0 unlabeled=112 label_errors=0
  eval: evaluation_split=evaluation calibration_split=calibration
  eval: BLOCKED - no human labels; metrics not computed
  ```
  There are no before or after precision, recall or F1 numbers.

**Versions**
- Policies: `er-researcher-policy-v1`, `er-work-policy-v1`
- Resolver: stage `er.resolve`, version `er-resolve-v1`; output format `er-resolution-v1`
- Features: `er-features-v1`; normalization: `er-normalize-v1`
- Prompt: `er-adjudication-prompt-v1`; model default `claude-opus-5-5` (a config string, recorded on each adjudication, never called in tests)
- Cache key: `StableHash.digest("er-adjudication-cache:v1", [inputHash, promptVersion, modelVersion, policyVersion])`

**Thresholds**

| Policy | reject at or below | adjudication band | accept at or above | min coverage |
|---|---|---|---|---|
| researcher | 0.45 | [0.60, 0.80] | 0.85 | 0.50 |
| work | 0.50 | [0.65, 0.85] | 0.90 | 0.50 |

- These are uncalibrated starting priors.
- Score is the weighted mean over the features that are present; missing features are left out, not counted as 0.
- Source reliability: crossref 0.95, orcid 0.95, openalex 0.9, dblp 0.9, any other 0.5.

**Features** (every value is in [0,1], rounded to 6 decimals, or explicitly missing)

| Feature | Kind | Weight | Definition | Missing when |
|---|---|---|---|---|
| researcher_name_similarity | R | 0.30 | 0.7·JaroWinkler(family) + 0.3·given-name agreement | a family name is empty |
| initials_compatibility | R | 0.10 | 0 if initials are not prefix-compatible or full first names differ; 1 if full first names are equal; 0.75 if compatible by initials only | either side has no given name |
| author_order | R | 0.05 | 1 − \|difference in relative position\| | position or team size unknown |
| coauthor_overlap | R | 0.20 | Jaccard of (family + first initial) keys | a list is empty |
| affiliation_compatibility | R | 0.10 | Jaccard of affiliation tokens, ignoring generic words | an affiliation is absent |
| external_id_agreement | R, W | 0.20 R / 0.10 W | share of ID schemes on both sides whose values agree | no scheme is shared |
| source_reliability | R, W | 0.05 | lower of the two per-dataset reliabilities | never |
| title_similarity | W | 0.40 | bigram Dice on titles with markup removed | a title is empty |
| year_distance | W | 0.10 | 1 − min(\|dy\|,3)/3 | a year is absent |
| venue_compatibility | W | 0.10 | 1 if equal or one is the other's acronym, else token Jaccard | a venue is absent |
| author_overlap | W | 0.20 | Jaccard of author keys | a list is empty |
| citation_neighborhood_overlap | W | 0.05 | Jaccard of normalized references (optional input) | no reference list |

**Decision order and paths**
- An input check runs first: a candidate whose kind or IDs do not match its records is kept as unresolved with `input-mismatch`.
- If an authoritative ID (DOI, ORCID, OpenAlex, S2) disagrees, the result is conflict: outcome NonMatch, a `ConflictRecordV1`, path exact-id, never merged.
- Otherwise, any normalized ID that agrees gives accepted on path exact-id.
- Otherwise, the deterministic-bibliographic rule can accept.
- Otherwise the score decides on path probabilistic. Scores inside the band go to the adjudicator, sorted by candidate ID, until the call budget runs out; that path is llm-adjudicated.
- Every input produces exactly one `ResolutionV1` in one of: accepted, rejected, unresolved, conflict. Each wraps a core `MatchDecision` and records candidate IDs, block keys, features, missing features, score, both thresholds, policy version, path, reason codes, ID issues, both source refs, and provenance (`er.resolve`, `er-resolve-v1`, runId).

**Review queue**
- It holds 112 pairs, short of the 200 target. The committed samples contain only 14 researcher records (12 author mentions plus a dblp and an ORCID profile) and 7 works (2 OpenAlex, 2 Crossref, 2 dblp, 1 ORCID). Pairing every record with every other gives exactly 91 + 21 = 112.
- Seed 20261124. Split: calibration 39, evaluation 73.

| Stratum (kind \| path \| score band) | Pairs |
|---|---|
| researcher \| deterministic-bibliographic \| accept | 8 |
| researcher \| exact-id \| accept | 9 |
| researcher \| exact-id \| reject | 4 |
| researcher \| exact-id \| unresolved | 7 |
| researcher \| probabilistic \| accept | 4 |
| researcher \| probabilistic \| reject | 32 |
| researcher \| probabilistic \| unresolved | 27 |
| work \| exact-id \| accept | 5 |
| work \| exact-id \| reject | 12 |
| work \| exact-id \| unresolved | 4 |

ASSUMPTIONS:
- Production input is a core `MatchCandidateV1` plus the two core `BlockMemberV1` records, adapted into a module-local `EntityRecord`. Extra IDs (OpenAlex, S2, arXiv, repo URL), author positions and references are optional enrichments.
- A conflict maps to `MatchOutcome.NonMatch`.
- `MatchDecision.threshold` holds t_reject for rejections and t_accept for everything else.
- Labels marked `unsure` are left out of precision and recall. Recall counts every gold match, so unresolved gold matches lower it.
- The threshold sweep uses only the calibration split; headline metrics use only the evaluation split.

RISKS:
- Thresholds and weights are uncalibrated. No labeled calibration split exists yet.
- The samples are synthetic and tiny, so the queue is 112 pairs, not 200. Several sample names ("Example Author A", "Example Author B") are near-identical, so the strata have little variety.
- Queue lines show the stratum (path and score band) to the reviewer, which can bias labeling. The README tells reviewers to label from the record contents.
- Records defined only in this module that should move to core (a domain-engineer follow-up):
  - `ConflictRecordV1` and `ResolutionV1` (format `er-resolution-v1`)
  - `AdjudicationRecordV1` and `AdjudicationRequest`
  - the review-queue line schema
  - decision IDs `erdec:v1:`, candidate IDs `ercand:v1:` and conflict IDs `erconflict:v1:` (string conventions, not core stable IDs)
  - the profile entity IDs `profile:dblp:<key>` and `profile:orcid:<id>`
- The sample loader is only for building the queue. It skips sample records that have no ID, without a reason code; production reject handling stays in hadoop.
- Diacritic folding strips accent marks only after Latin, Greek or Cyrillic letters, so Indic text is unchanged.

MANUAL ACTION REQUIRED:
- A human reviewer labels the queue as `gold-v1.jsonl`, using the schema in gold/README.md (`label`: match, non_match or unsure; `reviewer`; `reviewed_at`). This must be its own work order, separate from any threshold change.
- Optionally, a dataset-engineer work order for larger committed samples, so the queue can reach 200 or more pairs.

BLOCKED-ON OWNER: Human (gold labels), routed through the orchestrator. Larger samples: dataset-engineer (optional).

BLOCKED-ON EVIDENCE: The EvalMain output above (`labeled=0 unlabeled=112` ... `BLOCKED - no human labels; metrics not computed`).

NEXT GATE: Match-policy review of `er-researcher-policy-v1` and `er-work-policy-v1`, plus code review. Then the human labeling work order, and after it a separate calibration work order using the calibration split only.
