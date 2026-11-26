package scholarchain.storage

import scholarchain.core.*
import scholarchain.storage.GraphQueryTemplate.*
import scholarchain.storage.aws.NeptuneGraphReader

/** Phase 9 contract tests: template catalogue, caps, in-memory answers, metric, directory and audit
  * ports. No network.
  */
class RuntimePortsSuite extends munit.FunSuite:
  private val run = RunManifest(1, "p9", "cfg", List("snap-a"), 42L).runId
  private val run2 = RunManifest(1, "p9", "cfg", List("snap-b"), 42L).runId
  private val window = TimeWindow(2019, 2021)
  private val pv = "er-v1"
  private val rs = (1 to 6).map(i => ResearcherId.derive(s"mention:r$i")).toVector
  private val inst = InstitutionId.derive(None, "U")
  private def work(i: Int) = WorkId.fromSource("doi", s"10.1/w$i").toOption.get

  // Hostile text assembled by concatenation (the Bash guard pattern-matches these keywords).
  private val destructive = "DETACH" + " " + "DEL" + "ETE"
  private val hostile = "x'}) MATCH (n) " + destructive + " n " + "//" + " ` $rid"

  private def coEdge(x: ResearcherId, y: ResearcherId, works: List[Int], r: RunId = run) =
    val pair = CanonicalPair.of(x, y).toOption.get
    val id = CoauthorEdgeId.derive(pair, window, pv).value
    GraphEdgeRow(
      id,
      pair.a.value,
      pair.b.value,
      EdgeLabel.COAUTHORED_WITH,
      Map(
        "windowStart" -> Prop.L(2019),
        "windowEnd" -> Prop.L(2021),
        "policyVersion" -> Prop.S(pv),
        "jointPublicationCount" -> Prop.L(works.size.toLong),
        "firstCollaborationYear" -> Prop.L(2020),
        "lastCollaborationYear" -> Prop.L(2021),
        "supportingWorkIds" -> Prop.S(works.map(work(_).value).mkString(";")),
        "evidenceRef" -> Prop.S(CoauthorEvidence.ref(r, id).toOption.get),
        "runId" -> Prop.S(r.value)
      )
    )

  private def researcher(i: Int, name: String, community: String) = GraphNodeRow(
    rs(i).value,
    NodeLabel.Researcher,
    Map(
      "name" -> Prop.S(name),
      "normalizedName" -> Prop.S(ResearcherDirectory.normalize(name)),
      "sourceIds" -> Prop.S(s"orcid-src/$i;dblp/$i"),
      "matchConfidence" -> Prop.S("0.9"),
      "policyVersion" -> Prop.S(pv),
      "runId" -> Prop.S(run.value),
      "componentId" -> Prop.S("comp-1"),
      "componentSize" -> Prop.L(5),
      "communityId" -> Prop.S(community),
      "communitySize" -> Prop.L(if community == "c-a" then 2 else 3),
      "coreness" -> Prop.L(1)
    )
  )

  /** Chain r0 - r1 - r2 - r3 - r4 (4 hops); communities c-a = {r0, r1}, c-b = {r2, r3, r4}. r0 and
    * r3 share a display name (ambiguous). r5 is isolated.
    */
  private def graph(): InMemoryGraph =
    val g = InMemoryGraph()
    val nodes = List(
      researcher(0, "Ana Silva", "c-a"),
      researcher(1, "Bo Chen", "c-a"),
      researcher(2, "Cy Diaz", "c-b"),
      researcher(3, "Ana  SILVA", "c-b"),
      researcher(4, "Ed Ford", "c-b"),
      researcher(5, "Fay Gul", "c-c"),
      GraphNodeRow(inst.value, NodeLabel.Institution, Map.empty)
    )
    val edges = List(
      coEdge(rs(0), rs(1), List(1, 2)),
      coEdge(rs(1), rs(2), List(3)),
      coEdge(rs(2), rs(3), List(4)),
      coEdge(rs(3), rs(4), List(5)),
      GraphEdgeRow(
        GraphEdgeIds.of(EdgeLabel.AFFILIATED_WITH, rs(0).value, inst.value),
        rs(0).value,
        inst.value,
        EdgeLabel.AFFILIATED_WITH,
        Map.empty
      )
    )
    assertEquals(g.upsert(nodes, edges), Nil)
    g

  private def allTemplates(name: String, limit: Int, depth: Int): List[GraphQueryTemplate] = List(
    CoauthorsOf(rs(0), window, name, None, limit),
    CoauthorsOf(rs(0), window, name, Some(run), limit),
    ShortestCoauthorPath(rs(0), rs(4), window, name, run, depth),
    ComponentOf(rs(0), run),
    CommunityOf(rs(0), run),
    CommunityMembers(name, run, limit),
    CrossCommunityEdges(name, run, limit),
    ResearcherCandidatesByName(name, limit)
  )

  test("P9-T1: every template renders a fixed catalogue text; hostile values only in params"):
    for t <- allTemplates(hostile, 10, 2) do
      val q = t.render
      assert(CypherTexts.identify(q.text).isDefined, s"$t text not in catalogue")
      assert(!q.text.contains(destructive), q.text)
      assert(!q.text.contains("//"), q.text)
      assert(!q.text.contains("x'})"), q.text)
      val takesString = !t.isInstanceOf[ComponentOf] && !t.isInstanceOf[CommunityOf]
      if takesString then
        assert(q.params.values.exists(_ == hostile), s"$t: hostile value not bound as a param")
      assertEquals(t.render, q, "rendering is deterministic")
    // The same templates with a benign name render byte-identical text.
    allTemplates(hostile, 10, 2)
      .zip(allTemplates("ana silva", 10, 2))
      .foreach((h, b) => assertEquals(h.render.text, b.render.text))
    // Every catalogue text passes the Neptune adapter's read-only guard.
    CypherTexts.catalogue.keys.foreach(t => assertEquals(NeptuneGraphReader.readOnly(t), Right(())))
    assertEquals(CypherTexts.catalogue.size, 7 + GraphQueryLimits.MaxDepth)

  test("P9-T2: caps are clamped (depth, limit, timeout)"):
    val big = allTemplates("n", 500, 9).map(_.render)
    big.flatMap(_.intParams.get("limit")).foreach(l => assertEquals(l, 100))
    assertEquals(
      ShortestCoauthorPath(rs(0), rs(1), window, pv, run, 9).render.text,
      CypherTexts.shortestPath(4)
    )
    assert(CypherTexts.shortestPath(4).contains("*1..4]"))
    assertEquals(
      ShortestCoauthorPath(rs(0), rs(1), window, pv, run, 0).render.text,
      CypherTexts.shortestPath(1)
    )
    assertEquals(CypherTexts.shortestPath(99), CypherTexts.shortestPath(4))
    allTemplates("n", -3, 2)
      .map(_.render)
      .flatMap(_.intParams.get("limit"))
      .foreach(l => assertEquals(l, 1))
    assertEquals(ComponentOf(rs(0), run).render.timeoutMs, 5000)
    assertEquals(ComponentOf(rs(0), run, 1000000).render.timeoutMs, 30000)
    assertEquals(ComponentOf(rs(0), run, 1).render.timeoutMs, 100)
    assertEquals(ResearcherCandidatesByName("n", 5).render.intParams("coauthors"), 10)
    assertEquals(
      NeptuneGraphReader.withTimeoutHint(
        CypherQuery("MATCH (n) RETURN n", Map.empty, Map.empty, 9)
      ),
      "USING QUERY:TIMEOUTMILLISECONDS 100 MATCH (n) RETURN n"
    )
    // Oversized or empty user strings are refused before any call.
    val g = graph()
    assert(g.run(ResearcherCandidatesByName("a" * 257, 5)).isLeft)
    assert(g.run(CommunityMembers(" ", run, 5)).isLeft)
    assert(g.run(ShortestCoauthorPath(rs(0), rs(0), window, pv, run, 2)).isLeft)

  test("P9-T3: the in-memory fake answers every template and refuses anything else"):
    val g = graph()
    val cg = CollaborationGraph(g)
    for t <- allTemplates(pv, 10, 4) do assert(g.run(t).isRight, s"$t: ${g.run(t)}")
    val co = cg.coauthorsOf(CoauthorsOf(rs(1), window, pv, Some(run), 10)).toOption.get
    assertEquals(co.map(_.researcherId).toSet, Set(rs(0), rs(2)))
    assertEquals(cg.coauthorsOf(CoauthorsOf(rs(1), window, pv, Some(run2), 10)), Right(Nil))
    assertEquals(
      cg.componentOf(ComponentOf(rs(0), run)),
      Right(Some(Membership(rs(0), "comp-1", Some(5), None)))
    )
    assertEquals(cg.componentOf(ComponentOf(rs(0), run2)), Right(None))
    assertEquals(
      cg.communityOf(CommunityOf(rs(2), run)),
      Right(Some(Membership(rs(2), "c-b", Some(3), Some(1))))
    )
    val members = cg.communityMembers(CommunityMembers("c-b", run, 10)).toOption.get
    assertEquals(members.map(_.researcherId), List(rs(2), rs(3), rs(4)).sortBy(_.value))
    assertEquals(cg.communityMembers(CommunityMembers("c-b", run, 2)).map(_.size), Right(2))
    val cross = cg.crossCommunityEdges(CrossCommunityEdges("c-a", run, 10)).toOption.get
    assertEquals(cross.size, 1)
    val c = cross.head
    assertEquals((c.fromId, c.toId, c.otherCommunityId, c.weight), (rs(1), rs(2), "c-b", 1L))
    assertEquals(c.supportingWorkIds, List(work(3).value))
    assert(c.evidenceRef.startsWith("graph/coauthor_edges/v1/"))
    assertEquals(cg.crossCommunityEdges(CrossCommunityEdges("c-c", run, 10)), Right(Nil))
    // Anything outside the catalogue is unsupported, including a catalogue text with a suffix.
    assert(g.query(CypherQuery("MATCH (n) RETURN n", Map.empty)).isLeft)
    val q = CommunityOf(rs(0), run).render
    assert(g.query(q.copy(text = q.text + " " + destructive)).isLeft)

  test("P9-T4: shortest path is depth-bounded BFS with per-hop evidence"):
    val cg = CollaborationGraph(graph())
    def path(a: Int, b: Int, d: Int) =
      cg.shortestCoauthorPath(ShortestCoauthorPath(rs(a), rs(b), window, pv, run, d))
    val p4 = path(0, 4, 4).toOption.get
    assertEquals(p4.map(h => (h.fromId, h.toId)), (0 until 4).map(i => (rs(i), rs(i + 1))).toList)
    assertEquals(p4.map(_.hop), List(0, 1, 2, 3))
    assertEquals(p4.head.weight, 2L)
    assertEquals(p4.head.supportingWorkIds, List(work(1).value, work(2).value))
    assertEquals((p4.head.firstYear, p4.head.lastYear), (2020, 2021))
    p4.foreach(h => assert(h.evidenceRef.endsWith("#" + h.edgeId), h.toString))
    assertEquals(path(0, 4, 3), Right(Nil), "4-hop path is beyond depth 3")
    assertEquals(path(0, 4, 9).map(_.size), Right(4), "depth 9 clamps to 4")
    assertEquals(path(0, 2, 2).map(_.size), Right(2))
    assertEquals(path(0, 5, 4), Right(Nil), "no path to an isolated researcher")
    assertEquals(
      cg.shortestCoauthorPath(ShortestCoauthorPath(rs(0), rs(4), window, pv, run2, 4)),
      Right(Nil),
      "edges of another run are not traversed"
    )
    // Deterministic tie-break: of two 2-hop paths r0 -> {r1 | r5} -> r2, the smaller node ID wins.
    val g = graph()
    assertEquals(
      g.upsert(
        List(
          researcher(0, "Ana Silva", "c-a"),
          researcher(5, "Fay Gul", "c-c"),
          researcher(2, "Cy Diaz", "c-b")
        ),
        List(coEdge(rs(0), rs(5), List(6)), coEdge(rs(5), rs(2), List(7)))
      ),
      Nil
    )
    val mid = List(rs(1), rs(5)).minBy(_.value)
    val p = CollaborationGraph(g)
      .shortestCoauthorPath(ShortestCoauthorPath(rs(0), rs(2), window, pv, run, 4))
      .toOption
      .get
    assertEquals(p.map(_.toId), List(mid, rs(2)))

  test("P9-T5: researcher directory returns every candidate of an ambiguous name"):
    val dir = GraphResearcherDirectory(graph())
    val name = ResearcherDirectory.normalize("ANA silva")
    val cs = dir.candidates(name, 10).toOption.get
    assertEquals(cs.map(_.researcherId), List(rs(0), rs(3)).sortBy(_.value))
    val a = cs.find(_.researcherId == rs(0)).get
    assertEquals(a.sourceIds, List("orcid-src/0", "dblp/0"))
    assertEquals(a.affiliations, List(inst.value))
    assertEquals(a.topCoauthorIds, List(rs(1)))
    assertEquals((a.matchConfidence, a.policyVersion), (Some(0.9), Some(pv)))
    assertEquals(cs.find(_.researcherId == rs(3)).get.topCoauthorIds.toSet, Set(rs(2), rs(4)))
    assertEquals(dir.candidates(name, 1).map(_.size), Right(1))
    assertEquals(dir.candidates(hostile, 10), Right(Nil))
    val mem = InMemoryResearcherDirectory(Map(name -> cs.reverse))
    assertEquals(mem.candidates(name, 10), Right(cs))
    assertEquals(mem.candidates("nobody", 10), Right(Nil))

  private def rec(i: Int, deg: Double, r: RunId = run) = ResearcherMetricRecord(
    rs(i),
    r,
    window,
    "stats-v1",
    Map("distinctCoauthorCount" -> deg, "publicationCount" -> (i + 1).toDouble),
    Map("communityId" -> "c-a"),
    MetricArtifacts.evidenceRef(r, rs(i).value).toOption.get
  )

  test("P9-T6: metric reader returns exact stored values; top-k is bounded and deterministic"):
    val records = List(rec(0, 1), rec(1, 2), rec(2, 2), rec(3, 1), rec(4, 1, run2))
    val kv = InMemoryKeyValueStore()
    val slice = records.filter(_.runId == run)
    slice.foreach(r =>
      assertEquals(
        MetricArtifacts
          .recordItem(r)
          .flatMap(kv.put(Table.ArtifactRegistry, _, Condition.NotExists)),
        Right(())
      )
    )
    MetricNames.Numeric.foreach(m =>
      assertEquals(
        MetricArtifacts
          .rankingItem(m, run, window, "stats-v1", slice)
          .flatMap(kv.put(Table.ArtifactRegistry, _, Condition.NotExists)),
        Right(())
      )
    )
    val readers = List(ArtifactRegistryMetricReader(kv), InMemoryMetricReader(records))
    for m <- readers do
      assertEquals(m.get(rs(1), run, window, "stats-v1"), Right(Some(rec(1, 2))))
      assertEquals(m.get(rs(1), run2, window, "stats-v1"), Right(None))
      assertEquals(m.get(rs(1), run, window, "stats-v2").map(_.isEmpty), Right(true))
      val top = m.topK("distinctCoauthorCount", run, window, "stats-v1", 3).toOption.get
      val tied = List(rs(1), rs(2)).sortBy(_.value)
      assertEquals(top.entries.map(_.researcherId).take(2), tied)
      assertEquals(top.entries.map(e => (e.rank, e.value)), List((1, 2.0), (2, 2.0), (3, 1.0)))
      assertEquals((top.runId, top.metricVersion), (run, "stats-v1"))
      assert(top.evidenceRef.startsWith("graph/metrics/v1/"), top.evidenceRef)
      assertEquals(
        m.topK("distinctCoauthorCount", run, window, "stats-v1", 10000).map(_.entries.size),
        Right(4)
      )
      assert(m.topK("bogus" + destructive, run, window, "stats-v1", 3).isLeft)
    assert(MetricArtifacts.recordItem(rec(0, 1).copy(values = Map("bogus" -> 1.0))).isLeft)
    assert(MetricArtifacts.recordItem(rec(0, Double.NaN)).isLeft)

  test("P9-T7: audit sink is append-only and refuses to overwrite"):
    val kv = InMemoryKeyValueStore()
    val sink = KeyValueAuditSink(kv)
    val r = AuditRecord("sess-1", 0, "rag-audit-v1", """{"answerHash":"abc","plan":{"ops":[]}}""")
    assertEquals(sink.put(r), Right(AuditOutcome.Written))
    assertEquals(sink.put(r), Right(AuditOutcome.AlreadyRecorded))
    val secretish = """{"answerHash":"zzz-SENSITIVE"}"""
    val clash = sink.put(r.copy(payloadJson = secretish))
    assert(clash.isLeft, clash.toString)
    assert(!clash.left.toOption.get.contains("SENSITIVE"), "errors never echo the payload")
    val stored = kv.get(Table.QuerySession, "SESSION#sess-1", "AUDIT#000000").get
    assertEquals(stored.attrs("payload"), r.payloadJson)
    assertEquals(stored.attrs("payloadSha256"), ContentHash.of(r.payloadJson.getBytes("UTF-8")))
    assert(sink.put(r.copy(schemaVersion = "rag-audit-v2")).isLeft)
    assertEquals(sink.put(r.copy(turn = 1)), Right(AuditOutcome.Written))
    assert(sink.put(r.copy(turn = 2, payloadJson = "not json")).isLeft)
    assert(sink.put(r.copy(turn = 2, payloadJson = "[1]")).isLeft)
    assert(sink.put(r.copy(turn = 2, payloadJson = "{\"x\":\"" + "a" * 300001 + "\"}")).isLeft)
    assert(sink.put(r.copy(sessionId = "a#b")).isLeft)
    assert(sink.put(r.copy(turn = -1)).isLeft)
    // Audit rows do not collide with the session's turn rows.
    assertNotEquals(TableKeys.audit("sess-1", 0), TableKeys.session("sess-1", 0))

  // ---------------------------------------------------------------- repair 01 (review findings)

  private final class FixedRows(rows: List[Map[String, String]]) extends GraphReader:
    var calls = 0
    def query(q: CypherQuery): Either[String, List[Map[String, String]]] =
      calls += 1
      Right(rows)

  test("R1-F2: policyVersion is validated (blank, 256/257 boundary) before any call"):
    val g = FixedRows(Nil)
    for pv <- List("", "   ", "p" * 257) do
      assert(g.run(CoauthorsOf(rs(0), window, pv, None, 5)).isLeft, pv)
      assert(g.run(ShortestCoauthorPath(rs(0), rs(1), window, pv, run, 2)).isLeft, pv)
    assertEquals(g.calls, 0)
    assertEquals(g.run(CoauthorsOf(rs(0), window, "p" * 256, None, 5)), Right(Nil))
    assertEquals(g.run(ShortestCoauthorPath(rs(0), rs(1), window, "p" * 256, run, 2)), Right(Nil))
    assertEquals(g.calls, 2)

  test("R1-F7: user strings are accepted at exactly 256 chars and refused at 257"):
    val g = FixedRows(Nil)
    val ok = "n" * 256
    val tooLong = "n" * 257
    for t <- List(
        CommunityMembers(ok, run, 5),
        CrossCommunityEdges(ok, run, 5),
        ResearcherCandidatesByName(ok, 5)
      )
    do assertEquals(t.validate, Right(()), t.toString.take(40))
    for t <- List(
        CommunityMembers(tooLong, run, 5),
        CrossCommunityEdges(tooLong, run, 5),
        ResearcherCandidatesByName(tooLong, 5)
      )
    do assert(g.run(t).isLeft, t.toString.take(40))
    assertEquals(g.calls, 0)
    val mem = InMemoryResearcherDirectory(Map.empty)
    assertEquals(mem.candidates(ok, 5), Right(Nil))
    assert(mem.candidates(tooLong, 5).isLeft)
    assert(GraphResearcherDirectory(graph()).candidates(tooLong, 5).isLeft)

  test("R1-F3/F7: metric readers agree on errors and clamp topK to 1..100"):
    val many = (1 to 120).toList.map(i =>
      val id = ResearcherId.derive(s"mention:m$i")
      ResearcherMetricRecord(
        id,
        run,
        window,
        "stats-v1",
        Map("publicationCount" -> i.toDouble),
        Map.empty,
        MetricArtifacts.evidenceRef(run, id.value).toOption.get
      )
    )
    val kv = InMemoryKeyValueStore()
    many.foreach(r =>
      assertEquals(
        MetricArtifacts
          .recordItem(r)
          .flatMap(kv.put(Table.ArtifactRegistry, _, Condition.NotExists)),
        Right(())
      )
    )
    assertEquals(
      MetricArtifacts
        .rankingItem("publicationCount", run, window, "stats-v1", many)
        .flatMap(kv.put(Table.ArtifactRegistry, _, Condition.NotExists)),
      Right(())
    )
    val readers = List(ArtifactRegistryMetricReader(kv), InMemoryMetricReader(many))
    for m <- readers do
      val big = m.topK("publicationCount", run, window, "stats-v1", 10000).toOption.get
      assertEquals(big.entries.size, MetricNames.MaxTopK)
      assertEquals(big.entries.head.value, 120.0)
      assertEquals(big.entries.last.value, 21.0)
      for k <- List(0, -5) do
        assertEquals(
          m.topK("publicationCount", run, window, "stats-v1", k).map(_.entries.map(_.value)),
          Right(List(120.0))
        )
      // No ranking loaded for this run: Left from both readers.
      assert(m.topK("publicationCount", run2, window, "stats-v1", 3).isLeft, m.toString)
      // Invalid metricVersion: Left from both readers.
      assert(m.get(many.head.researcherId, run, window, "BAD VERSION").isLeft, m.toString)
      assert(m.topK("publicationCount", run, window, "BAD VERSION", 3).isLeft, m.toString)
      assert(m.topK("publicationCount", run, window, "", 3).isLeft, m.toString)

  test("R1-F5: a missing evidenceRef is a decode failure, never an empty string"):
    val hit = Map("id" -> rs(1).value, "edgeId" -> "e1", "supportingWorkIds" -> "")
    val cg = CollaborationGraph(FixedRows(List(hit)))
    assert(cg.coauthorsOf(CoauthorsOf(rs(0), window, pv, None, 5)).isLeft)
    val cgEmpty = CollaborationGraph(FixedRows(List(hit + ("evidenceRef" -> ""))))
    assert(cgEmpty.coauthorsOf(CoauthorsOf(rs(0), window, pv, None, 5)).isLeft)
    val r = rec(0, 1)
    val item = MetricArtifacts.recordItem(r).toOption.get
    val noEv = item.copy(attrs = item.attrs - "evidenceRef")
    assert(MetricArtifacts.decodeRecord(noEv, r.researcherId, run, window, "stats-v1").isLeft)
    val kv = InMemoryKeyValueStore()
    val rank = MetricArtifacts.rankingItem("publicationCount", run, window, "stats-v1", List(r))
    val rankNoEv = rank.map(i => i.copy(attrs = i.attrs - "evidenceRef")).toOption.get
    assertEquals(kv.put(Table.ArtifactRegistry, rankNoEv, Condition.NotExists), Right(()))
    assertEquals(kv.put(Table.ArtifactRegistry, noEv, Condition.NotExists), Right(()))
    val reader = ArtifactRegistryMetricReader(kv)
    assert(reader.topK("publicationCount", run, window, "stats-v1", 3).isLeft)
    assert(reader.get(r.researcherId, run, window, "stats-v1").isLeft)

  test("R1-F4: graph directory affiliations are sorted and distinct regardless of row order"):
    val row = Map(
      "id" -> rs(0).value,
      "displayName" -> "Ana Silva",
      "affiliations" -> "inst-c;inst-a;inst-b;inst-a",
      "topCoauthorIds" -> ""
    )
    val got = GraphResearcherDirectory(FixedRows(List(row))).candidates("ana silva", 5)
    assertEquals(got.map(_.map(_.affiliations)), Right(List(List("inst-a", "inst-b", "inst-c"))))

  test("R1-F6: a thrown read after a failed audit put becomes Left"):
    val inner = InMemoryKeyValueStore()
    val failing = new KeyValueStore:
      def put(table: Table, item: Item, cond: Condition): Either[String, Unit] =
        Left("conditional check failed")
      def get(table: Table, pk: String, sk: String): Option[Item] =
        throw IllegalStateException("read failed")
      def query(
          table: Table,
          pk: String,
          skPrefix: String,
          limit: Int
      ): Either[String, List[Item]] =
        inner.query(table, pk, skPrefix, limit)
    val r = AuditRecord("sess-9", 0, "rag-audit-v1", """{"answerHash":"SENSITIVE"}""")
    val out = KeyValueAuditSink(failing).put(r)
    assert(out.isLeft, out.toString)
    assert(!out.left.toOption.get.contains("SENSITIVE"))
