package scholarchain.services

import scholarchain.rag.workflow.Planner

import java.security.SecureRandom
import scala.util.Try

/** Typed error codes. Every error response is the envelope
  * `{"error":{"code","message","requestId","traceId","details"}}`; messages are fixed text and
  * never echo request content or carry stack traces.
  */
enum ErrorCode(val wire: String, val status: Int):
  case InvalidJson extends ErrorCode("invalid_json", 400)
  case InvalidRequest extends ErrorCode("invalid_request", 400)
  case InvalidParameter extends ErrorCode("invalid_parameter", 400)
  case InvalidCursor extends ErrorCode("invalid_cursor", 400)
  case Unauthorized extends ErrorCode("unauthorized", 401)
  case Forbidden extends ErrorCode("forbidden", 403)
  case NotFound extends ErrorCode("not_found", 404)
  case MethodNotAllowed extends ErrorCode("method_not_allowed", 405)
  case IdempotencyConflict extends ErrorCode("idempotency_conflict", 409)
  case IdempotencyInProgress extends ErrorCode("idempotency_in_progress", 409)
  case JobNotReady extends ErrorCode("job_not_ready", 409)
  case PayloadTooLarge extends ErrorCode("payload_too_large", 413)
  case UnsupportedMediaType extends ErrorCode("unsupported_media_type", 415)
  case UnsupportedConstraint extends ErrorCode("unsupported_constraint", 422)
  case Internal extends ErrorCode("internal_error", 500)
  case DownstreamFailure extends ErrorCode("downstream_failure", 502)
  case DownstreamUnavailable extends ErrorCode("downstream_unavailable", 503)
  case Overloaded extends ErrorCode("overloaded", 503)
  case Timeout extends ErrorCode("timeout", 504)

final case class ApiError(code: ErrorCode, message: String, details: ujson.Obj = ujson.Obj())

/** Per-request identifiers. `requestId` is the accepted `X-Request-Id` or a generated one;
  * `traceId` comes from a valid W3C `traceparent` or is generated; `spanId` is this hop's span.
  */
final case class RequestContext(requestId: String, traceId: String, spanId: String):
  def traceparent: String = s"00-$traceId-$spanId-01"

object RequestContext:
  private val rnd = new SecureRandom()
  private val RequestIdRe = "^[A-Za-z0-9._:-]{1,128}$".r
  private val TraceparentRe = "^00-([0-9a-f]{32})-([0-9a-f]{16})-([0-9a-f]{2})$".r

  def hex(bytes: Int): String =
    val b = new Array[Byte](bytes)
    rnd.nextBytes(b)
    b.map(x => f"${x & 0xff}%02x").mkString

  def from(requestId: Option[String], traceparent: Option[String]): RequestContext =
    val rid = requestId.map(_.trim).filter(RequestIdRe.matches).getOrElse("req-" + hex(12))
    val trace = traceparent.map(_.trim.toLowerCase) match
      case Some(TraceparentRe(t, _, _)) if t != "0" * 32 => t
      case _ => hex(16)
    RequestContext(rid, trace, hex(8))

object Json:
  def error(e: ApiError, ctx: RequestContext): ujson.Obj =
    ujson.Obj(
      "error" -> ujson.Obj(
        "code" -> e.code.wire,
        "message" -> e.message,
        "requestId" -> ctx.requestId,
        "traceId" -> ctx.traceId,
        "details" -> e.details
      )
    )

  def parse(body: Array[Byte]): Either[ApiError, ujson.Value] =
    Try(ujson.read(new String(body, java.nio.charset.StandardCharsets.UTF_8))).toEither.left
      .map(_ => ApiError(ErrorCode.InvalidJson, "request body is not valid JSON"))

  /** Key-sorted rendering, used for request hashing (idempotency). */
  def canonical(v: ujson.Value): String = v match
    case o: ujson.Obj =>
      o.value.toList
        .sortBy(_._1)
        .map((k, x) => ujson.write(ujson.Str(k)) + ":" + canonical(x))
        .mkString("{", ",", "}")
    case a: ujson.Arr => a.value.map(canonical).mkString("[", ",", "]")
    case other => ujson.write(other)

  def opt(o: Option[String]): ujson.Value = o.fold[ujson.Value](ujson.Null)(ujson.Str(_))

  /** A user-supplied key is echoed only when it is a short identifier. */
  def safeKey(k: String): String =
    if "^[A-Za-z][A-Za-z0-9_]{0,63}$".r.matches(k) then k else "(not shown)"

enum QueryMode:
  case Sync, Async

/** `POST /v1/query` body (`query-request.v1`). */
final case class QueryRequest(question: String, mode: QueryMode, timeoutMs: Option[Int])

object QueryRequest:
  val Keys: Set[String] = Set("question", "mode", "constraints")
  val SupportedConstraints: List[String] = List("timeoutMs")

  def decode(
      js: ujson.Value,
      minTimeoutMs: Int,
      maxTimeoutMs: Int
  ): Either[ApiError, QueryRequest] =
    def bad(msg: String, d: ujson.Obj = ujson.Obj()) = Left(
      ApiError(ErrorCode.InvalidRequest, msg, d)
    )
    js.objOpt match
      case None => bad("request body must be a JSON object")
      case Some(o) =>
        val unknown = o.keySet.toList.sorted.filterNot(Keys.contains)
        if unknown.nonEmpty then
          bad("unknown request field", ujson.Obj("fields" -> unknown.map(Json.safeKey)))
        else
          for
            q <- o.get("question").flatMap(_.strOpt) match
              case None => bad("question is required and must be a string")
              case Some(s) =>
                Planner
                  .checkQuestion(s)
                  .left
                  .map(_ =>
                    ApiError(
                      ErrorCode.InvalidRequest,
                      s"question must be 1..${Planner.MaxQuestionChars} characters"
                    )
                  )
            mode <- o.get("mode") match
              case None => Right(QueryMode.Sync)
              case Some(ujson.Str("sync")) => Right(QueryMode.Sync)
              case Some(ujson.Str("async")) => Right(QueryMode.Async)
              case Some(_) => bad("mode must be \"sync\" or \"async\"")
            timeout <- o.get("constraints") match
              case None | Some(ujson.Null) => Right(None)
              case Some(c: ujson.Obj) =>
                c.value.keySet.toList.sorted.find(k => !SupportedConstraints.contains(k)) match
                  case Some(k) =>
                    Left(
                      ApiError(
                        ErrorCode.UnsupportedConstraint,
                        "query constraint is not supported",
                        ujson.Obj(
                          "constraint" -> Json.safeKey(k),
                          "supported" -> SupportedConstraints
                        )
                      )
                    )
                  case None =>
                    c.value.get("timeoutMs") match
                      case None => Right(None)
                      case Some(ujson.Num(n))
                          if n.isWhole && n >= minTimeoutMs && n <= maxTimeoutMs =>
                        Right(Some(n.toInt))
                      case Some(_) =>
                        bad(
                          s"constraints.timeoutMs must be an integer in $minTimeoutMs..$maxTimeoutMs"
                        )
              case Some(_) => bad("constraints must be a JSON object")
          yield QueryRequest(q, mode, timeout)
