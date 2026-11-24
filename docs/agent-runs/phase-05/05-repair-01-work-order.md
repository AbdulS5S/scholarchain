# Phase 5 repair 01 work orders

Trigger: `03-review-findings.md` (CHANGES-REQUESTED, MAJOR-1 and MAJOR-2) and
the human's request: "Can you fix the two issues the reviewer found and get the
list to 200 pairs for me to review? Run sbt check and have the reviewer check
the fixes. Keep it quick and tell me what's done."

Routing (one owner per path, `docs/agents.md`):

| Order | Agent | Scope |
|---|---|---|
| 1a | `domain-engineer` | Core `CandidateId.derive` reproducing Hadoop's `cand:hd:v1:` derivation exactly; contract test |
| 1b (parallel) | `dataset-engineer` | Append synthetic records to `datasets/samples/**` so the queue can reach ≥ 200 pairs with hard cases; manifest and validation tests; list downstream test assertions that change |
| 2a | `hadoop-engineer` | `Features.candidateId` delegates to core; update `PipelineIntegrationSuite` counts from an actual run |
| 2b (parallel) | `entity-resolution-engineer` | Queue IDs from core `CandidateId`; blind `review-queue-v2.jsonl` plus `review-queue-v2.meta.jsonl` sidecar; evaluator joins on the sidecar; label-free selection rule; post-hoc hard-case coverage; no labels, no threshold or weight changes |

Each work order instructed the agent to run
`JAVA_HOME=/Library/Java/JavaVirtualMachines/temurin-17.jdk/Contents/Home .claude/hooks/run-sbt-check.sh`
and report its exact line. The full work-order texts were sent in this
orchestrator session; their binding content is summarized in the table above
and reflected in each agent's report (`05-repair-01-*-report.md`).

Final check on the tree after all four agents finished: see
`02-command-output/05-repair-01-sbt-check.md` (`exit=0 status=PASSED seq=189`).
Re-review: `05-repair-01-review-findings.md` (APPROVE, new MINOR-A).
