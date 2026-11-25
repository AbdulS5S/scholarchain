package scholarchain.storage

import scholarchain.core.*
import upickle.default.{macroRW, write, ReadWriter}

import java.nio.charset.StandardCharsets.UTF_8

// ---------------------------------------------------------------- ports consumed by rag

/** Embedding model identity. `render` (`<modelId>@<version>`) is stored as the `modelVersion`
  * metadata value and in the vector-key registry; a change in either part is a new model version.
  */
final case class EmbeddingModelRef(modelId: String, version: String, dimension: Int):
  def render: String = s"$modelId@$version"
object EmbeddingModelRef:
  given ReadWriter[EmbeddingModelRef] = macroRW
  private val Part = "^[A-Za-z0-9][A-Za-z0-9._:/-]{0,127}$".r
  def validate(m: EmbeddingModelRef): Either[String, EmbeddingModelRef] =
    for
      _ <- EitherOps.cond(Part.matches(m.modelId), s"invalid modelId '${m.modelId}'")
      _ <- EitherOps.cond(Part.matches(m.version), s"invalid model version '${m.version}'")
      _ <- EitherOps.cond(
        m.dimension >= 1 && m.dimension <= VectorMetadata.MaxDimension,
        s"dimension ${m.dimension} outside 1..${VectorMetadata.MaxDimension}"
      )
    yield m

/** Embedding port (rag implements it). One output vector per input text, in input order. */
trait Embedder:
  def model: EmbeddingModelRef
  def embed(texts: List[String]): Either[String, List[Vector[Float]]]

/** One document to embed. Generic: rendering, templates, and chunking belong to rag. `key` is a
  * core `ChunkId` or `ProfileId`; `entityId`/`entityType` name the subject (researcher, community,
  * path, work, topic or institution); `text` is the exact text embedded and stored in S3.
  */
final case class SemanticDocument(
    key: String,
    index: VectorIndex,
    docType: String,
    text: String,
    sourceRefs: List[SourceRef],
    entityId: String,
    entityType: String,
    researcherId: Option[ResearcherId],
    communityId: Option[String],
    timeWindow: Option[TimeWindow],
    topicIds: List[TopicId],
    institutionIds: List[InstitutionId],
    sourceDatasetId: String,
    runId: RunId
)

// ---------------------------------------------------------------- manifest-driven queue

/** One queued unit: vector key, authoritative-text pointer, text hash, provenance. */
final case class EmbeddingWorkItem(
    key: String,
    textRef: String,
    textSha256: String,
    sourceRefs: List[SourceRef]
)
object EmbeddingWorkItem:
  given ReadWriter[SourceRef] = macroRW
  given ReadWriter[EmbeddingWorkItem] = macroRW

/** The bounded work queue of one (run, index): written once, put-if-absent, under
  * `reports/semantic-context/<index>/run=<run hash>/manifest.json`. Items are sorted by key and
  * batched in order, so batch `n` is the same on every rerun of the same input.
  */
final case class EmbeddingJobManifest(
    manifestVersion: Int,
    runId: RunId,
    index: String,
    model: EmbeddingModelRef,
    batchSize: Int,
    items: List[EmbeddingWorkItem]
)
object EmbeddingJobManifest:
  import EmbeddingWorkItem.given
  given ReadWriter[EmbeddingJobManifest] = macroRW
  val Version: Int = 1

/** Queue bounds. In-flight batches are fixed at one (sequential, ordered checkpoints);
  * `maxBatchesPerInvocation` bounds the work of one call, and the rest resumes on the next call.
  */
final case class EmbeddingQueueConfig(
    maxItemsPerManifest: Int = 20000,
    batchSize: Int = VectorBatching.DefaultBatchSize,
    maxBatchesPerInvocation: Int = 1000,
    maxTextBytes: Int = 65536
):
  require(maxItemsPerManifest >= 1, "maxItemsPerManifest >= 1")
  require(
    batchSize >= 1 && batchSize <= VectorBatching.MaxBatchSize,
    s"batchSize must be 1..${VectorBatching.MaxBatchSize}"
  )
  require(maxBatchesPerInvocation >= 1, "maxBatchesPerInvocation >= 1")
  require(maxTextBytes >= 1, "maxTextBytes >= 1")
  val maxInFlightBatches: Int = 1

