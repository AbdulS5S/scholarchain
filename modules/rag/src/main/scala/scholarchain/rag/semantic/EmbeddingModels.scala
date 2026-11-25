package scholarchain.rag.semantic

import scholarchain.core.*
import scholarchain.storage.*

import java.nio.charset.StandardCharsets.UTF_8

enum ModelKind:
  /** May serve production queries. */
  case Production

  /** Deterministic local model for tests and smoke runs; never valid for production indexes. */
  case LocalTest

/** A registered embedding model. `verified = false` means the model id and dimension were not
  * checked against provider documentation in the run that registered them.
  */
final case class RegisteredModel(
    ref: EmbeddingModelRef,
    kind: ModelKind,
    seed: Option[Long],
    verified: Boolean,
    note: String
):
  def render: String = ref.render

/** Embedding model registry and per-index bindings.
  *
  * Version bump rules:
  *   1. `EmbeddingModelRef.render` (`<modelId>@<version>`) is the stored `modelVersion`. A
  *      registered render is immutable: re-registering it with a different dimension, kind, or seed
  *      is refused.
  *   2. Any change to provider model id, model revision, output dimension, normalization, input
  *      truncation, or (for the local model) hash algorithm, tokenizer, stopwords, or seed is a new
  *      `version`.
  *   3. An index serves exactly one bound model. Queries embedded with another model, and hits
  *      whose stored `modelVersion` differs from the binding, are refused
  *      (`MODEL_VERSION_MISMATCH`).
  *   4. A model bump re-embeds unchanged text under the same keys (storage records
  *      `previousModelVersion`); changed text always gets a new key.
  *   5. Local-test model ids must start with `local-test/` and production ids must not, so local
  *      vectors cannot be mistaken for production vectors.
  */
final class EmbeddingModelRegistry private (
    val models: Map[String, RegisteredModel],
    val bindings: Map[VectorIndex, String]
):
  import EmbeddingModelRegistry.*

  def lookup(render: String): Option[RegisteredModel] = models.get(render)

  def register(m: RegisteredModel): Either[String, EmbeddingModelRegistry] =
    for
      _ <- EmbeddingModelRef.validate(m.ref)
      _ <- Ids.cond(
        m.kind match
          case ModelKind.LocalTest => m.ref.modelId.startsWith(LocalPrefix)
          case ModelKind.Production => !m.ref.modelId.startsWith(LocalPrefix)
        ,
        s"model id prefix '$LocalPrefix' must be used exactly for local-test models"
      )
      _ <- models.get(m.render) match
        case Some(prev) if prev != m =>
          Left(s"MODEL_VERSION_IMMUTABLE ${m.render} already registered")
        case _ => Right(())
    yield new EmbeddingModelRegistry(models.updated(m.render, m), bindings)

  def bind(index: VectorIndex, render: String): Either[String, EmbeddingModelRegistry] =
    lookup(render)
      .toRight(s"UNKNOWN_MODEL $render")
      .map(_ => new EmbeddingModelRegistry(models, bindings.updated(index, render)))

  def modelFor(index: VectorIndex): Either[String, RegisteredModel] =
    bindings.get(index).flatMap(lookup).toRight(s"NO_MODEL_BOUND ${index.indexName}")

  /** For production composition: refuses unbound indexes and local-test models. */
  def requireProduction(index: VectorIndex): Either[String, RegisteredModel] =
    modelFor(index).flatMap(m =>
      if m.kind == ModelKind.Production then Right(m)
      else Left(s"LOCAL_TEST_MODEL ${m.render} is not valid for production ${index.indexName}")
    )

  /** Query-time check: the query embedder must be exactly the bound model. */
  def checkQuery(index: VectorIndex, query: EmbeddingModelRef): Either[String, RegisteredModel] =
    modelFor(index).flatMap(m =>
      if m.ref == query then Right(m)
      else
        Left(s"$MismatchCode index ${index.indexName} bound to ${m.render}, query ${query.render}")
    )

  /** Hit-time check against the stored `modelVersion` metadata value. */
  def checkHit(index: VectorIndex, stored: Option[String]): Either[String, Unit] =
    modelFor(index).flatMap(m =>
      if stored.contains(m.render) then Right(())
      else Left(s"$MismatchCode stored ${stored.getOrElse("<none>")} != bound ${m.render}")
    )

