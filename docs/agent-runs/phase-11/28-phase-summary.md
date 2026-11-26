# Phase 11 summary: adversarial tests, adversarial review, repair loop

Assembled by the orchestrator on 2026-11-26. Base commit `54fc436`. Nothing committed; the human commits.

## Outcome
- Final reviewer verdict: **APPROVE** (`27-final-re-review-findings.md`), across reviews 04, 13, 16, 23.
- Final check: `exit=0 status=PASSED seq=498 time=2026-11-26T17:08:56Z head=54fc436 source=run-sbt-check.sh`;
  `.last-test-run` result=PASSED projects=9 suites=60 passed=564 failed=0 skipped=0
  run_id=de0cef10-1448-40a4-913f-ac9a22114400 (`02-command-output/sbt-check-final-status.txt`, `sbt-check-final.log`).
- Test count growth: base `sbt check` (Phase 10) 50 suites / 439 tests -> 60 suites / 564 tests. `tests` project: 4 suites / 33
  tests -> 12 suites / 119 tests.
- AWS integration tests: **PENDING** by human decision (none written; `aws`/`emulator` tags excluded from `sbt check`).

## Records (in order)
| File | Content |
|---|---|
| `prompt.md` | Human prompt, verbatim |
| `00-test-work-order.md`, `01-test-agent-report.md` | Adversarial tests (test-engineer): 71 new tests, 5 defects D1-D5, Spark suite blocked |
| `03-review-work-order.md`, `04-review-findings.md` | Adversarial review: REQUEST_CHANGES (D1-D5 confirmed, F1 major, N1/N2) |
| `05`-`10` repair work orders + reports | Round 1: build (Spark Test edge), storage D1, domain D5 + F1 core, rag D2/D3/F1, services D4/F1, tests N1/N2/Spark restore/LLM fixtures -> exposed spark S1/S2 |
| `11-repair-07-spark-*` | Spark S1/S2 fix; first full PASS |
| `12-re-review-work-order.md`, `13-re-review-findings.md` | Re-review: REQUEST_CHANGES (R1 major; R2-R9) |
| `14-repair-08-round2-work-orders.md` | Round 2 work orders (R1 decision: bump downstream versions) |
| `15-orchestrator-correction-01.md` | Corrects an orchestrator note in `10-...-agent-report.md` |
| `16-review-spark-findings.md` | Spark review: APPROVE (SR1-SR3 residual) |
| `17`-`21` | Round 2 reports: hadoop R1, ER R1, rag R4/R7/R8, services R6, tests R2/R3 |
| `22-final-review-work-order.md`, `23-final-review-findings.md` | Final review: REQUEST_CHANGES (G1 major: ER read stale hadoop v1 dirs) |
| `24-repair-13-14-work-orders.md`, `25`, `26` | ER G1/G3 fix; optional cross-module handoff test deferred (needs Hadoop Test edge) |
| `27-final-re-review-findings.md` | Final verdict APPROVE |
| `02-command-output/` | Check logs/status per repair, ER eval before/after |

## Defects found and fixed (owner, test)
| Id | Defect | Owner | Proving tests |
|---|---|---|---|
| D1 | S3 Vectors 408 not retried | storage-engineer | StorageFaultsSuite; AwsAdapterSuite (2 new) |
| D2 | Unicode-blank abstract chunked | rag-engineer | SemanticAdversarialSuite; ChunkingSuite |
| D3 | Semantic-context metadata not neutralized | rag-engineer | SemanticAdversarialSuite; SemanticContextSuite |
| D4 | Evidence readable cross-principal, leaked queryId | service-engineer | ApiAdversarialSuite; ApiSuite T5b/T5c/T5d |
| D5 | Invisible format chars split name tokens | domain-engineer | ConfigAndUnicodeSuite; TextNormalizationContractSuite |
| F1 | rag evidence-id scheme drifted from core | domain + rag + service | EvidenceIdV2ContractSuite; Repair11Suite; ApiSuite T5a |
| S1/S2 | Conflicting resolution fanned out to edges silently | spark-engineer | GraphKnownCasesSuite; CollaborationPipelineSuite (2 new) |
| R1 | Normalization change under unchanged stage/feature versions | hadoop + ER | KeysSuite; NormalizationSuite |
| R4/R7 | Core provenance wrong; C1 controls chunked | rag-engineer | Repair11Suite; ChunkingSuite |
| G1 | ER read hadoop `-v1` dirs after hadoop bumped to v2 | entity-resolution-engineer | SampleResolveSuite |
| N1/N2/R2/R3/G3 | Test-quality nits (raw invisibles, wrong titles) | test-engineer / ER | — |

## Coverage of the 21 required categories
All 21 are covered (`01-test-agent-report.md` table). Category 8 (degree, components, shortest path, bridges, k-core)
and the Spark parts of 6, 7 and 9 were GAP until repair 01 and are now covered by `GraphKnownCasesSuite` (15 tests,
all passing).

## Decisions taken in this phase
- Human (in conversation): D4 owner-scoped 404; F1 adopt core contract in rag now; D5 add normalization V3 now; AWS tests pending.
- Orchestrator: U+200B does not separate tokens (follows D5; `10-repair-06-test-work-order.md` item 4); R1 bump
  downstream versions rather than pin V2; repair 14 deferred.

## Residual risks for the human to accept or schedule
- R5 (minor): API answers use rag's internal evidence bundle on the wire; core `AnswerClaim`/`EvidenceBundle` mapping
  (`CoreEvidence`) has no production caller, and evidence paths are not joined to `GraphEdgeId`.
- R9 (nit): new `EvidenceType` values rejected by pre-change readers.
- SR1 (minor): Authorship count reconciliation off by one for some malformed-input cases; SR2/SR3 nits.
- G2 (minor): core `StageRecords.FeatureVersion = "hadoop-features-v1"` unchanged though hadoop features use V3 (candidate
  stage version is "2").
- G4/G5 (nits): pinned review-queue feature label; CoreEvidence ref x run cross product.
- Repair 14 deferred: no end-to-end Hadoop -> ER handoff test (needs a build-engineer Hadoop Test-scope edge that conflicts
  with Spark's Hadoop 3.3.4 client).
- Persisted data migration: evidence ids (v2), chunk keys (`chunk-policy.v3`), hadoop stage v2 outputs, ER
  `er-features-v2` and `er-sample-resolve-v2` all change identifiers; stored artifacts must be re-derived, not prefix-rewritten.
- In-memory services stores; timing-based concurrency tests; AWS adapters untested live.

## Gate
| Gate | Status |
|---|---|
| No critical or major verified finding remains | PASS (final APPROVE) |
| Every production behaviour change has a relevant test | PASS (per review 23/27; R6 test was green-first by design) |
| All tests pass under their declared profiles | PASS (564/564; AWS profile pending by human decision) |
| No reviewer wrote production code | PASS (code-reviewer has no write tools; reported FILES MODIFIED: None each time) |
| Repair records identify owners and rerun evidence | PASS (files 05-26) |

## Scope check
`git status --short`: only owned paths changed (build.sbt, project/Dependencies.scala, modules/{core,entity-resolution,hadoop,
rag,services,spark,storage}/**, tests/**, docs/agent-runs/phase-11/**). No constitutional, infra or dataset file changed.

## Human decision
Not recorded. The human writes `human-decision.md` and commits.
