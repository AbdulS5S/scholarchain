package scholarchain.storage.aws

import scholarchain.storage.RetryPolicy
import software.amazon.awssdk.awscore.exception.AwsErrorDetails
import software.amazon.awssdk.core.SdkBytes
import software.amazon.awssdk.core.exception.SdkClientException
import software.amazon.awssdk.services.secretsmanager.SecretsManagerClient
import software.amazon.awssdk.services.secretsmanager.model as sm

import scala.collection.mutable

/** Secrets Manager adapter against a hand-written fake of the SDK v2 client. No network. The fake
  * value and SDK messages carry sentinels that must never appear in any error text.
  */
class SecretsManagerSecretSourceSuite extends munit.FunSuite:
  private val apiKeys = "scholarchain/dev/api-keys.v1"
  private val llm = "scholarchain/dev/llm-api-key"
  private val value = "VALUE-SENTINEL-not-a-real-secret"
  private val msgSentinel = "MESSAGE-SENTINEL"
  private val policy = RetryPolicy(3, 1, 4)

  private def err[E <: sm.SecretsManagerException](
      b: sm.SecretsManagerException.Builder,
      status: Int,
      code: String
  ): E =
    b.message(s"$msgSentinel $value")
      .statusCode(status)
      .awsErrorDetails(AwsErrorDetails.builder().errorCode(code).errorMessage(msgSentinel).build())
      .build()
      .asInstanceOf[E]

  final class FakeSecrets(answer: Int => sm.GetSecretValueResponse) extends SecretsManagerClient:
    val calls = mutable.ListBuffer.empty[sm.GetSecretValueRequest]
    def serviceName(): String = "secretsmanager"
    def close(): Unit = ()
    override def getSecretValue(r: sm.GetSecretValueRequest): sm.GetSecretValueResponse =
      calls += r
      answer(calls.size)

  private def ok(v: String) =
    sm.GetSecretValueResponse.builder().name(apiKeys).secretString(v).build()

  private def clean(e: String): Unit =
    assert(!e.contains(value), s"value leaked: $e")
    assert(!e.contains(msgSentinel), s"SDK message leaked: $e")

  test("returns the AWSCURRENT string value of an allowed name; caches it for the TTL"):
    var now = 0L
    val fake = FakeSecrets(_ => ok(value))
    val src = SecretsManagerSecretSource(fake, Set(apiKeys, llm), 1000, policy, _ => (), () => now)
    assertEquals(src.fetch(apiKeys), Right(value))
    assertEquals(fake.calls.map(_.secretId).toList, List(apiKeys))
    assertEquals(fake.calls.head.versionStage, null, "default stage is AWSCURRENT")
    now = 999
    assertEquals(src.fetch(apiKeys), Right(value))
    assertEquals(fake.calls.size, 1, "served from cache within the TTL")
    now = 1000
    assertEquals(src.fetch(apiKeys), Right(value))
    assertEquals(fake.calls.size, 2, "refetched after the TTL (rotation is picked up)")
    val noCache = SecretsManagerSecretSource(fake, Set(apiKeys), 0, policy, _ => (), () => now)
    assertEquals(noCache.fetch(apiKeys), Right(value))
    assertEquals(noCache.fetch(apiKeys), Right(value))
    assertEquals(fake.calls.size, 4, "cacheTtlMs = 0 disables the cache")
    assert(!src.toString.contains(value))

  test("names outside the allowlist or the scholarchain/ pattern are refused before any call"):
    val fake = FakeSecrets(_ => ok(value))
    val src = SecretsManagerSecretSource(fake, Set(apiKeys), 0, policy, _ => ())
    assert(src.fetch(llm).left.exists(_.contains("allowlist")))
    assert(src.fetch("prod/db-password").isLeft)
    assert(src.fetch("scholarchain/dev/x y").isLeft)
    assertEquals(fake.calls.size, 0)
    intercept[IllegalArgumentException](SecretsManagerSecretSource(fake, Set.empty))
    intercept[IllegalArgumentException](SecretsManagerSecretSource(fake, Set("not/scholarchain")))

  test("missing or undecryptable secrets fail once, naming the secret, never the value or message"):
    val notFound = FakeSecrets(_ =>
      throw err[sm.ResourceNotFoundException](
        sm.ResourceNotFoundException.builder(),
        400,
        "ResourceNotFoundException"
      )
    )
    val e1 = SecretsManagerSecretSource(notFound, Set(apiKeys), 0, policy, _ => ()).fetch(apiKeys)
    assert(e1.left.exists(e => e.contains(apiKeys) && e.contains("AWSCURRENT")), e1.toString)
    e1.left.foreach(clean)
    assertEquals(notFound.calls.size, 1, "not found is not retried")
    val kms = FakeSecrets(_ =>
      throw err[sm.DecryptionFailureException](
        sm.DecryptionFailureException.builder(),
        400,
        "DecryptionFailure"
      )
    )
    val e2 = SecretsManagerSecretSource(kms, Set(apiKeys), 0, policy, _ => ()).fetch(apiKeys)
    assert(e2.left.exists(_.contains("KMS")), e2.toString)
    e2.left.foreach(clean)
    val denied = FakeSecrets(_ =>
      throw err[sm.SecretsManagerException](
        sm.SecretsManagerException.builder(),
        400,
        "AccessDeniedException"
      )
    )
    val e3 = SecretsManagerSecretSource(denied, Set(apiKeys), 0, policy, _ => ()).fetch(apiKeys)
    assert(e3.left.exists(_.contains("code=AccessDeniedException")), e3.toString)
    e3.left.foreach(clean)
    assertEquals(denied.calls.size, 1)

  test("throttling and 5xx are retried with bounded backoff; credential failures are not"):
    val slept = mutable.ListBuffer.empty[Long]
    val flaky = FakeSecrets(n =>
      if n < 3 then
        throw err[sm.SecretsManagerException](
          sm.SecretsManagerException.builder(),
          429,
          "ThrottlingException"
        )
      else ok(value)
    )
    assertEquals(
      SecretsManagerSecretSource(flaky, Set(apiKeys), 0, policy, slept += _).fetch(apiKeys),
      Right(value)
    )
    assertEquals(slept.toList, List(1L, 2L))
    val down = FakeSecrets(_ =>
      throw err[sm.SecretsManagerException](
        sm.SecretsManagerException.builder(),
        503,
        "ServiceUnavailable"
      )
    )
    val e = SecretsManagerSecretSource(down, Set(apiKeys), 0, policy, _ => ()).fetch(apiKeys)
    assert(e.left.exists(_.contains("exhausted 3 attempts")), e.toString)
    e.left.foreach(clean)
    assertEquals(down.calls.size, 3)
    val noCreds = FakeSecrets(_ =>
      throw SdkClientException.create("Unable to load credentials from any of the providers")
    )
    assert(
      SecretsManagerSecretSource(noCreds, Set(apiKeys), 0, policy, _ => ()).fetch(apiKeys).isLeft
    )
    assertEquals(noCreds.calls.size, 1)

  test("binary and blank secrets are refused without echoing them"):
    val binary = FakeSecrets(_ =>
      sm.GetSecretValueResponse
        .builder()
        .name(apiKeys)
        .secretBinary(SdkBytes.fromUtf8String(value))
        .build()
    )
    val e1 = SecretsManagerSecretSource(binary, Set(apiKeys), 0, policy, _ => ()).fetch(apiKeys)
    assert(e1.left.exists(_.contains("binary")), e1.toString)
    e1.left.foreach(clean)
    val blank = FakeSecrets(_ => ok("  \n"))
    assert(
      SecretsManagerSecretSource(blank, Set(apiKeys), 0, policy, _ => ())
        .fetch(apiKeys)
        .left
        .exists(_.contains("empty"))
    )
