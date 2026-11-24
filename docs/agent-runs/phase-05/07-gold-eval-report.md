# Phase 5 gold evaluation

Human instruction: "I checked all 200 labels in gold-v2-200-draft.jsonl. Copy just the labels into gold-v2-200.jsonl by candidate ID, run the Phase 5 evaluation, and save the results. Keep it to five minutes total and give me a quick summary."

Human answer to the orchestrator's question about the empty reviewer fields: reviewer "Abdul Samad", reviewed_at "2026-11-24" on all 200 lines.

Routed to `entity-resolution-engineer` (owner of `modules/entity-resolution/gold/**`). No weight, threshold, policy, feature or resolver change.

Orchestrator pre-check of the draft (read only): 200 lines, 200 unique candidate IDs, exactly the IDs of `review-queue-v2-200.jsonl`; non-label content identical to the queue; labels non_match 137, match 47, unsure 16; reviewer and reviewed_at null on every line.

Outputs:
- `modules/entity-resolution/gold/gold-v2-200.jsonl`, sha256 `40caf99bffdd075ef8ff7c78dbb96db5633ee7205631373ab1986607d28050b8`
- Full eval stdout: `modules/entity-resolution/gold/eval/eval-v2-200.txt`, copied unchanged to `02-command-output/07-gold-eval-v2-200.txt`
- Recorded check after the agent's final change: `exit=0 status=PASSED seq=199 time=2026-11-24T10:35:49Z head=396a76c source=run-sbt-check.sh` (suites=25, passed=233)

## Agent report (verbatim)

STATUS: COMPLETE

Summary: I copied the 200 labels into gold-v2-200.jsonl and checked the result: 200 lines, label counts match the draft, and the label slots are the only change from the queue. I then ran the Phase 5 evaluation: on the evaluation split both kinds got precision, recall and F1 of 1.0000, with no false positives or false negatives. The one weak spot is coverage for researchers (0.4625; 43 of their 80 labeled evaluation pairs were left unresolved). `sbt check` PASSED. I did not change any weight, threshold, policy, feature or resolver code, and I did not edit the draft.

OWNER: entity-resolution-engineer

WORK ORDER: Phase 5 gold evaluation. Copy the human-checked labels from the draft into gold-v2-200.jsonl, run EvalMain, save the output, run sbt check. This is a label change only, with no policy or code change.

FILES CREATED:
- /Users/abdulswork/Desktop/scholarchain/modules/entity-resolution/gold/eval/eval-v2-200.txt (full sbt stdout of the eval run, 41 lines, unedited)

FILES MODIFIED:
- /Users/abdulswork/Desktop/scholarchain/modules/entity-resolution/gold/gold-v2-200.jsonl (the file is untracked, so git shows no diff for it)

COMMANDS RUN:
1. `python3 -I <scratchpad>/merge.py review-queue-v2-200.jsonl gold-v2-200-draft.jsonl gold-v2-200.jsonl` (script at /private/tmp/claude-503/-Users-abdulswork-Desktop-scholarchain/40904444-b8f0-4ac0-aea6-f7a9c57a88f9/scratchpad/merge.py). It starts from the queue lines in their original order and fills in `label` from the draft line with the same candidate_id, `reviewer`="Abdul Samad" and `reviewed_at`="2026-11-24". It takes nothing else from the draft. Its checks, each of which would stop the script if it failed:
   - Exactly 200 queue lines and 200 unique draft IDs, and every ID matched with none left over.
   - Every queue line had null label, reviewer and reviewed_at.
   - Every label is match, non_match or unsure.
   - Non-label fields are equal to the queue line, with the same key order.
   - Each output line is byte-identical to its queue line apart from the three filled slots.
   Output: `lines 200 gold {'non_match': 137, 'unsure': 16, 'match': 47} draft {'non_match': 137, 'unsure': 16, 'match': 47} equal True`
2. `JAVA_HOME=/Library/Java/JavaVirtualMachines/temurin-17.jdk/Contents/Home sbt -batch "entityResolution/runMain scholarchain.er.eval.EvalMain"`: exit 0. Output saved verbatim to gold/eval/eval-v2-200.txt.
3. `JAVA_HOME=/Library/Java/JavaVirtualMachines/temurin-17.jdk/Contents/Home .claude/hooks/run-sbt-check.sh`: exit 0.

TEST RESULTS:
- Exact line: `run-sbt-check: sbt check PASSED; result recorded at .claude/state/sbt-check-last`
- Preceding lines:
  - `[info] markTestRun: wrote /Users/abdulswork/Desktop/scholarchain/.claude/.last-test-run (suites=25, passed=233)`
  - `[success] Total time: 204 s (0:03:24.0), completed Nov 24, 2026, 4:35:49 AM`

VALIDATION RESULTS: see `02-command-output/07-gold-eval-v2-200.txt` for the exact eval output. False positives and false negatives: none (fp=0, fn=0 for both kinds), so none can be listed. The `llm-adjudicated` path is empty because EvalMain resolves with no adjudicator. The output does not name the split on the `overall` and `path=` lines; in Evaluator.evaluate they are computed only from `evaluation`-split labels, and the sweep only from `calibration`.

Policy and model versions, from the code (not the eval output):
- Researcher policy `er-researcher-policy-v1`: tAccept=0.85, tReject=0.45, adjudicateLow=0.60, adjudicateHigh=0.80, minCoverage=0.50
- Work policy `er-work-policy-v1`: tAccept=0.90, tReject=0.50, adjudicateLow=0.65, adjudicateHigh=0.85, minCoverage=0.50
- Prompt version: `er-adjudication-prompt-v1` (Adjudication.scala:163); model version: `claude-opus-5-5` (Adjudication.scala:69). Neither was used in this run.

Missing from the eval output: policy versions, thresholds, prompt and model version (taken from code); a split label on overall and per-path lines; a JSON copy (EvalMain prints only text; adding JSON would be a code change outside this work order).

ASSUMPTIONS:
- The human's relayed statement ("I checked all 200 labels") is the human approval of these labels required by law 5 and the gold README. The per-label justification is the human's own review of every draft label.
- "Full stdout" includes sbt's own [info] and [success] lines, so the saved file is the unedited run output.

RISKS:
- The gold README says "Agents never write labels." I set the label values mechanically, copying them unchanged from the human-reviewed draft as the human instructed. Policy review should confirm this counts as human labelling.
- Researcher coverage on the evaluation split is low: 43 pairs labeled non_match were left unresolved on the probabilistic path (path coverage 0.1224).
- The sample is small (researcher evaluation total 80 resolved-or-unresolved pairs, work 50). Treat the 1.0000 scores with that in mind.
- The calibration sweep suggests the thresholds are sensitive, but any threshold change must be a separate policy work order. That order would bump the version, use only the calibration split, and must not touch labels.

MANUAL ACTION REQUIRED: The human should confirm the label copy (reviewer "Abdul Samad", reviewed_at "2026-11-24" on all 200 lines) and commit it in their own terminal.

BLOCKED-ON OWNER: None

BLOCKED-ON EVIDENCE: None

NEXT GATE: Match-policy review (gold-set evaluation recorded at /Users/abdulswork/Desktop/scholarchain/modules/entity-resolution/gold/eval/eval-v2-200.txt), then code review.