/** Outcome of one ingest call. `written` counts vectors put this call (new plus re-embedded);
  * `skippedUnchanged` counts keys whose registry binding already holds the same text hash and model
  * version; `duplicates` counts repeated keys in the input (also listed in `rejected`); `retries`
  * counts batch attempts beyond the first; `pendingBatches` remain for the next call.
  */
final case class IngestReport(
    index: VectorIndex,
    modelVersion: String,
    manifestKey: String,
    items: Int,
    batches: Int,
    batchesCommitted: Int,
    batchesResumed: Int,
    pendingBatches: Int,
    written: Int,
    reembedded: Int,
    skippedUnchanged: Int,
    duplicates: Int,
    textObjectsWritten: Int,
    rejected: List[RejectedRecord],
    retries: Int,
    failedAt: Option[Int],
    error: Option[String],
    elapsedMs: Long
)

// ---------------------------------------------------------------- metadata and pointers

/** Vector metadata written by [[EmbeddingIngestor]] (schema version 2, a superset of the Phase 7
  * required keys). See [[VectorMetadata]] for filterable and non-filterable keys.
  */
object EmbeddingMetadata:
  val SchemaVersion: Long = 2

  /** Content-addressed authoritative text: `semantic-context/<index>/v1/text/<sha256>.txt`. */
  def textRef(index: VectorIndex, sha256: String): String =
    s"${Zone.SemanticContext.prefix}/${index.indexName}/v1/text/$sha256.txt"

  def reportPrefix(index: VectorIndex, runId: RunId): String =
    s"${Zone.Reports.prefix}/${Zone.SemanticContext.prefix}/${index.indexName}/" +
      s"run=${ObjectKeys.runHash(runId)}/"
  def manifestKey(index: VectorIndex, runId: RunId): String =
    reportPrefix(index, runId) + "manifest.json"
  def rejectedKey(index: VectorIndex, runId: RunId, part: String): String =
    reportPrefix(index, runId) + s"rejected/$part.json"

  /** `sourceRefs` metadata value: distinct, sorted, `;`-separated. A backslash or `;` inside a ref
    * is escaped with a preceding backslash, so the list splits back unambiguously with
    * [[splitRefs]].
    */
  def joinRefs(refs: List[String]): String =
    refs.distinct.sorted.map(_.replace("\\", "\\\\").replace(";", "\\;")).mkString(";")

  def splitRefs(v: String): List[String] =
    if v.isEmpty then Nil
    else
      val out = List.newBuilder[String]
      val cur = new StringBuilder
      var i = 0
      while i < v.length do
        v.charAt(i) match
          case '\\' if i + 1 < v.length => cur += v.charAt(i + 1); i += 2
          case ';' => out += cur.result(); cur.clear(); i += 1
          case c => cur += c; i += 1
      out += cur.result()
      out.result()

  def build(
      d: SemanticDocument,
      sha256: String,
      model: EmbeddingModelRef
  ): Map[String, MetaValue] =
    import MetaValue.*
    Map(
      "entityId" -> Str(d.entityId),
      "entityType" -> Str(d.entityType),
      "runId" -> Str(d.runId.value),
      "schemaVersion" -> Num(SchemaVersion),
      "documentType" -> Str(d.docType),
      "source" -> Str(d.sourceDatasetId),
      "modelVersion" -> Str(model.render),
      "s3Ref" -> Str(textRef(d.index, sha256)),
      "textSha256" -> Str(sha256),
      "vectorKey" -> Str(d.key),
      "sourceRefs" -> Str(joinRefs(d.sourceRefs.map(_.render)))
    ) ++ d.researcherId.map(r => "researcherId" -> Str(r.value)) ++
      d.communityId.map("communityId" -> Str(_)) ++
      d.timeWindow.toList.flatMap(w =>
        List("yearStart" -> Num(w.startYear.toLong), "yearEnd" -> Num(w.endYear.toLong))
      ) ++
      Option.when(d.topicIds.nonEmpty)(
        "topicIds" -> StrList(d.topicIds.map(_.value).distinct.sorted)
      ) ++
      Option.when(d.institutionIds.nonEmpty)(
        "institutionIds" -> StrList(d.institutionIds.map(_.value).distinct.sorted)
      )

