package scholarchain.storage.aws

import scholarchain.storage.*
import software.amazon.awssdk.core.document.Document
import software.amazon.awssdk.services.s3vectors.S3VectorsClient
import software.amazon.awssdk.services.s3vectors.model.*

import scala.jdk.CollectionConverters.*

/** S3 Vectors adapter for [[VectorStore]]. The vector bucket and its indexes are Terraform
  * resources: this adapter never calls CreateVectorBucket, CreateIndex, or any delete operation.
  * Records are validated and de-duplicated locally ([[VectorBatching]]), written with `PutVectors`
  * in batches (keyed upsert, so a reload is idempotent), and each batch is retried under
  * [[RetryPolicy]] (HTTP 408 included, since PutVectors is a keyed upsert). A batch that still
  * fails is reported record by record as `WRITE_FAILED`.
  */
final class S3VectorsStore(
    client: S3VectorsClient,
    vectorBucket: String,
    val dimension: Int,
    batchSize: Int = VectorBatching.DefaultBatchSize,
    retry: RetryPolicy = RetryPolicy.Default,
    sleep: Long => Unit = AwsCall.realSleep
) extends VectorStore
    with VectorBatchWriter
    with VectorMetadataReader:
  require(dimension >= 1 && dimension <= VectorMetadata.MaxDimension, s"dimension $dimension")
  require(batchSize >= 1 && batchSize <= VectorBatching.MaxBatchSize, s"batchSize $batchSize")

  def putBatch(index: VectorIndex, batch: List[VectorRecord]): Either[String, Unit] =
    val req = PutVectorsRequest
      .builder()
      .vectorBucketName(vectorBucket)
      .indexName(index.indexName)
      .vectors(batch.map(S3VectorsStore.toInput).asJava)
      .build()
    AwsCall.run(retry, sleep, AwsCall.idempotentRetryable)(client.putVectors(req)).map(_ => ())

  def put(index: VectorIndex, records: Seq[VectorRecord]): VectorPutResult =
    val (batches, rejected) = VectorBatching.plan(records, dimension, batchSize)
    val results = batches.map(b => b -> putBatch(index, b))
    val failed = results.collect { case (b, Left(e)) =>
      b.map(r => RejectedRecord(r.key, "WRITE_FAILED", e))
    }.flatten
    val ok = results.collect { case (b, Right(())) => b }
    VectorPutResult(ok.map(_.size).sum, rejected ++ failed, ok.size)

  /** `GetVectors` with `returnMetadata=true`, `returnData=false`, at most
    * [[S3VectorsStore.MaxGetKeys]] keys per call. Metadata values that are not a string, a number,
    * or a string list fail the read.
    */
  def getMetadata(
      index: VectorIndex,
      keys: List[String]
  ): Either[String, Map[String, Map[String, MetaValue]]] =
    EitherOps
      .traverseInOrder(keys.distinct.grouped(S3VectorsStore.MaxGetKeys).toList) { ks =>
        val req = GetVectorsRequest
          .builder()
          .vectorBucketName(vectorBucket)
          .indexName(index.indexName)
          .keys(ks.asJava)
          .returnMetadata(true)
          .returnData(false)
          .build()
        AwsCall
          .run(retry, sleep, AwsCall.idempotentRetryable)(client.getVectors(req))
          .left
          .map(e => s"S3 Vectors get failed ${index.indexName}: $e")
          .flatMap(r =>
            EitherOps.traverse(r.vectors.asScala.toList)(v =>
              S3VectorsStore.fromDocument(v.metadata).map(v.key -> _)
            )
          )
      }
      .map(_.flatten.toMap)

  /** Score is `-distance` (higher is closer), ties broken by key; `topK` clamped to 1..MaxTopK. */
  def query(
      index: VectorIndex,
      q: Vector[Float],
      topK: Int,
      filter: Option[VectorFilter]
  ): Either[String, List[(String, Double)]] =
    val checked =
      if q.length != dimension then Left(s"query dimension ${q.length} != $dimension")
      else filter.fold(Right(None))(x => VectorFilter.validate(x).map(Some(_)))
    checked.flatMap { f =>
      val b = QueryVectorsRequest
        .builder()
        .vectorBucketName(vectorBucket)
        .indexName(index.indexName)
        .topK(Int.box(math.max(1, math.min(topK, VectorBatching.MaxTopK))))
        .queryVector(VectorData.fromFloat32(q.map(Float.box).asJava))
        .returnDistance(true)
        .returnMetadata(false)
      f.foreach(x => b.filter(S3VectorsStore.filterDocument(x)))
      AwsCall
        .run(retry, sleep, AwsCall.idempotentRetryable)(client.queryVectors(b.build()))
        .left
        .map(e => s"S3 Vectors query failed ${index.indexName}: $e")
        .map(
          _.vectors.asScala.toList
            .map(v => v.key -> -Option(v.distance).fold(0.0)(_.toDouble))
            .sortBy((k, s) => (-s, k))
        )
    }

object S3VectorsStore:
  /** GetVectors keys per call (UNVERIFIED this run; 100 is conservative). */
  val MaxGetKeys: Int = 100

  def value(v: MetaValue): Document = v match
    case MetaValue.Str(s) => Document.fromString(s)
    case MetaValue.Num(n) => Document.fromNumber(n)
    case MetaValue.StrList(vs) => Document.fromList(vs.map(Document.fromString).asJava)

  def fromValue(k: String, d: Document): Either[String, MetaValue] =
    if d.isString then Right(MetaValue.Str(d.asString))
    else if d.isNumber then Right(MetaValue.Num(d.asNumber.longValue))
    else if d.isList && d.asList.asScala.forall(_.isString) then
      Right(MetaValue.StrList(d.asList.asScala.toList.map(_.asString)))
    else Left(s"unsupported metadata value type for $k")

  def fromDocument(d: Document): Either[String, Map[String, MetaValue]] =
    if d == null || d.isNull then Right(Map.empty)
    else if !d.isMap then Left("metadata is not a map")
    else
      EitherOps
        .traverse(d.asMap.asScala.toList.sortBy(_._1))((k, v) => fromValue(k, v).map(k -> _))
        .map(_.toMap)

  def toInput(r: VectorRecord): PutInputVector = PutInputVector
    .builder()
    .key(r.key)
    .data(VectorData.fromFloat32(r.data.map(Float.box).asJava))
    .metadata(
      Document.fromMap(r.metadata.toList.sortBy(_._1).map((k, v) => k -> value(v)).toMap.asJava)
    )
    .build()

  private def op(field: String, name: String, v: Document): Document =
    Document.fromMap(Map(field -> Document.fromMap(Map(name -> v).asJava)).asJava)

  /** `{"f": {"$eq": v}}`, `{"f": {"$in": [..]}}`, `{"f": {"$gte": n}}`, `{"f": {"$lte": n}}`, and
    * `{"$and": [..]}`; numeric values are JSON numbers.
    */
  def filterDocument(f: VectorFilter): Document = f match
    case VectorFilter.Eq(k, v) => op(k, "$eq", value(v))
    case VectorFilter.In(k, vs) => op(k, "$in", Document.fromList(vs.map(value).asJava))
    case VectorFilter.Gte(k, n) => op(k, "$gte", Document.fromNumber(n))
    case VectorFilter.Lte(k, n) => op(k, "$lte", Document.fromNumber(n))
    case VectorFilter.And(ts) =>
      Document.fromMap(Map("$and" -> Document.fromList(ts.map(filterDocument).asJava)).asJava)
