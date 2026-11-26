# Phase 11 repair 09: entity-resolution-engineer final report (verbatim)

Copied by the orchestrator on 2026-11-26. Recorded check: `exit=0 status=PASSED seq=488 time=2026-11-26T16:22:46Z head=54fc436`.
Eval outputs copied to `02-command-output/er-eval-before-repair09.txt` and `er-eval-after-repair09.txt`; orchestrator
`diff` of the `eval:`/`[...]` lines differs only in the sbt `[success] Total time ... completed <timestamp>` line.

---

STATUS: COMPLETE

Summary: Repair 09 is done. `Text.key` now calls core `normalizeTextV3` directly. Before, it went through the `normalizeText` alias, which can move to a new version without notice. I bumped `Text.Version` to `er-normalize-v2` and `Features.Version` to `er-features-v2`. Every resolution decision records `featureVersion`, so it now names the normalization that produced it. I changed no gold-set labels, thresholds, weights or policy versions. The gold-set evaluation output is identical before and after. Both runs already went through V3, because core had moved the alias in repair 03; the 200-pair gold sample contains no format characters. `sbt check` PASSED. I ran it twice: the first run FAILED on formatting, explained below.

OWNER: entity-resolution-engineer

WORK ORDER: Phase 11 repair 09 (R1, ER side), from /Users/abdulswork/Desktop/scholarchain/docs/agent-runs/phase-11/14-repair-08-round2-work-orders.md. This is a code change plus a version bump. It is not a policy/threshold change and not a label change.

FILES CREATED: None

FILES MODIFIED:
- /Users/abdulswork/Desktop/scholarchain/modules/entity-resolution/src/main/scala/scholarchain/er/normalize/Text.scala: `Version = "er-normalize-v2"`; `def key(s: String): String = StableHash.normalizeTextV3(foldDiacritics(s))`; doc updated.
- /Users/abdulswork/Desktop/scholarchain/modules/entity-resolution/src/main/scala/scholarchain/er/features/Features.scala: `Version = "er-features-v2"`; new `val NormalizeVersion: String = Text.Version`, recording the normalization the features use.
- /Users/abdulswork/Desktop/scholarchain/modules/entity-resolution/src/main/scala/scholarchain/er/review/ReviewQueue.scala: new `val QueueFeatureVersion: String = "er-features-v1"`, used in `runManifest` in place of `Features.Version`. Without it, the bump would change the `run_id` of the frozen, human-labeled v2 queue. That `run_id` is stored in the committed sidecars the gold labels join to, and the "committed equals regenerated" tests would fail. Those tests still pass, which shows the queue content is unchanged under the new features.
- /Users/abdulswork/Desktop/scholarchain/modules/entity-resolution/src/main/scala/scholarchain/er/normalize/Names.scala and .../Identifiers.scala: doc comments only (`er-normalize-v1` to `er-normalize-v2`).
- /Users/abdulswork/Desktop/scholarchain/modules/entity-resolution/src/test/scala/scholarchain/er/NormalizationSuite.scala: 2 new tests.
  - "er-normalize-v2: soft hyphen and ZWSP never split a name (core normalizeTextV3)": `Text.key("Hans Mül­ler")` and `Text.key("Hans Mül​ler")` both give "hans muller"; `Names.parse` with a ZWSP or soft hyphen equals the clean name.
  - "feature version records the normalization that produced the features": checks `Features.Version == "er-features-v2"` and `Features.NormalizeVersion == Text.Version`.

COMMANDS RUN:
1. `JAVA_HOME=/Library/Java/JavaVirtualMachines/temurin-17.jdk/Contents/Home sbt -batch "entityResolution/runMain scholarchain.er.eval.EvalMain"` (baseline): exit 0.
2. `sbt -batch "entityResolution/testOnly scholarchain.er.NormalizationSuite"` with the new tests and no code change: failed to compile with `value NormalizeVersion is not a member of object scholarchain.er.features.Features`, as expected before the change.
3. `sbt -batch "entityResolution/test"` after the change: `Passed: Total 72, Failed 0, Errors 0, Passed 72`.
4. EvalMain again (after the change): exit 0. Diffing the eval and metric lines of the two runs printed IDENTICAL.
5. `.claude/hooks/run-sbt-check.sh` (first run): FAILED, exit 1. `scalafmt: 1 files must be formatted (modules/entity-resolution)`, recorded as `exit=1 status=FAILED seq=487 time=2026-11-26T16:16:11Z head=54fc436`. My edits were made through a Bash python script, so the format-on-write hook never ran on them.
6. `sbt -batch "entityResolution/scalafmtAll"`: `Reformatted 1 Scala sources`.
7. `.claude/hooks/run-sbt-check.sh` (final): PASSED, exit 0.

TEST RESULTS: The final `sbt check` passed and was recorded as `exit=0 status=PASSED seq=488 time=2026-11-26T16:22:46Z head=54fc436 source=run-sbt-check.sh`. Exact line: `run-sbt-check: sbt check PASSED; result recorded at .claude/state/sbt-check-last`. Every per-project line read `Failed 0, Errors 0`. The entity-resolution module shows `Passed: Total 72, Failed 0, Errors 0, Passed 72`.

