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
        // Catalogue template only (the adapter refuses any other text); the it-<uuid> name
        // matches no Researcher, so this is a bounded read returning no rows.
        val r = NeptuneGraphReader(np).run(GraphQueryTemplate.ResearcherCandidatesByName(ns, 1))
        assertEquals(r, Right(Nil))
      finally np.close()
    }

  /** Bounded live ingestion harness (Phase 8, pending until Phase 14). Bounds, declared up front:
    * at most [[MaxIngestVectors]] vectors (`SCHOLARCHAIN_STORAGE_IT_INGEST_COUNT`, default and
    * maximum 10,000) and [[MaxIngestSeconds]] seconds wall clock, asserted. Same test-scoped
    * targets and `it-<uuid>` namespace rules as above. The embedder is a deterministic hash
    * embedder (no model call); Phase 14 substitutes the rag embedder. Teardown deletes exactly the
    * recorded vector keys, registry and ledger items, and object keys under this run's prefixes.
    */
  val MaxIngestVectors: Int = 10000
  val MaxIngestSeconds: Long = 900

  test("live bounded embedding ingestion (>= 10,000 vectors)".tag(Aws).pending("Phase 14")):
    assume(env("PROFILE").nonEmpty, "SCHOLARCHAIN_STORAGE_IT_PROFILE not set")
    val names = List("BUCKET", "TABLE_PREFIX", "VECTOR_BUCKET").map(k => k -> env(k).getOrElse(""))
    names.foreach((k, v) => assert(v.startsWith(TestPrefix), s"$k must start with $TestPrefix"))
    val n = names.toMap
    val (bucket, tablePrefix, vbucket) = (n("BUCKET"), n("TABLE_PREFIX"), n("VECTOR_BUCKET"))
    val count = env("INGEST_COUNT").flatMap(_.toIntOption).getOrElse(MaxIngestVectors)
    assert(count >= 1 && count <= MaxIngestVectors, s"INGEST_COUNT must be 1..$MaxIngestVectors")
    val region = env("REGION").getOrElse("us-east-1")
    val profile = env("PROFILE")
    val dim = env("VECTOR_DIMENSION").flatMap(_.toIntOption).getOrElse(4)
    val run = RunManifest(1, "it-ingest", ns, List(ns), 1L).runId
    val index = VectorIndex.ResearcherProfile
    val s3 = AwsClients.s3(region, profile)
    val ddb = AwsClients.dynamo(region, profile)
    val vec = AwsClients.s3Vectors(region, profile)
    val objects = S3ObjectStore(s3, bucket)
    val kv = DynamoKeyValueStore(ddb, tablePrefix)
    val vs = S3VectorsStore(vec, vbucket, dim)
    val itModel = EmbeddingModelRef("it-hash-embedder", "v1", dim)
    val embedder = new Embedder:
      def model: EmbeddingModelRef = itModel
      def embed(ts: List[String]) = Right(ts.map { t =>
        val h = ContentHash.digest(t.getBytes("UTF-8"))
        Vector.tabulate(dim)(i => (h(i % h.length) & 0xff).toFloat / 255f + 0.01f)
      })
    val rid = ResearcherId.derive(s"mention:$ns")
    val docs = (0 until count).map { i =>
      val text = s"$ns researcher profile $i"
      SemanticDocument(
        ChunkId.derive(ns, "v1", "researcher_profile", Some(i), text).value,
        index,
        "researcher_profile",
        text,
        List(SourceRef("it", s"$ns-$i")),
        rid.value,
        "Researcher",
        Some(rid),
        None,
        Some(TimeWindow(2020, 2021)),
        Nil,
        Nil,
        "it",
        run
      )
    }
    def del(steps: List[(String, () => Unit)]) =
      LiveStorageIntegrationSuite.runCleanup(ns, steps).foreach(println)
    cleanup = cleanup ++ List(
      "ingest-vectors" -> (() =>
        del(
          docs
            .map(_.key)
            .grouped(500)
            .toList
            .zipWithIndex
            .map((ks, i) =>
              s"s3vectors chunk $i" -> (() =>
                val _ = vec.deleteVectors(
                  DeleteVectorsRequest
                    .builder()
                    .vectorBucketName(vbucket)
                    .indexName(index.indexName)
                    .keys(ks.asJava)
                    .build()
                )
              )
            )
        )
      ),
      "ingest-items" -> (() =>
        val reg = docs.toList
          .flatMap(d => TableKeys.vectorKey(d.key, index).toOption)
          .map(Table.ArtifactRegistry -> _)
        val led = (0 until (count + 99) / 100).toList
          .flatMap(i => TableKeys.batch(run, s"embed-${index.indexName}", i).toOption)
          .map(Table.RunLedger -> _)
        del(
          (reg ++ led).map { case (t, (pk, sk)) =>
            s"dynamodb ${t.tableName} $pk/$sk" -> (() =>
              val _ = ddb.deleteItem(
                DeleteItemRequest
                  .builder()
                  .tableName(kv.physicalName(t))
                  .key(
                    Map("PK" -> AttributeValue.fromS(pk), "SK" -> AttributeValue.fromS(sk)).asJava
                  )
                  .build()
              )
            )
          }
        )
      ),
      "ingest-objects" -> (() =>
        val texts = docs.toList.map(d =>
          EmbeddingMetadata.textRef(index, ContentHash.of(d.text.getBytes("UTF-8")))
        )
        val reports = objects.list(EmbeddingMetadata.reportPrefix(index, run))
        del(
          (texts ++ reports).map(k =>
            s"s3 $k" -> (() =>
              val _ = s3.deleteObject(DeleteObjectRequest.builder().bucket(bucket).key(k).build())
            )
          )
        )
      ),
      "ingest-close" -> (() => { s3.close(); ddb.close(); vec.close() })
    )
    val t0 = System.nanoTime()
    val r = EmbeddingIngestor(objects, kv, vs).ingest(index, run, docs, embedder)
    val secs = (System.nanoTime() - t0) / 1e9
    assert(secs <= MaxIngestSeconds.toDouble, s"$secs s > $MaxIngestSeconds s")
    val rep = r.toOption.get
    assertEquals((rep.written, rep.rejected, rep.failedAt), (count, Nil, None))
    println(
      f"live-ingest vectors=$count batches=${rep.batches} retries=${rep.retries} " +
        f"seconds=$secs%.3f vectorsPerSecond=${count / secs}%.1f model=${itModel.render}"
    )
    val sample = docs.take(5).toList
    val latencies = sample.map { d =>
      val q0 = System.nanoTime()
      val hits = vs.query(index, embedder.embed(List(d.text)).toOption.get.head, 5, None)
      val ms = (System.nanoTime() - q0) / 1e6
      assert(hits.exists(_.headOption.map(_._1).contains(d.key)), hits.toString)
      ms
    }
    println(s"live-ingest query-latency-ms=${latencies.map(m => f"$m%.1f").mkString(",")}")
    val fetched = SemanticText.fetchAll(vs, objects, index, sample.map(_.key))
    assertEquals(fetched.map(_.map(_._2)), Right(sample.map(d => Right(d.text))))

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
