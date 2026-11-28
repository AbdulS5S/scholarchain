package scholarchain.services

import org.slf4j.LoggerFactory

import java.net.URLDecoder
import java.nio.charset.StandardCharsets
import scala.util.control.NonFatal

/** Transport-neutral request. Header names are lower case. */
final case class HttpRequest(
    method: String,
    path: String,
    rawQuery: Option[String],
    headers: Map[String, String],
    body: Array[Byte]
):
  def header(name: String): Option[String] = headers.get(name.toLowerCase)

final case class HttpResponse(
    status: Int,
    body: String,
    headers: Map[String, String] = Map.empty,
    contentType: String = "application/json; charset=utf-8"
)

/** Transport adapter target: [[JdkHttpServer]] serves any handler. */
trait HttpHandler:
  def handle(req: HttpRequest): HttpResponse

/** A named readiness check: dependency reachability or capacity. Never reports configuration. */
final case class ReadinessCheck(name: String, check: () => Boolean, circuit: Option[CircuitBreaker])

/** Thin routing layer: parse, validate, authenticate, call one application service, map the result.
  * No retrieval, planning, ranking, or verification happens here.
  */
final class Router(
    queries: QueryService,
    evidence: EvidenceService,
    graph: GraphExplorationService,
    explain: ExplainService,
    auth: Authenticator,
    readiness: List[ReadinessCheck],
    metrics: Metrics,
    metricsEnabled: Boolean,
    minTimeoutMs: Int,
    syncTimeoutMs: Int,
    maxBodyBytes: Int
) extends HttpHandler:
  private val log = LoggerFactory.getLogger(classOf[Router])

  private enum Route(val template: String):
    case Healthz extends Route("/healthz")
    case Readyz extends Route("/readyz")
    case MetricsR extends Route("/metrics")
    case Query extends Route("/v1/query")
    case Job(id: String) extends Route("/v1/jobs/{jobId}")
    case JobResult(id: String) extends Route("/v1/jobs/{jobId}/result")
    case Evidence(id: String) extends Route("/v1/evidence/{evidenceId}")
    case Node(id: String) extends Route("/v1/graph/nodes/{nodeId}")
    case Neighbors(id: String) extends Route("/v1/graph/nodes/{nodeId}/neighbors")
    case Explain(id: String) extends Route("/v1/explain/{queryId}")

  private def decode(s: String): Option[String] =
    try Some(URLDecoder.decode(s.replace("+", "%2B"), StandardCharsets.UTF_8))
    catch case NonFatal(_) => None

  private def matchRoute(path: String): Option[(Route, String)] =
    val segs = path.split("/").toList.filter(_.nonEmpty).map(decode)
    if segs.exists(_.isEmpty) then None
    else
      segs.flatten match
        case List("healthz") => Some(Route.Healthz -> "GET")
        case List("readyz") => Some(Route.Readyz -> "GET")
        case List("metrics") => Some(Route.MetricsR -> "GET")
        case List("v1", "query") => Some(Route.Query -> "POST")
        case List("v1", "jobs", id) => Some(Route.Job(id) -> "GET")
        case List("v1", "jobs", id, "result") => Some(Route.JobResult(id) -> "GET")
        case List("v1", "evidence", id) => Some(Route.Evidence(id) -> "GET")
        case List("v1", "graph", "nodes", id) => Some(Route.Node(id) -> "GET")
        case List("v1", "graph", "nodes", id, "neighbors") => Some(Route.Neighbors(id) -> "GET")
        case List("v1", "explain", id) => Some(Route.Explain(id) -> "GET")
        case _ => None

  private def queryParams(raw: Option[String]): Either[ApiError, Map[String, String]] =
    val pairs = raw.toList.flatMap(_.split("&").toList).filter(_.nonEmpty).map { p =>
      val i = p.indexOf('=')
      if i < 0 then (decode(p), Some(""))
      else (decode(p.substring(0, i)), decode(p.substring(i + 1)))
    }
    if pairs.exists((k, v) => k.isEmpty || v.isEmpty) then
      Left(ApiError(ErrorCode.InvalidParameter, "query string is malformed"))
    else
      val kv = pairs.map((k, v) => k.getOrElse("") -> v.getOrElse(""))
      if kv.map(_._1).distinct.size != kv.size then
        Left(ApiError(ErrorCode.InvalidParameter, "a query parameter is repeated"))
      else Right(kv.toMap)

  private def json(status: Int, v: ujson.Value) = HttpResponse(status, ujson.write(v))

  def handle(req: HttpRequest): HttpResponse =
    val start = System.nanoTime()
    val ctx = RequestContext.from(req.header("x-request-id"), req.header("traceparent"))
    var keyId = "-"
    val matched = matchRoute(req.path)
    val template = matched.fold("unmatched")(_._1.template)
    val base =
      try
        matched match
          case None => Left(ApiError(ErrorCode.NotFound, "no such route"))
          case Some((_, m)) if m != req.method =>
            Left(
              ApiError(ErrorCode.MethodNotAllowed, "method not allowed", ujson.Obj("allow" -> m))
            )
          case Some((route, _)) =>
            dispatch(route, req, p => keyId = p.keyId)
      catch
        case NonFatal(e) =>
          log.error(
            "unhandled error route={} requestId={} type={}",
            template,
            ctx.requestId,
            e.getClass.getSimpleName
          )
          Left(ApiError(ErrorCode.Internal, "internal error"))
    val resp = base match
      case Right(r) => r
      case Left(e) =>
        val h = e.code match
          case ErrorCode.MethodNotAllowed =>
            Map("Allow" -> e.details.value.get("allow").flatMap(_.strOpt).getOrElse(""))
          case ErrorCode.Unauthorized => Map("WWW-Authenticate" -> "Bearer realm=\"scholarchain\"")
          case _ => Map.empty[String, String]
        HttpResponse(e.code.status, ujson.write(Json.error(e, ctx)), h)
    metrics.inc(
      "scholarchain_http_requests_total",
      "route" -> template,
      "status" -> resp.status.toString
    )
    log.info(
      "request method={} route={} status={} requestId={} traceId={} keyId={} ms={}",
      req.method,
      template,
      resp.status.toString,
      ctx.requestId,
      ctx.traceId,
      keyId,
      ((System.nanoTime() - start) / 1000000L).toString
    )
    resp.copy(headers =
      resp.headers ++ Map(
        "X-Request-Id" -> ctx.requestId,
        "X-Trace-Id" -> ctx.traceId,
        "traceparent" -> ctx.traceparent,
        "Cache-Control" -> "no-store"
      )
    )

  private def authed(
      req: HttpRequest,
      scope: Scope,
      seen: Principal => Unit
  ): Either[ApiError, Principal] =
    auth.authenticate(req.header("authorization")).flatMap { p =>
      seen(p)
      auth.authorize(p, scope)
    }

  private def noQuery(req: HttpRequest): Either[ApiError, Unit] =
    queryParams(req.rawQuery).flatMap(q =>
      if q.isEmpty then Right(())
      else Left(ApiError(ErrorCode.InvalidParameter, "this route takes no query parameters"))
    )

  private def dispatch(
      route: Route,
      req: HttpRequest,
      seen: Principal => Unit
  ): Either[ApiError, HttpResponse] =
    route match
      case Route.Healthz => Right(json(200, ujson.Obj("status" -> "ok")))
      case Route.Readyz => Right(ready())
      case Route.MetricsR =>
        if !metricsEnabled then Left(ApiError(ErrorCode.NotFound, "no such route"))
        else
          authed(req, Scope.Read, seen).map(_ =>
            HttpResponse(
              200,
              metricsText(),
              contentType = "text/plain; version=0.0.4; charset=utf-8"
            )
          )
      case Route.Query =>
        for
          p <- authed(req, Scope.Query, seen)
          _ <- noQuery(req)
          _ <- req.header("content-type").map(_.toLowerCase.trim) match
            case Some(ct) if ct == "application/json" || ct.startsWith("application/json;") =>
              Right(())
            case _ =>
              Left(
                ApiError(ErrorCode.UnsupportedMediaType, "Content-Type must be application/json")
              )
          _ <-
            if req.body.length > maxBodyBytes then
              Left(ApiError(ErrorCode.PayloadTooLarge, s"request body exceeds $maxBodyBytes bytes"))
            else Right(())
          js <- Json.parse(req.body)
          q <- QueryRequest.decode(js, minTimeoutMs, syncTimeoutMs)
          hash = scholarchain.core.StableHash.sha256Hex(Json.canonical(js))
          r <- queries.submit(p, q, req.header("idempotency-key").map(_.trim), hash)
        yield
          val h = Map("Idempotent-Replayed" -> r.replayed.toString) ++
            (r.body.objOpt
              .flatMap(_.get("links"))
              .flatMap(_.objOpt)
              .flatMap(_.get("self"))
              .flatMap(_.strOpt) match
              case Some(loc) if r.status == 202 => Map("Location" -> loc)
              case _ => Map.empty)
          HttpResponse(r.status, ujson.write(r.body), h)
      case Route.Job(id) =>
        for
          p <- authed(req, Scope.Read, seen)
          _ <- noQuery(req)
          j <- queries.job(p, id)
        yield json(200, j)
      case Route.JobResult(id) =>
        for
          p <- authed(req, Scope.Read, seen)
          _ <- noQuery(req)
          r <- queries.jobResult(p, id)
        yield json(r.status, r.body)
      case Route.Evidence(id) =>
        for
          p <- authed(req, Scope.Read, seen)
          _ <- noQuery(req)
          e <- evidence.get(p, id)
        yield json(200, e)
      case Route.Node(id) =>
        for
          _ <- authed(req, Scope.Read, seen)
          _ <- noQuery(req)
          n <- graph.node(id)
        yield json(200, n)
      case Route.Neighbors(id) =>
        for
          _ <- authed(req, Scope.Read, seen)
          q <- queryParams(req.rawQuery)
          n <- graph.neighbors(id, q)
        yield json(200, n)
      case Route.Explain(id) =>
        for
          p <- authed(req, Scope.Read, seen)
          _ <- noQuery(req)
          e <- explain.explain(p, id)
        yield json(200, e)

  /** Readiness: each dependency's reachability and circuit state, plus executor capacity. */
  private def ready(): HttpResponse =
    val checks = readiness.map { c =>
      val open = c.circuit.exists(_.state == BreakerState.Open)
      val up = !open && (try c.check()
      catch case NonFatal(_) => false)
      (c, up)
    } :+ (ReadinessCheck("query_executor", () => true, None), queries.queueRemaining > 0)
    val ok = checks.forall(_._2)
    json(
      if ok then 200 else 503,
      ujson.Obj(
        "status" -> (if ok then "ready" else "not_ready"),
        "checks" -> checks.map((c, up) =>
          ujson.Obj(
            "name" -> c.name,
            "status" -> (if up then "up" else "down"),
            "circuit" -> c.circuit.fold[ujson.Value](ujson.Null)(b => ujson.Str(b.state.wire))
          )
        )
      )
    )

  private def metricsText(): String =
    metrics.render(
      readiness
        .flatMap(_.circuit)
        .distinctBy(_.name)
        .map(b =>
          (
            "scholarchain_circuit_open",
            List("downstream" -> b.name),
            if b.state == BreakerState.Open then 1.0 else 0.0
          )
        ) :+ ("scholarchain_query_queue_remaining", Nil, queries.queueRemaining.toDouble)
    )

