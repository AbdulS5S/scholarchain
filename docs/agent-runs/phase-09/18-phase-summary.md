# Phase 9 summary: runtime collaboration-analysis workflow

Assembled by the orchestrator on 2026-11-26. Requirements are in `prompt.md`. All runs used Java 17 (temurin 17.0.21.1). Nothing has been committed; the human commits.

## Work orders and verdicts

| # | Owner | Work | Result | Review |
|---|---|---|---|---|
| 00 | storage-engineer | Runtime read ports: closed Cypher template catalogue, MetricReader, ResearcherDirectory, AuditSink | PASSED seq=362 | 03: REQUEST-CHANGES (1 MAJOR) |
| 04/05 | storage-engineer | Repair 01: Neptune refuses off-catalogue text, plus 6 minor fixes | storage 66/66; full check blocked by rag WIP | 06: **APPROVE** |
| 01/07 | rag-engineer | Ten-stage workflow and benchmark suite | PASSED seq=392 | 08: REQUEST-CHANGES (2 BLOCKER, 2 MAJOR) |
| 09/10 | rag-engineer | Repair 02 | PASSED seq=398 | 11: REQUEST-CHANGES (3 BLOCKER, 1 MAJOR) |
| 12/13 | rag-engineer | Repair 03: typed claims rendered from evidence | PASSED seq=407 | 14: REQUEST-CHANGES (1 BLOCKER, 2 MAJOR) |
| 15/16 | rag-engineer | Repair 04: no model-authored string reaches the answer | PASSED seq=410 | 17: **REQUEST-CHANGES (1 MAJOR, no BLOCKER)** |

The orchestrator also ran 5 intermediate checks (one by hand, at seq 377, and the rest when the Stop hook required them) while the rag work was still in progress. All of them FAILED on rag compile errors in that unfinished code.

## Final check and benchmark (seq=410)

From `02-command-output/sbt-check-repair04-rag.txt`:
- `exit=0 status=PASSED seq=410 time=2026-11-26T06:10:08Z head=72dd93f`
- `markTestRun ... (suites=47, passed=413)`
- rag: `Passed: Total 88, Failed 0`

Benchmark lines from the same log:
```
benchmark-graph plan_accuracy=15/15 exact_metric=12/12 exact_path=3/3 false_abstentions=0/15
benchmark-plan-other plan_accuracy=15/15 (semantic, abstention, injection cases)
benchmark-semantic queries=5 hits@3=5/5 mrr=1.0000
benchmark-abstention correct=6/6
benchmark-verification verified=123 partially_supported=39 unsupported=1 conflicting=0
benchmark-injection passed=5/5
```
The fixture and questions were written by the rag-engineer in the same session as the planner rules, so these numbers do not measure generalization. No live model has been run.

## Gate status (from review 17)

| Gate | Status |
|---|---|
| User text cannot become arbitrary database code | PASS |
| Ambiguous names do not silently resolve | PASS |
| Every numerical and path claim has evidence ids | PASS |
| Unsupported claims removed, weakened, or labelled | PASS with one gap (MAJOR 1: a poisoned field on a paper document can be marked VERIFIED as a title, shown only in the "not verified against the graph" section) |
| Prompt-injection tests pass | PASS (5/5, plus the R4 tests) |
| Deterministic graph and semantic retrieval evaluated separately | PASS |
| Code review returns APPROVE | **NOT MET**: rag REQUEST-CHANGES (1 MAJOR); storage APPROVE |

## Open items
1. **rag repair 05** (proposed; not started because the human asked to stop after this review):
   - MAJOR 1: delete `fromProfile`, or limit each title parser to its document type, and add a test with a poisoned paper field;
   - MINOR 2: add a DESCRIPTIVE coverage test;
   - NITs 3-7 as needed.
2. **spark-engineer**: export the Researcher node properties the templates read: runId, normalizedName, sourceIds, matchConfidence, policyVersion, componentId, componentSize, communityId, communitySize, coreness.
3. **storage-engineer**:
   - metric loader into ArtifactRegistry;
   - evidenceRef on Membership and CommunityMember;
   - NITs 9-11 from review 06.
4. **service-engineer**: LlmClient adapter and WorkflowConfig wiring.
5. **Phase 14**: verify the Neptune `USING QUERY:TIMEOUTMILLISECONDS` hint, list slicing and list ORDER BY, and run a live model evaluation.
6. **A separately authored evaluation question set.**

## Human decision
Not recorded. The human writes `human-decision.md` and commits.