VALIDATION RESULTS: Gold-set evaluation, before and after identical. Verbatim (calibration sweep lines omitted here; they are also identical):
```
eval: gold=modules/entity-resolution/gold/gold-v2-200.jsonl lines=200 sidecar=modules/entity-resolution/gold/review-queue-v2-200.meta.jsonl lines=200
eval: labeled=200 unlabeled=0 label_errors=0
eval: evaluation_split=evaluation calibration_split=calibration
[researcher] overall tp=25 fp=0 fn=0 tn=12 unresolved_match=0 unresolved_non_match=43 unsure=8 precision=1.0000 recall=1.0000 f1=1.0000 coverage=0.4625 unresolved_rate=0.5375
[researcher] path=exact-id tp=17 fp=0 fn=0 tn=9 unresolved_match=0 unresolved_non_match=0 unsure=0 precision=1.0000 recall=1.0000 f1=1.0000 coverage=1.0000 unresolved_rate=0.0000
[researcher] path=deterministic-bibliographic tp=5 fp=0 fn=0 tn=0 unresolved_match=0 unresolved_non_match=0 unsure=0 precision=1.0000 recall=1.0000 f1=1.0000 coverage=1.0000 unresolved_rate=0.0000
[researcher] path=probabilistic tp=3 fp=0 fn=0 tn=3 unresolved_match=0 unresolved_non_match=43 unsure=8 precision=1.0000 recall=1.0000 f1=1.0000 coverage=0.1224 unresolved_rate=0.8776
[researcher] path=llm-adjudicated tp=0 fp=0 fn=0 tn=0 unresolved_match=0 unresolved_non_match=0 unsure=0 precision=n/a recall=n/a f1=n/a coverage=n/a unresolved_rate=n/a
[work] overall tp=12 fp=0 fn=0 tn=36 unresolved_match=0 unresolved_non_match=2 unsure=1 precision=1.0000 recall=1.0000 f1=1.0000 coverage=0.9600 unresolved_rate=0.0400
[work] path=exact-id tp=10 fp=0 fn=0 tn=19 unresolved_match=0 unresolved_non_match=0 unsure=1 precision=1.0000 recall=1.0000 f1=1.0000 coverage=1.0000 unresolved_rate=0.0000
[work] path=deterministic-bibliographic tp=1 fp=0 fn=0 tn=0 unresolved_match=0 unresolved_non_match=0 unsure=0 precision=1.0000 recall=1.0000 f1=1.0000 coverage=1.0000 unresolved_rate=0.0000
[work] path=probabilistic tp=1 fp=0 fn=0 tn=17 unresolved_match=0 unresolved_non_match=2 unsure=0 precision=1.0000 recall=1.0000 f1=1.0000 coverage=0.9000 unresolved_rate=0.1000
[work] path=llm-adjudicated tp=0 fp=0 fn=0 tn=0 unresolved_match=0 unresolved_non_match=0 unsure=0 precision=n/a recall=n/a f1=n/a coverage=n/a unresolved_rate=n/a
```
The full outputs of both runs are in /private/tmp/claude-503/-Users-abdulswork-Desktop-scholarchain/a91bf82c-a0de-4ac7-996d-f96096759695/scratchpad/eval-before.txt and /private/tmp/claude-503/-Users-abdulswork-Desktop-scholarchain/a91bf82c-a0de-4ac7-996d-f96096759695/scratchpad/eval-after.txt. The committed /Users/abdulswork/Desktop/scholarchain/modules/entity-resolution/gold/eval/eval-v2-200.txt was not changed.

Hadoop stage versions: entity-resolution does not filter on `hadoop.blocking` or `hadoop.candidates` stage versions anywhere. `SampleResolve` reads the `candidates-v1/candidates` and `blocking-v1/blocks` part files by directory and checks no stage version. Hadoop's move to stage version "2" needs no change here.

ASSUMPTIONS:
- Policy versions (`er-researcher-policy-v1`, `er-work-policy-v1`) do not include `Text.Version` and no threshold changed, so I left them as they are. The normalization change is recorded through `Features.Version`, which every decision carries as `featureVersion`.
- The "before" evaluation already ran under V3, since core moved the alias in repair 03. So before and after both use the same normalization; the difference is the version labels and the explicit V3 call.

RISKS:
- Spark, or any later consumer that compares `featureVersion == "er-features-v1"`, would see `er-features-v2` on newly produced resolutions. Spark's tests pass inside `sbt check`.
- `ReviewQueue.QueueFeatureVersion` is pinned at `er-features-v1` on purpose, so the frozen labeled queue keeps its `run_id`. Any future queue regeneration must bump it deliberately.

MANUAL ACTION REQUIRED: None

BLOCKED-ON OWNER: None

BLOCKED-ON EVIDENCE: None

NEXT GATE: Match-policy review, then code review, of the entity-resolution diff. The reviewer should check the `QueueFeatureVersion` pin.
