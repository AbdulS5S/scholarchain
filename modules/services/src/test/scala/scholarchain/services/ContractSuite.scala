package scholarchain.services

import ServiceFixtures.*

import java.nio.charset.StandardCharsets

/** Request and response examples (the JSON files under `src/test/resources/examples`) are
  * executable contracts: every step is replayed against a fresh in-memory runtime and the response
  * must equal the example, except for the volatile fields (timestamps, latency, request and trace
  * ids). Every query request example must also decode with [[QueryRequest.decode]].
  */
class ContractSuite extends munit.FunSuite:
  val Examples: List[String] =
    List("query-sync", "query-async", "evidence-and-explain", "graph", "errors", "operations")
  val Volatile: Set[String] =
    Set("createdAt", "startedAt", "finishedAt", "latencyMs", "requestId", "traceId")

  private def load(name: String): ujson.Value =
    val in = getClass.getResourceAsStream(s"/examples/$name.json")
    assert(in != null, s"missing example $name")
    try ujson.read(new String(in.readAllBytes(), StandardCharsets.UTF_8))
    finally in.close()

  private def mask(v: ujson.Value): ujson.Value = v match
    case o: ujson.Obj =>
      ujson.Obj.from(
        o.value.map((k, x) => k -> (if Volatile(k) then ujson.Str("<volatile>") else mask(x)))
      )
    case a: ujson.Arr => ujson.Arr.from(a.value.map(mask))
    case x => x

  private def token(a: ujson.Value): Option[String] = a.strOpt.map {
    case "querier" => querierToken
    case "reader" => readerToken
    case _ => otherToken
  }

  test("every example file is listed and well formed"):
    Examples.foreach { n =>
      val ex = load(n)
      assertEquals(ex("name").str, n)
      assert(ex("steps").arr.nonEmpty)
    }

  Examples.foreach { name =>
    test(s"example $name matches the live contract"):
      val env = Env()
      load(name)("steps").arr.zipWithIndex.foreach { (step, i) =>
        val rq = step("request")
        val body = rq.obj.get("body").map {
          case ujson.Str(s) => s
          case other => ujson.write(other)
        }
        if rq("method").str == "POST" && step("response")("status").num < 300 then
          val decoded = QueryRequest.decode(ujson.read(body.get), 100, 15000)
          assert(decoded.isRight, s"$name step $i request does not decode: $decoded")
        def once() = env.call(
          rq("method").str,
          rq("path").str,
          body.getOrElse(""),
          token(rq("auth")),
          rq("headers").obj.toMap.map((k, v) => k -> v.str)
        )
        var r = once()
        rq.obj.get("pollUntil").foreach { p =>
          val end = System.currentTimeMillis() + 5000
          while js(r)(p("field").str).str != p("equals").str && System.currentTimeMillis() < end do
            Thread.sleep(10)
            r = once()
        }
        val want = step("response")
        assertEquals(r.status, want("status").num.toInt, s"$name step $i status: ${r.body}")
        val got =
          if r.contentType.startsWith("application/json") then js(r) else ujson.Str(r.body)
        assertEquals(mask(got), mask(want("body")), s"$name step $i body")
      }
  }

  test("every error example uses the typed envelope with a trace id"):
    load("errors")("steps").arr.map(_("response")).filter(_("status").num >= 400).foreach { r =>
      val e = r("body")("error")
      assertEquals(e.obj.keySet.toSet, Set("code", "message", "requestId", "traceId", "details"))
      assert(e("traceId").str.matches("^[0-9a-f]{32}$"))
      assertEquals(
        ErrorCode.values.find(_.wire == e("code").str).map(_.status),
        Some(r("status").num.toInt)
      )
    }