/** Fetch-back from a vector result to its authoritative text through the ordinary S3 pointer. */
object SemanticText:
  private def str(md: Map[String, MetaValue], k: String): Either[String, String] =
    md.get(k) match
      case Some(MetaValue.Str(v)) if v.nonEmpty => Right(v)
      case _ => Left(s"MISSING_METADATA $k")

  /** `key` is the vector key of the hit. Verifies the stored `vectorKey`, the object's recorded
    * content hash, and a fresh SHA-256 of the bytes against `textSha256`. Metadata with
    * `schemaVersion >= 2` must carry `vectorKey` (`MISSING_METADATA vectorKey` otherwise). Legacy
    * metadata (no `schemaVersion`, or `schemaVersion < 2`, as written before Phase 8) has no
    * `vectorKey`; it is checked against its text hash only, not against the key.
    */
  def fetch(
      objects: ObjectStore,
      key: String,
      md: Map[String, MetaValue]
  ): Either[String, String] =
    for
      ref <- str(md, "s3Ref")
      sha <- str(md, "textSha256")
      keyed = md.get("schemaVersion") match
        case Some(MetaValue.Num(v)) => v >= EmbeddingMetadata.SchemaVersion
        case _ => false
      _ <- md.get("vectorKey") match
        case Some(MetaValue.Str(k)) if k != key => Left(s"KEY_MISMATCH metadata vectorKey for $key")
        case Some(MetaValue.Str(k)) if k.nonEmpty => Right(())
        case _ if keyed => Left("MISSING_METADATA vectorKey")
        case _ => Right(())
      got <- scala.util
        .Try(objects.get(ref))
        .toEither
        .left
        .map(e => s"FETCH_FAILED $ref: ${e.getClass.getSimpleName}")
      obj <- got.toRight(s"TEXT_NOT_FOUND $ref")
      actual = ContentHash.of(obj._2)
      _ <- EitherOps.cond(actual == sha && obj._1.contentSha256 == sha, s"HASH_MISMATCH $ref")
    yield new String(obj._2, UTF_8)

  /** Metadata read-back plus [[fetch]] for each hit key, in hit order. */
  def fetchAll(
      reader: VectorMetadataReader,
      objects: ObjectStore,
      index: VectorIndex,
      keys: List[String]
  ): Either[String, List[(String, Either[String, String])]] =
    reader
      .getMetadata(index, keys)
      .map(mds =>
        keys.map(k => k -> mds.get(k).toRight(s"VECTOR_NOT_FOUND $k").flatMap(fetch(objects, k, _)))
      )

// ---------------------------------------------------------------- vector-key registry

/** Binding of a vector key (per index) to (text hash, model version) in [[Table.ArtifactRegistry]]
  * (`VKEY#<key>` / `INDEX#<index>`). Statuses: `PENDING` (claimed before the vector write) and
  * `ACTIVE` (vector written). A key is never rebound to a different text hash; a new model version
  * over the same text re-embeds and records `previousModelVersion`.
  */
