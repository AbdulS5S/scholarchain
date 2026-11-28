package scholarchain.services

import scholarchain.storage.aws.AwsClientSet
import software.amazon.awssdk.awscore.exception.AwsErrorDetails
import software.amazon.awssdk.core.ResponseBytes
import software.amazon.awssdk.core.document.Document
import software.amazon.awssdk.core.sync.RequestBody
import software.amazon.awssdk.services.dynamodb.DynamoDbClient
import software.amazon.awssdk.services.dynamodb.model as ddb
import software.amazon.awssdk.services.neptunedata.NeptunedataClient
import software.amazon.awssdk.services.neptunedata.model as np
import software.amazon.awssdk.services.s3.S3Client
import software.amazon.awssdk.services.s3.model as s3
import software.amazon.awssdk.services.s3vectors.S3VectorsClient
import software.amazon.awssdk.services.secretsmanager.SecretsManagerClient
import software.amazon.awssdk.services.secretsmanager.model as sm

import java.util.concurrent.ConcurrentLinkedQueue
import scala.collection.mutable
import scala.jdk.CollectionConverters.*

/** Hand-written stubs of the SDK v2 clients that storage's AWS adapters call. Services only hands
  * them to storage factories (no SDK call is made from services code). No network, no credentials.
  * Names follow `infra/terraform` (prefix `sc-dev-`, buckets `<name>-<zone>-<account>`).
  */
