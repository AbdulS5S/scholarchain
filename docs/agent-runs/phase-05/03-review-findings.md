# Phase 5 review findings: code-reviewer (verbatim)

Verdict: CHANGES-REQUESTED

STATUS: COMPLETE
OWNER: code-reviewer (I wrote nothing; this report is the deliverable)
WORK ORDER: Review the Phase 5 entity-resolution diff (modules/entity-resolution/**) against the seven required gate checks plus boundary, ID, provenance, drop, determinism, ownership and test checks.
FILES CREATED: None
FILES MODIFIED: None
COMMANDS RUN: None (I have no shell). I only used Read, Grep and Glob.
TEST RESULTS: /Users/abdulswork/Desktop/scholarchain/.claude/state/sbt-check-last says `exit=0 status=PASSED seq=172 time=2026-11-24T07:28:04Z head=396a76c source=run-sbt-check.sh`. UNVERIFIED: whether that run came after the last ER source change. I cannot see file mtimes or the dirty-record sequence numbers, and head=396a76c is the pre-Phase-5 commit, so the uncommitted tree was what got tested. No sbt output was supplied.

VALIDATION RESULTS

Verdict: CHANGES-REQUESTED (REQUEST-CHANGES in the contract's vocabulary). There are no blockers, but two MAJOR findings, and both must be fixed before any human labelling starts.

Gate checks:

1. Exact-ID conflicts never silently merge: PASS.
   - Resolver.scala:230-235 computes authoritative conflicts before agreements.
   - :235-260 sends conflicts to Category.Conflict (outcome NonMatch, Resolver.scala:25) with a ConflictRecordV1. Agreement is only checked in the `else if` at :261, so an agreement can never override a conflict.
   - Authoritative schemes are DOI, ORCID, OpenAlex and S2 (Identifiers.scala:10-16).
   - Tests: ResolverSuite.scala:60-80 (DOI conflict alongside an agreeing arXiv ID still gives a conflict) and :82-100 (ORCID agreement plus an OpenAlex conflict gives a conflict).

2. Abstain, strict schema, immutability and bounds: PASS.
   - Abstain, invalid and throwing responses are recorded with decision "abstain" and a reason code, and the pair stays unresolved: Resolver.scala:404-425 and :317-320 (with the try/NonFatal at :407-408).
   - Strict schema (Adjudication.scala:97-119): rejects extra fields (:104), missing fields (:105), unknown decisions (:109, :116), non-string evidence (:110), and IDs outside the request's allowed set (:113). Accept and reject must cite at least one ID (:114).
   - The allowed set is the candidate ID plus the entity ID, source record ID and normalized IDs of each side (:39-43).
   - Immutability: the adjudicator only gets an immutable RecordView/AdjudicationRequest copy (Resolver.scala:345-376), never the EntityRecord.
   - Bounds: the call is gated by the band check (Resolver.scala:298), and `inAdjudicationBand` (ScoringPolicy.scala:83-84) must lie strictly inside (tReject, tAccept), enforced at :53-57. Coverage is gated first (Resolver.scala:276). The budget is enforced at :401.
   - Tests: AdjudicationSuite.scala:38-75, 77-88, 90-102, 104-110, 112-133, 135-146.

3. Cache key: PASS.
   - AdjudicationCache.key = StableHash.digest over (inputHash, promptVersion, modelVersion, policyVersion) (Adjudication.scala:150-159).
   - inputHash is the SHA-256 of the canonical request JSON (:36). There is no clock or randomness.
   - Tests: AdjudicationSuite.scala:148-173. One caveat is MINOR-1 below.

4. Traceability of review-queue-v1.jsonl: PASS.
   - Each line carries left/right `source_dataset_id`, `source_record_id`, `entity_id` and `work_id` (ReviewQueue.scala:147-160), plus run_id and seed.
   - Grep found 112 lines and 0 occurrences of `"source_record_id":""`. Test: ReviewQueueSuite.scala:22.

5. No agent-written labels: PASS.
   - All 112 lines match `"label":null,"reviewer":null,"reviewed_at":null`, and that count equals both the total line count and the count of `"label":`.
   - No gold-v1* file exists anywhere (Glob).
   - The synthetic fixture is clearly marked and lives only in test scope (EvaluatorSuite.scala:10-12, reviewer "synthetic" at :75).

6. Precision and recall per kind and per path: PASS.
   - Evaluator.scala:136-146 computes per-kind and per-MatchPath confusion; render at :205-206. Test: EvaluatorSuite.scala:114-144.
   - Note: EvalMain.scala:22 runs with no adjudicator, so the llm-adjudicated path will always report zero counts. That is expected, but it should be stated in any report.

7. Data leakage: PASS for code paths, with a labelling-bias problem (MAJOR-2).
   - No main-scope matching package (features, policy, resolve, normalize, model, adjudication) imports eval or review. I grepped every import; EvalMain is the only reader of the gold path (EvalMain.scala:18-25), and the only resource loaded is the prompt (Adjudication.scala:169).
   - Weights and thresholds are hard-coded constants documented as "Initial expert prior, NOT calibrated" (ScoringPolicy.scala:91-135).
   - No labels exist, so nothing can have been derived from them.
   - The threshold sweep is report-only and calibration-split-only (Evaluator.scala:160-177).
   - Guard test: EvaluatorSuite.scala:151-162. It is only a substring check, so it misses relative imports such as `import eval.*` (NIT).

Findings:

- MAJOR-1: candidate IDs are derived two different ways, which breaks architecture invariant 1.
  - ER: `CandidateBuilder.candidateId` = `"ercand:v1:" + digest("er-candidate:v1", [kind, a, b])` (modules/entity-resolution/src/main/scala/scholarchain/er/review/ReviewQueue.scala:16-17).
  - Hadoop: `"cand:hd:v1:" + digest("match-candidate:v1", [kind, left, right])` (modules/hadoop/src/main/scala/scholarchain/hadoop/Keys.scala:209-210), and that is what it emits in MatchCandidateV1 (Logic.scala:365).
  - Both derive an ID for the same (kind, left, right) pair, and neither derivation is in core.
  - Consequence: gold labels keyed by `ercand:v1:` IDs will never join to production Hadoop candidates in Evaluator.evaluate (Evaluator.scala:135-140). They would show up as missing predictions.
  - Fix: a core `CandidateId.derive` owned by domain-engineer, used by both modules. The queue must be regenerated before labelling.
  - Related MINOR: SampleLoader makes up researcher-profile IDs `profile:dblp:$key` / `profile:orcid:$id` (SampleLoader.scala:200, 253). They reuse the `profile:` prefix that core's ProfileId owns (core Ids.scala:142-159, `profile:sc:v1:`) for a different concept, and they are not defined in core.

- MAJOR-2: the review queue shows labellers the system's own prediction, which will bias the labels.
  - `stratum` = `kind|path|scoreBand` is written into every labeller-facing line (ReviewQueue.scala:171). "exact-id", "deterministic-bibliographic" or the `accept`/`reject` band effectively tells the labeller what the matcher decided.
  - This creates anchoring and confirmation bias, which inflates measured precision and recall. It is not a code leak into matching, but it undermines gates 6 and 7.
  - README.md:24 only asks reviewers to ignore the stratum, which is a weak control.
  - Even with `stratum` removed, the round-robin order (ReviewQueue.scala:137-140) leaks the stratum through `position` modulo the number of strata.
  - `block_keys` (:175) is a milder hint.
  - Fix: write a blind labelling file (no stratum, no block_keys, order shuffled with the recorded seed), and keep stratum and position in a separate sidecar keyed by candidate_id for analysis.

- MINOR-1: model version provenance can be wrong. The cache key and record use `cfg.adjudication.modelVersion` (Resolver.scala:398, 413), while the `Adjudicator` trait declares its own `modelVersion` (Adjudication.scala:50), and nothing checks that the two are equal. A mismatched adjudicator would write wrong model provenance and could cause cache collisions. Validate that they are equal, or key on `adj.modelVersion`.

- MINOR-2: SampleLoader drops records silently, with no reason code:
  - OpenAlex lines without `id` (SampleLoader.scala:100)
  - Crossref lines without `DOI` (:134)
  - dblp elements other than www/article/inproceedings (:241)
  - dblp `www` entries without an author (:197)
  - It is a sample-only, review-queue stage, but the provenance law ("rejected records kept with a reason code") and the claim "nothing is hidden from review" (ReviewQueue.scala:21) both apply. Malformed JSON throws, which is fail-fast and acceptable.
  - Empty author names (`""`, :107) are kept as researcher records with an empty name. Worth flagging too.

- MINOR-3: the evaluator trusts the `split` field in the labelled file (Evaluator.scala:33-36, 138, 161). It does not recompute `ReviewQueue.split(seed, candidateId)`, so a hand-edited split would move pairs between calibration and evaluation without anyone noticing. Recompute or verify it, and report mismatches as label errors.

- MINOR-4: ResolutionV1.decision.provenance records only the left side's dataset ID, with candidateId used as the source record ID (Resolver.scala:168-174). Both sides are present in `sources`, so traceability holds, but the core Provenance is lossy for cross-dataset pairs. Documenting this is enough.

- NIT-1: Adjudication.scala:403-408. A prompt-load failure still counts against the call budget (calls + 1 at :425) even though no call was made.
- NIT-2: Prompt.render (Adjudication.scala:175-178) replaces placeholders one after another. If candidate data contains the literal `{{allowed_evidence_ids}}`, it gets substituted. Harmless, but substituting in a single pass is cleaner.
- NIT-3: an "accept" may cite only the candidate ID (allowed at :40), which is weak grounding. Consider requiring at least one record-level ID.
- NIT-4: gold/README.md:12-13 names `gold-v1.jsonl` as the labelled file, but EvalMain defaults to the review queue path (EvalMain.scala:18). Align them.

Other checks:
- Module boundary: PASS. build.sbt:137-143 gives `entityResolution.dependsOn(core)` only. Dependencies.scala:31 has only munit. Every import is scholarchain.core, scala, java, javax.xml (hardened against external entities, SampleLoader.scala:170-176), org.w3c.dom, or upickle/ujson. There is no HTTP, AWS or LLM SDK.
- Stable IDs: work and mention IDs come from core `WorkId.fromSource` and `MentionId.derive` (SampleLoader.scala:65-80), and the ORCID checksum uses core ResearcherId (Identifiers.scala:84). The exceptions are MAJOR-1 and the profile-ID MINOR.
- Determinism: PASS. Inputs are sorted (Resolver.scala:140), there is no clock, and the seed 20261124 is recorded in every queue line and in the RunManifest (ReviewQueue.scala:94, 98-107, 168). Tests: ResolverSuite.scala:174, ReviewQueueSuite.scala:11 and :17 (the committed queue equals a regenerated one).
- Nothing dropped in the resolver: every input yields exactly one resolution, including the input-mismatch path (Resolver.scala:221-228). Test: ResolverSuite.scala:157.
- Tests: every behaviour I reviewed has a test in modules/entity-resolution/src/test/**. Gaps: no test for MINOR-1 (model version mismatch), MINOR-2 (sample skips) or MINOR-3 (split tampering).
- Ownership: every ER path is under modules/entity-resolution/**, owned by entity-resolution-engineer. The other changed paths (modules/core Ids.scala and StageRecords.scala plus its suite, modules/hadoop Model.scala and Keys.scala) belong to domain-engineer and hadoop-engineer. The orchestrator described them as an earlier pending refactor, and I did not review them in depth. Whether they were written by their owners is UNVERIFIED. I found no ER-author writes outside ER territory.
- Gold-set and threshold changes in one diff (escalation rule 8): not triggered, because there are no labels. The policies are initial values.

ASSUMPTIONS: git status at session start lists every changed path. No author report or git diff was supplied, so I reviewed the files as they stand in the working tree.
RISKS: If MAJOR-1 is not fixed, human labelling effort is wasted, because the labels will not join to production candidates. If MAJOR-2 is not fixed, the reported precision and recall will be biased upward.
MANUAL ACTION REQUIRED: The human should not start labelling until both MAJOR findings are fixed and the queue is regenerated.
BLOCKED-ON OWNER: None for this review. Fixes route as follows: MAJOR-1 to domain-engineer (core CandidateId), then to hadoop-engineer and entity-resolution-engineer to adopt it. MAJOR-2 and the MINORs go to entity-resolution-engineer.
BLOCKED-ON EVIDENCE: Proof that the sbt check result (seq=172) was recorded after the final ER source change.
NEXT GATE: Re-review after the fixes, with `sbt check` output from the final tree, and then the human gold-labelling gate.
