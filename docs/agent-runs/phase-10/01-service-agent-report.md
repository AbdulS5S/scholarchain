# Phase 10 agent report: service-engineer (work order 00)

Copied verbatim by the orchestrator on 2026-11-26.

---

**STATUS:** COMPLETE. The Phase 10 REST API is built under `modules/services/**` only, and the single `sbt check` run PASSED. Two runtime adapters are still missing and are owned by storage-engineer (see BLOCKED-ON OWNER). So only local mode can start today; `aws` mode is refused at startup with a clear error.

**OWNER:** service-engineer

**WORK ORDER:** `/Users/abdulswork/Desktop/scholarchain/docs/agent-runs/phase-10/00-service-work-order.md`, with requirements from `/Users/abdulswork/Desktop/scholarchain/docs/agent-runs/phase-10/prompt.md`.

**FILES CREATED** (all new; nothing outside `modules/services/**` was touched):
- Main code, in `/Users/abdulswork/Desktop/scholarchain/modules/services/src/main/scala/scholarchain/services/`:
  - `Api.scala`: error codes and envelope, request and trace ids, JSON helpers, `QueryRequest` decoding and validation.
  - `Resilience.scala`: per-call timeout, retry, circuit breaker, and the wrappers around the storage ports.
  - `Ports.scala`: job store, idempotency store, query/evidence store, secret source, id generators, metrics (in-memory versions).
  - `Auth.scala`: bearer API keys, scopes, `api-keys.v1` secret format.
  - `ServiceConfig.scala`: typed services config that fails fast on bad values.
  - `AppServices.scala`: `QueryService` (sync and async, idempotency), `EvidenceService`, `GraphExplorationService`, `ExplainService`.
  - `Wire.scala`: JSON response formats.
  - `Http.scala`: thin `Router`, readiness, metrics.
  - `Runtime.scala`: composition root (`ServiceRuntime`), JDK `com.sun.net.httpserver` adapter, `Main`.
- Config: `/Users/abdulswork/Desktop/scholarchain/modules/services/src/main/resources/scholarchain-services-reference.conf`.
- Tests, in `/Users/abdulswork/Desktop/scholarchain/modules/services/src/test/scala/scholarchain/services/`: `ServiceFixtures.scala`, `ApiSuite.scala`, `ContractSuite.scala`.
- Examples, in `/Users/abdulswork/Desktop/scholarchain/modules/services/src/test/resources/examples/`: `query-sync.json`, `query-async.json`, `evidence-and-explain.json`, `graph.json`, `errors.json`, `operations.json`.

**FILES MODIFIED:** None.

**API CONTRACT (new):**

Route table. Every `/v1` route takes `Authorization: Bearer <key>`.

| Method | Path | Scope | Success |
|---|---|---|---|
| POST | `/v1/query` (`{question, mode: sync\|async, constraints:{timeoutMs}}`, optional `Idempotency-Key`) | query | 200 `query-response.v1`, or 202 `job.v1` with `Location` |
| GET | `/v1/jobs/{jobId}` | read, owner only | 200 `job.v1` (state, stage, createdAt, startedAt, finishedAt, error, resultLink) |
| GET | `/v1/jobs/{jobId}/result` | read, owner only | 200 `query-response.v1`; 409 `job_not_ready`; a failed job returns its stored error |
| GET | `/v1/evidence/{evidenceId}` | read | 200 `evidence.v1` (provenance, sourceRecords, sourceUri(s), graphPath or textPointer, compact content) |
| GET | `/v1/graph/nodes/{nodeId}` | read | 200 `graph-node.v1` |
| GET | `/v1/graph/nodes/{nodeId}/neighbors?depth&edgeTypes&limit&timeoutMs&windowStart&windowEnd&cursor` | read | 200 `graph-neighbors.v1` with an opaque `nextCursor` |
| GET | `/v1/explain/{queryId}` | read, owner only | 200 `explain.v1` |
| GET | `/healthz` | none | 200 `{"status":"ok"}` (liveness only) |
| GET | `/readyz` | none | 200 or 503; per check: name, up/down, circuit state |
| GET | `/metrics` | read; only when `services.metrics.enabled=true`, else 404 | Prometheus text |

