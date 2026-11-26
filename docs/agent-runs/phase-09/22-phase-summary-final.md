# Phase 9 final summary (supersedes the gate status in 18-phase-summary.md)

Assembled by the orchestrator on 2026-11-26. `18-phase-summary.md` is left unchanged, because records are append-only.

## Since 18-phase-summary.md
- Repair 05 (`19`/`20`): the paper-title parse is limited to the `Title:` field of `paper_summary` documents, and the profile-section parse is deleted. A DESCRIPTIVE claim with uncovered or empty subjects is now UNSUPPORTED. Two new tests (R5-1, R5-2) failed before the fix and pass after it.
- Check, run once (`02-command-output/sbt-check-repair05-rag.txt`): `exit=0 status=PASSED seq=413 time=2026-11-26T06:30:35Z head=72dd93f`, `markTestRun (suites=48, passed=415)`, rag `Passed: Total 90, Failed 0`.
- Benchmark (from the same log):
```
benchmark-graph plan_accuracy=15/15 exact_metric=12/12 exact_path=3/3 false_abstentions=0/15
benchmark-plan-other plan_accuracy=15/15 (semantic, abstention, injection cases)
benchmark-semantic queries=5 hits@3=5/5 mrr=1.0000
benchmark-abstention correct=6/6
benchmark-verification verified=123 partially_supported=39 unsupported=1 conflicting=0
benchmark-injection passed=5/5
```
- Review 21: **APPROVE** (2 optional NITs). Storage review 06: **APPROVE**.

## Scope check (orchestrator, `git status --short`, `git diff --stat`)
- Source changes are under `modules/rag/**` and `modules/storage/**` only:
  - tracked: 5 files changed, 227 insertions(+), 50 deletions(-);
  - plus untracked rag workflow files, prompts, schemas and tests, and the storage `RuntimePorts` files.
- No change to core, build or constitutional files.

## Gate status

| Gate | Status |
|---|---|
| User text cannot become arbitrary database code | PASS |
| Ambiguous names do not silently resolve | PASS |
| Every numerical and path claim has evidence ids | PASS |
| Unsupported claims removed, weakened, or labelled | PASS |
| Prompt-injection tests pass | PASS |
| Deterministic graph and semantic retrieval evaluated separately | PASS |
| Code review returns APPROVE | PASS (storage 06, rag 21) |

## Still open (not Phase 9 gate items)
See `18-phase-summary.md`, open items 2-6:
- the Spark Researcher node properties;
- the storage metric loader and Membership evidenceRef;
- the services wiring;
- Phase 14 checks of the Neptune syntax details and a live model evaluation;
- a separately authored evaluation set.

Accepted residual risk: a poisoned real Title field of a paper document can appear only under "Descriptive context (not verified against the graph)" and is never counted as graph evidence.

## Human decision
Not recorded. The human writes `human-decision.md` and commits.