object EmbeddingModelRegistry:
  val LocalPrefix: String = "local-test/"
  val MismatchCode: String = "MODEL_VERSION_MISMATCH"

  /** Intended production model: Amazon Bedrock Titan Text Embeddings V2, 1024 dimensions,
    * normalized output. Model id and dimension are UNVERIFIED (no provider documentation checked).
    */
  val TitanTextV2: RegisteredModel = RegisteredModel(
    EmbeddingModelRef("amazon.titan-embed-text-v2:0", "dim1024-norm", 1024),
    ModelKind.Production,
    None,
    verified = false,
    note = "UNVERIFIED: Bedrock model id and 1024-dimension output not checked against docs"
  )

  val LocalHashSeed: Long = 20261125L
  val LocalHashDimension: Int = 256

  /** Deterministic local model; its ref equals `LocalHashEmbedder(LocalHashSeed, 256).model`. */
  val LocalHashV1: RegisteredModel = RegisteredModel(
    LocalHashEmbedder.ref(LocalHashSeed, LocalHashDimension),
    ModelKind.LocalTest,
    Some(LocalHashSeed),
    verified = true,
    note = "test and smoke runs only; hashed bag of words, not semantic"
  )

  val empty: EmbeddingModelRegistry = new EmbeddingModelRegistry(Map.empty, Map.empty)

  private def withAll(m: RegisteredModel): EmbeddingModelRegistry =
    VectorIndex.values.foldLeft(
      empty.register(TitanTextV2).flatMap(_.register(LocalHashV1)).fold(e => sys.error(e), identity)
    )((r, i) => r.bind(i, m.render).fold(e => sys.error(e), identity))

  /** Every required index bound to the intended production model. */
  def production: EmbeddingModelRegistry = withAll(TitanTextV2)

  /** Every required index bound to the local deterministic model. */
  def localTest: EmbeddingModelRegistry = withAll(LocalHashV1)

/** Deterministic hashed bag-of-words embedder (local tests and smoke runs only).
  *
  * Tokens: `StableHash.normalizeTextV2` words of length >= 2 that are not stopwords. Each distinct
  * token adds `1 + ln(tf)` at index `h mod dimension` with sign from one hash bit, where `h` is the
  * SHA-256 of `"<seed>:<token>"`. Vectors are L2-normalized, so dot product is cosine similarity.
  * Errors never echo input text (storage writes them into RunLedger).
  */
final class LocalHashEmbedder(val seed: Long, val dimension: Int) extends Embedder:
  val model: EmbeddingModelRef = LocalHashEmbedder.ref(seed, dimension)

  def embedOne(text: String): Either[String, Vector[Float]] =
    val toks = LocalHashEmbedder.tokens(text)
    if toks.isEmpty then Left("EMPTY_TEXT no embeddable tokens")
    else
      val acc = Array.fill(dimension)(0.0)
      toks.groupMapReduce(identity)(_ => 1)(_ + _).toList.sortBy(_._1).foreach { (t, tf) =>
        val h = ContentHash.digest(s"$seed:$t".getBytes(UTF_8))
        val i = (((h(0) & 0xff) << 24 | (h(1) & 0xff) << 16 | (h(2) & 0xff) << 8 | (h(
          3
        ) & 0xff)).toLong & 0xffffffffL) % dimension
        val sign = if (h(4) & 1) == 0 then 1.0 else -1.0
        acc(i.toInt) += sign * (1.0 + math.log(tf.toDouble))
      }
      val norm = math.sqrt(acc.map(x => x * x).sum)
      if norm == 0.0 then Left("ZERO_VECTOR hash collisions cancelled every token")
      else Right(acc.toVector.map(x => (x / norm).toFloat))

  def embed(texts: List[String]): Either[String, List[Vector[Float]]] =
    Ids.seq(texts.zipWithIndex.map((t, i) => embedOne(t).left.map(e => s"$e (text #$i)")))

object LocalHashEmbedder:
  def ref(seed: Long, dimension: Int): EmbeddingModelRef =
    EmbeddingModelRef(s"${EmbeddingModelRegistry.LocalPrefix}hash-bow", s"v1-seed$seed", dimension)

  val Stopwords: Set[String] = Set(
    "a",
    "an",
    "and",
    "are",
    "as",
    "at",
    "be",
    "by",
    "for",
    "from",
    "in",
    "is",
    "it",
    "of",
    "on",
    "or",
    "the",
    "to",
    "with",
    "none",
    "recorded"
  )

  def tokens(text: String): List[String] =
    StableHash.normalizeTextV2(text).split(' ').toList.filter(t => t.length >= 2 && !Stopwords(t))
