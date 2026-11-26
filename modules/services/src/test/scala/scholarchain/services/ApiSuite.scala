package scholarchain.services

import ServiceFixtures.*

import java.net.URI
import java.net.http.{HttpClient, HttpRequest as JRequest, HttpResponse as JResponse}

/** Phase 10 API tests: in-process router calls plus one loopback HTTP lifecycle test, over bounded
  * in-memory fixtures and fakes.
  */
class ApiSuite extends munit.FunSuite:

  private def errorOf(r: HttpResponse): ujson.Obj = js(r)("error").obj

  private def assertEnvelope(r: HttpResponse, status: Int, code: String): ujson.Obj =
    assertEquals(r.status, status, r.body)
    val e = errorOf(r)
    assertEquals(e("code").str, code)
    assert(e("message").str.nonEmpty)
    assert(e("traceId").str.matches("^[0-9a-f]{32}$"), "error carries a trace id")
    assertEquals(e("traceId").str, r.headers("X-Trace-Id"))
    assertEquals(e("requestId").str, r.headers("X-Request-Id"))
    assert(e.value.contains("details"))
    assert(!r.body.contains("Exception") && !r.body.contains("\tat "), "no stack trace")
    e

  private def await(cond: => Boolean, ms: Long = 5000): Unit =
    val end = System.currentTimeMillis() + ms
    while !cond && System.currentTimeMillis() < end do Thread.sleep(10)
    assert(cond, "condition not reached in time")

  test("T1 successful synchronous query returns an evidence-backed answer"):
    val env = Env()
    val tp = "00-4bf92f3577b34da6a3ce929d0e0e4736-00f067aa0ba902b7-01"
    val r =
      env.post(queryBody(), headers = Map("X-Request-Id" -> "client-req-1", "traceparent" -> tp))
    assertEquals(r.status, 200, r.body)
    assertEquals(r.headers("X-Request-Id"), "client-req-1")
    assertEquals(r.headers("X-Trace-Id"), "4bf92f3577b34da6a3ce929d0e0e4736")
    assert(r.headers("traceparent").startsWith("00-4bf92f3577b34da6a3ce929d0e0e4736-"))
    val b = js(r)
    assertEquals(b("schema").str, "query-response.v1")
    assertEquals(b("status").str, "ANSWERED")
    val ids = b("evidenceIds").arr.map(_.str).toSet
    val claims = b("claims").arr
    assert(claims.nonEmpty)
    claims.foreach(c =>
      assert(c("evidenceIds").arr.nonEmpty && c("evidenceIds").arr.forall(i => ids(i.str)))
    )
    assertEquals(b("provenance")("runId").str, run.value)
    assertEquals(b("provenance")("policyVersion").str, pv)
    assertEquals(b("provenance")("audit")("outcome").str, "WRITTEN")
    assert(
      b("answer").str.contains(bob.id.value) || b("answer").str.contains("Bob"),
      b("answer").str
    )

  test("T2 asynchronous query: 202 job reference, job states and timestamps, result link"):
    val gate = Gate()
    val env = Env(reader = FakeReader(graph(), () => gate.await()))
    try
      val r = env.post(queryBody(mode = "async"))
      assertEquals(r.status, 202, r.body)
      val b = js(r)
      val jobId = b("jobId").str
      assertEquals(r.headers("Location"), s"/v1/jobs/$jobId")
      assertEquals(b("links")("result").str, s"/v1/jobs/$jobId/result")
      val pending = js(env.get(s"/v1/jobs/$jobId"))
      assert(Set("QUEUED", "RUNNING").contains(pending("state").str))
      assertEquals(pending("resultLink"), ujson.Null)
      assertEnvelope(env.get(s"/v1/jobs/$jobId/result"), 409, "job_not_ready")
      assertEnvelope(env.get(s"/v1/jobs/$jobId", Some(otherToken)), 404, "not_found")
      gate.open()
      await(js(env.get(s"/v1/jobs/$jobId"))("state").str == "SUCCEEDED")
      val done = js(env.get(s"/v1/jobs/$jobId"))
      assert(
        done("createdAt").str.nonEmpty && done("startedAt").str.nonEmpty && done(
          "finishedAt"
        ).str.nonEmpty
      )
      assertEquals(done("stage").str, "completed")
      assertEquals(done("error"), ujson.Null)
      assertEquals(done("resultLink").str, s"/v1/jobs/$jobId/result")
      val res = env.get(s"/v1/jobs/$jobId/result")
      assertEquals(res.status, 200)
      assertEquals(js(res)("status").str, "ANSWERED")
      assertEquals(js(res)("queryId").str, b("queryId").str)
    finally gate.open()

  test("T3 invalid JSON and malformed requests are typed 400/415 errors"):
    val env = Env()
    assertEnvelope(env.post("{not json"), 400, "invalid_json")
    assertEnvelope(env.post("[1,2]"), 400, "invalid_request")
    assertEnvelope(
      env.post("""{"question":"x","cypher":"MATCH (n) RETURN n"}"""),
      400,
      "invalid_request"
    )
    assertEnvelope(env.post("""{"mode":"sync"}"""), 400, "invalid_request")
    assertEnvelope(env.post("""{"question":"   "}"""), 400, "invalid_request")
    assertEnvelope(env.post(queryBody(mode = "later")), 400, "invalid_request")
    assertEnvelope(
      env.post(queryBody(), headers = Map("Content-Type" -> "text/plain")),
      415,
      "unsupported_media_type"
    )
    assertEnvelope(env.post("{\"question\":\"" + "a" * 20000 + "\"}"), 413, "payload_too_large")
    assertEnvelope(env.call("GET", "/v1/query"), 405, "method_not_allowed")
    assertEnvelope(env.get("/v1/nothing"), 404, "not_found")
    assert(!env.post("{not json").body.contains("not json"), "errors never echo input")

  test("T4 unsupported query constraint is 422; out-of-range supported constraint is 400"):
    val env = Env()
    val e = assertEnvelope(
      env.post(queryBody(extra = ""","constraints":{"maxDepth":9}""")),
      422,
      "unsupported_constraint"
    )
    assertEquals(e("details")("constraint").str, "maxDepth")
    assertEquals(e("details")("supported").arr.map(_.str).toList, List("timeoutMs"))
    assertEnvelope(
      env.post(queryBody(extra = ""","constraints":{"timeoutMs":5}""")),
      400,
      "invalid_request"
    )
    assertEquals(env.post(queryBody(extra = ""","constraints":{"timeoutMs":5000}""")).status, 200)

  test("T5 missing evidence is 404; malformed evidence id is 400"):
    val env = Env()
    assertEnvelope(env.get("/v1/evidence/evidence:sc:v2:graph:" + "0" * 32), 404, "not_found")
    assertEnvelope(env.get("/v1/evidence/evidence:sc:v2:semantic:" + "0" * 32), 404, "not_found")
    assertEnvelope(env.get("/v1/evidence/evidence:sc:v1:" + "0" * 32), 404, "not_found")
    assertEnvelope(env.get("/v1/evidence/not-an-id"), 400, "invalid_parameter")
    assertEnvelope(env.get("/v1/evidence/ev:g:" + "0" * 32), 400, "invalid_parameter")
    assertEnvelope(env.get("/v1/explain/q-unknown"), 404, "not_found")

  test("T5a answer evidence ids use core EvidenceId scheme v2"):
    val env = Env()
    val ans = js(env.post(queryBody()))
    val ids = ans("evidenceIds").arr.map(_.str).toList
    assert(ids.nonEmpty)
    ids.foreach(id => assert(id.matches("^evidence:sc:v2:(graph|semantic):[0-9a-f]{32}$"), id))

  test("T5b evidence is owner-scoped: another principal gets the unknown-id 404"):
    val env = Env()
    val ans = js(env.post(queryBody()))
    val qid = ans("queryId").str
    ans("evidenceIds").arr.map(_.str).foreach { id =>
      assertEquals(env.get(s"/v1/evidence/$id").status, 200)
      val other = env.get(s"/v1/evidence/$id", Some(otherToken))
      val unknown = env.get("/v1/evidence/evidence:sc:v2:graph:" + "0" * 32, Some(otherToken))
      assertEnvelope(other, 404, "not_found")
      assertEquals(js(other)("error")("message"), js(unknown)("error")("message"))
      assert(!other.body.contains(qid), other.body)
      assertEnvelope(env.get(s"/v1/evidence/$id", Some(readerToken)), 404, "not_found")
    }

  test("T5c two principals with the same question each see only their own query id"):
    val env = Env()
    val a = js(env.post(queryBody()))
    val b = js(env.post(queryBody(), Some(otherToken)))
    val (qa, qb) = (a("queryId").str, b("queryId").str)
    assertNotEquals(qa, qb)
    val shared = a("evidenceIds").arr.map(_.str).toSet
    assertEquals(b("evidenceIds").arr.map(_.str).toSet, shared)
    shared.foreach { id =>
      val ea = env.get(s"/v1/evidence/$id")
      val eb = env.get(s"/v1/evidence/$id", Some(otherToken))
      assertEquals(ea.status, 200, ea.body)
      assertEquals(eb.status, 200, eb.body)
      assertEquals(js(ea)("provenance")("queryId").str, qa)
      assertEquals(js(eb)("provenance")("queryId").str, qb)
      assert(!ea.body.contains(qb), ea.body)
      assert(!eb.body.contains(qa), eb.body)
    }

  test("T5d eviction (maxRetained=1) drops only the evicted query's owner-scoped evidence"):
    val env = Env(overrides = Seq("services.query.maxRetained" -> "1"))
    val a = js(env.post(queryBody()))
    val qa = a("queryId").str
    val ids = a("evidenceIds").arr.map(_.str).toList
    assert(ids.nonEmpty)
    ids.foreach(id => assertEquals(env.get(s"/v1/evidence/$id").status, 200))
    val b = js(env.post(queryBody(), Some(otherToken)))
    val qb = b("queryId").str
    assertNotEquals(qa, qb)
    assertEquals(b("evidenceIds").arr.map(_.str).toList.toSet, ids.toSet)
    ids.foreach { id =>
      assertEnvelope(env.get(s"/v1/evidence/$id"), 404, "not_found")
      val eb = env.get(s"/v1/evidence/$id", Some(otherToken))
      assertEquals(eb.status, 200, eb.body)
      assertEquals(js(eb)("provenance")("queryId").str, qb)
      assert(!eb.body.contains(qa), eb.body)
    }

  test("T6idempotent repeated request replays; same key with a different body conflicts"):
    val env = Env()
    val h = Map("Idempotency-Key" -> "idem-1")
    val r1 = env.post(queryBody(), headers = h)
    val calls = env.reader.calls.get()
    val r2 = env.post(queryBody(), headers = h)
    assertEquals(r1.status, 200)
    assertEquals(r2.status, 200)
    assertEquals(r2.headers("Idempotent-Replayed"), "true")
    assertEquals(r1.headers("Idempotent-Replayed"), "false")
    assertEquals(js(r2)("queryId").str, js(r1)("queryId").str)
    assertEquals(env.reader.calls.get(), calls, "the replay did not run the workflow again")
    // Key order does not matter: the request hash is canonical.
    val reordered = s"""{"mode":"sync","question":${ujson.write(ujson.Str(question))}}"""
    assertEquals(js(env.post(reordered, headers = h))("queryId").str, js(r1)("queryId").str)
    assertEnvelope(
      env.post(queryBody("List the coauthors of \"Bob Fold\""), headers = h),
      409,
      "idempotency_conflict"
    )
    // Keys are scoped per principal.
    val other = env.post(queryBody(), Some(otherToken), h)
    assertEquals(other.headers("Idempotent-Replayed"), "false")
    assertNotEquals(js(other)("queryId").str, js(r1)("queryId").str)
    assertEnvelope(
      env.post(queryBody(), headers = Map("Idempotency-Key" -> "bad key!")),
      400,
      "invalid_parameter"
    )
    // Async replays return the same job reference.
    val a1 = env.post(queryBody(mode = "async"), headers = Map("Idempotency-Key" -> "idem-async"))
    val a2 = env.post(queryBody(mode = "async"), headers = Map("Idempotency-Key" -> "idem-async"))
    assertEquals(a1.status, 202)
    assertEquals(js(a2)("jobId").str, js(a1)("jobId").str)

  test("T7a downstream per-call timeout maps to 504 after bounded retries"):
    val env = Env(
      reader = FakeReader(graph(), () => { Thread.sleep(400); None }),
      overrides =
        Seq("services.downstream.timeoutMs" -> "50", "services.downstream.maxAttempts" -> "2")
    )
    val r = env.post(queryBody())
    val e = assertEnvelope(r, 504, "timeout")
    assertEquals(e("details")("downstreams").arr.map(_.str).toList, List("graph"))
    assert(e("details")("queryId").str.nonEmpty)
    await(env.reader.calls.get() >= 2)
    assertEquals(env.reader.calls.get(), 2, "one call retried once (maxAttempts=2)")

  test("T7b downstream failure is 502 without its message; open breaker is 503 and not ready"):
    val env = Env(
      reader = FakeReader(graph(), () => Some("secret-ish internal failure text")),
      overrides = Seq(
        "services.downstream.breakerFailureThreshold" -> "2",
        "services.downstream.maxAttempts" -> "2"
      )
    )
    val r1 = env.post(queryBody())
    assertEnvelope(r1, 502, "downstream_failure")
    assert(!r1.body.contains("internal failure text"))
    assertEquals(env.runtime.downstreams.graph.breaker.state, BreakerState.Open)
    val r2 = env.post(queryBody())
    assertEnvelope(r2, 503, "downstream_unavailable")
    val ready = env.get("/readyz", None)
    assertEquals(ready.status, 503)
    val g = js(ready)("checks").arr.find(_("name").str == "graph").get
    assertEquals(g("circuit").str, "open")
    assertEquals(g("status").str, "down")
    assertEquals(env.get("/healthz", None).status, 200)
    // Explain still records the failed query.
    val qid = errorOf(r1)("details")("queryId").str
    assertEquals(js(env.get(s"/v1/explain/$qid"))("status").str, "FAILED")
    // Graph exploration maps the open circuit too.
    assertEnvelope(env.get(s"/v1/graph/nodes/${alice.id.value}"), 503, "downstream_unavailable")

  test("T7c a query exceeding its request timeout is 504 with its query id"):
    val gate = Gate()
    val env = Env(
      reader = FakeReader(graph(), () => gate.await()),
      overrides = Seq("services.downstream.timeoutMs" -> "20000")
    )
    try
      val e = assertEnvelope(
        env.post(queryBody(extra = ""","constraints":{"timeoutMs":200}""")),
        504,
        "timeout"
      )
      assertEquals(e("details")("timeoutMs").num.toInt, 200)
    finally gate.open()

  test("T8 unauthorized and forbidden requests"):
    val env = Env()
    val r = env.post(queryBody(), token = None)
    assertEnvelope(r, 401, "unauthorized")
    assert(r.headers("WWW-Authenticate").startsWith("Bearer"))
    assertEnvelope(env.post(queryBody(), token = Some("wrong-token")), 401, "unauthorized")
    assertEnvelope(
      env
        .call("GET", "/v1/evidence/x", headers = Map("Authorization" -> "Basic abc"), token = None),
      401,
      "unauthorized"
    )
    val f = assertEnvelope(env.post(queryBody(), token = Some(readerToken)), 403, "forbidden")
    assertEquals(f("details")("requiredScope").str, "query")
    assertEnvelope(env.get(s"/v1/graph/nodes/${alice.id.value}", None), 401, "unauthorized")
    assertEquals(env.get(s"/v1/graph/nodes/${alice.id.value}", Some(readerToken)).status, 200)
    assert(!r.body.contains(querierToken))

  test("T9 health is liveness only; readiness reports dependencies; neither exposes secrets"):
    val env = Env()
    val h = env.get("/healthz", None)
    assertEquals(h.status, 200)
    assertEquals(js(h), ujson.Obj("status" -> "ok"))
    val ready = env.get("/readyz", None)
    assertEquals(ready.status, 200)
    val rb = js(ready)
    assertEquals(rb("status").str, "ready")
    assertEquals(
      rb("checks").arr.map(_("name").str).toList,
      List("graph", "metrics", "audit", "query_executor")
    )
    val failing = Env(reader = FakeReader(graph(), () => Some("down")))
    assertEquals(failing.get("/healthz", None).status, 200)
    assertEquals(failing.get("/readyz", None).status, 503)
    val forbidden = List(
      scholarchain.core.config.ConfigLoader.LocalPlaceholder,
      SecretName,
      querierToken,
      readerToken,
      keysJson,
      run.value,
      "8080",
      "127.0.0.1",
      "sha256"
    )
    for r <- List(h, ready, failing.get("/readyz", None)); s <- forbidden do
      assert(!r.body.contains(s), s"health output exposes '$s'")
    val local = ServiceRuntime
      .build(
        config("services.auth.apiKeysSecretName" -> "local-placeholder-not-a-secret"),
        Env().ports,
        LocalSecretSource
      )
      .toOption
      .get
    val lh =
      local.router.handle(HttpRequest("GET", "/healthz", None, Map.empty, Array.emptyByteArray))
    val lr =
      local.router.handle(HttpRequest("GET", "/readyz", None, Map.empty, Array.emptyByteArray))
    List(lh, lr).foreach(r => assert(!r.body.contains("local-placeholder"), r.body))

  test("T10 full lifecycle over loopback HTTP: query -> evidence -> explain"):
    val env = Env()
    val server = JdkHttpServer(env.router, "127.0.0.1", 0, env.cfg.maxBodyBytes, 4)
    server.start()
    val client = HttpClient.newHttpClient()
    def send(method: String, path: String, body: Option[String] = None) =
      val b = JRequest
        .newBuilder(URI.create(s"http://127.0.0.1:${server.boundPort}$path"))
        .header("Authorization", s"Bearer $querierToken")
      val req = body.fold(b.GET())(x =>
        b.header("Content-Type", "application/json")
          .method(method, JRequest.BodyPublishers.ofString(x))
      )
      client.send(req.build(), JResponse.BodyHandlers.ofString())
    try
      val q = send("POST", "/v1/query", Some(queryBody()))
      assertEquals(q.statusCode, 200, q.body)
      assert(q.headers.firstValue("traceparent").isPresent)
      val ans = ujson.read(q.body)
      assertEquals(ans("status").str, "ANSWERED")
      val ids = ans("evidenceIds").arr.map(_.str).toList
      assert(ids.nonEmpty)
      val cited = ans("claims").arr.flatMap(_("evidenceIds").arr.map(_.str)).distinct
      assert(cited.nonEmpty)
      cited.foreach { id =>
        val e = send("GET", s"/v1/evidence/$id")
        assertEquals(e.statusCode, 200, e.body)
        val ev = ujson.read(e.body)
        assertEquals(ev("evidenceId").str, id)
        assertEquals(ev("provenance")("runId").str, run.value)
        assertEquals(ev("provenance")("queryId").str, ans("queryId").str)
        assert(ev("sourceRecords").arr.nonEmpty)
      }
      val edgeEv =
        ans("evidence").arr.find(_("kind").str == "CoauthorEdge").map(_("evidenceId").str)
      edgeEv.foreach { id =>
        val ev = ujson.read(send("GET", s"/v1/evidence/$id").body)
        assert(
          ev("sourceUris").arr.exists(_.str.contains(run.value)) || ev("graphPath")(
            "key"
          ).str.nonEmpty
        )
      }
      val x = send("GET", s"/v1/explain/${ans("queryId").str}")
      assertEquals(x.statusCode, 200)
      val ex = ujson.read(x.body)
      assertEquals(ex("evidenceIds").arr.map(_.str).toList, ids)
      assertEquals(ex("plan")("operations").arr.map(_.str).toList, List("DIRECT_COAUTHORS"))
      assert(
        ex("stagesExecuted").arr.exists(s => s("stage").str == "verification" && s("executed").bool)
      )
      assert(ex("promptVersions").obj.isEmpty || ex("promptVersions").obj.nonEmpty)
      assertEquals(ex("modelVersions")("synthesizerName").str, "template-synthesizer.v3")
      assert(ex("counters")("graphEvidence").num > 0)
      assert(ex("verification")("counts")("VERIFIED").num > 0)
      val keys = scala.collection.mutable.ListBuffer.empty[String]
      def walk(v: ujson.Value): Unit = v match
        case o: ujson.Obj => o.value.foreach((k, c) => { keys += k.toLowerCase; walk(c) })
        case a: ujson.Arr => a.value.foreach(walk)
        case _ => ()
      walk(ex)
      List("reasoning", "chainofthought", "thoughts", "rawoutput", "scratchpad").foreach(k =>
        assert(!keys.exists(_.contains(k)), s"explain exposes $k")
      )
      assertEquals(send("GET", "/v1/explain/" + ans("queryId").str).statusCode, 200)
    finally server.stop()

  test("graph node and bounded, cursored neighborhood"):
    val env = Env()
    val n = env.get(s"/v1/graph/nodes/${alice.id.value}")
    assertEquals(n.status, 200)
    assertEquals(js(n)("community")("id").str, "c-quantum")
    assertEnvelope(
      env.get("/v1/graph/nodes/" + scholarchain.core.ResearcherId.derive("mention:none").value),
      404,
      "not_found"
    )
    assertEnvelope(env.get("/v1/graph/nodes/garbage"), 400, "invalid_parameter")
    val base = s"/v1/graph/nodes/${alice.id.value}/neighbors"
    val one = js(env.get(base))
    assertEquals(one("items").arr.map(_("nodeId").str).toSet, Set(bob.id.value, eve.id.value))
    assertEquals(one("nextCursor"), ujson.Null)
    // Depth 2, one item per page, follow the cursor.
    var cursor: Option[String] = None
    val seen = scala.collection.mutable.ListBuffer.empty[(String, Int)]
    var pages = 0
    while pages == 0 || cursor.isDefined do
      val p = js(env.get(base + "?depth=2&limit=1" + cursor.fold("")(c => s"&cursor=$c")))
      p("items").arr.foreach(i => seen += (i("nodeId").str -> i("hop").num.toInt))
      cursor = p("nextCursor").strOpt
      pages += 1
    assertEquals(pages, 3)
    assertEquals(seen.toSet, Set(bob.id.value -> 1, eve.id.value -> 1, dan.id.value -> 2))
    assertEnvelope(env.get(base + "?depth=3"), 422, "unsupported_constraint")
    assertEnvelope(env.get(base + "?depth=0"), 400, "invalid_parameter")
    assertEnvelope(env.get(base + "?limit=1000"), 400, "invalid_parameter")
    assertEnvelope(env.get(base + "?edgeTypes=AUTHORED"), 422, "unsupported_constraint")
    assertEnvelope(env.get(base + "?edgeTypes=DROP"), 400, "invalid_parameter")
    assertEnvelope(env.get(base + "?timeoutMs=999999"), 400, "invalid_parameter")
    assertEnvelope(env.get(base + "?cypher=x"), 400, "invalid_parameter")
    assertEnvelope(env.get(base + "?cursor=AAAA"), 400, "invalid_cursor")
    val c1 = js(env.get(base + "?depth=2&limit=1"))("nextCursor").str
    assertEnvelope(env.get(base + s"?depth=1&limit=1&cursor=$c1"), 400, "invalid_cursor")

  test("graph neighborhood timeout is 504"):
    val env = Env(
      reader = FakeReader(graph(), () => { Thread.sleep(300); None }),
      overrides =
        Seq("services.downstream.timeoutMs" -> "50", "services.downstream.maxAttempts" -> "1")
    )
    assertEnvelope(
      env.get(s"/v1/graph/nodes/${alice.id.value}/neighbors?timeoutMs=100"),
      504,
      "timeout"
    )

  test("metrics endpoint is gated by configuration and authentication"):
    assertEnvelope(Env().get("/metrics"), 404, "not_found")
    val env = Env(overrides = Seq("services.metrics.enabled" -> "true"))
    val _ = env.post(queryBody())
    assertEnvelope(env.get("/metrics", None), 401, "unauthorized")
    val m = env.get("/metrics")
    assertEquals(m.status, 200)
    assert(m.contentType.startsWith("text/plain"))
    assert(
      m.body.contains("""scholarchain_http_requests_total{route="/v1/query",status="200"} 1"""),
      m.body
    )
    assert(m.body.contains("scholarchain_circuit_open"))
    assert(!m.body.contains(querierToken))

  test("configuration is validated at startup and fails fast"):
    val bad = ServiceConfig.fromText(
      Map(
        "SCHOLARCHAIN_SERVICES_HTTP_PORT" -> "99999",
        "SCHOLARCHAIN_SERVICES_AUTH_API_KEYS_SECRET_NAME" -> "plain-secret-value",
        "SCHOLARCHAIN_SERVICES_WORKFLOW_RUN_ID" -> "run-1"
      ),
      reference,
      Some("services.unknownKey = 1")
    )
    val errs = bad.left.getOrElse(Nil)
    assert(errs.exists(_.contains("services.http.port")), errs.toString)
    assert(errs.exists(_.contains("apiKeysSecretName")))
    assert(errs.exists(_.contains("runId")))
    assert(errs.exists(_.contains("unknown key")))
    assert(!errs.exists(_.contains("plain-secret-value")), "errors never echo secret-like values")
    assert(ServiceConfig.fromText(Map.empty, reference, None).isRight)
    val noSecret = ServiceRuntime.build(config(), Env().ports, LocalSecretSource)
    assert(noSecret.isLeft, "a real secret name without a Secrets Manager adapter fails startup")
    assert(Authenticator.parseKeys(SecretName, """{"schema":"api-keys.v1","keys":[]}""").isLeft)
