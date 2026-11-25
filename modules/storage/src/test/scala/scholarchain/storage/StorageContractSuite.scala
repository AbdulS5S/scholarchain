package scholarchain.storage

import scholarchain.core.*

class StorageContractSuite extends munit.FunSuite:
  private val run = RunManifest(1, "p7", "cfg", List("snap-a"), 42L).runId
  private val run2 = RunManifest(1, "p7", "cfg", List("snap-b"), 42L).runId
  private val r1 = ResearcherId.derive("mention:a")
  private val r2 = ResearcherId.derive("mention:b")
  private val r3 = ResearcherId.derive("mention:c")
  private val pair = CanonicalPair.of(r1, r2).toOption.get
  private val w1 = WorkId.fromSource("doi", "10.1/x").toOption.get
  private val w2 = WorkId.fromSource("doi", "10.1/y").toOption.get
  private val venue = VenueId.derive(None, "J")
  private val topic = TopicId.derive(None, "graphs")
  private val inst = InstitutionId.derive(None, "U")
  private val window = TimeWindow(2019, 2021)
  private val coId = CoauthorEdgeId.derive(pair, window, "er-v1").value
  private val ref = CoauthorEvidence.ref(run, coId).toOption.get

  private def coProps(
      works: List[String] = List(w1.value),
      runId: RunId = run
  ): Map[String, Prop] = Map(
    "windowStart" -> Prop.L(2019),
    "windowEnd" -> Prop.L(2021),
    "policyVersion" -> Prop.S("er-v1"),
    "jointPublicationCount" -> Prop.L(works.size.toLong),
    "firstCollaborationYear" -> Prop.L(2020),
    "lastCollaborationYear" -> Prop.L(2020),
    "supportingWorkIds" -> Prop.S(works.mkString(";")),
    "evidenceRef" -> Prop.S(CoauthorEvidence.ref(runId, coId).toOption.get),
    "runId" -> Prop.S(runId.value)
  )
  private def coEdge(
      props: Map[String, Prop] = coProps(),
      id: String = coId,
      from: String = pair.a.value,
      to: String = pair.b.value
  ) = GraphEdgeRow(id, from, to, EdgeLabel.COAUTHORED_WITH, props)
  private def edge(label: EdgeLabel, from: String, to: String) =
    GraphEdgeRow(GraphEdgeIds.of(label, from, to), from, to, label, Map.empty)
  private def nodes = List(
    GraphNodeRow(r1.value, NodeLabel.Researcher, Map.empty),
    GraphNodeRow(r2.value, NodeLabel.Researcher, Map.empty),
    GraphNodeRow(w1.value, NodeLabel.Work, Map("year" -> Prop.L(2020))),
    GraphNodeRow(venue.value, NodeLabel.Venue, Map.empty),
    GraphNodeRow(topic.value, NodeLabel.Topic, Map.empty),
    GraphNodeRow(inst.value, NodeLabel.Institution, Map.empty)
  )

  test("object keys are versioned and deterministic; manifest round-trips"):
    val k = ObjectKeys.versioned(Zone.Curated, "works", 1, run, "part-00000.jsonl")
    assertEquals(k, ObjectKeys.versioned(Zone.Curated, "works", 1, run, "part-00000.jsonl"))
    assert(k.toOption.get.startsWith("curated/works/v1/run="))
    assert(ObjectKeys.versioned(Zone.Raw, "Bad Name", 1, run, "x").isLeft)
    val m = RecordedRunManifest.of(RunManifest(1, "p7", "cfg", List("snap-a"), 42L))
    val json = upickle.default.write(m)
    assertEquals(upickle.default.read[RecordedRunManifest](json), m)
    assertEquals(ObjectKeys.runManifest(run), s"reports/runs/${ObjectKeys.runHash(run)}.json")

  test("object store put is idempotent and refuses overwrite"):
    val s = InMemoryObjectStore()
    val b = "hello".getBytes("UTF-8")
    val meta = ObjectMeta("curated/x", ContentHash.of(b), run, List(SourceRef("ds", "r")))
    assertEquals(s.putIfAbsent(meta, b), Right(PutOutcome.Written))
    assertEquals(s.putIfAbsent(meta, b), Right(PutOutcome.Unchanged))
    val b2 = "other".getBytes("UTF-8")
    assert(s.putIfAbsent(meta.copy(contentSha256 = ContentHash.of(b2)), b2).toOption.get match
      case PutOutcome.Conflict(_) => true
      case _ => false)
    assert(s.putIfAbsent(meta, b2).isLeft, "hash mismatch rejected")

  test(
    "M1: COAUTHORED_WITH ~id is the core CoauthorEdgeId; evidence changes never mint a new edge"
  ):
    val g = InMemoryGraph()
    assertEquals(g.upsert(nodes, List(coEdge())), Nil)
    val w2Node = GraphNodeRow(w2.value, NodeLabel.Work, Map.empty)
    assertEquals(g.upsert(w2Node :: nodes, List(coEdge(coProps(List(w1.value, w2.value))))), Nil)
    assertEquals((g.nodeCount, g.edgeCount), (7, 1))
    val gedge = GraphEdgeId
      .derive("COAUTHORED_WITH", pair.a.value, pair.b.value, false, "er-v1", Nil)
      .value
    assert(GraphValidation.edge(coEdge(id = gedge)).isLeft, "storage-derived gedge id refused")

  test("M1: coauthorsOf filters by window, policy and optional run"):
    val g = InMemoryGraph()
    val other = CoauthorEdgeId.derive(pair, TimeWindow(2015, 2018), "er-v1").value
    val oProps = coProps() ++ Map(
      "windowStart" -> Prop.L(2015),
      "windowEnd" -> Prop.L(2018),
      "firstCollaborationYear" -> Prop.L(2016),
      "lastCollaborationYear" -> Prop.L(2016),
      "evidenceRef" -> Prop.S(CoauthorEvidence.ref(run, other).toOption.get)
    )
    assertEquals(g.upsert(nodes, List(coEdge(), coEdge(oProps, id = other))), Nil)
    val rows = g.query(CypherQueries.coauthorsOf(r1, window, "er-v1", None, 10)).toOption.get
    assertEquals(
      rows,
      List(
        Map(
          "id" -> r2.value,
          "edgeId" -> coId,
          "supportingWorkIds" -> w1.value,
          "evidenceRef" -> ref
        )
      )
    )
    assertEquals(g.query(CypherQueries.coauthorsOf(r1, window, "er-v2", None, 10)), Right(Nil))
    assertEquals(
      g.query(CypherQueries.coauthorsOf(r1, window, "er-v1", Some(run2), 10)),
      Right(Nil)
    )
    assertEquals(
      g.query(CypherQueries.coauthorsOf(r1, window, "er-v1", Some(run), 10)).map(_.size),
      Right(1)
    )
    val q = CypherQueries.coauthorsOf(r1, window, "er-v1", Some(run), 500)
    assert(q.text.contains("e.windowStart = $ws") && q.text.contains("e.runId = $run"))
    assertEquals(q.intParams("limit"), 100)

  test("M2/M3: coauthor evidence pointer is required and validated"):
    assert(GraphValidation.edge(coEdge()).isRight)
    val p = coProps()
    val bad = List(
      "missing supportingWorkIds" -> coEdge(p - "supportingWorkIds"),
      "empty supportingWorkIds" -> coEdge(p + ("supportingWorkIds" -> Prop.S(""))),
      "invalid work id" -> coEdge(p + ("supportingWorkIds" -> Prop.S("not-a-work"))),
      "duplicate works" -> coEdge(
        p ++ Map(
          "supportingWorkIds" -> Prop.S(s"${w1.value};${w1.value}"),
          "jointPublicationCount" -> Prop.L(2)
        )
      ),
      "count mismatch" -> coEdge(p + ("jointPublicationCount" -> Prop.L(2))),
      "first > last" -> coEdge(p + ("firstCollaborationYear" -> Prop.L(2021))),
      "outside window" -> coEdge(
        p ++ Map("firstCollaborationYear" -> Prop.L(2010), "lastCollaborationYear" -> Prop.L(2010))
      ),
      "missing window" -> coEdge(p - "windowEnd"),
      "string-typed count" -> coEdge(p + ("jointPublicationCount" -> Prop.S("1"))),
      "missing evidenceRef" -> coEdge(p - "evidenceRef"),
      "wrong evidenceRef" -> coEdge(p + ("evidenceRef" -> Prop.S("graph/other#x"))),
      "evidenceRef of another run" -> coEdge(p + ("runId" -> Prop.S(run2.value))),
      "bad sourceRefs" -> coEdge(p + ("sourceRefs" -> Prop.S("no-slash"))),
      "bad evidenceIds" -> coEdge(p + ("evidenceIds" -> Prop.S("evidence:bogus"))),
      "swapped endpoints" -> coEdge(from = pair.b.value, to = pair.a.value),
      "non-researcher endpoint" -> coEdge(from = w1.value)
    )
    bad.foreach((why, e) => assert(GraphValidation.edge(e).isLeft, why))
    val ev = EvidenceId.derive(EvidenceType.SourceRecord, "w", "ds", "rec", "c").value
    val upstream = p ++ Map("sourceRefs" -> Prop.S("ds/rec"), "evidenceIds" -> Prop.S(ev))
    assert(GraphValidation.edge(coEdge(upstream)).isRight, "upstream evidence IDs accepted")

  test("M3: endpoint type contract enforced for every edge label"):
    val good = List(
      edge(EdgeLabel.AUTHORED, r1.value, w1.value),
      edge(EdgeLabel.PUBLISHED_IN, w1.value, venue.value),
      edge(EdgeLabel.AFFILIATED_WITH, r1.value, inst.value),
      edge(EdgeLabel.HAS_TOPIC, w1.value, topic.value)
    )
    good.foreach(e => assert(GraphValidation.edge(e).isRight, e.label.toString))
    val bad = List(
      edge(EdgeLabel.AUTHORED, w1.value, r1.value),
      edge(EdgeLabel.PUBLISHED_IN, w1.value, topic.value),
      edge(EdgeLabel.AFFILIATED_WITH, r1.value, venue.value),
      edge(EdgeLabel.HAS_TOPIC, venue.value, topic.value),
      edge(EdgeLabel.RESOLVES_TO, r1.value, r2.value),
      edge(EdgeLabel.AUTHORED, r1.value, w1.value).copy(id = "gedge:sc:v1:00")
    )
    bad.foreach(e => assert(GraphValidation.edge(e).isLeft, e.toString))

  test(
    "graph load plan rejects invalid nodes, duplicates and dangling endpoints; reload idempotent"
  ):
    val g = InMemoryGraph()
    val ns = nodes :+ GraphNodeRow("not-an-id", NodeLabel.Work, Map.empty) :+ nodes.head
    val es = List(
      coEdge(),
      edge(EdgeLabel.AUTHORED, r3.value, w1.value),
      edge(EdgeLabel.AUTHORED, r1.value, w1.value),
      edge(EdgeLabel.AUTHORED, r1.value, w1.value)
    )
    val rej = g.upsert(ns, es)
    assertEquals(
      rej.map(_.reasonCode),
      List("INVALID_NODE_ID", "DUPLICATE_KEY", "DANGLING_ENDPOINT", "DUPLICATE_KEY")
    )
    assertEquals(g.upsert(ns, es), rej)
    assertEquals((g.nodeCount, g.edgeCount), (6, 2))

  test("neptune csv is deterministic, typed, and escapes quotes, commas, CR and LF"):
    val n = List(
      GraphNodeRow(r2.value, NodeLabel.Researcher, Map("name" -> Prop.S("B, \"x\""))),
      GraphNodeRow(r1.value, NodeLabel.Researcher, Map("name" -> Prop.S("A\rB"))),
      GraphNodeRow(w1.value, NodeLabel.Work, Map("year" -> Prop.L(2020)))
    )
    val csv = NeptuneCsv.nodes(n).toOption.get
    assertEquals(NeptuneCsv.nodes(n.reverse), Right(csv))
    assert(csv.startsWith("~id,~label,name:String(single),year:Long(single)\n"), csv)
    assert(csv.contains("\"B, \"\"x\"\"\""))
    assert(csv.contains("\"A\rB\""), "CR is quoted")
    assertEquals(NeptuneCsv.esc("a\rb"), "\"a\rb\"")
    val mixed = n :+ GraphNodeRow(w2.value, NodeLabel.Work, Map("year" -> Prop.S("2020")))
    assert(NeptuneCsv.nodes(mixed).isLeft, "mixed property types refused")
    val e = NeptuneCsv.edges(List(coEdge())).toOption.get
    assert(e.startsWith("~id,~from,~to,~label,"))
    assert(e.contains("jointPublicationCount:Long") && e.contains("windowStart:Long"))

  test("conditional writes and TTL policy"):
    val kv = InMemoryKeyValueStore()
    val (pk, sk) = TableKeys.runStage(run, "spark").toOption.get
    val it = Item(pk, sk, Map("status" -> "STARTED"), 1)
    assertEquals(kv.put(Table.RunLedger, it, Condition.NotExists), Right(()))
    assert(kv.put(Table.RunLedger, it, Condition.NotExists).isLeft)
    assert(kv.put(Table.RunLedger, it.copy(version = 3), Condition.VersionIs(1)).isLeft)
    assertEquals(kv.put(Table.RunLedger, it.copy(version = 2), Condition.VersionIs(1)), Right(()))
    assert(kv.put(Table.RunLedger, it.copy(version = 3), Condition.VersionIs(1)).isLeft)
    assertEquals(kv.get(Table.RunLedger, pk, sk).map(_.version), Some(2L))
    val ttl = Item("SESSION#s", "TURN#000001", Map("expiresAt" -> "1"), 1)
    assert(kv.put(Table.EvidenceBundle, ttl, Condition.NotExists).isLeft)
    assertEquals(kv.put(Table.QuerySession, ttl, Condition.NotExists), Right(()))
    assertEquals(Table.values.count(_.ttlAttr.nonEmpty), 2)

  test("M6: key components reject '#'; mention IDs are escaped; query by partition and SK prefix"):
    assert(TableKeys.runStage(run, "a#b").isLeft)
    assert(TableKeys.session("s#1", 1).isLeft)
    assert(TableKeys.artifact(run, "").isLeft)
    assert(TableKeys.batchPrefix("x#y").isLeft)
    val mention = MentionId.derive(w1, 0)
    val (mpk, msk) = TableKeys.entityLink(mention, "er-v1").toOption.get
    assertEquals(mpk.count(_ == '#'), 1)
    assertEquals(msk, "POLICY#er-v1")
    val kv = InMemoryKeyValueStore()
    (0 until 5).reverse.foreach { i =>
      val (pk, sk) = TableKeys.batch(run, "load", i).toOption.get
      assertEquals(
        kv.put(Table.RunLedger, Item(pk, sk, Map.empty, 1), Condition.NotExists),
        Right(())
      )
    }
    val (spk, ssk) = TableKeys.runStage(run, "load").toOption.get
    assertEquals(
      kv.put(Table.RunLedger, Item(spk, ssk, Map.empty, 1), Condition.NotExists),
      Right(())
    )
    val prefix = TableKeys.batchPrefix("load").toOption.get
    val got = kv.query(Table.RunLedger, spk, prefix, 3).toOption.get
    assertEquals(got.map(_.sk), (0 until 3).map(i => f"STAGE#load#BATCH#$i%06d").toList)
    assertEquals(kv.query(Table.RunLedger, spk, "STAGE#", 1000).map(_.size), Right(6))
    assertEquals(kv.query(Table.RunLedger, spk, "", 0).map(_.size), Right(1), "limit clamped")
    assertEquals(kv.query(Table.QuerySession, spk, "", 10), Right(Nil))

  private val key = ChunkId.derive(r1.value, "v1", "profile", None, "text").value
  private val meta: Map[String, MetaValue] = Map(
    "entityId" -> MetaValue.Str(r1.value),
    "entityType" -> MetaValue.Str("Researcher"),
    "runId" -> MetaValue.Str(run.value),
    "schemaVersion" -> MetaValue.Num(1),
    "s3Ref" -> MetaValue.Str("semantic-context/profiles/v1/x.txt")
  )
  private def ck(i: Int) = ChunkId.derive("e", "v", "d", Some(i), "t").value

  test("vector index names, duplicates, metadata guards, idempotent reload"):
    assertEquals(VectorIndex.values.map(_.indexName).toList.sorted.size, 5)
    val vs = InMemoryVectorStore(dimension = 2, batchSize = 1)
    val recs = List(
      VectorRecord(key, Vector(1f, 0f), meta),
      VectorRecord(key, Vector(0f, 1f), meta),
      VectorRecord("bad", Vector(1f, 0f), meta),
      VectorRecord(ProfileId.derive("e", "v", "d", None, "t").value, Vector(1f), meta),
      VectorRecord(ck(0), Vector(1f, 1f), meta - "s3Ref"),
      VectorRecord(ck(1), Vector(1f, 1f), meta + ("runId" -> MetaValue.Str("x"))),
      VectorRecord(ck(2), Vector(1f, 1f), meta + ("source" -> MetaValue.Str("z" * 300))),
      VectorRecord(ck(3), Vector(1f, 1f), meta + ("text" -> MetaValue.Str("body"))),
      VectorRecord(ck(4), Vector(1f, 1f), meta + ("yearStart" -> MetaValue.Str("2020"))),
      VectorRecord(ck(5), Vector(1f, 1f), meta + ("researcherId" -> MetaValue.Str("x"))),
      VectorRecord(
        ck(6),
        Vector(1f, 1f),
        meta ++ Map("yearStart" -> MetaValue.Num(2022), "yearEnd" -> MetaValue.Num(2020))
      )
    )
    val res = vs.put(VectorIndex.ResearcherProfile, recs)
    assertEquals(
      res.rejected.map(_.reasonCode),
      List(
        "DUPLICATE_KEY",
        "INVALID_KEY",
        "DIMENSION_MISMATCH",
        "MISSING_METADATA",
        "MALFORMED_METADATA",
        "METADATA_TOO_LONG",
        "UNKNOWN_METADATA_KEY",
        "MALFORMED_METADATA",
        "MALFORMED_METADATA",
        "MALFORMED_METADATA"
      )
    )
    assertEquals((res.written, res.batches), (1, 1))
    vs.put(VectorIndex.ResearcherProfile, recs)
    assertEquals(vs.count(VectorIndex.ResearcherProfile), 1)

  test("M5: typed metadata filters support $eq, $in, $gte, $lte and $and"):
    val vs = InMemoryVectorStore(dimension = 2)
    def rec(i: Int, ys: Long, ye: Long, src: String) = VectorRecord(
      ck(i),
      Vector(1f, i.toFloat / 10),
      meta ++ Map(
        "yearStart" -> MetaValue.Num(ys),
        "yearEnd" -> MetaValue.Num(ye),
        "source" -> MetaValue.Str(src),
        "documentType" -> MetaValue.Str("researcher_profile"),
        "researcherId" -> MetaValue.Str(r1.value)
      )
    )
    val recs =
      List(rec(1, 2010, 2012, "dblp"), rec(2, 2015, 2018, "openalex"), rec(3, 2020, 2021, "dblp"))
    assertEquals(vs.put(VectorIndex.ResearcherProfile, recs).rejected, Nil)
    def hits(f: VectorFilter) =
      vs.query(VectorIndex.ResearcherProfile, Vector(1f, 0f), 10, Some(f)).map(_.map(_._1).toSet)
    import VectorFilter.*
    assertEquals(hits(Gte("yearStart", 2015)), Right(Set(ck(2), ck(3))))
    assertEquals(hits(Lte("yearEnd", 2012)), Right(Set(ck(1))))
    assertEquals(
      hits(And(List(Gte("yearStart", 2012), Lte("yearEnd", 2019)))),
      Right(Set(ck(2)))
    )
    assertEquals(
      hits(In("source", List(MetaValue.Str("openalex"), MetaValue.Str("x")))),
      Right(Set(ck(2)))
    )
    assertEquals(hits(Eq("source", MetaValue.Str("dblp"))), Right(Set(ck(1), ck(3))))
    assertEquals(hits(Eq("yearStart", MetaValue.Num(2010))), Right(Set(ck(1))))
    assert(hits(Eq("s3Ref", MetaValue.Str("x"))).isLeft, "s3Ref not filterable")
    assert(hits(Gte("source", 1)).isLeft, "range on string field refused")
    assert(hits(Eq("yearStart", MetaValue.Str("2010"))).isLeft, "type mismatch refused")
    assert(hits(In("source", Nil)).isLeft)
    assert(hits(And(Nil)).isLeft)
    assert(hits(Eq("year", MetaValue.Num(2020))).isLeft, "year is metadata, not a filter field")
    assertEquals(
      VectorMetadata.Filterable.toSet,
      Set(
        "researcherId",
        "yearStart",
        "yearEnd",
        "source",
        "topicId",
        "institutionId",
        "communityId",
        "documentType",
        "modelVersion",
        "topicIds",
        "institutionIds"
      )
    )
    assertEquals(
      VectorMetadata.NonFilterable,
      List("s3Ref", "textSha256", "sourceRefs", "vectorKey")
    )

  test("retry policy is bounded with capped exponential backoff"):
    val p = RetryPolicy(4, 100, 250)
    assertEquals((1 to 4).map(p.delayMs).toList, List(100L, 200L, 250L, 250L))
    var calls = 0
    val slept = scala.collection.mutable.ListBuffer.empty[Long]
    val r = p.run[Int](slept += _) { calls += 1; Left("throttled") }
    assert(r.isLeft); assertEquals(calls, 4); assertEquals(slept.toList, List(100L, 200L, 250L))
    calls = 0
    assertEquals(
      p.run[Int](_ => ())({ calls += 1; if calls < 3 then Left("x") else Right(7) }),
      Right(7)
    )
