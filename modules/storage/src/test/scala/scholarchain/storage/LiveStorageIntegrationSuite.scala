package scholarchain.storage

import scholarchain.core.*
import scholarchain.storage.aws.*
import software.amazon.awssdk.services.dynamodb.model.{AttributeValue, DeleteItemRequest}
import software.amazon.awssdk.services.s3.model.DeleteObjectRequest
import software.amazon.awssdk.services.s3vectors.model.DeleteVectorsRequest

import scala.collection.mutable
import scala.jdk.CollectionConverters.*

/** Live adapter round-trips. Tagged `aws` (excluded from `sbt check`) and pending until Phase 14.
  *
  * Bounds, declared up front: at most [[MaxRecords]] records per service and [[MaxDurationSeconds]]
  * seconds per test. Runs only when `SCHOLARCHAIN_STORAGE_IT_PROFILE` names an AWS profile and
  * every target name starts with [[TestPrefix]] (a test-scoped stack, never a deployed
  * environment): `SCHOLARCHAIN_STORAGE_IT_REGION`, `_BUCKET`, `_TABLE_PREFIX`, `_VECTOR_BUCKET`,
  * `_VECTOR_DIMENSION`, `_NEPTUNE_ENDPOINT`. Every key it writes is under a fresh `it-<uuid>`
  * namespace; teardown deletes exactly the keys recorded in `created`, nothing else. Neptune is
  * read-only here.
  */
