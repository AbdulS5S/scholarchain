package scholarchain.storage.aws

import scholarchain.storage.{RetryPolicy, SecretNames, SecretReader}
import software.amazon.awssdk.services.secretsmanager.SecretsManagerClient
import software.amazon.awssdk.services.secretsmanager.model.{
  DecryptionFailureException,
  GetSecretValueRequest,
  ResourceNotFoundException
}

/** AWS Secrets Manager adapter for [[SecretReader]]: `GetSecretValue` on the `AWSCURRENT` version
  * of a secret whose name is in `allowed` (the names from validated configuration; any other name
  * is refused before a call). Only string secrets are accepted; binary or blank values are refused.
  *
  * Read-only: this adapter never creates, updates, rotates, or deletes a secret. The secrets are
  * created empty by Terraform and filled by the human.
  *
  * Error text is the secret name plus [[AwsCall.describe]] (exception class, HTTP status, AWS error
  * code): never the SDK message, the response, or the value. Transient failures (throttling, 5xx,
  * 408, client I/O) are retried under [[RetryPolicy]]; credential-chain failures are not.
  *
  * Successful values are cached in memory for `cacheTtlMs` (0 disables the cache), so per-request
  * lookups do not call the service every time, and a rotated value is picked up after the TTL.
  */
final class SecretsManagerSecretSource(
    client: SecretsManagerClient,
    allowed: Set[String],
    cacheTtlMs: Long = SecretsManagerSecretSource.DefaultCacheTtlMs,
    retry: RetryPolicy = RetryPolicy.Default,
    sleep: Long => Unit = AwsCall.realSleep,
    clockMs: () => Long = () => System.currentTimeMillis()
) extends SecretReader:
  require(cacheTtlMs >= 0, "cacheTtlMs >= 0")
  require(allowed.nonEmpty, "at least one allowed secret name")
  require(allowed.forall(n => SecretNames.validate(n).isRight), "allowed secret names are invalid")

  private val cache = scala.collection.mutable.HashMap.empty[String, (String, Long)]

  def fetch(name: String): Either[String, String] =
    if SecretNames.validate(name).isLeft then Left("invalid secret name; refused")
    else if !allowed.contains(name) then Left(s"secret '$name' is not in the configured allowlist")
    else
      val now = clockMs()
      synchronized(cache.get(name)).filter((_, at) => cacheTtlMs > 0 && now - at < cacheTtlMs) match
        case Some((v, _)) => Right(v)
        case None =>
          load(name).map { v =>
            if cacheTtlMs > 0 then synchronized(cache.update(name, (v, now)))
            v
          }

  private def load(name: String): Either[String, String] =
    val req = GetSecretValueRequest.builder().secretId(name).build()
    AwsCall
      .run(retry, sleep, AwsCall.idempotentRetryable) {
        try Right(Option(client.getSecretValue(req).secretString))
        catch
          case _: ResourceNotFoundException =>
            Left(
              s"secret '$name' not found or has no AWSCURRENT value; the human sets it in Secrets Manager"
            )
          case _: DecryptionFailureException =>
            Left(s"secret '$name' cannot be decrypted with its KMS key (check key policy and role)")
      }
      .left
      .map(e => s"secret '$name' unavailable: $e")
      .flatMap(identity)
      .flatMap {
        case None => Left(s"secret '$name' has no string value (binary secrets are not supported)")
        case Some(v) if v.trim.isEmpty => Left(s"secret '$name' is empty")
        case Some(v) => Right(v)
      }

  override def toString: String = s"SecretsManagerSecretSource(${allowed.size} allowed names)"

object SecretsManagerSecretSource:
  val DefaultCacheTtlMs: Long = 300000L
