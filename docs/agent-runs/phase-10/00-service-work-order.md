# Phase 10 work order 00: service-engineer (REST microservices)

Date: 2026-11-26. Routed by: orchestrator. Agent: `service-engineer`.
Requirements: `docs/agent-runs/phase-10/prompt.md` (all services, HTTP behavior, required tests, gate). Read it in full.

## Ownership and boundaries
- Write only under `modules/services/**` (main, test, resources). Nothing else.
- `services` depends on `core`, `storage`, `rag` only. Use the existing Phase 9 workflow
  (`scholarchain.rag.workflow`: `Compose`, `WorkflowAnswer`, `Audit`, `AccessGuard`, ...) and the storage ports
  (`scholarchain.storage.RuntimePorts`: `GraphQueryTemplate`, `GraphQueryLimits`, `MetricReader`,
  `ResearcherDirectory`, `AuditSink`, ...) as they are. No AWS SDK calls from services code (invariant 4).
  If a port or workflow API is missing or wrong, report BLOCKED-ON rag-engineer / storage-engineer; do not work around it.
- Current `servicesDeps` = slf4j-api, logback (Runtime), munit; JSON = uPickle via core. Prefer the JDK built-in
  `com.sun.net.httpserver` (module `jdk.httpserver`) so no new dependency is needed. If a library is truly required,
  stop and report BLOCKED-ON build-engineer with the exact coordinates.
- No live AWS, no live LLM, no network beyond loopback in tests. Tests bind to 127.0.0.1 on an ephemeral port or
  call the router/handler in-process.

## Design requirements
1. Thin routes: route handlers parse, validate, call an application service, map the result. Retrieval, planning,
   ranking, and verification stay in `rag`; routes contain none of it.
2. Application services and ports: QueryService (sync and async via a bounded executor and an in-memory JobStore
   port), IdempotencyStore port (key + request hash; same key + same body replays; same key + different body -> 409),
   EvidenceService, GraphExplorationService (depth, edge types allowlist, limit, timeout, opaque cursor), ExplainService
   (plan, stages, prompt and model versions, evidence ids, score components, counters, verification status; never
   hidden reasoning).
3. HTTP: JSON contracts, `/v1` path versioning, `X-Request-Id` (accepted or generated) and `traceparent`/trace id on
   every response, typed error envelope `{error:{code,message,requestId,traceId,details}}` on every error.
4. Resilience: per-call timeouts, bounded retries for idempotent downstream reads only, a circuit breaker per
   downstream; document the policy values.
5. Auth: appropriate for a course deployment (for example bearer API keys whose values come from a Secrets Manager
   port with a local placeholder `local-placeholder-not-a-secret` in `reference.conf`/tests); keys compared in
   constant time, hashed or omitted in logs; `/healthz` unauthenticated and secret-free; scopes for read vs query.
6. `/healthz` = liveness only; `/readyz` = dependency readiness (circuit state, store reachability) without
   exposing configuration values or secrets; `/metrics` = Prometheus text of counters, gated by config.
7. Configuration typed and validated at startup; invalid config fails fast. `services` is the only composition root.
8. Request/response examples for each route in a test resource (for example `modules/services/src/test/resources/examples/**`)
   and a ContractSuite that decodes/encodes them, so examples match tests.

## Required tests (in `modules/services/src/test/**`)
All ten tests from the prompt, plus: error responses carry a trace id; health output has no secret or placeholder
value; at least one end-to-end API test goes POST /v1/query -> answer with evidence ids -> GET /v1/evidence/{id}
-> GET /v1/explain/{queryId}, over bounded in-memory fixtures with fakes.

## Finish
Run sbt check exactly once at the end the same way as Phase 9:
`JAVA_HOME=/Library/Java/JavaVirtualMachines/temurin-17.jdk/Contents/Home PATH=$JAVA_HOME/bin:/Users/abdulswork/Downloads/sbt/bin:$PATH .claude/hooks/run-sbt-check.sh`
(Inner-loop `sbt services/test` runs are fine before that.)
Report: route table, status-code mapping, timeout/retry/breaker policy, module dependency graph, authentication
method, exact test counts (services suite counts and the markTestRun totals), the sbt-check-last status line, files
changed, and any BLOCKED-ON items. Work quickly.
