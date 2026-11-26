package scholarchain.core

import upickle.default.*

/** Contract for evidence id scheme v2 (Graph-RAG runtime evidence) and the additive
  * [[EvidenceType]] values. Scheme v1 stays frozen.
  */
class EvidenceIdV2ContractSuite extends munit.FunSuite:

  private val w = Some(TimeWindow(2018, 2022))
  private val f1 = EvidenceFact("researcher:a", "degree", "3", "run:x")
  private val f2 = EvidenceFact("researcher:b", "degree", "5", "run:x")
  private def g(
      kind: String = "MetricRecord",
      key: String = "researcher:a",
      window: Option[TimeWindow] = w,
      subjects: Seq[String] = Seq("researcher:a", "researcher:b"),
      facts: Seq[EvidenceFact] = Seq(f1, f2)
  ) = EvidenceId.deriveGraph(kind, key, window, subjects, facts)

  test("graph v2 ids have the documented shape and exact digest") {
    val expected = "evidence:sc:v2:graph:" + StableHash.digest(
      "evidence:v2:graph",
      Seq("MetricRecord", "researcher:a", "2018-2022", "2", "researcher:a", "researcher:b", "2") ++
        Seq("researcher:a", "degree", "3", "run:x", "researcher:b", "degree", "5", "run:x")
    )
    assertEquals(g().value, expected)
    assert(g().value.matches("^evidence:sc:v2:graph:[0-9a-f]{32}$"))
    assertEquals(EvidenceId.parse(g().value), Right(g()))
    assert(g().isGraph && !g().isSemantic && !g().isSource)
  }

  test("graph v2 ids are order-insensitive and de-duplicated in subjects and facts") {
    assertEquals(g(subjects = Seq("researcher:b", "researcher:a", "researcher:b")), g())
    assertEquals(g(facts = Seq(f2, f1, f2)), g())
  }

  test("graph v2 ids separate every input, including subject/fact boundaries") {
    val base = g()
    assertNotEquals(g(kind = "MetricRank"), base)
    assertNotEquals(g(key = "researcher:b"), base)
    assertNotEquals(g(window = None), base)
    assertNotEquals(g(window = Some(TimeWindow(2018, 2023))), base)
    assertNotEquals(g(subjects = Seq("researcher:a")), base)
    assertNotEquals(g(facts = Seq(f1)), base)
    assertNotEquals(g(facts = Seq(f1.copy(runId = "run:y"), f2)), base)
    // A subject that looks like a flattened fact never collides with a real fact.
    val tricky = EvidenceFact("s", "n", "v", "r")
    assertNotEquals(
      g(subjects = Seq("s", "n", "v", "r"), facts = Nil),
      g(subjects = Nil, facts = Seq(tricky))
    )
    // Field content cannot shift between fact fields.
    assertNotEquals(
      g(facts = Seq(EvidenceFact("a|b", "c", "d", "e"))),
      g(facts = Seq(EvidenceFact("a", "b|c", "d", "e")))
    )
  }

  test("semantic v2 ids have the documented shape and exact digest") {
    val sha = StableHash.sha256Hex("some text")
    val id = EvidenceId.deriveSemantic("profiles", "vk-1", sha, "model-v1")
    assertEquals(
      id.value,
      "evidence:sc:v2:semantic:" +
        StableHash.digest("evidence:v2:semantic", Seq("profiles", "vk-1", sha, "model-v1"))
    )
    assert(id.isSemantic && !id.isGraph && !id.isSource)
    assertEquals(EvidenceId.parse(id.value), Right(id))
    assertNotEquals(EvidenceId.deriveSemantic("profiles", "vk-1", sha, "model-v2"), id)
    assertNotEquals(EvidenceId.deriveSemantic("chunks", "vk-1", sha, "model-v1"), id)
  }

  test("graph and semantic domains never share an id for the same parts") {
    val s = EvidenceId.deriveSemantic("a", "b", "c", "d")
    val gr = EvidenceId.deriveGraph("a", "b", None, Nil, Nil)
    assertNotEquals(s.value.split(':').last, gr.value.split(':').last)
  }

  test("v1 evidence ids are unchanged and still parse; rag-local ids are rejected") {
    val v1 = EvidenceId.derive(EvidenceType.SourceRecord, "w", "ds", "rec", "c")
    assertEquals(
      v1.value,
      "evidence:sc:v1:" + StableHash.digest(
        "evidence:v1",
        Seq("source_record", "w", "ds", "rec", StableHash.sha256Hex("c"))
      )
    )
    assert(v1.isSource && !v1.isGraph && !v1.isSemantic)
    assertEquals(EvidenceId.parse(v1.value), Right(v1))
    for bad <- List(
        "ev:g:" + "0" * 32,
        "ev:s:" + "0" * 32,
        "evidence:sc:v2:" + "0" * 32,
        "evidence:sc:v2:graph:" + "0" * 31,
        "evidence:sc:v2:other:" + "0" * 32,
        "evidence:sc:v2:graph:" + "A" * 32
      )
    do assert(EvidenceId.parse(bad).isLeft, bad)
  }

  test("v2 ids round-trip through the EvidenceId codec and join GraphEdge evidence lists") {
    val ids = List(g(), EvidenceId.deriveSemantic("i", "k", "s", "m"))
    assertEquals(read[List[EvidenceId]](write(ids)), ids)
    val edge = GraphEdge(
      1,
      GraphEdgeId.derive("COAUTHOR", "a", "b", false, "p", ids),
      "COAUTHOR",
      "a",
      "b",
      false,
      "p",
      ids,
      Nil
    )
    assertEquals(read[GraphEdge](write(edge)), edge)
  }

  test("EvidenceType adds graph_fact and semantic_context; old wire values are unchanged") {
    assertEquals(write(EvidenceType.GraphFact), "\"graph_fact\"")
    assertEquals(write(EvidenceType.SemanticContext), "\"semantic_context\"")
    assertEquals(read[EvidenceType]("\"semantic_context\""), EvidenceType.SemanticContext)
    assertEquals(
      EvidenceType.values.map(_.wire).toList,
      List(
        "graph_node",
        "graph_edge",
        "source_record",
        "text_chunk",
        "graph_fact",
        "semantic_context"
      )
    )
    assertEquals(
      EvidenceType.values.filter(_.isSemantic).toList,
      List(EvidenceType.SemanticContext)
    )
  }

  test("EvidenceFact wire shape") {
    assertEquals(
      write(f1),
      """{"subjectId":"researcher:a","name":"degree","value":"3","runId":"run:x"}"""
    )
    assertEquals(read[EvidenceFact](write(f1)), f1)
  }
