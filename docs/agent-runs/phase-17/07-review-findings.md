# WO-17-R1 code-reviewer findings, condensed copy by the orchestrator

Condensed, not verbatim. Verdict: **CHANGES REQUESTED**. The numbers are sound: the Experiment A, DBLP slice, dev-2c8e73b-001, dev-43d14bf-001, cleanup, ER, retrieval, sample-1g, service-limits and threat-model references were checked against committed records and match. No secrets, account IDs, ARNs or instance IDs found in the diff. No ownership violation; no agent-written human decision. Required README heading at README.md:57; all nine Phase 17 documents exist. Demo command matches build.sbt:180 and ApiSuite (20 tests; not replayed).

| ID | Severity | Blocks submission | Location | Finding |
|---|---|---|---|---|
| F1 | MAJOR | yes | docs/evaluation.md:121-122, 191-192, phase table; reports/final-report.md:24 | "No phase folder after phase-14 / for phase 15" is now false; phase-15/ exists |
| F2 | MAJOR | yes (human file) | reports/final-report.md:63; README.md:27 | Unresolved "Before submission, add..." instruction; README calls the report a draft |
| F3 | MAJOR | yes | docs/evaluation.md:143-146 | Attributes the "separate EMR approval" quote to dev-43d14bf-001.yaml (it is in dev-2c8e73b-001.yaml:14) and implies the EMR approval is recorded; it is not archived |
| F4 | MAJOR | no (security escalation) | docs/runbook.md:119-124 | Gap in the guard's executor binding for guard-bound infra scripts (only usage text was printed); route to factory-engineer; remove the reproduction detail from the runbook |
| F5 | MINOR | no | docs/evaluation.md:148-149 | V1 self-check counts stated as fact; CSV not archived |
| F6 | MINOR | no | README.md:139-141; docs/runbook.md:102-115 | Replayed-command results have no archived output |
| F7 | MINOR | no (human file) | reports/final-report.md:26 | "the reviewer accepted" stated as fact; review records unarchived |
| F8 | MINOR | no | docs/runbook.md:22 | Experiment A ran via run-pipeline.sh (YAML manifest), not run-experiment.sh |
| F9 | MINOR | no | README.md:261-263 | README pending note omits live S3 Vectors testing and the AWS API demo |
| F10 | MINOR | no | reports/final-report.md | Unowned path; docs/agents.md assigns the final report to docs/report/** |
| F11 | NIT | no | docs/diagrams/module-dag.mmd:14; docs/architecture.md:24 | `tests` drawn depending only on core; build.sbt:218-221 shows all modules |
| F12 | NIT | no | reports/final-report.md:50-61 | Omits evaluation pending items 9 and 10 (points to full list) |
| F13 | NIT | no | phase-17/02-command-output/sbt-check-seq607.txt:1 | Contains a local home-directory path |

Orchestrator confirmation (2026-11-30): F1, F2, F3 and F7 text confirmed at the cited lines; the "separate EMR approval" quote occurs only in releases/records/dev-2c8e73b-001.yaml.