class LiveStorageIntegrationSuite extends munit.FunSuite:
  private val Aws = new munit.Tag("aws")
  val MaxRecords: Int = 10
  val MaxDurationSeconds: Int = 60
  val TestPrefix: String = "scholarchain-it-"
  override val munitTimeout = scala.concurrent.duration.Duration(MaxDurationSeconds, "s")

  private def env(k: String) = sys.env.get(s"SCHOLARCHAIN_STORAGE_IT_$k")
  private val ns = s"it-${java.util.UUID.randomUUID()}"
  private val createdObjects = mutable.ListBuffer.empty[(String, String)]
  private val createdItems = mutable.ListBuffer.empty[(String, String, String)]
  private val createdVectors = mutable.ListBuffer.empty[(String, String, String)]
  private var cleanup: List[(String, () => Unit)] = Nil

  override def afterAll(): Unit =
    val failures = LiveStorageIntegrationSuite.runCleanup(ns, cleanup)
    failures.foreach(println)

  test("live S3/DynamoDB/S3 Vectors round-trip and Neptune read".tag(Aws).pending("Phase 14")):
    assume(env("PROFILE").nonEmpty, "SCHOLARCHAIN_STORAGE_IT_PROFILE not set")
    val names = List("BUCKET", "TABLE_PREFIX", "VECTOR_BUCKET").map(k => k -> env(k).getOrElse(""))
    names.foreach((k, v) => assert(v.startsWith(TestPrefix), s"$k must start with $TestPrefix"))
    val n = names.toMap
    val (bucket, tablePrefix, vbucket) = (n("BUCKET"), n("TABLE_PREFIX"), n("VECTOR_BUCKET"))
    val region = env("REGION").getOrElse("us-east-1")
    val profile = env("PROFILE")
    val run = RunManifest(1, "it", ns, List(ns), 1L).runId

    val s3 = AwsClients.s3(region, profile)
    val ddb = AwsClients.dynamo(region, profile)
    val vec = AwsClients.s3Vectors(region, profile)
    // One step per recorded key, built lazily at teardown, so one failure never skips the rest.
    cleanup = List(
      "objects" -> (() =>
        LiveStorageIntegrationSuite
          .runCleanup(
            ns,
            createdObjects.toList.map((b, k) =>
              s"s3 $k" -> (() =>
                val _ = s3.deleteObject(DeleteObjectRequest.builder().bucket(b).key(k).build())
              )
            )
          )
          .foreach(println)
      ),
      "items" -> (() =>
        LiveStorageIntegrationSuite
          .runCleanup(
            ns,
            createdItems.toList.map((t, pk, sk) =>
              s"dynamodb $t $pk/$sk" -> (() =>
                val _ = ddb.deleteItem(
                  DeleteItemRequest
                    .builder()
                    .tableName(t)
                    .key(
                      Map("PK" -> AttributeValue.fromS(pk), "SK" -> AttributeValue.fromS(sk)).asJava
                    )
                    .build()
                )
              )
            )
          )
          .foreach(println)
      ),
      "vectors" -> (() =>
        LiveStorageIntegrationSuite
          .runCleanup(
            ns,
            createdVectors.toList.map((b, i, k) =>
              s"s3vectors $i $k" -> (() =>
                val _ = vec.deleteVectors(
                  DeleteVectorsRequest
                    .builder()
                    .vectorBucketName(b)
                    .indexName(i)
                    .keys(List(k).asJava)
                    .build()
                )
              )
            )
          )
          .foreach(println)
      ),
      "close" -> (() => { s3.close(); ddb.close(); vec.close() })
    )

    val objects = S3ObjectStore(s3, bucket)
    (0 until 3).foreach { i =>
      val bytes = s"record $i".getBytes("UTF-8")
      val key = s"logs/$ns/$i.txt"
      createdObjects += bucket -> key
      val meta = ObjectMeta(key, ContentHash.of(bytes), run, List(SourceRef("it", s"r$i")))
      assertEquals(objects.putIfAbsent(meta, bytes), Right(PutOutcome.Written))
      assertEquals(objects.putIfAbsent(meta, bytes), Right(PutOutcome.Unchanged))
      assertEquals(objects.get(key).map(_._1), Some(meta))
    }

    val kv = DynamoKeyValueStore(ddb, tablePrefix)
    val (pk, sk) = TableKeys.runStage(run, ns).toOption.get
    createdItems += ((kv.physicalName(Table.RunLedger), pk, sk))
    assertEquals(
      kv.put(Table.RunLedger, Item(pk, sk, Map("status" -> "IT"), 1), Condition.NotExists),
      Right(())
    )
    assert(kv.put(Table.RunLedger, Item(pk, sk, Map.empty, 1), Condition.NotExists).isLeft)
    assertEquals(kv.get(Table.RunLedger, pk, sk).map(_.version), Some(1L))

    val dim = env("VECTOR_DIMENSION").flatMap(_.toIntOption).getOrElse(4)
    val vs = S3VectorsStore(vec, vbucket, dim, batchSize = 2)
    val recs = (0 until 3).map { i =>
      VectorRecord(
        ChunkId.derive(ns, "v1", "it", Some(i), "t").value,
        Vector.tabulate(dim)(j => if j == i % dim then 1f else 0f),
        Map(
          "entityId" -> MetaValue.Str(ns),
          "entityType" -> MetaValue.Str("IT"),
          "runId" -> MetaValue.Str(run.value),
          "schemaVersion" -> MetaValue.Num(1),
          "s3Ref" -> MetaValue.Str(s"semantic-context/$ns/$i.txt")
        )
      )
    }
    recs.foreach(r => createdVectors += ((vbucket, VectorIndex.ResearcherProfile.indexName, r.key)))
    assert(createdObjects.size + createdItems.size + createdVectors.size <= MaxRecords)
    assertEquals(vs.put(VectorIndex.ResearcherProfile, recs).rejected, Nil)
    val hits = vs.query(
      VectorIndex.ResearcherProfile,
      recs.head.data,
      3,
      Some(VectorFilter.Eq("entityId", MetaValue.Str(ns)))
    )
    assert(hits.exists(_.map(_._1).contains(recs.head.key)), hits.toString)

    env("NEPTUNE_ENDPOINT").foreach { ep =>
      val np = AwsClients.neptune(region, profile, ep)
      try
        val r = NeptuneGraphReader(np).query(
          CypherQuery("MATCH (n) RETURN count(n) AS c LIMIT 1", Map.empty)
        )
        assert(r.isRight, r.toString)
      finally np.close()
    }

  test("m1: cleanup runs every step even when one fails, and failures name the namespace"):
    val done = mutable.ListBuffer.empty[String]
    val steps: List[(String, () => Unit)] = List(
      "s3 a" -> (() => { val _ = done += "a" }),
      "s3 b" -> (() => throw new IllegalStateException("secret-bearing message")),
      "s3 c" -> (() => { val _ = done += "c" })
    )
    val failures = LiveStorageIntegrationSuite.runCleanup("it-123", steps)
    assertEquals(done.toList, List("a", "c"))
    assertEquals(failures, List("cleanup ns=it-123 step=s3 b failed: IllegalStateException"))

object LiveStorageIntegrationSuite:
  /** Runs each step in its own `Try`; returns one line per failure with the namespace, the step,
    * and the exception class only (never the message).
    */
  def runCleanup(ns: String, steps: List[(String, () => Unit)]): List[String] =
    steps.flatMap((name, f) =>
      scala.util
        .Try(f())
        .failed
        .toOption
        .map(e => s"cleanup ns=$ns step=$name failed: ${e.getClass.getSimpleName}")
    )
