# Phase 5 repair 01 re-review: code-reviewer (verbatim)

Verdict: APPROVE. Both MAJOR findings are resolved. I found no new blocker or MAJOR. One new MINOR: conflict detection fires too broadly. It never merges anything, but it is the reason the queue is 532 pairs instead of about 200, so the human should decide on it before labelling starts.

STATUS: COMPLETE
OWNER: code-reviewer (I wrote nothing)
WORK ORDER: Re-review of Phase 5 repair 01 against docs/agent-runs/phase-05/03-review-findings.md
FILES CREATED: None
FILES MODIFIED: None
COMMANDS RUN: None. I used only Read, Grep and Glob.
TEST RESULTS: /Users/abdulswork/Desktop/scholarchain/.claude/state/sbt-check-last reads `exit=0 status=PASSED seq=189 time=2026-11-24T08:08:08Z head=396a76c source=run-sbt-check.sh`, which matches what you reported. seq 189 is later than the earlier 172. The per-module suite counts (hadoop 57/57, ER 62/62, core 63/63, datasets 12/12) are UNVERIFIED because no sbt output was supplied. That the run came after the last edit by all four agents is also UNVERIFIED; I have only your statement.

VALIDATION RESULTS

1. MAJOR-1 (candidate-ID derivation): RESOLVED.
   - There is a single derivation, at modules/core/src/main/scala/scholarchain/core/Ids.scala:238-241. It puts the pair in canonical order (`if left <= right`) and builds `"cand:hd:v1:" + StableHash.digest("match-candidate:v1", Seq(kind, a, b))`.
   - Hadoop's Keys.scala:210-211 and ER's ReviewQueue.scala:20 both delegate to it.
   - `ercand:` no longer appears in any .scala file. The only other `cand:hd:v1:` strings are restated formulas in tests: StableIdContractSuite.scala:24-31, KeysSuite.scala:199-208 and ReviewQueueSuite.scala:26-36.
   - Phase 4 values are pinned two ways. StableIdContractSuite.scala:24 checks the literal `cand:hd:v1:000e7230c02defef323da9a729bc0bcf`, and KeysSuite.scala:200-207 checks the Phase 4 formula, including with the arguments swapped.
   - The blind queue's IDs use `cand:hd:v1:`.

2. MAJOR-2 (blind labelling file): RESOLVED.
   - The blind line contains only `candidate_id, kind, left, right, label, reviewer, reviewed_at` (ReviewQueue.scala:113-114 and 219-231).
   - Searching review-queue-v2.jsonl for the keys stratum, path, score, score_band, band, block_keys, features, split, position, selection and category found 0 matches.
   - Order is a seeded shuffle of the sorted candidate IDs only (ReviewQueue.scala:161-163 and 186), so position no longer reveals stratum. ReviewQueueSuite.scala:88-103 tests that the order is not round-robin and that every large stratum is spread across the whole queue.
   - The sidecar is a separate file keyed by candidate_id. It has 532 lines, the same as the blind file, and ReviewQueueSuite.scala:79-86 checks that it covers exactly the same IDs in the same order.
   - The evaluator no longer trusts split or kind from the label file. Evaluator.scala:55-95 takes split from the sidecar and rejects a mismatched kind. Label lines missing from the sidecar, sidecar entries with no label, and duplicates are all reported as errors. This also closes MINOR-3, since ReviewQueueSuite.scala:20 pins the sidecar to the regenerated output.
   - Remaining blind fields are entity_id, source IDs, name_or_title, work_id, year, venue, affiliation, coauthors and external_ids. These are source record content and leak no prediction. entity_id shows mention, work or profile identity, not a cluster.
   - Caveat: external_ids (for example two different OpenAlex author IDs) are exactly the signal that drives the conflict category. That is a legitimate labeller input, not a leak.

3. No labels; no threshold or weight changes: PASS.
   - The gold directory holds only .gitkeep, README.md, review-queue-v2.jsonl and review-queue-v2.meta.jsonl. There is no gold-v2.jsonl.
   - All 532 blind lines end with `"label":null,"reviewer":null,"reviewed_at":null}`.
   - Thresholds are at ScoringPolicy.scala:106-107 (0.85/0.45) and 128-129 (0.90/0.50), still documented "NOT calibrated" at :91 and :115.
   - Whether these values are unchanged from round 1 is UNVERIFIED: the ER tree is untracked and has no git baseline, and my earlier report did not record the values. Escalation rule 8 is not triggered either way, because no labels exist.

4. No leakage into matching: PASS.
   - In src/main, only EvalMain imports scholarchain.er.review (EvalMain.scala:7).
   - No matching package imports eval or review, or reads the gold or sidecar files.
   - The only main resource is prompts/er-adjudication-prompt-v1.txt, loaded at Adjudication.scala:169.

