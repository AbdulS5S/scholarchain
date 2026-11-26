package scholarchain.tests.storage

import scholarchain.core.*
import scholarchain.services.ServiceFixtures
import scholarchain.storage.*
import scholarchain.storage.aws.*
import scholarchain.tests.services.Harness.Rt
import software.amazon.awssdk.core.exception.{ApiCallTimeoutException, SdkClientException}
import software.amazon.awssdk.services.dynamodb.DynamoDbClient
import software.amazon.awssdk.services.dynamodb.model as ddb
import software.amazon.awssdk.services.neptunedata.NeptunedataClient
import software.amazon.awssdk.services.neptunedata.model as np
import software.amazon.awssdk.services.s3vectors.S3VectorsClient
import software.amazon.awssdk.services.s3vectors.model as sv

import java.util.concurrent.atomic.AtomicInteger
import scala.collection.mutable
import scala.jdk.CollectionConverters.*

/** Phase 11: Neptune timeouts, DynamoDB conditional-write conflicts, S3 Vectors throttling and
  * transient failures, and duplicate vector keys, against hand-written SDK fakes. No network.
  */
class StorageFaultsSuite extends munit.FunSuite:
  private val run = RunManifest(1, "p11", "cfg", List("snap-p11"), 11L).runId
  private val policy = RetryPolicy(3, 1, 4)
  private val r1 = ResearcherId.derive("mention:p11-storage")
  private val window = TimeWindow(2019, 2021)

  // ------------------------------------------------------------------ Neptune timeout

  final class TimingOutNeptune(err: () => RuntimeException) extends NeptunedataClient:
    val calls = new AtomicInteger(0)
    def serviceName(): String = "neptune-db"
    def close(): Unit = ()
    override def executeOpenCypherQuery(
        r: np.ExecuteOpenCypherQueryRequest
    ): np.ExecuteOpenCypherQueryResponse =
      val _ = calls.incrementAndGet()
      throw err()

  private def timeLimit: RuntimeException =
    np.TimeLimitExceededException
      .builder()
      .statusCode(500)
      .message("ZZSERVER query text leaked here")
      .build()
      .asInstanceOf[RuntimeException]

  test("Neptune server-side TimeLimitExceeded: bounded retries, Left, no server message") {
    val fake = TimingOutNeptune(() => timeLimit)
    val g = NeptuneGraphReader(fake, policy, _ => ())
    val q = CypherQueries.coauthorsOf(r1, window, "er-v1", Some(run), 50)
    val res = g.query(q)
    assert(res.isLeft)
    assertEquals(fake.calls.get(), 3, "maxAttempts bounds the retries")
    assert(!res.left.toOption.get.contains("ZZSERVER"), res.toString)
  }

  test("Neptune client-side API call timeout is a bounded Left, never an exception") {
    val fake = TimingOutNeptune(() => ApiCallTimeoutException.builder().message("t").build())
    val g = NeptuneGraphReader(fake, policy, _ => ())
    val res = g.query(CypherQueries.coauthorsOf(r1, window, "er-v1", Some(run), 50))
    assert(res.isLeft)
    assert(fake.calls.get() >= 1 && fake.calls.get() <= 3, fake.calls.get().toString)
  }

  test("Neptune timeout through the API is a typed 5xx with no downstream message") {
    val fake = TimingOutNeptune(() => timeLimit)
    val rt = Rt(
      reader = NeptuneGraphReader(fake, RetryPolicy(2, 0, 0), _ => ()),
      overrides = Seq("services.downstream.maxAttempts" -> "2")
    )
    val r = rt.post(ServiceFixtures.queryBody())
    assert(r.status == 502 || r.status == 504, r.body)
    assert(!r.body.contains("ZZSERVER") && !r.body.contains("TimeLimitExceeded"), r.body)
    assert(fake.calls.get() <= 2 * 2 * 8, s"unbounded calls: ${fake.calls.get()}")
  }

  // ------------------------------------------------------------------ DynamoDB conflict

  final class ConflictDynamo(stored: Option[Map[String, ddb.AttributeValue]])
      extends DynamoDbClient:
    val puts = new AtomicInteger(0)
    def serviceName(): String = "dynamodb"
    def close(): Unit = ()
    override def putItem(r: ddb.PutItemRequest): ddb.PutItemResponse =
      val _ = puts.incrementAndGet()
      throw ddb.ConditionalCheckFailedException.builder().statusCode(400).build()
    override def getItem(r: ddb.GetItemRequest): ddb.GetItemResponse =
      val b = ddb.GetItemResponse.builder()
      stored.foreach(s => b.item(s.asJava))
      b.build()

  test("DynamoDB conditional-write conflict: Left on first attempt, never retried") {
    val fake = ConflictDynamo(None)
    val kv = DynamoKeyValueStore(fake, "sc-p11-", policy, _ => ())
    val res =
      kv.put(Table.RunLedger, Item("RUN#a", "STAGE#s", Map("s" -> "x"), 1), Condition.NotExists)
    assert(res.left.exists(_.startsWith("ConditionalCheckFailed")), res.toString)
    assertEquals(fake.puts.get(), 1)
  }

  test("audit sink over a conflicting DynamoDB item never overwrites and reports Left") {
    val mine = AuditRecord("q-1", 1, "collab-audit.v3", """{"a":1}""")
    val theirs = DynamoKeyValueStore.encode(
      Table.QuerySession,
      Item(
        "SESSION#q-1",
        "AUDIT#000001",
        Map(
          "kind" -> "audit",
          "schemaVersion" -> "collab-audit.v3",
          "payload" -> """{"a":2}""",
          "payloadSha256" -> ContentHash.of("""{"a":2}""".getBytes("UTF-8"))
        ),
        1
      )
    )
    val fake = ConflictDynamo(Some(theirs))
    val sink = KeyValueAuditSink(DynamoKeyValueStore(fake, "sc-p11-", policy, _ => ()))
    val res = sink.put(mine)
    assert(res.isLeft, res.toString)
    assertEquals(fake.puts.get(), 1)
    val same = ConflictDynamo(
      Some(
        DynamoKeyValueStore
          .encode(
            Table.QuerySession,
            Item(
              "SESSION#q-1",
              "AUDIT#000001",
              Map(
                "kind" -> "audit",
                "schemaVersion" -> "collab-audit.v3",
                "payload" -> """{"a":1}""",
                "payloadSha256" -> ContentHash.of("""{"a":1}""".getBytes("UTF-8"))
              ),
              1
            )
          )
      )
    )
    assertEquals(
      KeyValueAuditSink(DynamoKeyValueStore(same, "sc-p11-", policy, _ => ())).put(mine),
      Right(AuditOutcome.AlreadyRecorded),
      "an identical replay is AlreadyRecorded"
    )
  }

  test("two runtimes sharing one audit table: a colliding session id withholds the answer") {
    val kv = new InMemoryKeyValueStore
    val first = Rt(kv = kv).post(ServiceFixtures.queryBody())
    assertEquals(first.status, 200, first.body)
    val q1 = ujson.read(first.body)("queryId").str
    val (pk, sk) = TableKeys.audit(q1, 1).toOption.get
    val before = kv.get(Table.QuerySession, pk, sk).get
    val second = Rt(kv = kv).post(ServiceFixtures.queryBody("List the coauthors of \"Bob Fold\""))
    val b = ujson.read(second.body)
    if second.status == 200 then
      assertEquals(b("provenance")("audit")("outcome").str, "NOT_WRITTEN", second.body)
      assertEquals(b("claims").arr.size, 0, "an unauditable answer is withheld")
    else
      assertEquals(second.status, 502, second.body)
      assertEquals(b("error")("code").str, "downstream_failure")
      assertEquals(b("error")("details")("downstreams").arr.map(_.str).toList, List("audit"))
      assertEquals(b("error")("details")("queryId").str, q1, "sequential ids collide")
    assert(!second.body.contains("Bob"), "no unaudited answer content is served")
    assertEquals(kv.get(Table.QuerySession, pk, sk).get, before, "existing audit not overwritten")
  }

  // ------------------------------------------------------------------ S3 Vectors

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

  final class FlakyVectors(fail: Int => Option[RuntimeException]) extends S3VectorsClient:
    val puts = new AtomicInteger(0)
    val queries = new AtomicInteger(0)
    val stored = mutable.Map.empty[String, sv.PutInputVector]
    def serviceName(): String = "s3vectors"
    def close(): Unit = ()
    override def putVectors(r: sv.PutVectorsRequest): sv.PutVectorsResponse =
      val n = puts.incrementAndGet()
      fail(n).foreach(e => throw e)
      r.vectors.asScala.foreach(v => stored.update(v.key, v))
      sv.PutVectorsResponse.builder().build()
    override def queryVectors(r: sv.QueryVectorsRequest): sv.QueryVectorsResponse =
      val n = queries.incrementAndGet()
      fail(n).foreach(e => throw e)
      sv.QueryVectorsResponse.builder().vectors(List.empty[sv.QueryOutputVector].asJava).build()

  private def tooMany: RuntimeException =
    sv.TooManyRequestsException.builder().statusCode(429).build().asInstanceOf[RuntimeException]
  private def reqTimeout: RuntimeException =
    sv.RequestTimeoutException.builder().statusCode(408).build().asInstanceOf[RuntimeException]

  test("S3 Vectors throttling (429) is retried with backoff and every vector is written once") {
    val fake = FlakyVectors(n => if n <= 2 then Some(tooMany) else None)
    val slept = mutable.ListBuffer.empty[Long]
    val vs = S3VectorsStore(fake, "sc-p11-vectors", 2, 100, policy, ms => slept += ms)
    val res = vs.put(VectorIndex.ResearcherProfile, (0 until 5).map(vrec))
    assertEquals((res.written, res.rejected), (5, Nil))
    assertEquals(fake.puts.get(), 3)
    assertEquals(slept.toList, List(policy.delayMs(1), policy.delayMs(2)))
    assertEquals(fake.stored.size, 5)
  }

  test("S3 Vectors persistent throttling: bounded attempts, every record WRITE_FAILED, kept") {
    val fake = FlakyVectors(_ => Some(tooMany))
    val vs = S3VectorsStore(fake, "sc-p11-vectors", 2, 2, policy, _ => ())
    val res = vs.put(VectorIndex.ResearcherProfile, (0 until 3).map(vrec))
    assertEquals(res.written, 0)
    assertEquals(res.rejected.map(_.key).sorted, (0 until 3).map(vrec(_).key).toList.sorted)
    assert(res.rejected.forall(_.reasonCode == "WRITE_FAILED"), res.rejected.toString)
    assert(fake.puts.get() <= 2 * 3, fake.puts.get().toString)
  }

  test("S3 Vectors RequestTimeout (408) on an idempotent keyed put is retried as transient") {
    val fake = FlakyVectors(n => if n == 1 then Some(reqTimeout) else None)
    val vs = S3VectorsStore(fake, "sc-p11-vectors", 2, 100, policy, _ => ())
    val res = vs.put(VectorIndex.ResearcherProfile, (0 until 3).map(vrec))
    assertEquals((res.written, res.rejected), (3, Nil), s"puts=${fake.puts.get()}")
  }

  test("S3 Vectors query under throttling and client errors is a bounded Left") {
    val fake = FlakyVectors(_ => Some(tooMany))
    val vs = S3VectorsStore(fake, "sc-p11-vectors", 2, 100, policy, _ => ())
    assert(vs.query(VectorIndex.ResearcherProfile, Vector(1f, 0f), 5, None).isLeft)
    assertEquals(fake.queries.get(), 3)
    val broken = FlakyVectors(_ => Some(SdkClientException.builder().message("io").build()))
    val vs2 = S3VectorsStore(broken, "sc-p11-vectors", 2, 100, policy, _ => ())
    assert(vs2.query(VectorIndex.ResearcherProfile, Vector(1f, 0f), 5, None).isLeft)
  }

  // ------------------------------------------------------------------ duplicate vector keys

  test("duplicate vector keys in one load: first wins, later copies rejected DUPLICATE_KEY") {
    val a = vrec(1)
    val b = vrec(1).copy(data = Vector(9f, 9f))
    val fake = FlakyVectors(_ => None)
    val vs = S3VectorsStore(fake, "sc-p11-vectors", 2, 100, policy, _ => ())
    val res = vs.put(VectorIndex.ResearcherProfile, List(a, b, a))
    assertEquals(res.written, 1)
    assertEquals(res.rejected.map(_.reasonCode), List("DUPLICATE_KEY", "DUPLICATE_KEY"))
    assertEquals(fake.stored(a.key).data.float32.asScala.map(_.floatValue).toList, List(1f, 1f))
    val mem = InMemoryVectorStore(2)
    val r2 = mem.put(VectorIndex.ResearcherProfile, List(b, a))
    assertEquals((r2.written, r2.rejected.map(_.reasonCode)), (1, List("DUPLICATE_KEY")))
    assertEquals(mem.record(VectorIndex.ResearcherProfile, a.key).map(_.data), Some(b.data))
  }

  test("replayed vector load is idempotent: same keys, same count, no duplicates") {
    val mem = InMemoryVectorStore(2)
    val recs = (0 until 7).map(vrec)
    mem.put(VectorIndex.ResearcherProfile, recs)
    mem.put(VectorIndex.ResearcherProfile, recs.reverse)
    assertEquals(mem.count(VectorIndex.ResearcherProfile), 7)
  }