/** Served when the runtime could not be built (for example AWS ports or the API key secret were
  * unavailable at startup): liveness stays `ok` so the process is not mistaken for a crash loop,
  * readiness is 503 with one `runtime` check `down`, and every other route is a typed 503. The
  * reason is logged once at startup by the caller and never appears in a response.
  */
final class NotReadyHandler extends HttpHandler:
  private def json(status: Int, v: ujson.Value, h: Map[String, String] = Map.empty) =
    HttpResponse(status, ujson.write(v), h)

  def handle(req: HttpRequest): HttpResponse =
    val ctx = RequestContext.from(req.header("x-request-id"), req.header("traceparent"))
    val segs = req.path.split("/").toList.filter(_.nonEmpty)
    def err(e: ApiError, h: Map[String, String] = Map.empty) =
      HttpResponse(e.code.status, ujson.write(Json.error(e, ctx)), h)
    val resp = segs match
      case List("healthz" | "readyz") if req.method != "GET" =>
        err(
          ApiError(ErrorCode.MethodNotAllowed, "method not allowed", ujson.Obj("allow" -> "GET")),
          Map("Allow" -> "GET")
        )
      case List("healthz") => json(200, ujson.Obj("status" -> "ok"))
      case List("readyz") =>
        json(
          503,
          ujson.Obj(
            "status" -> "not_ready",
            "checks" -> ujson.Arr(
              ujson.Obj("name" -> "runtime", "status" -> "down", "circuit" -> ujson.Null)
            )
          )
        )
      case _ => err(ApiError(ErrorCode.DownstreamUnavailable, "the service is not ready"))
    resp.copy(headers =
      resp.headers ++ Map(
        "X-Request-Id" -> ctx.requestId,
        "X-Trace-Id" -> ctx.traceId,
        "traceparent" -> ctx.traceparent,
        "Cache-Control" -> "no-store"
      )
    )
