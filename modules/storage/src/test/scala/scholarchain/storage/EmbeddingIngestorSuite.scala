package scholarchain.storage

import scholarchain.core.*
import scholarchain.storage.aws.S3VectorsStore

/** Phase 8 embedding ingestion contract tests: in-memory fakes only, deterministic. */
class EmbeddingIngestorSuite extends munit.FunSuite:
  private val Dim = 4
  private val run1 = RunManifest(1, "p8", "cfg", List("snap-a"), 7L).runId
  private val run2 = RunManifest(1, "p8", "cfg", List("snap-b"), 7L).runId
  private val r1 = ResearcherId.derive("mention:a")
  private val topic = TopicId.derive(None, "graphs")
  private val inst = InstitutionId.derive(None, "U")
  private val idx = VectorIndex.ResearcherProfile
  private val m1 = EmbeddingModelRef("amazon.titan-embed-text-v2:0", "v1", Dim)
  private val m2 = m1.copy(version = "v2")
  private val noRetry = RetryPolicy(1, 0, 0)

  /** Deterministic embedder: vector derived from the text's SHA-256. */
  final class FakeEmbedder(val model: EmbeddingModelRef, nan: Set[String] = Set.empty)
      extends Embedder:
    var calls = 0
    var texts = 0
    def embed(ts: List[String]): Either[String, List[Vector[Float]]] =
      calls += 1; texts += ts.size
      Right(ts.map { t =>
        if nan(t) then Vector.fill(model.dimension)(Float.NaN)
        else
          val h = ContentHash.digest(t.getBytes("UTF-8"))
          Vector.tabulate(model.dimension)(i => (h(i) & 0xff).toFloat / 255f + 0.01f)
      })

  /** Writer that fails while `failing(batchFirstKey)` holds. */
  final class FlakyWriter(val inner: InMemoryVectorStore, var failing: String => Boolean)
      extends VectorBatchWriter:
    var calls = 0
    def dimension: Int = inner.dimension
    def putBatch(index: VectorIndex, b: List[VectorRecord]): Either[String, Unit] =
      calls += 1
      if failing(b.head.key) then Left("ServiceUnavailable 503") else inner.putBatch(index, b)

  private def doc(i: Int, text: String, run: RunId = run1, key: Option[String] = None) =
    SemanticDocument(
      key = key.getOrElse(ChunkId.derive(s"e$i", "v1", "researcher_profile", None, text).value),
      index = idx,
      docType = "researcher_profile",
      text = text,
      sourceRefs = List(SourceRef("dblp", s"rec$i")),
      entityId = r1.value,
      entityType = "Researcher",
      researcherId = Some(r1),
      communityId = None,
      timeWindow = Some(TimeWindow(2019, 2021)),
      topicIds = List(topic),
      institutionIds = List(inst),
      sourceDatasetId = "dblp",
      runId = run
    )
  private def docs(n: Int, run: RunId = run1) =
    (0 until n).map(i => doc(i, s"profile text $i", run))

  private final case class Env(
      objects: InMemoryObjectStore = InMemoryObjectStore(),
      kv: InMemoryKeyValueStore = InMemoryKeyValueStore(),
      vs: InMemoryVectorStore = InMemoryVectorStore(Dim)
  ):
    def ingestor(
        cfg: EmbeddingQueueConfig = EmbeddingQueueConfig(batchSize = 2),
        w: VectorBatchWriter = vs,
        retry: RetryPolicy = noRetry
    ) = EmbeddingIngestor(objects, kv, w, cfg, retry, _ => (), () => 0L)
    def ledger(run: RunId, n: Int): Option[Item] =
      val (pk, sk) = TableKeys.batch(run, s"embed-${idx.indexName}", n).toOption.get
      kv.get(Table.RunLedger, pk, sk)
    def binding(key: String) = VectorKeyRegistry.get(kv, idx, key).toOption.flatten

  test("ingest writes text, metadata, registry, manifest; unchanged text is skipped"):
    val e = Env()
    val emb = FakeEmbedder(m1)
    val r = e.ingestor().ingest(idx, run1, docs(5), emb).toOption.get
    assertEquals(
      (r.items, r.batches, r.batchesCommitted, r.written, r.textObjectsWritten),
      (5, 3, 3, 5, 5)
    )
    assertEquals((r.rejected, r.failedAt, r.retries, r.modelVersion), (Nil, None, 0, m1.render))
    assertEquals(e.vs.count(idx), 5)
    assert(e.objects.get(r.manifestKey).isDefined)
    assertEquals(
      r.manifestKey,
      s"reports/semantic-context/researcher-profile-v1/run=${ObjectKeys.runHash(run1)}/manifest.json"
    )
    val d0 = docs(1).head
    assertEquals(
      e.binding(d0.key).map(b => (b.status, b.modelVersion)),
      Some(("ACTIVE", m1.render))
    )
    // A later run with identical text and model: nothing embedded or written.
    val r2 = e.ingestor().ingest(idx, run2, docs(5, run2), emb).toOption.get
    assertEquals((r2.skippedUnchanged, r2.written, r2.textObjectsWritten), (5, 0, 0))
    assertEquals(emb.calls, 3, "no embed call for unchanged batches")
    // Same run rerun: every batch resumes from its committed checkpoint.
    val r3 = e.ingestor().ingest(idx, run1, docs(5), emb).toOption.get
    assertEquals((r3.batchesResumed, r3.batchesCommitted, r3.written), (3, 0, 0))

  test("a key can never silently point to different text (across calls and within input)"):
    val e = Env()
    val emb = FakeEmbedder(m1)
    val d = doc(0, "original")
    e.ingestor().ingest(idx, run1, List(d), emb)
    val before = e.vs.record(idx, d.key).get
    val rebind = doc(0, "different text", run2, key = Some(d.key))
    val r = e.ingestor().ingest(idx, run2, List(rebind), emb).toOption.get
    assertEquals(r.rejected.map(_.reasonCode), List("KEY_REBIND"))
    assertEquals(r.written, 0)
    assertEquals(e.vs.record(idx, d.key), Some(before))
    assertEquals(
      e.binding(d.key).map(_.textSha256),
      Some(ContentHash.of("original".getBytes("UTF-8")))
    )
    // Model bump does not license a rebind either.
    val run3 = RunManifest(1, "p8", "cfg", List("snap-c"), 7L).runId
    val r2 = e.ingestor().ingest(idx, run3, List(rebind.copy(runId = run3)), FakeEmbedder(m2))
    assertEquals(r2.map(_.rejected.map(_.reasonCode)), Right(List("KEY_REBIND")))
    assertEquals(e.vs.record(idx, d.key), Some(before))
    // Within one input: same text is DUPLICATE_KEY, different text is KEY_REBIND; first wins.
    val e2 = Env()
    val a = doc(1, "a")
    val in = List(a, a, a.copy(text = "b"))
    val r3 = e2.ingestor().ingest(idx, run1, in, emb).toOption.get
    assertEquals(r3.rejected.map(_.reasonCode), List("DUPLICATE_KEY", "KEY_REBIND"))
    assertEquals((r3.duplicates, r3.written), (2, 1))

  test("a new model version re-embeds unchanged text and records the version"):
    val e = Env()
    e.ingestor().ingest(idx, run1, docs(3), FakeEmbedder(m1))
    val emb2 = FakeEmbedder(m2)
    val r = e.ingestor().ingest(idx, run2, docs(3, run2), emb2).toOption.get
    assertEquals(
      (r.reembedded, r.written, r.skippedUnchanged, r.modelVersion),
      (3, 3, 0, m2.render)
    )
    assertEquals(emb2.texts, 3)
    val k = docs(1).head.key
    assertEquals(
      e.vs.record(idx, k).map(_.metadata("modelVersion")),
      Some(MetaValue.Str(m2.render))
    )
    val b = e.binding(k).get
    assertEquals((b.modelVersion, b.status), (m2.render, "ACTIVE"))
    assertEquals(b.item.attrs.get("previousModelVersion"), Some(m1.render))
    assert(
      e.ingestor().ingest(idx, run2, docs(3, run2), FakeEmbedder(m2.copy(dimension = 8))).isLeft
    )

  test("batch failure: retries counted in RunLedger, FAILED row, resume on the next call"):
    val e = Env()
    val ds = docs(4)
    val second = ds.sortBy(_.key).drop(2).head.key
    val w = FlakyWriter(e.vs, _ == second)
    val ing = e.ingestor(w = w, retry = RetryPolicy(2, 0, 0))
    val r = ing.ingest(idx, run1, ds, FakeEmbedder(m1)).toOption.get
    assertEquals((r.batchesCommitted, r.failedAt, r.retries, r.pendingBatches), (1, Some(1), 1, 1))
    assert(r.error.exists(_.contains("ServiceUnavailable")), r.error.toString)
    val row = e.ledger(run1, 1).get
    assertEquals(row.attrs.get("status"), Some("FAILED"))
    assertEquals(row.attrs.get("attempts"), Some("2"))
    assert(row.attrs.get("lastError").exists(_.contains("503")))
    assertEquals(e.ledger(run1, 0).flatMap(_.attrs.get("status")), Some("COMMITTED"))
    // Claims stay PENDING with the same hash, so the retry proceeds; nothing is rebound.
    assertEquals(e.binding(second).map(_.status), Some("PENDING"))
    // Transient: fails once more, then succeeds within the same call.
    var left = 1
    w.failing = k => k == second && { left -= 1; left >= 0 }
    val r2 = ing.ingest(idx, run1, ds, FakeEmbedder(m1)).toOption.get
    assertEquals((r2.batchesResumed, r2.batchesCommitted, r2.failedAt, r2.retries), (1, 1, None, 1))
    val row2 = e.ledger(run1, 1).get
    assertEquals(row2.attrs.get("status"), Some("COMMITTED"))
    assertEquals(row2.attrs.get("attempts"), Some("4"))
    assertEquals(row2.version, 2L)
    assertEquals(e.vs.count(idx), 4)
    assertEquals(e.binding(second).map(_.status), Some("ACTIVE"))

  test("metadata schema: compact keys, typed round trip through the S3 Vectors Document"):
    val d = doc(0, "hello")
    val sha = ContentHash.of("hello".getBytes("UTF-8"))
    val md = EmbeddingMetadata.build(d, sha, m1)
    assertEquals(
      md.keySet,
      Set(
        "entityId",
        "entityType",
        "runId",
        "schemaVersion",
        "documentType",
        "source",
        "modelVersion",
        "s3Ref",
        "textSha256",
        "vectorKey",
        "sourceRefs",
        "researcherId",
        "yearStart",
        "yearEnd",
        "topicIds",
        "institutionIds"
      )
    )
    assertEquals(
      md("s3Ref"),
      MetaValue.Str(s"semantic-context/researcher-profile-v1/v1/text/$sha.txt")
    )
    assertEquals(md("topicIds"), MetaValue.StrList(List(topic.value)))
    val rec = VectorRecord(d.key, Vector(1f, 0f, 0f, 0f), md)
    assertEquals(VectorMetadata.validate(rec, Dim), Right(rec))
    val back = S3VectorsStore.fromDocument(S3VectorsStore.toInput(rec).metadata)
    assertEquals(back, Right(md))
    // Non-filterable keys do not count toward the 2 KB filterable budget.
    val bigRefs = md + ("sourceRefs" -> MetaValue.Str("x" * 4000))
    assert(VectorMetadata.validate(rec.copy(metadata = bigRefs), Dim).isRight)
    val bigFilterable = md + ("topicIds" -> MetaValue.StrList(List.fill(60)(topic.value)))
    assertEquals(
      VectorMetadata.validate(rec.copy(metadata = bigFilterable), Dim).left.map(_.reasonCode),
      Left("METADATA_TOO_LARGE")
    )
    assertEquals(
      VectorMetadata
        .validate(rec.copy(metadata = md + ("vectorKey" -> MetaValue.Str("other"))), Dim)
        .left
        .map(_.reasonCode),
      Left("MALFORMED_METADATA")
    )
    // List filters match any element; non-filterable keys are refused in filters.
    import VectorFilter.*
    assert(matches(Eq("topicIds", MetaValue.Str(topic.value)), md))
    assert(!matches(Eq("topicIds", MetaValue.Str("topic:x:y")), md))
    assert(validate(Eq("textSha256", MetaValue.Str(sha))).isLeft)
    assert(validate(Eq("modelVersion", MetaValue.Str(m1.render))).isRight)

  test("fetch-back: vector hit -> metadata -> S3 text, with hash and key verification"):
    val e = Env()
    val ds = docs(3)
    e.ingestor().ingest(idx, run1, ds, FakeEmbedder(m1))
    val q = FakeEmbedder(m1).embed(List("profile text 1")).toOption.get.head
    val hits =
      e.vs.query(idx, q, 3, Some(VectorFilter.Eq("modelVersion", MetaValue.Str(m1.render))))
    val keys = hits.toOption.get.map(_._1)
    assertEquals(keys.size, 3)
    val fetched = SemanticText.fetchAll(e.vs, e.objects, idx, keys).toOption.get
    val byKey = ds.map(d => d.key -> d.text).toMap
    fetched.foreach((k, t) => assertEquals(t, Right(byKey(k))))
    val k = keys.head
    val md = e.vs.record(idx, k).get.metadata
    assertEquals(
      SemanticText
        .fetch(e.objects, k, md + ("textSha256" -> MetaValue.Str("0" * 64)))
        .left
        .map(_.take(13)),
      Left("HASH_MISMATCH")
    )
    assertEquals(
      SemanticText.fetch(e.objects, "other", md).left.map(_.take(12)),
      Left("KEY_MISMATCH")
    )
    val tampered = new ObjectStore:
      def putIfAbsent(m: ObjectMeta, b: Array[Byte]) = Left("read-only")
      def get(key: String) = e.objects.get(key).map((m, _) => (m, "tampered".getBytes("UTF-8")))
      def list(prefix: String) = Nil
    assertEquals(SemanticText.fetch(tampered, k, md).left.map(_.take(13)), Left("HASH_MISMATCH"))
    assertEquals(
      SemanticText.fetchAll(e.vs, e.objects, idx, List("missing")).map(_.map(_._2.isLeft)),
      Right(List(true))
    )

  test("bounded queue: manifest item limit, per-call batch limit, manifest put-if-absent"):
    val e = Env()
    val tooMany = e
      .ingestor(EmbeddingQueueConfig(maxItemsPerManifest = 3))
      .ingest(idx, run1, docs(4), FakeEmbedder(m1))
    assert(tooMany.left.exists(_.startsWith("QUEUE_LIMIT")), tooMany.toString)
    assertEquals(e.objects.list(""), Nil, "nothing written when the queue limit is exceeded")
    val cfg = EmbeddingQueueConfig(batchSize = 1, maxBatchesPerInvocation = 2)
    assertEquals(cfg.maxInFlightBatches, 1)
    val r = e.ingestor(cfg).ingest(idx, run1, docs(5), FakeEmbedder(m1)).toOption.get
    assertEquals((r.batchesCommitted, r.pendingBatches, r.written), (2, 3, 2))
    val r2 = e.ingestor(cfg).ingest(idx, run1, docs(5), FakeEmbedder(m1)).toOption.get
    assertEquals((r2.batchesResumed, r2.batchesCommitted, r2.pendingBatches), (2, 2, 1))
    val changed = e.ingestor(cfg).ingest(idx, run1, docs(4), FakeEmbedder(m1))
    assert(changed.left.exists(_.startsWith("MANIFEST_CONFLICT")), changed.toString)
    intercept[IllegalArgumentException](EmbeddingQueueConfig(batchSize = 501))

  test("rejected records keep reason codes and are retained under the run report prefix"):
    val e = Env()
    val ok = doc(0, "fine")
    val in = List(
      ok,
      doc(1, "wrong index").copy(index = VectorIndex.PaperAbstract),
      doc(2, "wrong run", run2),
      doc(3, "   "),
      doc(4, "x" * 70000),
      doc(5, "bad type").copy(docType = "Bad Type"),
      doc(6, "no refs").copy(sourceRefs = Nil),
      doc(7, "bad key", key = Some("not-a-chunk")),
      doc(8, "nan text")
    )
    val r = e.ingestor().ingest(idx, run1, in, FakeEmbedder(m1, nan = Set("nan text"))).toOption.get
    assertEquals(
      r.rejected.map(_.reasonCode),
      List(
        "INDEX_MISMATCH",
        "RUN_MISMATCH",
        "EMPTY_TEXT",
        "TEXT_TOO_LARGE",
        "INVALID_DOC_TYPE",
        "MISSING_PROVENANCE",
        "INVALID_KEY",
        "EMBEDDING_NON_FINITE"
      )
    )
    assertEquals(r.written, 1)
    val preKeys = e.objects.list(EmbeddingMetadata.reportPrefix(idx, run1) + "rejected/preflight-")
    assertEquals(preKeys.size, 1)
    val pre = e.objects.get(preKeys.head).get._2
    val retained = ujson.read(new String(pre, "UTF-8")).arr.map(_("reasonCode").str).toList
    assertEquals(retained, r.rejected.map(_.reasonCode).dropRight(1))
    assert(e.objects.list(EmbeddingMetadata.reportPrefix(idx, run1) + "rejected/batch-").nonEmpty)
    assert(!new String(pre, "UTF-8").contains("x" * 100), "no payload text in rejections")

  test("rejections that differ under the same run and index are all persisted, never dropped"):
    val e = Env()
    val ok = doc(0, "fine")
    val first = e.ingestor().ingest(idx, run1, List(ok, doc(1, "   ")), FakeEmbedder(m1))
    // Same accepted set (manifest Unchanged), different rejected documents.
    val second = e
      .ingestor()
      .ingest(
        idx,
        run1,
        List(ok, doc(2, "x" * 70000), doc(3, "no refs").copy(sourceRefs = Nil)),
        FakeEmbedder(m1)
      )
    assertEquals(first.map(_.rejected.map(_.reasonCode)), Right(List("EMPTY_TEXT")))
    assertEquals(
      second.map(_.rejected.map(_.reasonCode)),
      Right(List("TEXT_TOO_LARGE", "MISSING_PROVENANCE"))
    )
    val pre = EmbeddingMetadata.reportPrefix(idx, run1) + "rejected/preflight-"
    val persisted = e.objects
      .list(pre)
      .map(k => e.objects.get(k).get._2)
      .flatMap(b =>
        ujson.read(new String(b, "UTF-8")).arr.map(r => (r("key").str, r("reasonCode").str))
      )
      .toSet
    assertEquals(
      persisted,
      Set(
        (doc(1, "   ").key, "EMPTY_TEXT"),
        (doc(2, "x" * 70000).key, "TEXT_TOO_LARGE"),
        (doc(3, "no refs").key, "MISSING_PROVENANCE")
      )
    )
    // A retry with the same rejection set adds no object.
    e.ingestor().ingest(idx, run1, List(ok, doc(1, "   ")), FakeEmbedder(m1))
    assertEquals(e.objects.list(pre).size, 2)
    // A conflicting object at the content address fails the call instead of being ignored.
    val conflicting = new ObjectStore:
      def putIfAbsent(m: ObjectMeta, b: Array[Byte]) =
        if m.key.contains("/rejected/") then Right(PutOutcome.Conflict("existing differs"))
        else e.objects.putIfAbsent(m, b)
      def get(key: String) = e.objects.get(key)
      def list(prefix: String) = e.objects.list(prefix)
    val r = EmbeddingIngestor(
      conflicting,
      e.kv,
      e.vs,
      EmbeddingQueueConfig(batchSize = 2),
      noRetry,
      _ => (),
      () => 0L
    )
      .ingest(idx, run1, List(ok, doc(1, "   ")), FakeEmbedder(m1))
    assert(r.left.exists(_.startsWith("REJECTION_CONFLICT")), r.toString)

  test("activate refuses a claim lost to a concurrent call with another model"):
    val e = Env()
    val d = doc(0, "shared text")
    val dB = d.copy(runId = run2)
    // Call B (model m2) runs while call A (model m1) is embedding, re-claims the key, then fails.
    final class InterleavingEmbedder extends Embedder:
      val model: EmbeddingModelRef = m1
      private val inner = FakeEmbedder(m1)
      var nested = false
      def embed(ts: List[String]) =
        if !nested then
          nested = true
          val failingB = new Embedder:
            val model: EmbeddingModelRef = m2
            def embed(ts: List[String]) = Left("model m2 unavailable")
          val rb = e.ingestor().ingest(idx, run2, List(dB), failingB)
          assertEquals(rb.map(_.failedAt), Right(Some(0)))
        inner.embed(ts)
    val ra = e.ingestor().ingest(idx, run1, List(d), InterleavingEmbedder()).toOption.get
    assert(ra.error.exists(_.contains("CLAIM_LOST")), ra.error.toString)
    assertEquals(
      e.binding(d.key).map(b => (b.status, b.modelVersion)),
      Some(("PENDING", m2.render))
    )
    // Registry and vector never disagree: the key is not ACTIVE under m2 with an m1 vector.
    // Resuming A re-claims for m1 and activates consistently.
    val ra2 = e.ingestor().ingest(idx, run1, List(d), FakeEmbedder(m1)).toOption.get
    assertEquals((ra2.failedAt, ra2.written), (None, 1))
    val b = e.binding(d.key).get
    assertEquals((b.status, b.modelVersion), ("ACTIVE", m1.render))
    assertEquals(
      e.vs.record(idx, d.key).map(_.metadata("modelVersion")),
      Some(MetaValue.Str(b.modelVersion))
    )
    // Direct check: a mismatched hash or model version is refused.
    val sha = ContentHash.of("shared text".getBytes("UTF-8"))
    assert(VectorKeyRegistry.activate(e.kv, idx, d.key, sha, m2.render).isLeft)
    assert(VectorKeyRegistry.activate(e.kv, idx, d.key, "0" * 64, m1.render).isLeft)
    assertEquals(VectorKeyRegistry.activate(e.kv, idx, d.key, sha, m1.render), Right(()))

  test("reembedded counts only claims made by this run; another run's PENDING claim is a write"):
    val e = Env()
    val ds = docs(2)
    e.ingestor().ingest(idx, run1, ds, FakeEmbedder(m1))
    val failing = FlakyWriter(e.vs, _ => true)
    val run3 = RunManifest(1, "p8", "cfg", List("snap-c"), 7L).runId
    val rf = e.ingestor(w = failing).ingest(idx, run2, docs(2, run2), FakeEmbedder(m2)).toOption.get
    assertEquals(rf.failedAt, Some(0))
    // Same run resumes its own re-embed claims: counted as re-embeds.
    val rSame = e.ingestor().ingest(idx, run2, docs(2, run2), FakeEmbedder(m2)).toOption.get
    assertEquals((rSame.written, rSame.reembedded), (2, 2))
    // A different run picking up a PENDING claim left by another run counts plain writes.
    val e2 = Env()
    e2.ingestor().ingest(idx, run1, ds, FakeEmbedder(m1))
    e2.ingestor(w = FlakyWriter(e2.vs, _ => true))
      .ingest(idx, run2, docs(2, run2), FakeEmbedder(m2))
    val rOther = e2.ingestor().ingest(idx, run3, docs(2, run3), FakeEmbedder(m2)).toOption.get
    assertEquals((rOther.written, rOther.reembedded), (2, 0))
    assertEquals(e2.binding(ds.head.key).flatMap(_.item.attrs.get("runId")), Some(run3.value))

  test("FAILED-row save errors are surfaced in the report error"):
    val e = Env()
    val ledgerDown = new KeyValueStore:
      export e.kv.{get, query}
      def put(t: Table, it: Item, c: Condition) =
        if t == Table.RunLedger then Left("ledger throttled") else e.kv.put(t, it, c)
    val r = EmbeddingIngestor(
      e.objects,
      ledgerDown,
      FlakyWriter(e.vs, _ => true),
      EmbeddingQueueConfig(batchSize = 2),
      noRetry,
      _ => (),
      () => 0L
    )
      .ingest(idx, run1, docs(1), FakeEmbedder(m1))
      .toOption
      .get
    assert(r.error.exists(_.contains("FAILED-row save failed: ledger throttled")), r.error.toString)

  test("sourceRefs metadata escapes ';' and round-trips; schemaVersion 2 requires vectorKey"):
    val refs = List(SourceRef("ds", "a;b"), SourceRef("ds", "c\\d"), SourceRef("ds", "e"))
    val d = doc(0, "refs").copy(sourceRefs = refs)
    val md = EmbeddingMetadata.build(d, ContentHash.of("refs".getBytes("UTF-8")), m1)
    val v = md("sourceRefs") match
      case MetaValue.Str(s) => s
      case other => fail(other.toString)
    assertEquals(EmbeddingMetadata.splitRefs(v), refs.map(_.render).sorted)
    assertEquals(EmbeddingMetadata.splitRefs(v).size, 3)
    // fetch: schemaVersion 2 metadata without vectorKey is refused; legacy metadata is exempt.
    val e = Env()
    e.ingestor().ingest(idx, run1, List(d), FakeEmbedder(m1))
    val stored = e.vs.record(idx, d.key).get.metadata
    assertEquals(SemanticText.fetch(e.objects, d.key, stored), Right("refs"))
    assertEquals(
      SemanticText.fetch(e.objects, d.key, stored - "vectorKey"),
      Left("MISSING_METADATA vectorKey")
    )
    val legacy = stored - "vectorKey" + ("schemaVersion" -> MetaValue.Num(1))
    assertEquals(SemanticText.fetch(e.objects, d.key, legacy), Right("refs"))
    assertEquals(SemanticText.fetch(e.objects, d.key, legacy - "schemaVersion"), Right("refs"))

  test("local bounded harness: 10,000 vectors through in-memory fakes"):
    // Declared bounds: at most MaxVectors documents, MaxSeconds wall clock; in-memory only.
    val MaxVectors = 10000
    val MaxSeconds = 120L
    val e = Env()
    val emb = FakeEmbedder(m1)
    val ing = EmbeddingIngestor(e.objects, e.kv, e.vs, EmbeddingQueueConfig(batchSize = 100))
    val t0 = System.nanoTime()
    val r = ing.ingest(idx, run1, docs(MaxVectors), emb).toOption.get
    val secs = (System.nanoTime() - t0) / 1e9
    assertEquals(
      (r.written, r.batches, r.rejected, e.vs.count(idx)),
      (MaxVectors, 100, Nil, MaxVectors)
    )
    assertEquals(emb.calls, 100)
    assert(secs < MaxSeconds, s"$secs s")
    val again = ing.ingest(idx, run2, docs(MaxVectors, run2), emb).toOption.get
    assertEquals(again.skippedUnchanged, MaxVectors)
    println(
      f"local-harness vectors=$MaxVectors batches=${r.batches} seconds=$secs%.3f " +
        f"vectorsPerSecond=${MaxVectors / secs}%.0f objects=${e.objects.list("").size}"
    )
