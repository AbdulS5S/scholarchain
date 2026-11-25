package scholarchain.rag.semantic

import scholarchain.storage.*
import EmbeddingModelRegistry.*

class EmbeddingModelSuite extends munit.FunSuite:
  private val local = new LocalHashEmbedder(LocalHashSeed, LocalHashDimension)

  test("registered model versions: production Titan (UNVERIFIED) and local-test hash model") {
    assertEquals(TitanTextV2.render, "amazon.titan-embed-text-v2:0@dim1024-norm")
    assertEquals(TitanTextV2.ref.dimension, 1024)
    assertEquals(TitanTextV2.verified, false)
    assertEquals(LocalHashV1.render, "local-test/hash-bow@v1-seed20261125")
    assertEquals(LocalHashV1.ref, local.model)
    assertEquals(LocalHashV1.seed, Some(20261125L))
    assert(EmbeddingModelRef.validate(TitanTextV2.ref).isRight)
    assert(EmbeddingModelRef.validate(LocalHashV1.ref).isRight)
  }

  test("local embedder is deterministic, normalized, seed-dependent, and does not echo input") {
    val a = local.embed(List("quantum error correction", "coral reef")).toOption.get
    val b = local.embed(List("quantum error correction", "coral reef")).toOption.get
    assertEquals(a, b)
    a.foreach(v => assertEqualsDouble(math.sqrt(v.map(x => x.toDouble * x).sum), 1.0, 1e-5))
    val other = new LocalHashEmbedder(1L, LocalHashDimension)
    assertNotEquals(other.embed(List("quantum error correction")).toOption.get.head, a.head)
    assertNotEquals(other.model.render, local.model.render)
    val secret = "the and of SECRET-PAYLOAD"
    val err = local.embed(List("fine text", "!!! ...")).left.toOption.get
    assert(!err.contains("!!!"), err)
    assert(local.embed(List(secret)).isRight)
  }

  test("registry refuses rebinding a version, wrong prefixes, and unknown models") {
    val r = production
    assert(r.register(TitanTextV2.copy(ref = TitanTextV2.ref.copy(dimension = 512))).isLeft)
    assert(r.register(LocalHashV1.copy(seed = Some(1L))).isLeft)
    assert(r.register(TitanTextV2).isRight)
    val fakeProd = RegisteredModel(
      EmbeddingModelRef("local-test/x", "v1", 8),
      ModelKind.Production,
      None,
      true,
      ""
    )
    assert(r.register(fakeProd).isLeft)
    val fakeLocal =
      RegisteredModel(EmbeddingModelRef("amazon.x", "v1", 8), ModelKind.LocalTest, None, true, "")
    assert(r.register(fakeLocal).isLeft)
    assert(r.bind(VectorIndex.ResearcherProfile, "nope@v1").isLeft)
    assert(empty.modelFor(VectorIndex.ResearcherProfile).isLeft)
  }

  test("query-time model-version mismatch is rejected; local models are refused for production") {
    VectorIndex.values.foreach { idx =>
      assert(localTest.checkQuery(idx, local.model).isRight)
      val e = production.checkQuery(idx, local.model).left.toOption.get
      assert(e.startsWith(MismatchCode), e)
      assert(localTest.checkQuery(idx, local.model.copy(version = "v2-seed20261125")).isLeft)
      assert(production.requireProduction(idx).isRight)
      assert(localTest.requireProduction(idx).left.toOption.get.startsWith("LOCAL_TEST_MODEL"))
      assert(localTest.checkHit(idx, Some(LocalHashV1.render)).isRight)
      assert(localTest.checkHit(idx, Some(TitanTextV2.render)).isLeft)
      assert(localTest.checkHit(idx, None).isLeft)
    }
  }