object AwsFakes:
  val account = "123456789012"
  val apiKeysName = "scholarchain/dev/api-keys.v1"
  val llmName = "scholarchain/dev/llm-api-key"
  val tablePrefix = "sc-dev-"
  val curated = s"sc-dev-curated-$account"
  val vectors = s"sc-dev-vectors-$account"
  val neptune = "https://sc-dev-neptune.cluster-abc.us-east-1.neptune.amazonaws.com:8182"
  val roleArn = s"arn:aws:iam::$account:role/sc-dev-neptune-s3-load"
  val runId: String = ServiceFixtures.run.value

  /** The ECS environment Terraform sets (`infra/terraform/stack/main.tf` `runtime_environment`)
    * plus the variables this work order adds.
    */
  val terraformEnv: Map[String, String] = Map(
    "SCHOLARCHAIN_AWS_ACCOUNT_ID" -> account,
    "SCHOLARCHAIN_AWS_REGION" -> "us-east-1",
    "SCHOLARCHAIN_STORAGE_RAW_BUCKET" -> s"sc-dev-raw-$account",
    "SCHOLARCHAIN_STORAGE_CURATED_BUCKET" -> curated,
    "SCHOLARCHAIN_ENDPOINTS_NEPTUNE" -> neptune,
    "SCHOLARCHAIN_ENDPOINTS_OPEN_SEARCH" -> "https://opensearch.disabled.invalid",
    "SCHOLARCHAIN_ENDPOINTS_DYNAMO_TABLE" -> tablePrefix,
    "SCHOLARCHAIN_MODELS_EMBEDDING_MODEL_ID" -> "amazon.titan-embed-text-v2:0",
    "SCHOLARCHAIN_SECRETS_LLM_API_KEY_SECRET_NAME" -> llmName,
    "SCHOLARCHAIN_SERVICES_RUNTIME_MODE" -> "aws",
    "SCHOLARCHAIN_SERVICES_HTTP_HOST" -> "0.0.0.0",
    "SCHOLARCHAIN_SERVICES_HTTP_PORT" -> "8080",
    "SCHOLARCHAIN_SERVICES_AUTH_API_KEYS_SECRET_NAME" -> apiKeysName,
    "SCHOLARCHAIN_DEPLOY_GIT_SHA" -> "0123456789abcdef0123456789abcdef01234567",
    "SCHOLARCHAIN_DEPLOY_VECTOR_BUCKET" -> vectors,
    "SCHOLARCHAIN_DEPLOY_DYNAMO_TABLE_PREFIX" -> tablePrefix,
    // added by this work order (infra-engineer must set them)
    "SCHOLARCHAIN_SERVICES_WORKFLOW_RUN_ID" -> runId,
    "SCHOLARCHAIN_ENTITY_RESOLUTION_POLICY_VERSION" -> ServiceFixtures.pv,
    "SCHOLARCHAIN_SERVICES_LOADER_NEPTUNE_LOAD_ROLE_ARN" -> roleArn
  )

  final class Calls:
    val log = new ConcurrentLinkedQueue[String]()
    val closed = new ConcurrentLinkedQueue[String]()
    def has(prefix: String): Boolean = log.asScala.exists(_.startsWith(prefix))
    def all: List[String] = log.asScala.toList

  private def s3Error(status: Int) = s3.S3Exception
    .builder()
    .statusCode(status)
    .awsErrorDetails(AwsErrorDetails.builder().errorCode(status.toString).build())
    .build()

  final class FakeS3(calls: Calls) extends S3Client:
    val objects = mutable.Map.empty[(String, String), Array[Byte]]
    def serviceName(): String = "s3"
    def close(): Unit = { val _ = calls.closed.add("s3") }
    override def putObject(r: s3.PutObjectRequest, body: RequestBody): s3.PutObjectResponse =
      val _ = calls.log.add(s"s3.put ${r.bucket}/${r.key}")
      throw s3Error(403)
    override def headObject(r: s3.HeadObjectRequest): s3.HeadObjectResponse =
      val _ = calls.log.add(s"s3.head ${r.bucket}/${r.key}")
      objects.get((r.bucket, r.key)) match
        case Some(b) => s3.HeadObjectResponse.builder().contentLength(b.length.toLong).build()
        case None => throw s3Error(404)
    override def getObjectAsBytes(r: s3.GetObjectRequest): ResponseBytes[s3.GetObjectResponse] =
      val _ = calls.log.add(s"s3.get ${r.bucket}/${r.key}")
      ResponseBytes.fromByteArray(
        s3.GetObjectResponse.builder().build(),
        objects((r.bucket, r.key))
      )

  final class FakeDynamo(calls: Calls) extends DynamoDbClient:
    def serviceName(): String = "dynamodb"
    def close(): Unit = { val _ = calls.closed.add("dynamodb") }
    override def putItem(r: ddb.PutItemRequest): ddb.PutItemResponse =
      val _ = calls.log.add(s"ddb.put ${r.tableName}")
      ddb.PutItemResponse.builder().build()
    override def getItem(r: ddb.GetItemRequest): ddb.GetItemResponse =
      val _ = calls.log.add(s"ddb.get ${r.tableName}")
      ddb.GetItemResponse.builder().build()
    override def query(r: ddb.QueryRequest): ddb.QueryResponse =
      val _ = calls.log.add(s"ddb.query ${r.tableName}")
      ddb.QueryResponse.builder().items(Nil.asJava).build()

  final class FakeVectors(calls: Calls) extends S3VectorsClient:
    def serviceName(): String = "s3vectors"
    def close(): Unit = { val _ = calls.closed.add("s3vectors") }

  final class FakeNeptune(calls: Calls, fail: Boolean = false) extends NeptunedataClient:
    def serviceName(): String = "neptune-db"
    def close(): Unit = { val _ = calls.closed.add("neptune") }
    override def executeOpenCypherQuery(
        r: np.ExecuteOpenCypherQueryRequest
    ): np.ExecuteOpenCypherQueryResponse =
      val _ = calls.log.add("neptune.query")
      if fail then throw np.NeptunedataException.builder().statusCode(500).build()
      np.ExecuteOpenCypherQueryResponse.builder().results(Document.fromList(Nil.asJava)).build()

  /** Returns `secret` for the api-keys name, or throws not-found when `secret` is None. */
  final class FakeSecrets(calls: Calls, secret: Option[String]) extends SecretsManagerClient:
    def serviceName(): String = "secretsmanager"
    def close(): Unit = { val _ = calls.closed.add("secretsmanager") }
    override def getSecretValue(r: sm.GetSecretValueRequest): sm.GetSecretValueResponse =
      val _ = calls.log.add(s"secrets.get ${r.secretId}")
      secret match
        case Some(v) if r.secretId == apiKeysName =>
          sm.GetSecretValueResponse.builder().secretString(v).build()
        case _ =>
          throw sm.ResourceNotFoundException.builder().statusCode(400).message("nope").build()

  final class Clients(
      secret: Option[String] = Some(ServiceFixtures.keysJson),
      neptuneFails: Boolean = false
  ):
    val calls = Calls()
    val s3c = FakeS3(calls)
    var built = 0
    def set: AwsClientSet =
      built += 1
      AwsClientSet(
        s3c,
        FakeDynamo(calls),
        FakeVectors(calls),
        FakeNeptune(calls, neptuneFails),
        FakeSecrets(calls, secret)
      )
