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

import scala.collection.mutable
import scala.jdk.CollectionConverters.*

/** Adapter contract tests against hand-written fakes of the SDK v2 client interfaces. No network.
  */
class AwsAdapterSuite extends munit.FunSuite:
  private val run = RunManifest(1, "p7", "cfg", List("snap-a"), 42L).runId
  private val policy = RetryPolicy(3, 1, 4)
  private def sleeper = mutable.ListBuffer.empty[Long]

  private def s3Err(status: Int, code: String): s3.S3Exception =
    s3.S3Exception
      .builder()
      .statusCode(status)
      .awsErrorDetails(AwsErrorDetails.builder().errorCode(code).build())
      .build()
      .asInstanceOf[s3.S3Exception]

  /** Minimal S3: honours If-None-Match, verifies ChecksumSHA256, can fail the first N puts. */
  final class FakeS3(var transientPutFailures: Int = 0) extends S3Client:
    val objects = mutable.TreeMap.empty[String, (Map[String, String], Array[Byte])]
    val puts = mutable.ListBuffer.empty[s3.PutObjectRequest]
    def serviceName(): String = "s3"
    def close(): Unit = ()
    override def putObject(r: s3.PutObjectRequest, body: RequestBody): s3.PutObjectResponse =
      puts += r
      if transientPutFailures > 0 then
        transientPutFailures -= 1
        throw s3Err(503, "SlowDown")
      val bytes = body.contentStreamProvider().newStream().readAllBytes()
      val b64 = java.util.Base64.getEncoder.encodeToString(ContentHash.digest(bytes))
      if r.checksumSHA256 != b64 then throw s3Err(400, "BadDigest")
      if r.ifNoneMatch == "*" && objects.contains(r.key) then throw s3Err(412, "PreconditionFailed")
      objects.update(r.key, (r.metadata.asScala.toMap, bytes))
      s3.PutObjectResponse.builder().build()
    override def headObject(r: s3.HeadObjectRequest): s3.HeadObjectResponse =
      objects.get(r.key) match
        case Some((md, _)) => s3.HeadObjectResponse.builder().metadata(md.asJava).build()
        case None => throw s3Err(404, "NotFound")
    override def getObjectAsBytes(
        r: s3.GetObjectRequest
    ): ResponseBytes[s3.GetObjectResponse] =
      ResponseBytes.fromByteArray(s3.GetObjectResponse.builder().build(), objects(r.key)._2)
    override def listObjectsV2(r: s3.ListObjectsV2Request): s3.ListObjectsV2Response =
      val all = objects.keys.filter(_.startsWith(r.prefix)).toList
      val from = Option(r.continuationToken).fold(0)(_.toInt)
      val page = all.slice(from, from + 2)
      val more = from + 2 < all.size
      val b = s3.ListObjectsV2Response
        .builder()
        .contents(page.map(k => s3.S3Object.builder().key(k).build()).asJava)
        .isTruncated(more)
      if more then { val _ = b.nextContinuationToken((from + 2).toString) }
      b.build()

  test("ContentHash is SHA-256 of raw bytes, including bytes >= 0x80"):
    val bytes = Array[Byte](0xc3.toByte, 0xa9.toByte, 0xff.toByte)
    val expected = java.security.MessageDigest
      .getInstance("SHA-256")
      .digest(bytes)
      .map(b => f"${b & 0xff}%02x")
      .mkString
    assertEquals(ContentHash.of(bytes), expected)
    assert(ContentHash.base64OfHex("zz").isLeft)

  test("S3: put-if-absent with checksum and provenance metadata; 412 maps to Unchanged/Conflict"):
    val fake = FakeS3()
    val store = S3ObjectStore(fake, "bucket", policy, _ => ())
    val b = "café".getBytes("UTF-8")
    val meta =
      ObjectMeta("curated/w/v1/run=x/p.jsonl", ContentHash.of(b), run, List(SourceRef("ds", "r1")))
    assertEquals(store.putIfAbsent(meta, b), Right(PutOutcome.Written))
    val req = fake.puts.head
    assertEquals(req.ifNoneMatch, "*")
    assertEquals(req.metadata.get(S3ObjectStore.RunIdKey), run.value)
    assertEquals(store.putIfAbsent(meta, b), Right(PutOutcome.Unchanged))
    val b2 = "other".getBytes("UTF-8")
    assertEquals(
      store.putIfAbsent(meta.copy(contentSha256 = ContentHash.of(b2)), b2),
      Right(PutOutcome.Conflict(ContentHash.of(b)))
    )
    assert(store.putIfAbsent(meta, b2).isLeft, "hash mismatch refused before any call")
    assertEquals(fake.objects(meta.key)._2.toList, b.toList, "never overwritten")
    val (gotMeta, gotBytes) = store.get(meta.key).get
    assertEquals(gotMeta, meta)
    assertEquals(gotBytes.toList, b.toList)
    assertEquals(store.get("nope"), None)

  test("S3: transient 503 retried with backoff; oversize metadata refused; list paginates"):
    val fake = FakeS3(transientPutFailures = 2)
    val slept = sleeper
    val store = S3ObjectStore(fake, "bucket", policy, slept += _)
    val b = "x".getBytes("UTF-8")
    val m = ObjectMeta("raw/a/1", ContentHash.of(b), run, Nil)
    assertEquals(store.putIfAbsent(m, b), Right(PutOutcome.Written))
    assertEquals(slept.toList, List(1L, 2L))
    val giveUp = S3ObjectStore(FakeS3(transientPutFailures = 9), "bucket", policy, _ => ())
    assert(giveUp.putIfAbsent(m, b).left.exists(_.startsWith("exhausted 3 attempts")))
    val big =
      m.copy(key = "raw/a/2", sourceRefs = List.fill(100)(SourceRef("dataset", "record-id")))
    assert(store.putIfAbsent(big, b).left.exists(_.startsWith("METADATA_TOO_LARGE")))
    List("raw/a/3", "raw/a/4", "raw/b/1").foreach(k =>
      assertEquals(store.putIfAbsent(m.copy(key = k), b), Right(PutOutcome.Written))
    )
    assertEquals(store.list("raw/a/"), List("raw/a/1", "raw/a/3", "raw/a/4"))

  /** DynamoDB fake that evaluates the two condition shapes the adapter emits. */
  class FakeDynamo(var throttles: Int = 0) extends DynamoDbClient:
    val items = mutable.Map.empty[(String, String, String), Map[String, ddb.AttributeValue]]
    val requests = mutable.ListBuffer.empty[ddb.PutItemRequest]
    def serviceName(): String = "dynamodb"
    def close(): Unit = ()
    override def putItem(r: ddb.PutItemRequest): ddb.PutItemResponse =
      requests += r
      if throttles > 0 then
        throttles -= 1
        throw ddb.DynamoDbException
          .builder()
          .statusCode(400)
          .awsErrorDetails(AwsErrorDetails.builder().errorCode("ThrottlingException").build())
          .build()
      val it = r.item.asScala.toMap
      val k = (r.tableName, it("PK").s, it("SK").s)
      val ok = r.conditionExpression match
        case "attribute_not_exists(PK)" => !items.contains(k)
        case "#ver = :expected" =>
          items.get(k).exists(_("version").n == r.expressionAttributeValues.get(":expected").n)
        case other => fail(s"unexpected condition $other")
      if !ok then throw ddb.ConditionalCheckFailedException.builder().message("ccf").build()
      items.update(k, it)
      ddb.PutItemResponse.builder().build()
    override def getItem(r: ddb.GetItemRequest): ddb.GetItemResponse =
      val k = (r.tableName, r.key.get("PK").s, r.key.get("SK").s)
      items
        .get(k)
        .fold(ddb.GetItemResponse.builder().build())(i =>
          ddb.GetItemResponse.builder().item(i.asJava).build()
        )
    val queries = mutable.ListBuffer.empty[ddb.QueryRequest]

    /** Evaluates `#pk = :pk [AND begins_with(#sk, :sk)]`; pages of at most 2 items. */
    override def query(r: ddb.QueryRequest): ddb.QueryResponse =
      queries += r
      val pk = r.expressionAttributeValues.get(":pk").s
      val skp = Option(r.expressionAttributeValues.get(":sk")).map(_.s).getOrElse("")
      val all = items.toList
        .collect { case ((t, p, s), it) if t == r.tableName && p == pk && s.startsWith(skp) => it }
        .sortBy(_("SK").s)
      val from = Option(r.exclusiveStartKey)
        .filter(!_.isEmpty)
        .fold(0)(k => all.indexWhere(_("SK").s == k.get("SK").s) + 1)
      val page = all.slice(from, from + math.min(2, r.limit.intValue))
      val b = ddb.QueryResponse.builder().items(page.map(_.asJava).asJava)
      if from + page.size < all.size then
        val _ = b.lastEvaluatedKey(Map("PK" -> page.last("PK"), "SK" -> page.last("SK")).asJava)
      b.build()

  test("DynamoDB: conditional writes map ConditionalCheckFailed to Left; TTL is a Number"):
    val fake = FakeDynamo(throttles = 1)
    val kv = DynamoKeyValueStore(fake, "sc-test-", policy, _ => ())
    val (pk, sk) = TableKeys.runStage(run, "spark").toOption.get
    val it = Item(pk, sk, Map("status" -> "STARTED"), 1)
    assertEquals(kv.put(Table.RunLedger, it, Condition.NotExists), Right(()))
    assertEquals(fake.requests.size, 2, "throttled once, retried")
    assertEquals(fake.requests.head.tableName, "sc-test-run-ledger")
    assert(
      kv.put(Table.RunLedger, it, Condition.NotExists)
        .left
        .exists(_.startsWith("ConditionalCheckFailed"))
    )
    assert(kv.put(Table.RunLedger, it.copy(version = 3), Condition.VersionIs(1)).isLeft)
    assertEquals(kv.put(Table.RunLedger, it.copy(version = 2), Condition.VersionIs(1)), Right(()))
    assert(kv.put(Table.RunLedger, it.copy(version = 2), Condition.VersionIs(1)).isLeft)
    assertEquals(kv.get(Table.RunLedger, pk, sk), Some(it.copy(version = 2)))
    assertEquals(kv.get(Table.RunLedger, pk, "STAGE#none"), None)
    val ttl = Item("SESSION#s", "TURN#000001", Map("expiresAt" -> "1700000000"), 1)
    assert(kv.put(Table.EvidenceBundle, ttl, Condition.NotExists).isLeft)
    assertEquals(kv.put(Table.QuerySession, ttl, Condition.NotExists), Right(()))
    assertEquals(fake.requests.last.item.get("expiresAt").n, "1700000000")
    assert(
      kv.put(Table.RunLedger, Item("p", "s", Map("big" -> "x" * 410000), 1), Condition.NotExists)
        .isLeft
    )
    assert(kv.put(Table.RunLedger, Item("p", "s", Map("PK" -> "x"), 1), Condition.NotExists).isLeft)

  test("M6: DynamoDB query uses PK and begins_with(SK), strongly consistent, paginates to limit"):
    val fake = FakeDynamo()
    val kv = DynamoKeyValueStore(fake, "sc-test-", policy, _ => ())
    (0 until 5).foreach { i =>
      val (pk, sk) = TableKeys.batch(run, "load", i).toOption.get
      assertEquals(
        kv.put(Table.RunLedger, Item(pk, sk, Map("n" -> i.toString), 1), Condition.NotExists),
        Right(())
      )
    }
    val (pk, _) = TableKeys.runStage(run, "load").toOption.get
    val prefix = TableKeys.batchPrefix("load").toOption.get
    val got = kv.query(Table.RunLedger, pk, prefix, 4).toOption.get
    assertEquals(got.map(_.attrs("n")), List("0", "1", "2", "3"))
    assertEquals(got.head.version, 1L)
    val q = fake.queries.head
    assertEquals(q.keyConditionExpression, "#pk = :pk AND begins_with(#sk, :sk)")
    assertEquals(q.expressionAttributeNames.asScala.toMap, Map("#pk" -> "PK", "#sk" -> "SK"))
    assert(q.consistentRead && q.scanIndexForward)
    assertEquals(fake.queries.map(_.limit.intValue).toList, List(4, 2))
    assertEquals(kv.query(Table.RunLedger, pk, "", 1000).map(_.size), Right(5))
    assertEquals(fake.queries.last.keyConditionExpression, "#pk = :pk")

  test(
    "m2: ConditionalCheckFailed after a lost response is success only if the stored item matches"
  ):
    /** First put is applied but its response is lost (503); the retry then hits the condition. */
    class LostResponse extends FakeDynamo():
      var lost = 1
      override def putItem(r: ddb.PutItemRequest): ddb.PutItemResponse =
        val resp = super.putItem(r)
        if lost > 0 then
          lost -= 1
          throw ddb.DynamoDbException.builder().statusCode(503).build()
        resp
    val fake = LostResponse()
    val kv = DynamoKeyValueStore(fake, "sc-test-", policy, _ => ())
    val it = Item("RUN#x", "STAGE#s", Map("status" -> "OK"), 1)
    assertEquals(kv.put(Table.RunLedger, it, Condition.NotExists), Right(()))
    assertEquals(fake.requests.size, 2)

    /** First attempt fails (503) while a concurrent writer stores a different item. */
    val racing = new FakeDynamo():
      var first = true
      override def putItem(r: ddb.PutItemRequest): ddb.PutItemResponse =
        if first then
          first = false
          val theirs =
            DynamoKeyValueStore.encode(Table.RunLedger, it.copy(attrs = Map("status" -> "THEIRS")))
          items.update(("sc-test-run-ledger", it.pk, it.sk), theirs)
          throw ddb.DynamoDbException.builder().statusCode(503).build()
        super.putItem(r)
    val kv2 = DynamoKeyValueStore(racing, "sc-test-", policy, _ => ())
    assert(
      kv2
        .put(Table.RunLedger, it, Condition.NotExists)
        .left
        .exists(_.startsWith("ConditionalCheckFailed")),
      "a different stored item is a real conflict"
    )
    val fresh = FakeDynamo()
    val kv3 = DynamoKeyValueStore(fresh, "sc-test-", policy, _ => ())
    assertEquals(kv3.put(Table.RunLedger, it, Condition.NotExists), Right(()))
    assert(kv3.put(Table.RunLedger, it, Condition.NotExists).isLeft, "first-attempt CCF stays Left")

  test("DynamoDB: non-retryable errors are not retried"):
    val fake = new FakeDynamo():
      override def putItem(r: ddb.PutItemRequest): ddb.PutItemResponse =
        requests += r
        throw ddb.ResourceNotFoundException.builder().statusCode(400).build()
    val kv = DynamoKeyValueStore(fake, "sc-test-", policy, _ => ())
    assert(kv.put(Table.RunLedger, Item("p", "s", Map.empty, 1), Condition.NotExists).isLeft)
    assertEquals(fake.requests.size, 1)

  private val r1 = ResearcherId.derive("mention:a")
  private def vrec(i: Int) = VectorRecord(
    ChunkId.derive(r1.value, "v1", "profile", Some(i), "t").value,
    Vector(1f, i.toFloat),
    Map(
      "entityId" -> MetaValue.Str(r1.value),
      "entityType" -> MetaValue.Str("Researcher"),
      "runId" -> MetaValue.Str(run.value),
      "schemaVersion" -> MetaValue.Num(1),
      "yearStart" -> MetaValue.Num(2020),
      "s3Ref" -> MetaValue.Str(s"semantic-context/profiles/v1/$i.txt")
    )
  )

  /** S3 Vectors fake; `failCall(n)` decides whether call n (1-based) throws. */
  final class FakeVectors(failCall: Int => Option[RuntimeException] = _ => None)
      extends S3VectorsClient:
    val puts = mutable.ListBuffer.empty[sv.PutVectorsRequest]
    val queries = mutable.ListBuffer.empty[sv.QueryVectorsRequest]
    val stored = mutable.Map.empty[String, sv.PutInputVector]
    def serviceName(): String = "s3vectors"
    def close(): Unit = ()
    override def putVectors(r: sv.PutVectorsRequest): sv.PutVectorsResponse =
      puts += r
      failCall(puts.size).foreach(e => throw e)
      r.vectors.asScala.foreach(v => stored.update(v.key, v))
      sv.PutVectorsResponse.builder().build()
    val gets = mutable.ListBuffer.empty[sv.GetVectorsRequest]
    override def getVectors(r: sv.GetVectorsRequest): sv.GetVectorsResponse =
      gets += r
      sv.GetVectorsResponse
        .builder()
        .vectors(
          r.keys.asScala.toList
            .flatMap(stored.get)
            .map(v => sv.GetOutputVector.builder().key(v.key).metadata(v.metadata).build())
            .asJava
        )
        .build()
    override def queryVectors(r: sv.QueryVectorsRequest): sv.QueryVectorsResponse =
      queries += r
      sv.QueryVectorsResponse
        .builder()
        .vectors(
          sv.QueryOutputVector.builder().key("b").distance(0.5f).build(),
          sv.QueryOutputVector.builder().key("a").distance(0.1f).build()
        )
        .build()

  private def unavailable =
    sv.ServiceUnavailableException.builder().statusCode(503).build().asInstanceOf[RuntimeException]
  private def invalid =
    sv.ValidationException.builder().statusCode(400).build().asInstanceOf[RuntimeException]

  test("S3 Vectors: GetVectors reads typed metadata back (string lists included), 100 keys/call"):
    val fake = FakeVectors()
    val vs = S3VectorsStore(fake, "sc-test-vectors", 2, 100, policy, _ => ())
    val topic = TopicId.derive(None, "graphs").value
    val recs = (0 until 150).map(i =>
      val r = vrec(i)
      r.copy(metadata = r.metadata + ("topicIds" -> MetaValue.StrList(List(topic))))
    )
    assertEquals(vs.put(VectorIndex.ResearcherProfile, recs).rejected, Nil)
    val got = vs.getMetadata(VectorIndex.ResearcherProfile, recs.map(_.key).toList :+ "absent")
    assertEquals(got.map(_.size), Right(150))
    assertEquals(got.map(_(recs(3).key)), Right(recs(3).metadata))
    assertEquals(fake.gets.map(_.keys.size).toList, List(100, 51))
    assert(fake.gets.forall(g => g.returnMetadata && !g.returnData))
    assertEquals(fake.gets.head.indexName, "researcher-profile-v1")

  test("S3 Vectors: batches, transient retry, metadata as Document, rejected vectors kept"):
    val fake = FakeVectors(n => if n == 2 then Some(unavailable) else None)
    val vs = S3VectorsStore(fake, "sc-test-vectors", 2, 100, policy, _ => ())
    val recs = (0 until 250).map(vrec) :+ vrec(0) :+ VectorRecord("bad", Vector(1f, 0f), Map.empty)
    val res = vs.put(VectorIndex.ResearcherProfile, recs)
    assertEquals((res.written, res.batches), (250, 3))
    assertEquals(res.rejected.map(_.reasonCode), List("DUPLICATE_KEY", "INVALID_KEY"))
    assertEquals(fake.puts.map(_.vectors.size).toList, List(100, 100, 100, 50))
    val first = fake.puts.head
    assertEquals(
      (first.vectorBucketName, first.indexName),
      ("sc-test-vectors", "researcher-profile-v1")
    )
    val md0 = first.vectors.get(0).metadata.asMap
    assertEquals(md0.get("entityType").asString, "Researcher")
    assert(md0.get("yearStart").isNumber, "numeric metadata stored as a number")
    assertEquals(md0.get("yearStart").asNumber.intValue, 2020)
    assertEquals(fake.stored.size, 250)
    vs.put(VectorIndex.ResearcherProfile, recs)
    assertEquals(fake.stored.size, 250, "keyed upsert: reload is idempotent")

  test("S3 Vectors: non-retryable batch failure reports WRITE_FAILED per record, no retry"):
    val fake = FakeVectors(n => if n == 1 then Some(invalid) else None)
    val vs = S3VectorsStore(fake, "sc-test-vectors", 2, 2, policy, _ => ())
    val res = vs.put(VectorIndex.PaperAbstract, (0 until 3).map(vrec))
    assertEquals(fake.puts.size, 2)
    assertEquals(res.written, 1)
    assertEquals(res.rejected.map(_.reasonCode), List("WRITE_FAILED", "WRITE_FAILED"))
    assert(res.rejected.forall(_.detail.contains("ValidationException")))

  private def timeout408 =
    sv.RequestTimeoutException.builder().statusCode(408).build().asInstanceOf[RuntimeException]

  test("D1: S3 Vectors PutVectors 408 RequestTimeout is retried (keyed upsert) and written"):
    val fake = FakeVectors(n => if n == 1 then Some(timeout408) else None)
    val slept = sleeper
    val vs = S3VectorsStore(fake, "sc-test-vectors", 2, 100, policy, ms => slept += ms)
    val res = vs.put(VectorIndex.ResearcherProfile, (0 until 3).map(vrec))
    assertEquals((res.written, res.rejected), (3, Nil))
    assertEquals(fake.puts.size, 2)
    assertEquals(slept.toList, List(policy.delayMs(1)))
    assertEquals(fake.stored.size, 3)

  test("D1: DynamoDB conditional write is still single-attempt on 408"):
    val fake = new FakeDynamo():
      override def putItem(r: ddb.PutItemRequest): ddb.PutItemResponse =
        requests += r
        throw ddb.DynamoDbException.builder().statusCode(408).build()
    val kv = DynamoKeyValueStore(fake, "sc-test-", policy, _ => ())
    assert(kv.put(Table.RunLedger, Item("p", "s", Map.empty, 1), Condition.NotExists).isLeft)
    assertEquals(fake.requests.size, 1)
    assert(!AwsCall.retryable(ddb.DynamoDbException.builder().statusCode(408).build()))

  test("M5: S3 Vectors query clamps topK, builds typed $eq/$in/$gte/$lte/$and, ranks by distance"):
    val fake = FakeVectors()
    val vs = S3VectorsStore(fake, "sc-test-vectors", 2, 100, policy, _ => ())
    import VectorFilter.*
    val f = And(
      List(
        Eq("entityType", MetaValue.Str("Researcher")),
        In("source", List(MetaValue.Str("dblp"), MetaValue.Str("openalex"))),
        Gte("yearStart", 2015),
        Lte("yearEnd", 2020)
      )
    )
    val hits = vs.query(VectorIndex.ResearcherProfile, Vector(1f, 0f), 1000, Some(f))
    assertEquals(hits.map(_.map(_._1)), Right(List("a", "b")))
    val q = fake.queries.head
    assertEquals(q.topK.intValue, VectorBatching.MaxTopK)
    val and = q.filter.asMap.get("$and").asList.asScala.toList
    assertEquals(
      and.map(_.asMap.keySet.asScala.head),
      List("entityType", "source", "yearStart", "yearEnd")
    )
    assertEquals(and.head.asMap.get("entityType").asMap.get("$eq").asString, "Researcher")
    assertEquals(and(1).asMap.get("source").asMap.get("$in").asList.size, 2)
    val gte = and(2).asMap.get("yearStart").asMap.get("$gte")
    assert(gte.isNumber); assertEquals(gte.asNumber.intValue, 2015)
    assertEquals(and(3).asMap.get("yearEnd").asMap.get("$lte").asNumber.intValue, 2020)
    val bad = vs.query(VectorIndex.ResearcherProfile, Vector(1f, 0f), 5, Some(Gte("source", 1)))
    assert(bad.isLeft)
    assertEquals(fake.queries.size, 1, "invalid filter never reaches S3 Vectors")

  test("checkpointed vector load resumes from the last committed batch"):
    val kv = InMemoryKeyValueStore()
    val recs = (0 until 5).map(vrec)
    val failing = FakeVectors(n => if n >= 2 then Some(invalid) else None)
    val (r1, c1) = ResumableLoads.vectors(
      S3VectorsStore(failing, "sc-test-vectors", 2, 2, policy, _ => ()),
      kv,
      run,
      VectorIndex.ResearcherProfile,
      recs,
      2
    )
    assertEquals(c1, CheckpointReport(0, 1, Some(1), c1.error))
    assertEquals((r1.written, r1.rejected.map(_.reasonCode).distinct), (2, List("WRITE_FAILED")))
    val healthy = FakeVectors()
    val (r2, c2) = ResumableLoads.vectors(
      S3VectorsStore(healthy, "sc-test-vectors", 2, 2, policy, _ => ()),
      kv,
      run,
      VectorIndex.ResearcherProfile,
      recs,
      2
    )
    assertEquals(c2, CheckpointReport(1, 2, None, None))
    assertEquals(healthy.puts.map(_.vectors.size).toList, List(2, 1), "batch 0 not rewritten")
    assertEquals(r2.rejected, Nil)
    val changed = ResumableLoads
      .vectors(InMemoryVectorStore(2), kv, run, VectorIndex.ResearcherProfile, recs.drop(1), 2)
      ._2
    assertEquals(changed.failedAt, Some(0), "changed input under same run is refused")

  /** Neptune data API fake. */
  class FakeNeptune(statuses: Iterator[String]) extends NeptunedataClient:
    val starts = mutable.ListBuffer.empty[np.StartLoaderJobRequest]
    val queries = mutable.ListBuffer.empty[np.ExecuteOpenCypherQueryRequest]
    def serviceName(): String = "neptune-db"
    def close(): Unit = ()
    override def executeOpenCypherQuery(
        r: np.ExecuteOpenCypherQueryRequest
    ): np.ExecuteOpenCypherQueryResponse =
      queries += r
      val row = Document.fromMap(
        Map(
          "id" -> Document.fromString("researcher:sc:v1:b"),
          "supportingWorkIds" -> Document.fromList(
            List(Document.fromString("e1"), Document.fromString("e2")).asJava
          ),
          "n" -> Document.fromNumber(3)
        ).asJava
      )
      np.ExecuteOpenCypherQueryResponse
        .builder()
        .results(Document.fromList(List(row).asJava))
        .build()
    override def startLoaderJob(r: np.StartLoaderJobRequest): np.StartLoaderJobResponse =
      starts += r
      np.StartLoaderJobResponse
        .builder()
        .status("200 OK")
        .payload(Map("loadId" -> s"load-${starts.size}").asJava)
        .build()
    override def getLoaderJobStatus(
        r: np.GetLoaderJobStatusRequest
    ): np.GetLoaderJobStatusResponse =
      val st = Document.fromMap(Map("status" -> Document.fromString(statuses.next())).asJava)
      np.GetLoaderJobStatusResponse
        .builder()
        .status("200 OK")
        .payload(Document.fromMap(Map("overallStatus" -> st).asJava))
        .build()

  test("Neptune reader: read-only guard, JSON parameters, flattened rows"):
    val fake = FakeNeptune(Iterator.empty)
    val g = NeptuneGraphReader(fake, policy, _ => ())
    val q = CypherQueries.coauthorsOf(r1, TimeWindow(2019, 2021), "er-v1", Some(run), 500)
    val rows = g.query(q).toOption.get
    assertEquals(
      rows,
      List(Map("id" -> "researcher:sc:v1:b", "supportingWorkIds" -> "e1;e2", "n" -> "3"))
    )
    assertEquals(
      fake.queries.head.openCypherQuery,
      "USING QUERY:TIMEOUTMILLISECONDS 5000 " + q.text
    )
    val p = ujson.read(fake.queries.head.parameters)
    assertEquals((p("rid").str, p("limit").num), (r1.value, 100.0))
    assertEquals(
      (p("ws").num, p("we").num, p("pv").str, p("run").str),
      (2019.0, 2021.0, "er-v1", run.value)
    )
    assert(g.query(CypherQuery("MATCH (n) DETACH DELETE n", Map.empty)).isLeft)
    assert(g.query(CypherQuery("CREATE (n:X)", Map.empty)).isLeft)
    assertEquals(fake.queries.size, 1, "refused queries never reach Neptune")

  test("Neptune reader: read-only text outside the catalogue never reaches the client"):
    val fake = FakeNeptune(Iterator.empty)
    val g = NeptuneGraphReader(fake, policy, _ => ())
    val marker = "probe-marker-42"
    val offCatalogue = List(
      CypherQuery(s"MATCH (n) WHERE n.name = '$marker' RETURN n", Map.empty),
      CypherQuery("MATCH (n) RETURN count(n) AS c LIMIT 1", Map.empty),
      CypherQueries
        .coauthorsOf(r1, TimeWindow(2019, 2021), "er-v1", None, 5)
        .copy(text =
          CypherQueries.coauthorsOf(r1, TimeWindow(2019, 2021), "er-v1", None, 5).text +
            s" // $marker"
        )
    )
    offCatalogue.foreach { q =>
      assertEquals(NeptuneGraphReader.readOnly(q.text), Right(()), "these texts are read-only")
      assertEquals(g.query(q), Left(NeptuneGraphReader.NotInCatalogue))
    }
    assert(!NeptuneGraphReader.NotInCatalogue.contains(marker), "the text is never echoed")
    assertEquals(fake.queries.size, 0, "off-catalogue text never reaches Neptune")
    CypherTexts.catalogue.keys.foreach(t =>
      assertEquals(NeptuneGraphReader.inCatalogue(t), Right(()))
    )

  test("Neptune loader: queued jobs chained by dependency, bounded polling, failure statuses"):
    val ok = FakeNeptune(Iterator("LOAD_IN_QUEUE", "LOAD_IN_PROGRESS", "LOAD_COMPLETED"))
    val slept = sleeper
    val l = NeptuneBulkLoader(
      ok,
      "arn:aws:iam::000000000000:role/test",
      "us-east-1",
      5,
      10,
      policy,
      slept += _
    )
    val m = BulkLoadManifest(run, List("graph/n.csv"), List("graph/e.csv"))
    assertEquals(l.loadManifest(m, "sc-test-bucket"), Right(List("load-1", "load-2")))
    assertEquals(
      ok.starts.map(_.source).toList,
      List("s3://sc-test-bucket/graph/n.csv", "s3://sc-test-bucket/graph/e.csv")
    )
    assertEquals(ok.starts(1).dependencies.asScala.toList, List("load-1"))
    assert(
      ok.starts.forall(s => s.updateSingleCardinalityProperties && s.queueRequest && s.failOnError)
    )
    assertEquals(l.await("load-2"), Right(LoaderStatus.Completed))
    assertEquals(slept.toList, List(10L, 10L))
    val stuck = NeptuneBulkLoader(
      FakeNeptune(Iterator.continually("LOAD_IN_PROGRESS")),
      "arn",
      "us-east-1",
      3,
      0,
      policy,
      _ => ()
    )
    assert(stuck.await("x").left.exists(_.contains("after 3 polls")))
    val bad = NeptuneBulkLoader(
      FakeNeptune(Iterator("LOAD_FAILED")),
      "arn",
      "us-east-1",
      3,
      0,
      policy,
      _ => ()
    )
    assert(bad.await("x").left.exists(_.contains("LOAD_FAILED")))
    assert(l.start("https://not-s3/x").isLeft)
    val tooMany = BulkLoadManifest(run, List.fill(65)("graph/n.csv"), Nil)
    assert(l.loadManifest(tooMany, "b").isLeft)

  test("m2: startLoaderJob is not retried on 5xx (a lost response may mean a started job)"):
    val fake = new FakeNeptune(Iterator.empty):
      override def startLoaderJob(r: np.StartLoaderJobRequest): np.StartLoaderJobResponse =
        starts += r
        throw np.InternalFailureException.builder().statusCode(500).build()
    val l = NeptuneBulkLoader(fake, "arn", "us-east-1", 3, 0, policy, _ => ())
    assert(l.start("s3://b/k").isLeft)
    assertEquals(fake.starts.size, 1)
    val throttled = new FakeNeptune(Iterator.empty):
      var n = 0
      override def startLoaderJob(r: np.StartLoaderJobRequest): np.StartLoaderJobResponse =
        n += 1
        if n == 1 then throw np.TooManyRequestsException.builder().statusCode(429).build()
        super.startLoaderJob(r)
    assertEquals(
      NeptuneBulkLoader(throttled, "arn", "us-east-1", 3, 0, policy, _ => ()).start("s3://b/k"),
      Right("load-1")
    )

  test("nit: credential-chain failures are not retried"):
    val cred = software.amazon.awssdk.core.exception.SdkClientException
      .builder()
      .message("Unable to load credentials from any of the providers in the chain")
      .build()
    val net = software.amazon.awssdk.core.exception.SdkClientException
      .builder()
      .message("connect timed out")
      .build()
    assert(!AwsCall.retryable(cred))
    assert(AwsCall.retryable(net))
    var calls = 0
    val r = AwsCall.run(policy, _ => ()) { calls += 1; throw cred }
    assertEquals((r, calls), (Left("SdkClientException"), 1))

  test("checkpointed graph file load skips committed files on rerun"):
    val kv = InMemoryKeyValueStore()
    val calls = mutable.ListBuffer.empty[String]
    var failOn = "graph/e.csv"
    val loader = new BulkFileLoader:
      def loadAndAwait(u: String): Either[String, String] =
        calls += u; if u == failOn then Left("LOAD_FAILED") else Right("id")
    val files = List(GraphFile("graph/n.csv", "a" * 64), GraphFile("graph/e.csv", "b" * 64))
    assertEquals(ResumableLoads.graphFiles(loader, kv, run, "g", files).failedAt, Some(1))
    failOn = ""
    assertEquals(
      ResumableLoads.graphFiles(loader, kv, run, "g", files),
      CheckpointReport(1, 1, None, None)
    )
    assertEquals(calls.toList, List("graph/n.csv", "graph/e.csv", "graph/e.csv"))
    val changed = List(GraphFile("graph/n.csv", "c" * 64), files(1))
    val r = ResumableLoads.graphFiles(loader, kv, run, "g", changed)
    assertEquals(r.failedAt, Some(0), "m4: same file name, changed content halts")
    assertEquals(calls.size, 3, "changed file not loaded")

  private val wk = WorkId.fromSource("doi", "10.1/x").toOption.get
  private val r2 = ResearcherId.derive("mention:b")
  private val gNodes = List(
    GraphNodeRow(r1.value, NodeLabel.Researcher, Map("name" -> Prop.S("A"))),
    GraphNodeRow(wk.value, NodeLabel.Work, Map("year" -> Prop.L(2020)))
  )
  private val authoredEdge = GraphEdgeRow(
    GraphEdgeIds.of(EdgeLabel.AUTHORED, r1.value, wk.value),
    r1.value,
    wk.value,
    EdgeLabel.AUTHORED,
    Map("runId" -> Prop.S(run.value))
  )
  private val danglingEdge = GraphEdgeRow(
    GraphEdgeIds.of(EdgeLabel.AUTHORED, r2.value, wk.value),
    r2.value,
    wk.value,
    EdgeLabel.AUTHORED,
    Map.empty
  )

  test(
    "M4: NeptuneGraphLoader validates, rejects dangling, writes CSV to S3, loads nodes then edges"
  ):
    val objects = InMemoryObjectStore()
    val kv = InMemoryKeyValueStore()
    val calls = mutable.ListBuffer.empty[String]
    val loader = new BulkFileLoader:
      def loadAndAwait(u: String): Either[String, String] = { calls += u; Right("id") }
    val g = NeptuneGraphLoader(objects, "sc-test-bucket", loader, kv, run, "sample")
    val rej = g.upsert(gNodes, List(authoredEdge, danglingEdge))
    assertEquals(rej.map(r => (r.key, r.reasonCode)), List((danglingEdge.id, "DANGLING_ENDPOINT")))
    val keys = objects.list("graph/neptune-csv/v1/")
    assertEquals(keys.size, 2)
    assertEquals(calls.size, 2)
    assert(
      calls.head.contains("/sample-nodes-") && calls(1).contains("/sample-edges-"),
      calls.toString
    )
    assert(calls.forall(_.startsWith("s3://sc-test-bucket/graph/neptune-csv/v1/run=")))
    val edgeCsv = new String(objects.get(keys.find(_.contains("edges")).get).get._2, "UTF-8")
    assert(edgeCsv.contains(authoredEdge.id) && !edgeCsv.contains(danglingEdge.id))
    assertEquals(g.upsert(gNodes, List(authoredEdge, danglingEdge)), rej, "rerun is idempotent")
    assertEquals(calls.size, 2, "committed files are not reloaded")
    assertEquals(objects.list("graph/").size, 2)

  test("M4: NeptuneGraphLoader reports WRITE_FAILED for records of a file that failed to load"):
    val kv = InMemoryKeyValueStore()
    val failEdges = new BulkFileLoader:
      def loadAndAwait(u: String): Either[String, String] =
        if u.contains("-edges-") then Left("LOAD_FAILED") else Right("id")
    val g = NeptuneGraphLoader(InMemoryObjectStore(), "b", failEdges, kv, run, "fail")
    assertEquals(
      g.upsert(gNodes, List(authoredEdge)).map(r => (r.key, r.reasonCode)),
      List((authoredEdge.id, "WRITE_FAILED"))
    )
    val failAll = new BulkFileLoader:
      def loadAndAwait(u: String): Either[String, String] = Left("LOAD_FAILED")
    val g2 =
      NeptuneGraphLoader(InMemoryObjectStore(), "b", failAll, InMemoryKeyValueStore(), run, "x")
    assertEquals(
      g2.upsert(gNodes, List(authoredEdge)).map(_.reasonCode),
      List.fill(3)("WRITE_FAILED")
    )
