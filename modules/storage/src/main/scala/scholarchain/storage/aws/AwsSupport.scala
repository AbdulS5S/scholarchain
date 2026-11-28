package scholarchain.storage.aws

import scholarchain.storage.RetryPolicy
import software.amazon.awssdk.auth.credentials.{
  AwsCredentialsProvider,
  DefaultCredentialsProvider,
  ProfileCredentialsProvider
}
import software.amazon.awssdk.awscore.exception.AwsServiceException
import software.amazon.awssdk.awscore.retry.AwsRetryStrategy
import software.amazon.awssdk.core.client.config.ClientOverrideConfiguration
import software.amazon.awssdk.core.exception.SdkClientException
import software.amazon.awssdk.http.urlconnection.UrlConnectionHttpClient
import software.amazon.awssdk.regions.Region
import software.amazon.awssdk.services.dynamodb.DynamoDbClient
import software.amazon.awssdk.services.neptunedata.NeptunedataClient
import software.amazon.awssdk.services.s3.S3Client
import software.amazon.awssdk.services.s3vectors.S3VectorsClient
import software.amazon.awssdk.services.secretsmanager.SecretsManagerClient

import java.net.URI
import scala.util.control.NonFatal

/** Bounded retry around one SDK call. The SDK's own retries are disabled in [[AwsClients]] so the
  * only retry layer is [[RetryPolicy]]. Error text carries the exception class, HTTP status, and
  * AWS error code only, never the message body or the request payload.
  */
object AwsCall:
  def retryable(t: Throwable): Boolean = t match
    case e: AwsServiceException =>
      val code = Option(e.awsErrorDetails).flatMap(d => Option(d.errorCode)).getOrElse("")
      e.isThrottlingException || e.statusCode == 429 || e.statusCode >= 500 ||
      (e.statusCode == 409 && code == "ConditionalRequestConflict")
    case e: SdkClientException => !credentialFailure(e)
    case _ => false

  /** [[retryable]] plus HTTP 408 (request timeout). Only for calls that are safe to repeat: keyed
    * upserts (S3 Vectors `PutVectors`) and reads or queries. Conditional writes and non-idempotent
    * calls keep [[retryable]] or [[throttledOnly]], so a 408 there stays single-attempt.
    */
  def idempotentRetryable(t: Throwable): Boolean = retryable(t) || (t match
    case e: AwsServiceException => e.statusCode == 408
    case _ => false)

  /** Throttling only: used where a lost response may mean the request was accepted (for example
    * Neptune `startLoaderJob`), so a 5xx or client error is not blindly repeated.
    */
  def throttledOnly(t: Throwable): Boolean = t match
    case e: AwsServiceException => e.isThrottlingException || e.statusCode == 429
    case _ => false

  /** Credential-chain failures are configuration errors, not transient; never retried. The cause
    * chain is inspected for credential errors by message, which is never logged.
    */
  def credentialFailure(t: Throwable): Boolean =
    Iterator
      .iterate(t)(_.getCause)
      .takeWhile(_ != null)
      .take(10)
      .exists(c => Option(c.getMessage).exists(_.toLowerCase.contains("credentials")))

  def describe(t: Throwable): String = t match
    case e: AwsServiceException =>
      val code = Option(e.awsErrorDetails).flatMap(d => Option(d.errorCode)).getOrElse("-")
      s"${e.getClass.getSimpleName} status=${e.statusCode} code=$code"
    case e => e.getClass.getSimpleName

  def run[A](
      policy: RetryPolicy,
      sleep: Long => Unit,
      retryOn: Throwable => Boolean = retryable
  )(op: => A): Either[String, A] =
    @annotation.tailrec
    def loop(n: Int): Either[String, A] =
      val r =
        try Right(op)
        catch case NonFatal(t) => Left(t)
      r match
        case Right(a) => Right(a)
        case Left(t) if retryOn(t) && n < policy.maxAttempts =>
          sleep(policy.delayMs(n)); loop(n + 1)
        case Left(t) if retryOn(t) =>
          Left(s"exhausted ${policy.maxAttempts} attempts: ${describe(t)}")
        case Left(t) => Left(describe(t))
    loop(1)

  val realSleep: Long => Unit = ms => Thread.sleep(ms)

/** Explicit client construction: region and (optional) profile are parameters; with no profile the
  * default credential chain is used. Sync clients over `UrlConnectionHttpClient` only (Netty and
  * Apache clients are excluded from the build). No call is made here.
  */
object AwsClients:
  def credentials(profile: Option[String]): AwsCredentialsProvider =
    profile.fold[AwsCredentialsProvider](DefaultCredentialsProvider.builder().build())(p =>
      ProfileCredentialsProvider.create(p)
    )
  private def overrides =
    ClientOverrideConfiguration.builder().retryStrategy(AwsRetryStrategy.doNotRetry()).build()

  def s3(region: String, profile: Option[String]): S3Client = S3Client
    .builder()
    .region(Region.of(region))
    .credentialsProvider(credentials(profile))
    .httpClientBuilder(UrlConnectionHttpClient.builder())
    .overrideConfiguration(overrides)
    .build()

  def dynamo(region: String, profile: Option[String]): DynamoDbClient = DynamoDbClient
    .builder()
    .region(Region.of(region))
    .credentialsProvider(credentials(profile))
    .httpClientBuilder(UrlConnectionHttpClient.builder())
    .overrideConfiguration(overrides)
    .build()

  def s3Vectors(region: String, profile: Option[String]): S3VectorsClient = S3VectorsClient
    .builder()
    .region(Region.of(region))
    .credentialsProvider(credentials(profile))
    .httpClientBuilder(UrlConnectionHttpClient.builder())
    .overrideConfiguration(overrides)
    .build()

  def secretsManager(region: String, profile: Option[String]): SecretsManagerClient =
    SecretsManagerClient
      .builder()
      .region(Region.of(region))
      .credentialsProvider(credentials(profile))
      .httpClientBuilder(UrlConnectionHttpClient.builder())
      .overrideConfiguration(overrides)
      .build()

  /** `endpoint` is the Neptune cluster endpoint from configuration, e.g. `https://host:8182`. */
  def neptune(region: String, profile: Option[String], endpoint: String): NeptunedataClient =
    NeptunedataClient
      .builder()
      .region(Region.of(region))
      .endpointOverride(URI.create(endpoint))
      .credentialsProvider(credentials(profile))
      .httpClientBuilder(UrlConnectionHttpClient.builder())
      .overrideConfiguration(overrides)
      .build()
