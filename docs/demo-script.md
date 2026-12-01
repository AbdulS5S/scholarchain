# ScholarChain demo script

Written 2026-11-30 for commit `2c8e73b`. Part A is the local fixture demo, which has recorded
evidence. Part B is the AWS API demo, which is **pending**: it has never succeeded on record.

## Part A: local fixture demo (evidence exists)

**What it shows.** The services API over a real loopback HTTP server with bounded in-memory
fixtures: a collaboration query returns an evidence-backed answer, each cited evidence id can be
fetched, and the explain endpoint returns no reasoning or chain-of-thought keys. This is test
`T10 full lifecycle over loopback HTTP: query -> evidence -> explain` in
[`ApiSuite.scala`](../modules/services/src/test/scala/scholarchain/services/ApiSuite.scala)
(line 346), described in the
[Phase 10 service report](agent-runs/phase-10/01-service-agent-report.md) (line 112). Test `T1`
(line 32) covers a single synchronous evidence-backed answer.

**Steps.**

1. Show the fixtures and the test:
   [`ServiceFixtures.scala`](../modules/services/src/test/scala/scholarchain/services/ServiceFixtures.scala)
   and `ApiSuite.scala` line 346.
2. Run the API suite:

   ```
   sbt "services/testOnly scholarchain.services.ApiSuite"
   ```

3. Point out the result line for `scholarchain.services.ApiSuite` (0 failed).
4. Show the provenance in the answer: evidence ids follow the core `EvidenceId` scheme (test `T5a`,
   line 137), and evidence is scoped to its owner (`T5b`, line 144).
5. Show prompt-injection handling as text, not as a live model call: the untrusted-text markers in
   [`Prompts.scala`](../modules/rag/src/main/scala/scholarchain/rag/workflow/Prompts.scala) and the
   planner prompt [`collab-planner.v2.txt`](../modules/rag/src/main/resources/prompts/collab-planner.v2.txt).

**Recorded evidence.**

- Phase 10: `scholarchain.services.ApiSuite finished: 0 failed, 0 ignored, 16 total`
  ([log](agent-runs/phase-10/02-command-output/sbt-check-wo00-service.txt), line 280), inside an
  `sbt check` that PASSED at seq 439 ([Phase 10 summary](agent-runs/phase-10/03-phase-summary.md)).
- Latest full check: `sbt check` PASSED at HEAD `2c8e73b`, 70 suites, 631 tests, 0 failed
  ([seq 607 record](agent-runs/phase-17/02-command-output/sbt-check-seq607.txt)). That record
  gives totals only, not per-suite lines.

**Replay status.** The `sbt "services/testOnly ..."` command above was **not replayed** for this
document: `sbt` is not on the PATH of the documentation agent's shell (`command not found`, exit
127). The recorded results above are the evidence. Rehearse the command before presenting.

The command was checked statically against the source on 2026-11-30 (commit `5abfc2c`):

- `services` is the sbt project id: `lazy val services = (project in file("modules/services"))`
  in [`build.sbt`](../build.sbt) line 180, aggregated by the root project.
- `scholarchain.services.ApiSuite` is the fully qualified suite name: `package scholarchain.services`
  (line 1) and `class ApiSuite extends munit.FunSuite` (line 11) in `ApiSuite.scala`.
- The test names quoted above match the source: `T1` at line 32, `T5a` at line 137, `T5b` at
  line 144, `T10` at line 346.
- `ApiSuite.scala` now defines 20 tests (`grep -c 'test("'`); the Phase 10 log line says 16
  total, so expect a different total in a fresh run.

## Part B: AWS API demo (PENDING, not verified)

**Status.** No archived record shows the deployed API answering a question. The latest archived
smoke run, for `dev-2c8e73b-001`, had 23 PASS, 1 FAIL (`api-readyz` with healthy_targets=0), and
1 SKIPPED (the API HTTP query); the api task was running (1 of 1)
([smoke record](../releases/deployments/dev-2c8e73b-001-smoke.json)). The earlier
`dev-43d14bf-001` run had 22 PASS, 2 FAIL (`api-running` with running=0 desired=1, `api-readyz`
with healthy_targets=0), and 1 SKIPPED
([smoke record](../releases/deployments/dev-43d14bf-001-smoke.json)).

**Steps it would need** (each step names its source; none has been run for this demo):

1. Diagnose why the api target never becomes healthy: the human invokes `/incident`;
   `incident-responder` diagnoses read-only ([`incident.md`](../.claude/commands/incident.md)).
   The `dev-2c8e73b-001` smoke record says target-health reasons, task stop reasons, and
   container logs were not read, so the cause is UNVERIFIED.
2. Fix through the owning agent, then a forward release: `plan.sh`, review, human approval,
   `/deploy` ([runbook](runbook.md)).
3. Have a successfully loaded run in Neptune and DynamoDB. The only archived loader run FAILED
   ([record](../releases/pipeline-runs/dev-loader-sample-1g-20261130T032554Z-failed.md)); a retry is
   reported but not archived. The Experiment A real-data run did not complete Spark and was not
   loaded ([pipeline run record](../releases/pipeline-runs/dev-exp-a-dblp-1-20261130T204916Z-failed.md)). `workflow_run_id` in
   [`envs/dev/terraform.tfvars`](../infra/terraform/envs/dev/terraform.tfvars) line 45 must name
   the loaded run.
4. Reach the internal API. The ALB is internal (tfvars line 37). ECS Exec on the api service is
   enabled in dev for operator SSM port forwarding to container port 8080 (tfvars lines 49 to 51).
   The port-forward command itself is not documented in the repository.
5. The human creates an API key file from Secrets Manager. `smoke-test.sh` sends it with
   `curl -H @file` and never prints it ([`infra/scripts/README.md`](../infra/scripts/README.md)).
6. `deploy-engineer` or `incident-responder` runs:

   ```
   infra/scripts/smoke-test.sh dev --expect-sha <sha> --api-url <url> \
     --api-key-file <file> --question "Who are the coauthors of <researcher>?"
   ```

   (usage from [`infra/scripts/README.md`](../infra/scripts/README.md) "Typical flow"; not run).
7. Archive the result under `releases/deployments/` and link it here.

## Pending / not yet verified

- **AWS API demo:** pending. 0 healthy targets in the last archived smoke run
  (`dev-2c8e73b-001`).
- **Live semantic (vector) retrieval:** not wired on AWS, so the AWS demo would show graph and
  metric answers only ([Phase 14 services report](agent-runs/phase-14/10-services-agent-report.md)
  line 154).
- **Live model answers:** no live model evaluation is archived
  ([Phase 9 summary](agent-runs/phase-09/18-phase-summary.md) line 34).
- **Part A replay:** not replayed for this document (see above).
- **Demo video or link:** none recorded.
