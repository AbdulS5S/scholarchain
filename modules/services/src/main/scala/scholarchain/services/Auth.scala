package scholarchain.services

import scholarchain.core.StableHash
import scholarchain.core.config.ConfigLoader

import java.nio.charset.StandardCharsets
import java.security.MessageDigest
import scala.util.Try

enum Scope(val wire: String):
  case Read extends Scope("read")
  case Query extends Scope("query")

object Scope:
  def fromWire(s: String): Option[Scope] = values.find(_.wire == s)

/** An authenticated caller. Only the key id is ever logged or stored, never the key. */
final case class Principal(keyId: String, scopes: Set[Scope])

/** One accepted API key: its id, the SHA-256 (hex) of the key value, and its scopes. */
final case class ApiKey(id: String, sha256Hex: String, scopes: Set[Scope])

/** Bearer API-key authentication. The presented token is hashed and compared against every
  * configured digest with `MessageDigest.isEqual` (constant time per comparison, no early exit
  * across keys).
  */
final class Authenticator(keys: List[ApiKey]):
  private val digests = keys.map(k => k -> hexBytes(k.sha256Hex))

  private def hexBytes(h: String): Array[Byte] =
    h.grouped(2).map(x => Integer.parseInt(x, 16).toByte).toArray

  def authenticate(authorization: Option[String]): Either[ApiError, Principal] =
    val token = authorization.map(_.trim).collect {
      case h if h.regionMatches(true, 0, "Bearer ", 0, 7) => h.substring(7).trim
    }
    token.filter(t => t.nonEmpty && t.length <= 512) match
      case None => Left(ApiError(ErrorCode.Unauthorized, "missing or malformed bearer token"))
      case Some(t) =>
        val d = MessageDigest.getInstance("SHA-256").digest(t.getBytes(StandardCharsets.UTF_8))
        val hit = digests.foldLeft(Option.empty[ApiKey]) { case (acc, (k, kd)) =>
          val eq = MessageDigest.isEqual(d, kd)
          if eq && acc.isEmpty then Some(k) else acc
        }
        hit
          .map(k => Principal(k.id, k.scopes))
          .toRight(ApiError(ErrorCode.Unauthorized, "invalid credentials"))

  def authorize(p: Principal, needed: Scope): Either[ApiError, Principal] =
    if p.scopes.contains(needed) then Right(p)
    else
      Left(
        ApiError(
          ErrorCode.Forbidden,
          "the credential lacks the required scope",
          ujson.Obj("requiredScope" -> needed.wire)
        )
      )

object Authenticator:
  private val IdRe = "^[a-z0-9][a-z0-9-]{0,63}$".r
  private val HexRe = "^[0-9a-f]{64}$".r

  /** The local development key set: one key whose value is the approved placeholder, scopes read
    * and query. Used only when the configured secret name is the placeholder.
    */
  val LocalKeyId: String = "local-dev"

  /** Secret format (`api-keys.v1`), stored in Secrets Manager:
    * `{"schema":"api-keys.v1","keys":[{"id":"...","sha256":"<64 hex>","scopes":["read","query"]}]}`.
    * Only digests are stored, never key values. The local placeholder maps to [[LocalKeyId]].
    */
  def parseKeys(secretName: String, secretValue: String): Either[String, List[ApiKey]] =
    if secretName == ConfigLoader.LocalPlaceholder then
      Right(
        List(
          ApiKey(LocalKeyId, StableHash.sha256Hex(secretValue), Set(Scope.Read, Scope.Query))
        )
      )
    else
      for
        js <- Try(ujson.read(secretValue)).toEither.left.map(_ => "api key secret is not JSON")
        _ <- Either.cond(
          js.objOpt.flatMap(_.get("schema")).flatMap(_.strOpt).contains("api-keys.v1"),
          (),
          "api key secret schema must be api-keys.v1"
        )
        arr <- js.obj.get("keys").flatMap(_.arrOpt).toRight("api key secret has no keys array")
        keys <- arr.toList.foldLeft[Either[String, List[ApiKey]]](Right(Nil)) { (acc, k) =>
          acc.flatMap { ks =>
            val id = k.objOpt.flatMap(_.get("id")).flatMap(_.strOpt).filter(IdRe.matches)
            val h = k.objOpt.flatMap(_.get("sha256")).flatMap(_.strOpt).filter(HexRe.matches)
            val sc = k.objOpt
              .flatMap(_.get("scopes"))
              .flatMap(_.arrOpt)
              .map(_.toList.map(_.strOpt.flatMap(Scope.fromWire)))
            (id, h, sc) match
              case (Some(i), Some(d), Some(s)) if s.nonEmpty && s.forall(_.isDefined) =>
                Right(ks :+ ApiKey(i, d, s.flatten.toSet))
              case _ => Left("api key secret has a malformed key entry")
          }
        }
        _ <- Either.cond(keys.nonEmpty, (), "api key secret has no keys")
        _ <- Either.cond(keys.map(_.id).distinct.size == keys.size, (), "duplicate api key id")
      yield keys