object VectorKeyRegistry:
  val Pending: String = "PENDING"
  val Active: String = "ACTIVE"

  enum Decision:
    case Unchanged
    case Proceed(reembed: Boolean)
    case Reject(code: String, detail: String)

  final case class Binding(item: Item):
    def textSha256: String = item.attrs.getOrElse("textSha256", "")
    def modelVersion: String = item.attrs.getOrElse("modelVersion", "")
    def status: String = item.attrs.getOrElse("status", "")

  def get(kv: KeyValueStore, index: VectorIndex, key: String): Either[String, Option[Binding]] =
    TableKeys
      .vectorKey(key, index)
      .map((pk, sk) => kv.get(Table.ArtifactRegistry, pk, sk).map(Binding(_)))

  /** Claims the key for (sha, model) or decides it is unchanged or must be rejected. */
  def claim(
      kv: KeyValueStore,
      index: VectorIndex,
      key: String,
      sha: String,
      model: String,
      runId: RunId,
      textRef: String
  ): Either[String, Decision] =
    TableKeys.vectorKey(key, index).flatMap { (pk, sk) =>
      def attrs(prev: Option[String]) = Map(
        "status" -> Pending,
        "textSha256" -> sha,
        "modelVersion" -> model,
        "runId" -> runId.value,
        "s3Ref" -> textRef
      ) ++ prev.map("previousModelVersion" -> _)
      kv.get(Table.ArtifactRegistry, pk, sk).map(Binding(_)) match
        case None =>
          kv.put(Table.ArtifactRegistry, Item(pk, sk, attrs(None), 1), Condition.NotExists)
            .map(_ => Decision.Proceed(reembed = false))
        case Some(b) if b.textSha256 != sha =>
          Right(Decision.Reject("KEY_REBIND", s"key bound to text ${b.textSha256.take(12)}"))
        case Some(b) if b.modelVersion == model && b.status == Active => Right(Decision.Unchanged)
        case Some(b) if b.modelVersion == model =>
          // Resumed PENDING claim. It counts as a re-embed only when this run made the claim; a
          // claim left by another run is taken over (runId updated) and counted as a plain write.
          if b.item.attrs.get("runId").contains(runId.value) then
            Right(Decision.Proceed(b.item.attrs.contains("previousModelVersion")))
          else
            val next = Item(
              pk,
              sk,
              attrs(b.item.attrs.get("previousModelVersion")),
              b.item.version + 1
            )
            kv.put(Table.ArtifactRegistry, next, Condition.VersionIs(b.item.version))
              .map(_ => Decision.Proceed(reembed = false))
        case Some(b) =>
          val next = Item(pk, sk, attrs(Some(b.modelVersion)), b.item.version + 1)
          kv.put(Table.ArtifactRegistry, next, Condition.VersionIs(b.item.version))
            .map(_ => Decision.Proceed(reembed = true))
    }

  /** Flips this batch's PENDING claim to ACTIVE. Refuses (`CLAIM_LOST`) when the row no longer
    * holds the text hash and model version the batch claimed, for example when a concurrent call
    * with another model re-claimed the key after this batch's claim.
    */
  def activate(
      kv: KeyValueStore,
      index: VectorIndex,
      key: String,
      sha: String,
      model: String
  ): Either[String, Unit] =
    TableKeys.vectorKey(key, index).flatMap { (pk, sk) =>
      kv.get(Table.ArtifactRegistry, pk, sk) match
        case Some(it)
            if !it.attrs.get("textSha256").contains(sha) ||
              !it.attrs.get("modelVersion").contains(model) =>
          Left(s"CLAIM_LOST $key now bound to ${it.attrs.getOrElse("modelVersion", "?")}")
        case Some(it) if it.attrs.get("status").contains(Active) => Right(())
        case Some(it) =>
          kv.put(
            Table.ArtifactRegistry,
            it.copy(attrs = it.attrs.updated("status", Active), version = it.version + 1),
            Condition.VersionIs(it.version)
          )
        case None => Left(s"no registry claim for $key")
    }

// ---------------------------------------------------------------- ingestor

/** Manifest-driven, resumable embedding ingestion. Per call:
  *
  *   1. Preflight: validate every document (reason-coded rejections, first key wins), refuse the
  *      call when the input exceeds `maxItemsPerManifest`, and write the manifest put-if-absent (a
  *      different manifest under the same run and index stops the call).
  *   2. Per batch, in order, checkpointed in [[Table.RunLedger]] (`STAGE#embed-<index>#BATCH#<n>`,
  *      attrs `status`, `batchSha256`, `attempts`, `lastError`, counts): store each text
  *      content-addressed in S3 (put-if-absent), claim its key in [[VectorKeyRegistry]], embed the
  *      claimed texts, write them with [[VectorBatchWriter.putBatch]], then activate the claims.
  *      The batch is retried under [[RetryPolicy]]; a batch that still fails is recorded `FAILED`
  *      with its cumulative attempts and the call stops; the next call retries it.
  *   3. Rejections are retained as JSON objects under the run's report prefix.
  */