- Every response carries `X-Request-Id` (the caller's value if valid, else generated), `X-Trace-Id`, `traceparent` (the incoming W3C trace id is kept) and `Cache-Control: no-store`.
- Every error uses `{error:{code,message,requestId,traceId,details}}`. Messages are fixed text, with no stack traces and no echo of request input or downstream messages.

Status-code mapping:
- 400: `invalid_json`, `invalid_request`, `invalid_parameter`, `invalid_cursor`
- 401: `unauthorized` (sent with `WWW-Authenticate: Bearer`)
- 403: `forbidden` (missing scope)
- 404: `not_found`
- 405: `method_not_allowed` (sent with `Allow`)
- 409: `idempotency_conflict`, `idempotency_in_progress`, `job_not_ready`
- 413: `payload_too_large`
- 415: `unsupported_media_type`
- 422: `unsupported_constraint` (unknown query constraint, depth above the max, an edge type that exists but is not allowed)
- 500: `internal_error`
- 502: `downstream_failure`
- 503: `downstream_unavailable` (circuit open), `overloaded` (query executor queue full)
- 504: `timeout` (per-call or per-request)

Idempotency:
- Records are keyed by key id plus `Idempotency-Key`, with a SHA-256 of the key-sorted request body.
- Same key and same body replays the stored response (`Idempotent-Replayed: true`); same key and different body is 409.
- 4xx results are stored; 5xx results are dropped so the client can retry.

Timeout, retry and breaker policy (defaults in the reference conf; all configurable and range-checked):
- **Per-call timeout:** 5000 ms for each of the three downstreams (graph, which also serves the researcher directory; metrics; audit). Calls run on a bounded pool of 16 threads.
- **Retries:** up to 2 attempts with a 50 ms backoff, for idempotent reads only (graph, directory, metrics). Audit writes get one attempt. No retry while a circuit is open.
- **Circuit breaker:** one per downstream. It opens after 5 consecutive failures, stays open 30000 ms, then lets one trial call through.
- **Sync query timeout:** 15000 ms. A request may lower it with `constraints.timeoutMs` (100..15000). The rag workflow deadline is set to the same value.
- **Query executor:** 4 workers with a queue of 64; when full, the response is 503 `overloaded`.
- **Graph exploration:** default timeout 2000 ms, max 10000 ms. Max depth 2; depth 3..10 is 422 and anything else out of range is 400. Page size 1..100 (default 25). The whole neighbourhood is capped at 500 nodes, and each hop query is capped by storage `GraphQueryLimits` (100); hitting either cap sets `truncated`. Only `COAUTHORED_WITH` edges are allowed.

Module dependency graph: `services -> core, storage, rag` (unchanged, build not edited). Routes contain no retrieval logic. They parse, authenticate, call one application service and map the result. Planning, retrieval, ranking and verification all run inside rag's `CollaborationWorkflow`. Services only wraps the storage ports with timeout, retry and breaker logic. There are no AWS SDK calls in services code.

Authentication method:
- Bearer API keys with scopes `read` and `query`.
- The key list comes from a Secrets Manager secret named by `services.auth.apiKeysSecretName`, format `api-keys.v1`. The secret holds only SHA-256 digests of the keys, never key values.
- The presented token is hashed and compared to every stored digest with `MessageDigest.isEqual`, with no early exit.
- Only the key id is logged. `/healthz` and `/readyz` need no auth and contain no secrets.
- With the local placeholder `local-placeholder-not-a-secret`, there is one dev key `local-dev` with read and query scopes.

Configuration:
- Uses core's `ConfParser` syntax and `ConfigLoader.envKey` environment mapping, plus core `ConfigLoader.load` for the main config.
- Every error is collected and startup exits on any of them.
- `services.runtime.mode=aws` fails fast (see BLOCKED-ON).

**COMMANDS RUN:**
- `sbt -batch services/compile`
- `sbt -batch services/test` (4 inner-loop runs)
- `sbt -batch "services/testOnly ..."` (twice, with throwaway suites used to generate the example files; both deleted)
- `sbt -batch services/scalafmtAll`
- Once: `JAVA_HOME=/Library/Java/JavaVirtualMachines/temurin-17.jdk/Contents/Home PATH=$JAVA_HOME/bin:/Users/abdulswork/Downloads/sbt/bin:$PATH .claude/hooks/run-sbt-check.sh` (exit 0)

**TEST RESULTS:**
- Services suites in the `sbt check` run: ApiSuite 16 tests (0 failed); ContractSuite 8 tests (0 failed). That is 24, also seen in the last inner-loop run as "Passed: Total 24, Failed 0, Errors 0, Passed 24".
- markTestRun totals (`.claude/.last-test-run`): result=PASSED, projects=9, suites=50, passed=439, failed=0, skipped=0, git_head=4ad2dd3f7f3e8e359405a18e56edac52c84b1ebe, run_id=5d81dc05-767f-4e0e-9e7a-06c0e9b53cb5.
- Required tests and where they are (all in ApiSuite):
  - T1 sync success
  - T2 async path
  - T3 invalid JSON
  - T4 unsupported constraint
  - T5 missing evidence
  - T6 idempotent repeat and conflict
  - T7a per-call timeout (504), T7b downstream failure (502), then open breaker (503) and readyz 503, T7c request timeout (504)
  - T8 unauthorized and forbidden
  - T9 health vs readiness, with no secret, placeholder, token, run id, host or port in health output
  - T10 full lifecycle over a real 127.0.0.1 ephemeral-port HTTP server: POST query, then each cited evidence id, then explain (checks there are no reasoning or chain-of-thought keys)
- Also covered: graph node and neighbours with cursor paging and every bound; graph timeout 504; metrics gating; config fail-fast.
- Every error assertion checks the trace id, the request id and that no stack trace is present.

**VALIDATION RESULTS:**
- `.claude/state/sbt-check-last` status line: `exit=0 status=PASSED seq=439 time=2026-11-26T07:04:29Z head=4ad2dd3 source=run-sbt-check.sh`
- The hook printed: "run-sbt-check: sbt check PASSED; result recorded at .claude/state/sbt-check-last".
- Gate items:
  - Routes do not embed retrieval: yes.
  - Errors include trace ids: yes, tested.
  - Health exposes no secrets: yes, tested.
  - Examples match contract tests: yes. ContractSuite replays every example step against a fresh runtime and requires an exact match except timestamps, latency, requestId and traceId, and decodes every query request example.
  - End-to-end evidence-backed answer over bounded fixtures: yes (T10).

**ASSUMPTIONS:**
- Each query's audit record uses its queryId as the session id and turn 1.
- The only supported query constraint is `timeoutMs`.
- Explain returns the unredacted `QueryPlan`, so explain is owner-scoped. Everything else in explain comes from rag's `Audit.payload` and the answer.
- `stage` on jobs is coarse (`queued`, `workflow`, `completed`), because the workflow does not report intermediate stages.
- Node lookup uses the ComponentOf and CommunityOf templates, so it has no display name.
- Depth 2 is a bounded breadth-first walk over the `CoauthorsOf` template, done in `GraphExplorationService`.
- `/metrics` needs read scope even when enabled.
- The services config lives in services, because core has no services config contract yet.

**RISKS:**
- Jobs, idempotency records and query/evidence records are in memory: lost on restart and not shared between replicas.
- Timed-out work is cancelled by interrupt, but a downstream that ignores interrupts can keep a pool thread busy until it returns.
- Evidence is readable by any read-scoped key, while jobs and explain are owner-only.
- Tests T2, T7a, T7c and the graph timeout test rely on short sleeps and a latch; they passed in every run, but they are timing-based.

**MANUAL ACTION REQUIRED:** Saving the prompt and the test results into `docs/agent-runs/phase-10/` is the orchestrator's job; I did not write there. The full check log is at `/private/tmp/claude-503/-Users-abdulswork-Desktop-scholarchain/800bf72f-132c-408c-9861-6eed7f0f8d71/scratchpad/check.log`. The human reviews and commits.

**BLOCKED-ON OWNER:**
- storage-engineer, for two things:
  - (1) A Secrets Manager adapter that implements services' `SecretSource` contract. Right now `LocalSecretSource` returns only the placeholder.
  - (2) A runtime port factory that builds `GraphReader`, `MetricReader` and `AuditSink` from validated config, so services can wire Neptune and DynamoDB without touching SDK client types.
- domain-engineer, optional: a core config contract for the services keys, if it should live in core.

**BLOCKED-ON EVIDENCE:** `grep -i secret` over `modules/storage/src/main` finds no Secrets Manager adapter, and the storage AWS classes only take raw SDK clients (`NeptuneGraphReader(client: NeptunedataClient, ...)`, `DynamoKeyValueStore(client: DynamoDbClient, ...)`). So `Main` refuses `services.runtime.mode=aws` with: "services.runtime.mode=aws needs the storage Secrets Manager adapter and runtime port factory, which are not available".

**NEXT GATE:** code-reviewer review of the `modules/services/**` diff, then the orchestrator files the phase evidence and the human reviews and commits.