5. Selection rule: PASS.
   - Mandatory pairs are chosen by the system's own category and band (ReviewQueue.scala:138-139), with seeded reject filler (:173-180). It uses no labels and no knowledge of which dataset records are hard cases.
   - The seed 20261124 is recorded in every sidecar line (:241) and in the RunManifest.
   - Determinism is covered by ReviewQueueSuite.scala:14 and :20, and the seed changing the filler set by :117-121.

6. Datasets: PASS.
   - Records are synthetic. DOIs use the 10.5555 Crossref test prefix. The only ORCID is ORCID's documented fictional example iD 0000-0002-1825-0097. Names are placeholders such as "Example Author", "Fictitia", "Placeholder", "Invented" and "Jordan Sample".
   - The manifest marks the records synthetic (dataset-manifest.yaml:5, 24, 48, 72, 96).
   - The checksums match, because DatasetManifestContractSuite.scala:94-98 recomputes the sha256 of every sample and the recorded check passed.
   - Ownership: every changed path sits in its owner's territory (datasets/** for dataset-engineer, modules/core/** for domain-engineer, modules/hadoop/** for hadoop-engineer, modules/entity-resolution/** for entity-resolution-engineer). Which agent actually wrote each file is UNVERIFIED, since I cannot see writer identity.

7. Hadoop count updates: PASS; the assertions were not weakened.
   - They are still exact equalities.
   - DBLP accounting is consistent with the manifest's 9 DBLP records:
     - 9 in, 9 accepted (PipelineIntegrationSuite.scala:46).
     - With 2 malformed records added: 11 in, 9 accepted, 2 rejected (:104, :109), and the reject reason list is unchanged (:115-123).
     - With 1 truncated record added: 10 in, 9 accepted, 1 rejected (:158).
   - Job 2 input of 14 equals the manifest counts for OpenAlex, ORCID and Crossref: 6 + 1 + 7 (:48).
   - Works 19, pairs 12 and teams 19 (:50, :56, :57) are consistent with ReviewQueueSuite's 19 works (ReviewQueueSuite.scala:106). I did not derive them independently from the raw samples (UNVERIFIED beyond the passing check).

Findings:

- MINOR-A (new; conflict detection fires too broadly). Resolver.scala:230-235 labels a pair "conflict" whenever any shared authoritative scheme differs, regardless of how dissimilar the records are.
  - Effect: two plainly unrelated works with different DOIs, or two OpenAlex mentions with different OpenAlex author IDs, get category conflict instead of rejected. Example: blind line 1 / meta line 1 is "researcher|exact-id|unresolved", conflict, score 0.55.
  - Correctness: this is NOT a merge-safety bug. Conflict maps to NonMatch (Resolver.scala:25), so these pairs are correctly not merged, and precision and recall over positives are unaffected.
  - Cost 1: it makes the conflict category useless for diagnosis.
  - Cost 2: it drives the queue size. Every conflict is mandatory (ReviewQueue.scala:138-139), giving 482 mandatory pairs and 167 of the 171 work pairs (ReviewQueueSuite.scala:108, 111), about 2.7 times the 200 target. Human effort goes on easy negatives.
  - Cost 3: an OpenAlex author ID is OpenAlex's own disambiguation output, not a ground-truth identifier. Treating it as authoritative turns OpenAlex split-profile errors into permanent false negatives.
  - Suggested fix for entity-resolution-engineer: emit conflict only when non-ID evidence is at least tReject. Otherwise reject with a reason code such as `authoritative-id-differs`, still keeping the IdConflict record. As a lighter alternative, let reject-band conflicts count as filler in queue selection.
  - Either fix changes behaviour and needs a test. It touches no threshold or weight, but it regenerates the queue, so the human should decide before labelling.
- NIT: StableIdContractSuite.scala:28 and KeysSuite.scala:201 restate the formula. KeysSuite would be a stronger Phase 4 pin if it also asserted the literal ID string, as core does at :24.
- Carried forward from round 1 and not re-examined (out of scope for this repair): MINOR-1 (adjudicator model version), MINOR-2 (silent skips in SampleLoader), MINOR-4 (lossy provenance), the profile-ID prefix MINOR, and NIT-1 to NIT-3. NIT-4 appears resolved: EvalMain now defaults to gold-v2 plus the sidecar (EvalMain.scala:9-20, 32).

ASSUMPTIONS: The git status snapshot at session start lists every changed path. The ER tree has no git baseline, so I reviewed files as they now stand.
RISKS: If MINOR-A is left as is, labelling costs 532 pairs, and OpenAlex author-ID errors show up as conflicts that are never merged.
MANUAL ACTION REQUIRED: The human decides whether to address MINOR-A before labelling starts. Labels are keyed by candidate_id, so they would survive a queue regeneration, but the selection would change.
BLOCKED-ON OWNER: None
BLOCKED-ON EVIDENCE: None for the verdict. The suite counts and the ordering of the check after the final edits stay UNVERIFIED unless the sbt output is supplied.
NEXT GATE: The human decides on MINOR-A, then the human gold-labelling gate on modules/entity-resolution/gold/review-queue-v2.jsonl, written to gold/gold-v2.jsonl.
