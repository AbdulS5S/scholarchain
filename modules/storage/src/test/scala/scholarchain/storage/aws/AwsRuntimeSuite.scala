package scholarchain.storage.aws

import scholarchain.core.*
import scholarchain.storage.*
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
import software.amazon.awssdk.services.s3vectors.model as sv
import software.amazon.awssdk.services.secretsmanager.SecretsManagerClient
import software.amazon.awssdk.services.secretsmanager.model as sm

import scala.collection.mutable
import scala.jdk.CollectionConverters.*

/** Phase 14: the AWS runtime and loader port factories, wired to hand-written fakes of the SDK v2
  * clients. Names follow `infra/terraform` (prefix `<name>-`, buckets `<name>-<zone>-<account>`,
  * vector bucket `<name>-vectors-<account>`). No network.
  */
class AwsRuntimeSuite extends munit.FunSuite:
  private val run = RunManifest(1, "p14", "cfg", List("snap"), 42L).runId
  private val apiKeys = "scholarchain/dev/api-keys.v1"
  private val llm = "scholarchain/dev/llm-api-key"
  private val cfg = AwsStorageConfig(
    region = "us-east-1",
    neptuneEndpoint = "https://sc-dev-neptune.cluster-abc.us-east-1.neptune.amazonaws.com:8182",
    tablePrefix = "sc-dev-",
    curatedBucket = "sc-dev-curated-123456789012",
    vectorBucket = "sc-dev-vectors-123456789012",
    vectorDimension = 4,
    secretNames = Set(apiKeys, llm),
    graphTimeoutMs = 2000,
    retry = RetryPolicy(2, 1, 2)
  )
  private val roleArn = "arn:aws:iam::123456789012:role/sc-dev-neptune-s3-load"
  private val loaderCfg = AwsLoaderConfig(cfg, roleArn, maxPolls = 3, pollIntervalMs = 0)

  final class Calls:
    val log = mutable.ListBuffer.empty[String]

  final class FakeS3(calls: Calls) extends S3Client:
    val objects = mutable.TreeMap.empty[(String, String), (Map[String, String], Array[Byte])]
    def serviceName(): String = "s3"
    def close(): Unit = ()
    private def e(status: Int) = s3.S3Exception
      .builder()
      .statusCode(status)
      .awsErrorDetails(AwsErrorDetails.builder().errorCode(status.toString).build())
      .build()
    override def putObject(r: s3.PutObjectRequest, body: RequestBody): s3.PutObjectResponse =
      calls.log += s"s3.put ${r.bucket}/${r.key}"
      if r.ifNoneMatch == "*" && objects.contains((r.bucket, r.key)) then throw e(412)
      val bytes = body.contentStreamProvider().newStream().readAllBytes()
      objects.update((r.bucket, r.key), (r.metadata.asScala.toMap, bytes))
      s3.PutObjectResponse.builder().build()
    override def headObject(r: s3.HeadObjectRequest): s3.HeadObjectResponse =
      calls.log += s"s3.head ${r.bucket}/${r.key}"
      objects.get((r.bucket, r.key)) match
        case Some((md, _)) => s3.HeadObjectResponse.builder().metadata(md.asJava).build()
        case None => throw e(404)
    override def getObjectAsBytes(r: s3.GetObjectRequest): ResponseBytes[s3.GetObjectResponse] =
      ResponseBytes.fromByteArray(
        s3.GetObjectResponse.builder().build(),
        objects((r.bucket, r.key))._2
      )

  final class FakeDynamo(calls: Calls) extends DynamoDbClient:
    val items = mutable.Map.empty[(String, String, String), Map[String, ddb.AttributeValue]]
    def serviceName(): String = "dynamodb"
    def close(): Unit = ()
    override def putItem(r: ddb.PutItemRequest): ddb.PutItemResponse =
      calls.log += s"ddb.put ${r.tableName}"
      val it = r.item.asScala.toMap
      val k = (r.tableName, it("PK").s, it("SK").s)
      if r.conditionExpression == "attribute_not_exists(PK)" && items.contains(k) then
        throw ddb.ConditionalCheckFailedException.builder().message("ccf").build()
      items.update(k, it)
      ddb.PutItemResponse.builder().build()
    override def getItem(r: ddb.GetItemRequest): ddb.GetItemResponse =
      calls.log += s"ddb.get ${r.tableName}"
      items
        .get((r.tableName, r.key.get("PK").s, r.key.get("SK").s))
        .fold(ddb.GetItemResponse.builder().build())(i =>
          ddb.GetItemResponse.builder().item(i.asJava).build()
        )

  final class FakeVectors(calls: Calls) extends S3VectorsClient:
    def serviceName(): String = "s3vectors"
    def close(): Unit = ()
    override def queryVectors(r: sv.QueryVectorsRequest): sv.QueryVectorsResponse =
      calls.log += s"vectors.query ${r.vectorBucketName}/${r.indexName}"
      sv.QueryVectorsResponse.builder().vectors(Nil.asJava).build()

  final class FakeNeptune(calls: Calls) extends NeptunedataClient:
    val starts = mutable.ListBuffer.empty[np.StartLoaderJobRequest]
    val queries = mutable.ListBuffer.empty[np.ExecuteOpenCypherQueryRequest]
    def serviceName(): String = "neptune-db"
    def close(): Unit = ()
    override def executeOpenCypherQuery(
        r: np.ExecuteOpenCypherQueryRequest
    ): np.ExecuteOpenCypherQueryResponse =
      calls.log += "neptune.query"
      queries += r
      np.ExecuteOpenCypherQueryResponse.builder().results(Document.fromList(Nil.asJava)).build()
    override def startLoaderJob(r: np.StartLoaderJobRequest): np.StartLoaderJobResponse =
      calls.log += "neptune.startLoaderJob"
      starts += r
      np.StartLoaderJobResponse
        .builder()
        .status("200 OK")
        .payload(Map("loadId" -> s"load-${starts.size}").asJava)
        .build()
    override def getLoaderJobStatus(
        r: np.GetLoaderJobStatusRequest
    ): np.GetLoaderJobStatusResponse =
      val st = Document.fromMap(Map("status" -> Document.fromString("LOAD_COMPLETED")).asJava)
      np.GetLoaderJobStatusResponse
        .builder()
        .status("200 OK")
        .payload(Document.fromMap(Map("overallStatus" -> st).asJava))
        .build()

  final class FakeSecrets(calls: Calls) extends SecretsManagerClient:
    def serviceName(): String = "secretsmanager"
    def close(): Unit = ()
    override def getSecretValue(r: sm.GetSecretValueRequest): sm.GetSecretValueResponse =
      calls.log += s"secrets.get ${r.secretId}"
      sm.GetSecretValueResponse.builder().secretString("""{"keys":[]}""").build()

  private def fakes() =
    val c = Calls()
    val s3c = FakeS3(c)
    val dyn = FakeDynamo(c)
    val nep = FakeNeptune(c)
    (c, s3c, dyn, nep, AwsClientSet(s3c, dyn, FakeVectors(c), nep, FakeSecrets(c)))

  test("config: a Terraform-shaped config is valid; reference placeholders all fail fast"):
    assertEquals(AwsStorageConfig.validate(cfg), Right(cfg))
    val placeholders = AwsStorageConfig(
      region = "us-east-1",
      neptuneEndpoint = "http://localhost:8182",
      tablePrefix = "scholarchain-local-placeholder-table",
      curatedBucket = "scholarchain-local-placeholder-curated",
      vectorBucket = "Bad_Bucket",
      vectorDimension = 0,
      secretNames = Set("local-placeholder-not-a-secret"),
      graphTimeoutMs = 1
    )
    val errs = AwsStorageConfig.validate(placeholders).left.getOrElse(Nil)
    List(
      "neptuneEndpoint",
      "tablePrefix",
      "curatedBucket",
      "vectorBucket",
      "vectorDimension",
      "secretNames",
      "graphTimeoutMs"
    ).foreach(k => assert(errs.exists(_.startsWith(k + ":")), s"$k not reported in $errs"))
    assert(AwsStorageConfig.validate(cfg.copy(region = "mars-1")).isLeft)
    assert(AwsStorageConfig.validate(cfg.copy(neptuneEndpoint = "https://h:99999")).isLeft)
    assert(AwsStorageConfig.validate(cfg.copy(neptuneEndpoint = "http://h.example:8182")).isLeft)
    assert(AwsLoaderConfig.validate(loaderCfg).isRight)
    assert(AwsLoaderConfig.validate(loaderCfg.copy(neptuneLoadRoleArn = "role")).isLeft)
    assert(
      AwsLoaderConfig
        .validate(loaderCfg.copy(neptuneLoadRoleArn = "arn:aws:iam::000000000000:role/x"))
        .isLeft
    )
    assert(AwsLoaderConfig.validate(loaderCfg.copy(maxPolls = 0)).isLeft)

  test("runtime ports: each port reaches the Terraform-named resource through its adapter"):
    val (calls, _, dyn, nep, clients) = fakes()
    val ports = AwsRuntimePorts.build(cfg, clients, _ => ()).fold(e => fail(e.mkString), identity)
    val w = TimeWindow(2019, 2021)
    val rid = ResearcherId.derive("mention:p14")
    assertEquals(ports.metrics.get(rid, run, w, "metrics.v1"), Right(None))
    assert(calls.log.contains("ddb.get sc-dev-artifact-registry"), calls.log.toString)
    assertEquals(
      ports.audit.put(AuditRecord("s1", 0, "audit.v1", """{"q":"x"}""")),
      Right(AuditOutcome.Written)
    )
    assert(calls.log.contains("ddb.put sc-dev-query-session"), calls.log.toString)
    assert(dyn.items.keySet.exists(_._1 == "sc-dev-query-session"))
    assertEquals(ports.directory.candidates("ada lovelace", 5), Right(Nil))
    assert(
      nep.queries.head.openCypherQuery.startsWith("USING QUERY:TIMEOUTMILLISECONDS 2000 "),
      "directory uses the configured graph timeout"
    )
    assertEquals(
      ports.vectors.query(VectorIndex.ResearcherProfile, Vector.fill(4)(0.5f), 3, None),
      Right(Nil)
    )
    assert(calls.log.contains("vectors.query sc-dev-vectors-123456789012/researcher-profile-v1"))
    assertEquals(ports.objects.get("curated/none"), None)
    assert(calls.log.contains("s3.head sc-dev-curated-123456789012/curated/none"))
    assertEquals(ports.secrets.fetch(apiKeys), Right("""{"keys":[]}"""))
    assert(ports.secrets.fetch("scholarchain/prod/other").isLeft, "only configured names")
    assertEquals(calls.log.count(_.startsWith("secrets.get")), 1)

  test("runtime ports: invalid configuration fails with every error and touches no client"):
    val (calls, _, _, _, clients) = fakes()
    val r = AwsRuntimePorts.build(cfg.copy(curatedBucket = "x", vectorDimension = 0), clients)
    assertEquals(r.left.map(_.size), Left(2))
    assertEquals(calls.log.toList, Nil)

  test("loader ports: graph CSVs go to the curated graph/neptune-csv prefix and bulk load"):
    val (calls, s3c, _, nep, clients) = fakes()
    val ports =
      AwsLoaderPorts.build(loaderCfg, clients, _ => ()).fold(e => fail(e.mkString), identity)
    val work = WorkId.fromSource("doi", "10.1/x").toOption.get
    val venue = VenueId.derive(None, "J")
    val nodes = List(
      SparkGraphRows.SparkNode(
        work.value,
        "Work",
        Some("T"),
        Some(2020),
        None,
        None,
        Some("ds/r1"),
        run.value
      ),
      SparkGraphRows.SparkNode(
        venue.value,
        "Venue",
        Some("J"),
        None,
        None,
        None,
        Some("ds/r1"),
        run.value
      )
    ).map(SparkGraphRows.node(_).toOption.get)
    val edge = SparkGraphRows
      .workEdge(
        SparkGraphRows
          .SparkWorkEdge("PUBLISHED_IN", work.value, venue.value, Some("ds/r1"), run.value)
      )
      .toOption
      .get
    val loader = ports.graphLoader(run, "collab").fold(e => fail(e), identity)
    assertEquals(loader.upsert(nodes, List(edge)), Nil)
    val keys = s3c.objects.keys.toList
    assertEquals(keys.map(_._1).distinct, List(cfg.curatedBucket))
    assert(keys.forall(_._2.startsWith("graph/neptune-csv/v1/")), keys.toString)
    assertEquals(nep.starts.size, 2)
    nep.starts.foreach { r =>
      assertEquals(r.iamRoleArn, roleArn)
      assertEquals(r.s3BucketRegionAsString, "us-east-1")
      assert(r.source.startsWith(s"s3://${cfg.curatedBucket}/graph/neptune-csv/v1/"), r.source)
    }
    assertEquals(nep.starts(1).dependencies.asScala.toList, List("load-1"), "edges after nodes")
    assert(calls.log.contains("ddb.put sc-dev-run-ledger"), "checkpoints in the run ledger")
    val second = ports.graphLoader(run, "other").fold(e => fail(e), identity)
    assertEquals(second.upsert(nodes, Nil), Nil)
    assert(nep.starts(2).dependencies.isEmpty, "a fresh bulk loader per graph load")
    assert(ports.graphLoader(run, "Bad Name").isLeft)
    assert(AwsLoaderPorts.build(loaderCfg.copy(neptuneLoadRoleArn = "nope"), clients).isLeft)

  test("default clients build from configuration without any network call, and close"):
    val clients = AwsClientSet.default(cfg)
    clients.close()
    clients.close()
