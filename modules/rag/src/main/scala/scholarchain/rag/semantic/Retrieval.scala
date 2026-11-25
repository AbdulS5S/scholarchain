package scholarchain.rag.semantic

import scholarchain.storage.*

/** One vector hit, fetched back through its ordinary S3 pointer with hash verification. `score` is
  * vector similarity: ranking context only, never a count or graph metric.
  */
final case class SemanticHit(
    vectorKey: String,
    index: VectorIndex,
    score: Double,
    docType: String,
    entityIds: List[String],
    s3Ref: String,
    textSha256: String,
    modelVersion: String,
    runId: String,
    text: String
)

final case class RetrievalResult(
    index: VectorIndex,
    modelVersion: String,
    hits: List[SemanticHit],
    rejected: List[RejectedRecord]
)

/** Vector retrieval through storage ports only. Enforces the index's bound embedding model on the
  * query and on every hit, and drops hits whose text cannot be fetched and verified.
  */
final class SemanticRetriever(
    store: VectorStore & VectorMetadataReader,
    objects: ObjectStore,
    registry: EmbeddingModelRegistry
):
  def search(
      index: VectorIndex,
      query: String,
      embedder: Embedder,
      topK: Int,
      filter: Option[VectorFilter] = None
  ): Either[String, RetrievalResult] =
    for
      model <- registry.checkQuery(index, embedder.model)
      qv <- embedder
        .embed(List(query))
        .flatMap(
          _.headOption.toRight("embedder returned no query vector")
        )
      modelFilter = VectorFilter.Eq("modelVersion", MetaValue.Str(model.render))
      f = filter.fold[VectorFilter](modelFilter)(u => VectorFilter.And(List(modelFilter, u)))
      raw <- store.query(index, qv, topK, Some(f))
      mds <- store.getMetadata(index, raw.map(_._1))
    yield
      val checked = raw.map { (key, score) =>
        def rej(e: String) = RejectedRecord(key, e.takeWhile(_ != ' '), e)
        val r = for
          md <- mds.get(key).toRight(s"VECTOR_NOT_FOUND $key")
          _ <- registry.checkHit(index, str(md, "modelVersion"))
          text <- SemanticText.fetch(objects, key, md)
        yield SemanticHit(
          vectorKey = key,
          index = index,
          score = score,
          docType = str(md, "documentType").getOrElse(""),
          entityIds = entityIds(md),
          s3Ref = str(md, "s3Ref").getOrElse(""),
          textSha256 = str(md, "textSha256").getOrElse(""),
          modelVersion = model.render,
          runId = str(md, "runId").getOrElse(""),
          text = text
        )
        r.left.map(rej)
      }
      RetrievalResult(
        index,
        model.render,
        checked.collect { case Right(h) => h },
        checked.collect { case Left(r) => r }
      )

  private def str(md: Map[String, MetaValue], k: String): Option[String] =
    md.get(k).collect { case MetaValue.Str(v) => v }

  private def entityIds(md: Map[String, MetaValue]): List[String] =
    (List("entityId", "researcherId", "communityId").flatMap(str(md, _)) ++
      List("topicIds", "institutionIds").flatMap(k =>
        md.get(k).toList.collect { case MetaValue.StrList(vs) => vs }.flatten
      )).distinct.sorted