final class EmbeddingIngestor(
    objects: ObjectStore,
    kv: KeyValueStore,
    vectors: VectorBatchWriter,
    config: EmbeddingQueueConfig = EmbeddingQueueConfig(),
    retry: RetryPolicy = RetryPolicy.Default,
    sleep: Long => Unit = ms => Thread.sleep(ms),
    clockMs: () => Long = () => System.nanoTime() / 1000000L
):
  import EmbeddingIngestor.*
  private given ReadWriter[RejectedRecord] = macroRW

  def ingest(
      index: VectorIndex,
      runId: RunId,
      docs: Seq[SemanticDocument],
      embedder: Embedder
  ): Either[String, IngestReport] =
    val t0 = clockMs()
    val model = embedder.model
    for
      _ <- EmbeddingModelRef.validate(model)
      _ <- EitherOps.cond(
        model.dimension == vectors.dimension,
        s"model dimension ${model.dimension} != index dimension ${vectors.dimension}"
      )
      _ <- EitherOps.cond(
        docs.size <= config.maxItemsPerManifest,
        s"QUEUE_LIMIT ${docs.size} documents > maxItemsPerManifest ${config.maxItemsPerManifest}"
      )
      pre = preflight(index, runId, docs, model)
      (accepted, preRejected, dupes) = pre
      items = accepted.map(p => p.item)
      manifest = EmbeddingJobManifest(
        EmbeddingJobManifest.Version,
        runId,
        index.indexName,
        model,
        config.batchSize,
        items
      )
      mKey = EmbeddingMetadata.manifestKey(index, runId)
      _ <- putJson(mKey, runId, write(manifest)).flatMap {
        case PutOutcome.Conflict(_) =>
          Left(s"MANIFEST_CONFLICT $mKey: input or model changed under the same run")
        case _ => Right(())
      }
      _ <- retain(index, runId, "preflight", preRejected)
    yield
      val batches = accepted.grouped(config.batchSize).toList
      val r = runBatches(index, runId, model, embedder, batches)
      IngestReport(
        index,
        model.render,
        mKey,
        items.size,
        batches.size,
        r.committed,
        r.resumed,
        batches.size - r.committed - r.resumed,
        r.written,
        r.reembedded,
        r.unchanged,
        dupes,
        r.texts,
        preRejected ++ r.rejected,
        r.retries,
        r.failedAt,
        r.error,
        clockMs() - t0
      )

  private def putJson(key: String, runId: RunId, json: String): Either[String, PutOutcome] =
    val bytes = json.getBytes(UTF_8)
    objects.putIfAbsent(ObjectMeta(key, ContentHash.of(bytes), runId, Nil), bytes)

  /** Retains rejections content-addressed (`<part>-<sha256 of the JSON>`), so a call with a
    * different rejection set persists its own object; a retry with the same set is `Unchanged`. A
    * `Conflict` is never ignored: it fails the step.
    */
  private def retain(
      index: VectorIndex,
      runId: RunId,
      part: String,
      rs: List[RejectedRecord]
  ): Either[String, Unit] =
    if rs.isEmpty then Right(())
    else
      val json = write(rs)
      val key = EmbeddingMetadata.rejectedKey(
        index,
        runId,
        s"$part-${ContentHash.of(json.getBytes(UTF_8))}"
      )
      putJson(key, runId, json).flatMap {
        case PutOutcome.Conflict(_) => Left(s"REJECTION_CONFLICT $key")
        case _ => Right(())
      }

  private def preflight(
      index: VectorIndex,
      runId: RunId,
      docs: Seq[SemanticDocument],
      model: EmbeddingModelRef
  ): (List[Prepared], List[RejectedRecord], Int) =
    val seen = scala.collection.mutable.Map.empty[String, String]
    var dupes = 0
    val zero = Vector.fill(model.dimension)(0f)
    val (ok, rej) = docs.toList.partitionMap { d =>
      def rej(code: String, detail: String) = Right(RejectedRecord(d.key, code, detail))
      val bytes = d.text.getBytes(UTF_8)
      val sha = ContentHash.of(bytes)
      seen.get(d.key) match
        case Some(prev) =>
          dupes += 1
          if prev == sha then rej("DUPLICATE_KEY", "duplicate key and text in input")
          else rej("KEY_REBIND", "same key with different text in input")
        case None =>
          if d.index != index then rej("INDEX_MISMATCH", s"document index ${d.index.indexName}")
          else if d.runId != runId then rej("RUN_MISMATCH", "document runId differs from the call")
          else if d.text.trim.isEmpty then rej("EMPTY_TEXT", "blank text")
          else if bytes.length > config.maxTextBytes then
            rej("TEXT_TOO_LARGE", s"${bytes.length} bytes > ${config.maxTextBytes}")
          else if !DocType.matches(d.docType) then rej("INVALID_DOC_TYPE", "want [a-z][a-z0-9_]*")
          else if d.sourceRefs.isEmpty then rej("MISSING_PROVENANCE", "no sourceRefs")
          else
            val md = EmbeddingMetadata.build(d, sha, model)
            VectorMetadata.validate(VectorRecord(d.key, zero, md), model.dimension) match
              case Left(r) => Right(r)
              case Right(_) =>
                seen.update(d.key, sha)
                val ref = EmbeddingMetadata.textRef(index, sha)
                Left(Prepared(d, EmbeddingWorkItem(d.key, ref, sha, d.sourceRefs), md, bytes))
    }
    (ok.sortBy(_.item.key), rej, dupes)

  private def runBatches(
      index: VectorIndex,
      runId: RunId,
      model: EmbeddingModelRef,
      embedder: Embedder,
      batches: List[List[Prepared]]
  ): Acc =
    val stage = s"embed-${index.indexName}"
    @annotation.tailrec
    def loop(rest: List[(List[Prepared], Int)], acc: Acc, started: Int): Acc = rest match
      case Nil => acc
      case _ if started >= config.maxBatchesPerInvocation => acc
      case (b, i) :: tail =>
        val fp = StableHash.sha256Hex(
          (model.render :: b.map(p => s"${p.item.key}=${p.item.textSha256}")).mkString("\n")
        )
        TableKeys.batch(runId, stage, i) match
          case Left(e) => acc.copy(failedAt = Some(i), error = Some(e))
          case Right((pk, sk)) =>
            val row = kv.get(Table.RunLedger, pk, sk)
            row match
              case Some(it) if !it.attrs.get("batchSha256").contains(fp) =>
                acc.copy(failedAt = Some(i), error = Some(s"CHECKPOINT_MISMATCH at batch $i"))
              case Some(it) if it.attrs.get("status").contains(Committed) =>
                loop(tail, acc.copy(resumed = acc.resumed + 1), started)
              case _ =>
                val prior = row.flatMap(_.attrs.get("attempts")).flatMap(_.toIntOption).getOrElse(0)
                var n = 0
                val res = retry.run(sleep) {
                  n += 1
                  scala.util
                    .Try(processBatch(index, runId, model, embedder, b))
                    .fold(e => Left(s"exception ${e.getClass.getSimpleName}"), identity)
                }
                val attempts = prior + n
                val base = Map(
                  "batchSha256" -> fp,
                  "size" -> b.size.toString,
                  "attempts" -> attempts.toString
                )
                def save(attrs: Map[String, String]) =
                  val next = Item(pk, sk, attrs, row.fold(1L)(_.version + 1))
                  kv.put(
                    Table.RunLedger,
                    next,
                    row.fold(Condition.NotExists)(r => Condition.VersionIs(r.version))
                  )
                val acc1 = acc.copy(retries = acc.retries + n - 1)
                res.flatMap(o =>
                  retain(index, runId, f"batch-$i%06d", o.rejected).map(_ => o)
                ) match
                  case Right(o) =>
                    save(
                      base ++ Map(
                        "status" -> Committed,
                        "written" -> o.written.toString,
                        "skippedUnchanged" -> o.unchanged.toString,
                        "rejected" -> o.rejected.size.toString
                      )
                    ) match
                      case Left(e) => acc1.copy(failedAt = Some(i), error = Some(e))
                      case Right(_) =>
                        loop(
                          tail,
                          acc1.copy(
                            committed = acc1.committed + 1,
                            written = acc1.written + o.written,
                            reembedded = acc1.reembedded + o.reembedded,
                            unchanged = acc1.unchanged + o.unchanged,
                            texts = acc1.texts + o.texts,
                            rejected = acc1.rejected ++ o.rejected
                          ),
                          started + 1
                        )
                  case Left(e) =>
                    val err = sanitize(e)
                    val saveErr = save(base ++ Map("status" -> Failed, "lastError" -> err)).left
                      .map(se => s"; FAILED-row save failed: ${sanitize(se)}")
                      .swap
                      .getOrElse("")
                    acc1.copy(failedAt = Some(i), error = Some(err + saveErr))
    loop(batches.zipWithIndex, Acc(), 0)

  private def processBatch(
      index: VectorIndex,
      runId: RunId,
      model: EmbeddingModelRef,
      embedder: Embedder,
      b: List[Prepared]
  ): Either[String, Outcome] =
    import VectorKeyRegistry.Decision
    for
      stored <- EitherOps.traverseInOrder(b) { p =>
        val meta = ObjectMeta(p.item.textRef, p.item.textSha256, runId, Nil)
        objects.putIfAbsent(meta, p.bytes).map(o => p -> o)
      }
      texts = stored.count(_._2 == PutOutcome.Written)
      conflicts = stored.collect { case (p, PutOutcome.Conflict(_)) =>
        RejectedRecord(p.item.key, "TEXT_CONFLICT", "content-addressed text object differs")
      }
      okText = stored.collect { case (p, o) if !o.isInstanceOf[PutOutcome.Conflict] => p }
      decided <- EitherOps.traverseInOrder(okText)(p =>
        VectorKeyRegistry
          .claim(kv, index, p.item.key, p.item.textSha256, model.render, runId, p.item.textRef)
          .map(p -> _)
      )
      todo = decided.collect { case (p, Decision.Proceed(re)) => (p, re) }
      unchanged = decided.count(_._2 == Decision.Unchanged)
      rebinds = decided.collect { case (p, Decision.Reject(c, d)) =>
        RejectedRecord(p.item.key, c, d)
      }
      embedded <-
        if todo.isEmpty then Right(Nil)
        else embedder.embed(todo.map(_._1.doc.text)).left.map(e => s"embed failed: $e")
      _ <- EitherOps.cond(
        embedded.size == todo.size,
        s"embedder returned ${embedded.size} vectors for ${todo.size} texts"
      )
      checked = todo.zip(embedded).map { case ((p, re), v) =>
        VectorMetadata.validate(VectorRecord(p.item.key, v, p.metadata), model.dimension) match
          case Left(r) => Left(r.copy(reasonCode = s"EMBEDDING_${r.reasonCode}"))
          case Right(rec) => Right((rec, re, p.item.textSha256))
      }
      good = checked.collect { case Right(x) => x }
      bad = checked.collect { case Left(r) => r }
      _ <- if good.isEmpty then Right(()) else vectors.putBatch(index, good.map(_._1))
      _ <- EitherOps.traverseInOrder(good)((r, _, sha) =>
        VectorKeyRegistry.activate(kv, index, r.key, sha, model.render)
      )
    yield Outcome(
      written = good.size,
      reembedded = good.count(_._2),
      unchanged = unchanged,
      texts = texts,
      rejected = conflicts ++ rebinds ++ bad
    )

object EmbeddingIngestor:
  val Committed: String = "COMMITTED"
  val Failed: String = "FAILED"
  private val DocType = "^[a-z][a-z0-9_]*$".r

  /** Ledger errors are one line, at most 200 chars; payload text never enters an error string built
    * here, but embedder messages are truncated in case they echo input.
    */
  def sanitize(e: String): String = e.replaceAll("[\\r\\n\\t]+", " ").take(200)

  private final case class Prepared(
      doc: SemanticDocument,
      item: EmbeddingWorkItem,
      metadata: Map[String, MetaValue],
      bytes: Array[Byte]
  )
  private final case class Outcome(
      written: Int,
      reembedded: Int,
      unchanged: Int,
      texts: Int,
      rejected: List[RejectedRecord]
  )
  private final case class Acc(
      committed: Int = 0,
      resumed: Int = 0,
      written: Int = 0,
      reembedded: Int = 0,
      unchanged: Int = 0,
      texts: Int = 0,
      rejected: List[RejectedRecord] = Nil,
      retries: Int = 0,
      failedAt: Option[Int] = None,
      error: Option[String] = None
  )
