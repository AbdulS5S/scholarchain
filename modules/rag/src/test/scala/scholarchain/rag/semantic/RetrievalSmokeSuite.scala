package scholarchain.rag.semantic

import scholarchain.storage.*
import SemanticFixtures.*

/** Retrieval smoke test: a small fixed corpus goes through the storage ingestor into the in-memory
  * vector store with the local-test model; known queries must find known neighbours, and every hit
  * must fetch back its S3 text through the pointer with hash verification. Smoke corpus, not an
  * evaluation set.
  */
class RetrievalSmokeSuite extends munit.FunSuite:
  private val emb = new LocalHashEmbedder(
    EmbeddingModelRegistry.LocalHashSeed,
    EmbeddingModelRegistry.LocalHashDimension
  )
  private val TopK = 3

  private def ok[A](e: Either[String, A]): A = e.fold(err => fail(err), identity)

  private val researcherDocs = people.zipWithIndex.map((p, i) =>
    ok(Templates.researcherProfile(p.facts(i + 1.0, 0.1 * (i + 1)), ctx))
  )
  private val communityDocs = communities.map(c => ok(Templates.communityProfile(c, ctx)))
  private val topicDocs = topicSummaries.map(t => ok(Templates.topicSummary(t, ctx))) ++
    people.map(p => ok(Templates.institutionSummary(instFacts(p), ctx)))

  final class Env:
    val objects = new InMemoryObjectStore
    val store = new InMemoryVectorStore(emb.dimension)
    val ingestor = new EmbeddingIngestor(objects, new InMemoryKeyValueStore, store, sleep = _ => ())
    val retriever = new SemanticRetriever(store, objects, EmbeddingModelRegistry.localTest)
    List(researcherDocs, communityDocs, topicDocs).foreach { ds =>
      val docs = ds.map(_.toSemanticDocument)
      val rep = ok(ingestor.ingest(docs.head.index, run, docs, emb))
      assertEquals(rep.rejected, Nil)
      assertEquals(rep.written, docs.size)
    }

  private lazy val env = new Env

  private def keyOf(ds: List[RenderedDocument])(entity: String): String =
    ds.find(_.entityId == entity).get.key.value

  private val cases: List[(VectorIndex, String, String, String)] = List(
    (
      VectorIndex.ResearcherProfile,
      "surface code decoders quantum error correction",
      "Alice Qubit",
      keyOf(researcherDocs)(alice.id.value)
    ),
    (
      VectorIndex.ResearcherProfile,
      "coral bleaching ocean acidification",
      "Carol Reef",
      keyOf(researcherDocs)(carol.id.value)
    ),
    (
      VectorIndex.ResearcherProfile,
      "protein folding molecular dynamics pathways",
      "Bob Fold",
      keyOf(researcherDocs)(bob.id.value)
    ),
    (
      VectorIndex.TopicInstitutionSummary,
      "protein folding",
      "topic Protein folding",
      keyOf(topicDocs)(tFold.topicId)
    ),
    (
      VectorIndex.TopicInstitutionSummary,
      "graph neural networks",
      "topic Graph neural networks",
      keyOf(topicDocs)(tGnn.topicId)
    ),
    (
      VectorIndex.TopicInstitutionSummary,
      "marine science laboratory",
      "institution Marine Science Laboratory",
      keyOf(topicDocs)(iMarine.institutionId)
    ),
    (
      VectorIndex.CollaborationCommunity,
      "graph neural networks citation networks",
      "comm-graph",
      keyOf(communityDocs)("comm-graph")
    ),
    (
      VectorIndex.CollaborationCommunity,
      "quantum error correction surface codes",
      "comm-quantum",
      keyOf(communityDocs)("comm-quantum")
    )
  )

  test("smoke neighbours: expected researcher, topic, and community keys are in the top-k") {
    println(s"smoke-neighbours model=${emb.model.render} topK=$TopK")
    println("smoke | index | query | expected | rank | top1 score")
    val ranks = cases.map { (idx, q, label, expected) =>
      val res = ok(env.retriever.search(idx, q, emb, TopK))
      assertEquals(res.rejected, Nil)
      val keys = res.hits.map(_.vectorKey)
      val rank = keys.indexOf(expected) + 1
      println(f"smoke | ${idx.indexName} | $q | $label | $rank | ${res.hits.head.score}%.4f")
      assert(rank >= 1, s"$label not in top-$TopK for '$q': $keys")
      rank
    }
    println(
      f"smoke-summary hits@$TopK=${ranks.count(_ >= 1)}/${ranks.size} top1=${ranks.count(_ == 1)}/${ranks.size} mrr=${ranks.map(1.0 / _).sum / ranks.size}%.4f"
    )
  }

  test("every hit fetches back its S3 text through the pointer with hash verification") {
    val all = researcherDocs ++ communityDocs ++ topicDocs
    cases.foreach { (idx, q, _, _) =>
      val res = ok(env.retriever.search(idx, q, emb, TopK))
      res.hits.foreach { h =>
        val src = all.find(_.key.value == h.vectorKey).get
        assertEquals(h.text, src.text)
        assertEquals(h.textSha256, ContentHash.of(src.text.getBytes("UTF-8")))
        assertEquals(h.s3Ref, EmbeddingMetadata.textRef(idx, h.textSha256))
        assertEquals(h.modelVersion, emb.model.render)
        assertEquals(h.runId, run.value)
        assert(h.entityIds.contains(src.entityId))
      }
      val fetched =
        ok(SemanticText.fetchAll(env.store, env.objects, idx, res.hits.map(_.vectorKey)))
      assertEquals(fetched.map(_._2), res.hits.map(h => Right(h.text)))
    }
  }

  test(
    "query with a different model version is rejected; stored vectors of another model never surface"
  ) {
    val other = new LocalHashEmbedder(99L, emb.dimension)
    val e =
      env.retriever.search(VectorIndex.ResearcherProfile, "quantum", other, TopK).left.toOption.get
    assert(e.startsWith(EmbeddingModelRegistry.MismatchCode), e)
    val prod = new SemanticRetriever(env.store, env.objects, EmbeddingModelRegistry.production)
    assert(prod.search(VectorIndex.ResearcherProfile, "quantum", emb, TopK).isLeft)
    // A vector written under another model version, identical to the query vector.
    val src = researcherDocs.head.toSemanticDocument
    val alien = ProfileIdFor.alien
    val qv = emb.embed(List("zzalien token")).toOption.get.head
    val md = EmbeddingMetadata.build(src.copy(key = alien), "0" * 64, other.model)
    ok(env.store.putBatch(VectorIndex.ResearcherProfile, List(VectorRecord(alien, qv, md))))
    val res = ok(env.retriever.search(VectorIndex.ResearcherProfile, "zzalien token", emb, TopK))
    assert(!res.hits.exists(_.vectorKey == alien))
  }

  test("hit-level model check: a store that ignores filters still cannot surface an alien vector") {
    val e3 = new Env
    val other = new LocalHashEmbedder(99L, emb.dimension)
    val src = researcherDocs.head.toSemanticDocument
    val alien = ProfileIdFor.alien
    val qv = emb.embed(List("zzalien token")).toOption.get.head
    val md = EmbeddingMetadata.build(src.copy(key = alien), "0" * 64, other.model)
    ok(e3.store.putBatch(VectorIndex.ResearcherProfile, List(VectorRecord(alien, qv, md))))
    var seen = List.empty[Option[VectorFilter]]
    val leaky = new VectorStore with VectorMetadataReader:
      def put(index: VectorIndex, records: Seq[VectorRecord]) = e3.store.put(index, records)
      def query(index: VectorIndex, q: Vector[Float], topK: Int, filter: Option[VectorFilter]) =
        seen = filter :: seen
        e3.store.query(index, q, topK, None) // ignores the modelVersion filter
      def getMetadata(index: VectorIndex, keys: List[String]) = e3.store.getMetadata(index, keys)
    val r = new SemanticRetriever(leaky, e3.objects, EmbeddingModelRegistry.localTest)
    val res = ok(r.search(VectorIndex.ResearcherProfile, "zzalien token", emb, TopK))
    assert(seen.headOption.flatten.nonEmpty, "retriever must still send the model filter")
    assert(!res.hits.exists(_.vectorKey == alien))
    val rej = res.rejected.find(_.key == alien).get
    assertEquals(rej.reasonCode, EmbeddingModelRegistry.MismatchCode)
    assert(res.hits.forall(_.modelVersion == emb.model.render))
  }

  test("tampered S3 text is rejected with a reason code, not returned") {
    val e2 = new Env
    val target = keyOf(researcherDocs)(alice.id.value)
    val md = ok(e2.store.getMetadata(VectorIndex.ResearcherProfile, List(target)))(target)
    val tampered = new ObjectStore:
      def putIfAbsent(meta: ObjectMeta, bytes: Array[Byte]) = e2.objects.putIfAbsent(meta, bytes)
      def list(prefix: String) = e2.objects.list(prefix)
      def get(key: String) =
        e2.objects
          .get(key)
          .map((m, b) =>
            if md.get("s3Ref").contains(MetaValue.Str(key)) then (m, "forged".getBytes("UTF-8"))
            else (m, b)
          )
    val r = new SemanticRetriever(e2.store, tampered, EmbeddingModelRegistry.localTest)
    val res = ok(
      r.search(
        VectorIndex.ResearcherProfile,
        "surface code decoders quantum error correction",
        emb,
        TopK
      )
    )
    assert(!res.hits.exists(_.vectorKey == target))
    assertEquals(res.rejected.map(r => (r.key, r.reasonCode)), List(target -> "HASH_MISMATCH"))
  }

private object ProfileIdFor:
  val alien: String =
    scholarchain.core.ProfileId.derive("alien", "v", "researcher_profile", None, "alien").value
