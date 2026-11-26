package scholarchain.tests.services

import scholarchain.services.*
import scholarchain.services.ServiceFixtures.*
import Harness.*

import java.nio.charset.StandardCharsets
import java.util.concurrent.{CountDownLatch, Executors, TimeUnit}

/** Phase 11: API authentication, authorization, malformed bodies, timeouts, replay and idempotency,
  * and logging redaction, through the in-process router.
  */
class ApiAdversarialSuite extends munit.FunSuite:

  private def code(r: HttpResponse): String = js(r)("error")("code").str

  private def assertTyped(r: HttpResponse, status: Int, c: String)(using munit.Location): Unit =
    assertEquals(r.status, status, r.body)
    assertEquals(code(r), c, r.body)
    assert(!r.body.contains("Exception") && !r.body.contains("\tat "), r.body)

  // ------------------------------------------------------------------ authentication

  test(
    "bearer parsing: scheme case, empty, whitespace-only, oversize, unicode and doubled tokens"
  ) {
    val rt = Rt()
    assertEquals(
      rt.call(
        "GET",
        s"/v1/graph/nodes/${alice.id.value}",
        token = None,
        headers = Map("Authorization" -> s"bEaReR $readerToken")
      ).status,
      200,
      "the scheme is case-insensitive"
    )
    val bad = List(
      "Bearer",
      "Bearer ",
      "Bearer      ",
      "Bearer " + "x" * 513,
      "Bearer " + readerToken + " " + readerToken,
      "Bearer\t" + readerToken.reverse,
      "Bearer тест-токен-🙂",
      "Token " + readerToken,
      readerToken,
      "Bearer " + readerToken.toUpperCase
    )
    bad.foreach { h =>
      val r = rt.call(
        "GET",
        s"/v1/graph/nodes/${alice.id.value}",
        token = None,
        headers = Map("Authorization" -> h)
      )
      assertTyped(r, 401, "unauthorized")
      assert(!r.body.contains(readerToken), "token never echoed")
    }
  }

  test("a token equal to a stored digest (hash-as-password) is not accepted") {
    val rt = Rt()
    val digest = scholarchain.core.StableHash.sha256Hex(querierToken)
    assertTyped(rt.post(queryBody(), token = Some(digest)), 401, "unauthorized")
  }

  // ------------------------------------------------------------------ authorization

  test("jobs, results and explanations are invisible to another principal") {
    val rt = Rt()
    val a = rt.post(queryBody(mode = "async"))
    assertEquals(a.status, 202, a.body)
    val jobId = js(a)("jobId").str
    val end = System.currentTimeMillis() + 5000
    def state = js(rt.get(s"/v1/jobs/$jobId"))("state").str
    while state != "SUCCEEDED" && System.currentTimeMillis() < end do Thread.sleep(10)
    assertEquals(state, "SUCCEEDED")
    assertEquals(rt.get(s"/v1/jobs/$jobId", Some(otherToken)).status, 404)
    assertEquals(rt.get(s"/v1/jobs/$jobId/result", Some(otherToken)).status, 404)
    val sync = rt.post(queryBody())
    val qid = js(sync)("queryId").str
    assertEquals(rt.get(s"/v1/explain/$qid", Some(otherToken)).status, 404)
    assertEquals(rt.get(s"/v1/explain/$qid", Some(readerToken)).status, 404)
    assertEquals(rt.get(s"/v1/explain/$qid").status, 200)
  }

  test("evidence fetched by another principal never reveals the owner's query id") {
    val rt = Rt()
    val r = rt.post(queryBody())
    assertEquals(r.status, 200, r.body)
    val qid = js(r)("queryId").str
    val ev = js(r)("evidenceIds").arr.head.str
    val other = rt.get(s"/v1/evidence/$ev", Some(otherToken))
    assert(
      other.status == 404 || !other.body.contains(qid),
      s"principal 'other' read evidence of querier's query $qid: ${other.status} ${other.body}"
    )
  }

  test("reader scope cannot submit; query scope required even for an idempotent replay") {
    val rt = Rt()
    val h = Map("Idempotency-Key" -> "scope-replay")
    assertEquals(rt.post(queryBody(), h = h).status, 200)
    assertTyped(rt.post(queryBody(), Some(readerToken), h), 403, "forbidden")
  }

  // ------------------------------------------------------------------ malformed bodies

  test("malformed bodies are typed 4xx errors, never 500, and never echo the input") {
    val rt = Rt()
    val marker = "ZZ-ECHO-MARKER"
    val bodies = List(
      "",
      "null",
      "\"" + marker + "\"",
      "{\"question\":null}",
      "{\"question\":42}",
      "{\"question\":[\"" + marker + "\"]}",
      "{\"question\":\"" + marker + "\",\"mode\":null}",
      "{\"question\":\"" + marker + "\",\"constraints\":[]}",
      "{\"question\":\"" + marker + "\",\"constraints\":{\"timeoutMs\":\"500\"}}",
      "{\"question\":\"" + marker + "\",\"constraints\":{\"timeoutMs\":500.5}}",
      "{\"question\":\"" + marker + "\",\"constraints\":{\"timeoutMs\":-1}}",
      "{\"question\":\"" + marker + "\",\"constraints\":{\"timeoutMs\":1e308}}",
      "{\"question\":\"" + "q" * 1001 + "\"}",
      "[" * 5000 + "]" * 5000,
      "{\"question\":\"" + marker + "\"" // truncated
    )
    bodies.foreach { b =>
      val r = rt.post(b)
      assert(r.status >= 400 && r.status < 500, s"${r.status} for body ${b.take(60)}: ${r.body}")
      assert(!r.body.contains(marker), s"echoed input: ${r.body}")
    }
  }

  test("invalid UTF-8 and NUL bytes in the body are rejected or handled without a 500") {
    val rt = Rt()
    val bytes = "{\"question\":\"".getBytes(StandardCharsets.UTF_8) ++
      Array[Byte](0xc3.toByte, 0x28, 0x00, 0xff.toByte) ++ "\"}".getBytes(StandardCharsets.UTF_8)
    val r = rt.rawCall(
      HttpRequest(
        "POST",
        "/v1/query",
        None,
        Map("authorization" -> s"Bearer $querierToken", "content-type" -> "application/json"),
        bytes
      )
    )
    assert(r.status != 500, r.body)
  }

  test("paths and query strings: traversal, encoded slashes, repeats and junk are 4xx") {
    val rt = Rt()
    List(
      "/v1/evidence/..%2F..%2Fetc%2Fpasswd",
      "/v1/evidence/%",
      "/v1/graph/nodes/%00",
      "/v1/jobs//result",
      "/v1/explain/%E0%A4%A",
      "/v1/graph/nodes/" + alice.id.value + "/neighbors?depth=1&depth=2",
      "/v1/graph/nodes/" + alice.id.value + "/neighbors?depth=99",
      "/v1/graph/nodes/" + alice.id.value + "/neighbors?=x",
      "/v1/graph/nodes/" + alice.id.value + "?x=1"
    ).foreach { t =>
      val r = rt.get(t)
      assert(r.status >= 400 && r.status < 500, s"$t -> ${r.status} ${r.body}")
    }
  }

  test("request id and traceparent header injection is not reflected") {
    val rt = Rt()
    val r = rt.post(
      queryBody(),
      h = Map(
        "X-Request-Id" -> "abc\r\nSet-Cookie: x=1",
        "traceparent" -> "00-00000000000000000000000000000000-00f067aa0ba902b7-01"
      )
    )
    assert(
      !r.headers("X-Request-Id").contains("\n") && !r.headers("X-Request-Id").contains("Set-Cookie")
    )
    assert(r.headers("X-Request-Id").startsWith("req-"))
    assertNotEquals(r.headers("X-Trace-Id"), "0" * 32)
  }

  // ------------------------------------------------------------------ timeouts

  test("a request timeout below the configured minimum or above sync maximum is rejected") {
    val rt = Rt()
    assertTyped(
      rt.post(queryBody(extra = ""","constraints":{"timeoutMs":99}""")),
      400,
      "invalid_request"
    )
    assertTyped(
      rt.post(queryBody(extra = ""","constraints":{"timeoutMs":15001}""")),
      400,
      "invalid_request"
    )
    assertEquals(rt.post(queryBody(extra = ""","constraints":{"timeoutMs":100}""")).status, 200)
  }

  // ------------------------------------------------------------------ replay and idempotency

  test("concurrent requests with one Idempotency-Key run the workflow at most once") {
    val single = new RecordingReader(graph())
    assertEquals(Rt(reader = single).post(queryBody()).status, 200)
    val perRun = single.texts.size
    assert(perRun > 0)

    val shared = new RecordingReader(graph())
    val rt = Rt(reader = shared)
    val pool = Executors.newFixedThreadPool(8)
    val start = new CountDownLatch(1)
    try
      val futs = (1 to 8).map(_ =>
        pool.submit(() => {
          start.await(5, TimeUnit.SECONDS)
          rt.post(queryBody(), h = Map("Idempotency-Key" -> "race-1"))
        })
      )
      start.countDown()
      val rs = futs.map(_.get(30, TimeUnit.SECONDS))
      val ok = rs.filter(_.status == 200)
      assert(ok.nonEmpty, rs.map(_.status).toString)
      assertEquals(ok.map(r => js(r)("queryId").str).distinct.size, 1)
      rs.filterNot(_.status == 200).foreach(r => assertTyped(r, 409, "idempotency_in_progress"))
      assertEquals(shared.texts.size, perRun, "the workflow ran more than once")
    finally pool.shutdownNow(): Unit
  }

  test("replay after the original body is re-serialized with whitespace and unicode escapes") {
    val rt = Rt()
    val h = Map("Idempotency-Key" -> "ws-1")
    val r1 = rt.post(queryBody(), h = h)
    val spaced =
      "{ \"mode\" : \"sync\" ,\n \"question\" : " + ujson.write(ujson.Str(question)) + " }"
    val escaped =
      "{\"question\":\"List the coauthors of \\\"\\u0041lice Qubit\\\" from 2019 to 2021\",\"mode\":\"sync\"}"
    val r2 = rt.post(spaced, h = h)
    val r3 = rt.post(escaped, h = h)
    assertEquals(r2.headers("Idempotent-Replayed"), "true")
    assertEquals(r3.headers("Idempotent-Replayed"), "true")
    assertEquals(js(r2)("queryId").str, js(r1)("queryId").str)
    assertEquals(js(r3)("queryId").str, js(r1)("queryId").str)
  }

  test("same key, sync then async with the same question is a conflict, not a replay") {
    val rt = Rt()
    val h = Map("Idempotency-Key" -> "mode-1")
    assertEquals(rt.post(queryBody(), h = h).status, 200)
    assertTyped(rt.post(queryBody(mode = "async"), h = h), 409, "idempotency_conflict")
  }

  test("a replayed workflow on a fresh runtime is deterministic: same claims and evidence ids") {
    def answer() =
      val r = Rt().post(queryBody())
      assertEquals(r.status, 200, r.body)
      val b = js(r)
      (
        b("answer").str,
        b("evidenceIds").arr.map(_.str).toList,
        b("claims").arr.map(_("text").str).toList
      )
    assertEquals(answer(), answer())
  }

  // ------------------------------------------------------------------ logging redaction

  test("logs never contain the bearer token, the raw question, or injected newlines") {
    val cap = new LogCapture
    try
      val rt = Rt()
      val secretQ = "List the coauthors of \"Alice Qubit\" ZZQUESTIONMARKER"
      rt.post(queryBody(secretQ), h = Map("X-Request-Id" -> "evil\nFORGED-LOG-LINE"))
      rt.post(queryBody(), token = Some("wrong-" + querierToken))
      rt.post("{not json ZZBODYMARKER")
      rt.get("/v1/evidence/ZZPATHMARKER\nFORGED")
      val msgs = cap.messages
      assert(msgs.exists(_.contains("request method=")), s"no request log captured: $msgs")
      msgs.foreach { m =>
        assert(!m.contains(querierToken), m)
        assert(!m.contains("ZZQUESTIONMARKER"), m)
        assert(!m.contains("ZZBODYMARKER"), m)
        assert(!m.contains("FORGED"), m)
        assert(!m.contains("\n"), m)
      }
    finally cap.close()
  }

  test("the audit record holds hashes only: no question text, no token, no names") {
    val kv = new scholarchain.storage.InMemoryKeyValueStore
    val rt = Rt(kv = kv)
    val r = rt.post(queryBody())
    assertEquals(r.status, 200, r.body)
    val qid = js(r)("queryId").str
    val (pk, sk) = scholarchain.storage.TableKeys.audit(qid, 1).toOption.get
    val item = kv.get(scholarchain.storage.Table.QuerySession, pk, sk).get
    val payload = item.attrs("payload")
    assert(!payload.contains("Alice"), payload)
    assert(!payload.contains("coauthors of"), payload)
    assert(!payload.contains(querierToken))
    assertEquals(
      ujson.read(payload)("questionSha256").str,
      scholarchain.core.StableHash.sha256Hex(question)
    )
  }
