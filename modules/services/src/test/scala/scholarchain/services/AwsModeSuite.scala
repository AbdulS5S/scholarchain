package scholarchain.services

import scholarchain.services.AwsFakes.*
import scholarchain.services.ServiceFixtures.{js, keysJson, querierToken, queryBody}
import scholarchain.storage.aws.{AwsClientSet, AwsStorageConfig}

import java.nio.charset.StandardCharsets
import scala.jdk.CollectionConverters.*

/** Phase 14: `services.runtime.mode=aws`. Configuration validation (fail fast, every error listed
  * by key), wiring of the storage AWS port factories to stub SDK clients, the not-ready state when
  * the ports or the API key secret cannot be built, and client shutdown. No network.
  */
class AwsModeSuite extends munit.FunSuite:
  private def req(method: String, path: String, body: String = "", token: Option[String] = None) =
    HttpRequest(
      method,
      path,
      None,
      token.map(t => "authorization" -> s"Bearer $t").toMap ++
        (if method == "POST" then Map("content-type" -> "application/json") else Map.empty),
      body.getBytes(StandardCharsets.UTF_8)
    )

  private def neverBuild: AwsStorageConfig => AwsClientSet =
    _ => throw new AssertionError("clients must not be built when configuration is invalid")

  test("aws mode with local placeholders fails fast and lists every error by key"):
    val env = Map("SCHOLARCHAIN_SERVICES_RUNTIME_MODE" -> "aws")
    val errs = Main.startApi(env, None, None, neverBuild).left.getOrElse(fail("expected Left"))
    val keys = List(
      "aws.accountId",
      "endpoints.neptune",
      "storage.curatedBucket",
      "services.aws.tablePrefix",
      "services.aws.vectorBucket",
      "services.auth.apiKeysSecretName",
      "services.workflow.runId",
      "entityResolution.policyVersion"
    )
    keys.foreach(k => assert(errs.exists(_.startsWith(k + ":")), s"no error for $k in $errs"))
    assertEquals(errs.size, keys.size, errs.mkString("\n"))
    // the loader additionally needs the Neptune load role
    val (core, cfg) = (
      scholarchain.core.config.ConfigLoader.load(env, None).toOption.get,
      ServiceConfig.load(env, None).toOption.get
    )
    val lerrs = AwsMode.loaderConfig(core, cfg).left.getOrElse(Nil)
    assert(lerrs.exists(_.startsWith("services.loader.neptuneLoadRoleArn:")), lerrs.toString)
    assert(!lerrs.exists(_.startsWith("services.workflow.runId")), "run id is an API-only check")

  test("missing and malformed aws values fail fast with every error, never echoing values"):
    val env = terraformEnv ++ Map(
      "SCHOLARCHAIN_SERVICES_AWS_VECTOR_BUCKET" -> " ",
      "SCHOLARCHAIN_DEPLOY_DYNAMO_TABLE_PREFIX" -> "",
      "SCHOLARCHAIN_SERVICES_AWS_VECTOR_DIMENSION" -> "0"
    )
    val errs = Main.startApi(env, None, None, neverBuild).left.getOrElse(fail("expected Left"))
    assert(errs.exists(_.startsWith("services.aws.vectorBucket: missing or empty")), errs.toString)
    assert(errs.exists(_.startsWith("services.aws.tablePrefix: missing or empty")), errs.toString)
    assert(errs.exists(_.startsWith("services.aws.vectorDimension:")), errs.toString)
    val bad = terraformEnv ++ Map(
      "SCHOLARCHAIN_ENDPOINTS_NEPTUNE" -> "http://localhost:8182",
      "SCHOLARCHAIN_SERVICES_AUTH_API_KEYS_SECRET_NAME" -> "local-placeholder-not-a-secret",
      "SCHOLARCHAIN_SECRETS_LLM_API_KEY_SECRET_NAME" -> "local-placeholder-not-a-secret",
      "SCHOLARCHAIN_DEPLOY_VECTOR_BUCKET" -> "Bad_Bucket"
    )
    val e2 = Main.startApi(bad, None, None, neverBuild).left.getOrElse(fail("expected Left"))
    assertEquals(
      e2.map(_.takeWhile(_ != ':')).sorted,
      List("endpoints.neptune", "services.auth.apiKeysSecretName", "services.aws.vectorBucket"),
      e2.mkString("\n")
    )
    assert(!e2.exists(_.contains("Bad_Bucket")), "values are never echoed")

  test("Terraform environment maps to the storage config; canonical variables win over aliases"):
    val (core, cfg) = (
      scholarchain.core.config.ConfigLoader.load(terraformEnv, None).toOption.get,
      ServiceConfig.load(terraformEnv, None).toOption.get
    )
    val sc = AwsMode.apiConfig(core, cfg).fold(e => fail(e.mkString("; ")), identity)
    assertEquals(sc.region, "us-east-1")
    assertEquals(sc.neptuneEndpoint, neptune)
    assertEquals(sc.tablePrefix, tablePrefix)
    assertEquals(sc.curatedBucket, curated)
    assertEquals(sc.vectorBucket, vectors)
    assertEquals(sc.vectorDimension, 1024)
    assertEquals(sc.secretNames, Set(apiKeysName, llmName))
    val over = terraformEnv + ("SCHOLARCHAIN_SERVICES_AWS_TABLE_PREFIX" -> "sc-other-")
    assertEquals(ServiceConfig.load(over, None).toOption.get.aws.tablePrefix, "sc-other-")
    val lc = AwsMode
      .loaderConfig(core, cfg)
      .fold(e => fail(e.mkString("; ")), identity)
    assertEquals(lc.neptuneLoadRoleArn, roleArn)
    assertEquals((lc.maxPolls, lc.pollIntervalMs), (120, 5000L))

  test(
    "stub clients: ports wired into the API, ready, queries answered and audited; shutdown closes"
  ):
    val c = Clients()
    val (cfg, app, reasons) =
      Main.startApi(terraformEnv, None, None, _ => c.set).fold(e => fail(e.mkString), identity)
    assertEquals(reasons, Nil)
    assert(app.ready)
    assertEquals(c.built, 1)
    assertEquals(cfg.mode, RuntimeMode.Aws)
    assert(c.calls.has(s"secrets.get $apiKeysName"), c.calls.all.toString)
    val ready = app.handler.handle(req("GET", "/readyz"))
    assertEquals(ready.status, 200, ready.body)
    assertEquals(
      js(ready)("checks").arr.map(_("name").str).toList,
      List("graph", "metrics", "audit", "query_executor")
    )
    assert(c.calls.has("neptune.query"), "graph probe goes to Neptune")
    assert(c.calls.has(s"ddb.get ${tablePrefix}artifact-registry"), c.calls.all.toString)
    val q = app.handler.handle(req("POST", "/v1/query", queryBody(), Some(querierToken)))
    assertEquals(q.status, 200, q.body)
    val ans = js(q)
    assert(ans.obj.contains("answer"), q.body)
    assert(c.calls.has(s"ddb.put ${tablePrefix}query-session"), c.calls.all.toString)
    assert(!c.calls.has("s3vectors"), "semantic retrieval is disabled in aws mode")
    assertEquals(c.calls.closed.size, 0)
    app.shutdown()
    assertEquals(
      c.calls.closed.asScala.toList.sorted,
      List("dynamodb", "neptune", "s3", "s3vectors", "secretsmanager")
    )

  test("unreadable api key secret: liveness ok, readiness 503, typed 503s, nothing leaked"):
    val c = Clients(secret = None)
    val (_, app, reasons) =
      Main.startApi(terraformEnv, None, None, _ => c.set).fold(e => fail(e.mkString), identity)
    assert(!app.ready)
    assert(reasons.exists(_.contains("api key secret unavailable")), reasons.toString)
    assertEquals(c.calls.closed.size, 5, "clients are closed when the runtime cannot be built")
    val h = app.handler.handle(req("GET", "/healthz"))
    assertEquals((h.status, js(h)), (200, ujson.Obj("status" -> "ok")))
    val r = app.handler.handle(req("GET", "/readyz"))
    assertEquals(r.status, 503)
    assertEquals(js(r)("status").str, "not_ready")
    assertEquals(js(r)("checks").arr.map(_("name").str).toList, List("runtime"))
    val q = app.handler.handle(req("POST", "/v1/query", queryBody(), Some(querierToken)))
    assertEquals(q.status, 503)
    assertEquals(js(q)("error")("code").str, "downstream_unavailable")
    assert(q.headers.contains("X-Request-Id"))
    val m = app.handler.handle(req("POST", "/healthz"))
    assertEquals((m.status, m.headers.get("Allow")), (405, Some("GET")))
    val forbidden = List(
      apiKeysName,
      llmName,
      keysJson,
      querierToken,
      neptune,
      curated,
      account,
      tablePrefix,
      "us-east-1",
      "Exception",
      "ResourceNotFound"
    )
    for resp <- List(h, r, q, m); s <- forbidden do
      assert(!resp.body.contains(s), s"response exposes '$s': ${resp.body}")
    app.shutdown()

  test("clients that cannot be built give a not-ready app, not a crash"):
    val (_, app, reasons) = Main
      .startApi(terraformEnv, None, None, _ => throw new IllegalStateException("no creds"))
      .fold(e => fail(e.mkString), identity)
    assert(!app.ready)
    assertEquals(reasons, List("AWS clients could not be built: IllegalStateException"))
    assertEquals(app.handler.handle(req("GET", "/readyz")).status, 503)
    assertEquals(app.handler.handle(req("GET", "/healthz")).status, 200)
    app.shutdown()

  test("local mode is unchanged and never builds AWS clients"):
    val (cfg, app, reasons) =
      Main.startApi(Map.empty, None, None, neverBuild).fold(e => fail(e.mkString), identity)
    assertEquals((cfg.mode, app.ready, reasons), (RuntimeMode.Local, true, Nil))
    assertEquals(app.handler.handle(req("GET", "/readyz")).status, 200)
    app.shutdown()
