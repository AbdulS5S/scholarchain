package scholarchain.storage

import scholarchain.core.*
import SparkGraphRows.*

/** Conformance with `modules/spark` `CollaborationJob` output. The fixtures follow the Parquet
  * columns Spark writes for `nodes`, `institutions`, `authored`, `work_edges`, `affiliated_with`
  * and `coauthor_edges`, with IDs derived through the same core functions Spark calls.
  */
class SparkConformanceSuite extends munit.FunSuite:
  private val run = RunManifest(1, "p6", "cfg", List("snap"), 42L).runId
  private val work = WorkId.fromSource("doi", "10.1/x").toOption.get
  private val m0 = MentionId.derive(work, 0)
  private val m1 = MentionId.derive(work, 1)
  private val a = ResearcherId.derive(m0)
  private val b = ResearcherId.derive(m1)
  private val (lo, hi) = if a.value < b.value then (a, b) else (b, a)
  private val venue = VenueId.derive(None, "Journal of Tests")
  private val topic = TopicId.derive(None, "graphs")
  private val inst = InstitutionId.derive(None, "Test University")
  private val pair = CanonicalPair.of(lo, hi).toOption.get
  private val edgeId = CoauthorEdgeId.derive(pair, TimeWindow(2019, 2021), "er-policy-v1").value
  private val rv = run.value

  private val sparkNodes = List(
    SparkNode(lo.value, "Researcher", Some("A"), None, Some(2L), None, None, rv),
    SparkNode(hi.value, "Researcher", Some("B"), None, Some(1L), None, None, rv),
    SparkNode(
      work.value,
      "Work",
      Some("T"),
      Some(2020),
      None,
      Some("10.1/x"),
      Some("ds/rec-1"),
      rv
    ),
    SparkNode(
      venue.value,
      "Venue",
      Some("Journal of Tests"),
      None,
      None,
      None,
      Some("ds/rec-1"),
      rv
    ),
    SparkNode(topic.value, "Topic", Some("graphs"), None, None, None, Some("ds/rec-1"), rv)
  )
  private val sparkInst = SparkInstitution(inst.value, "Institution", Some("Test U"), List(m0), rv)
  private val sparkAuthored = List(lo, hi).zipWithIndex.map((r, i) =>
    SparkAuthored(r.value, work.value, Some(i), List(m0), Nil, List("ds/rec-1"), 2019, 2021, rv)
  )
  private val sparkWorkEdges = List(
    SparkWorkEdge("PUBLISHED_IN", work.value, venue.value, Some("ds/rec-1"), rv),
    SparkWorkEdge("HAS_TOPIC", work.value, topic.value, Some("ds/rec-1"), rv)
  )
  private val sparkAff =
    SparkAffiliatedWith(lo.value, inst.value, List(m0), List(work.value), "AFFILIATED_WITH", rv)
  private val sparkEdge = SparkCoauthorEdge(
    lo.value,
    hi.value,
    1L,
    2020,
    2020,
    List(work.value),
    List("ds/rec-1", "ds/rec-2"),
    2019,
    2021,
    "er-policy-v1",
    edgeId,
    rv
  )

  test("Spark node and institution IDs and labels pass the Neptune validators; numbers typed"):
    val rows = sparkNodes.map(node) :+ institution(sparkInst)
    assert(rows.forall(_.isRight), rows.collect { case Left(r) => r }.toString)
    assertEquals(rows.flatMap(_.toOption).map(_.label).toSet, NodeLabel.values.toSet)
    val w = rows(2).toOption.get
    assertEquals(w.props("year"), Prop.L(2020))
    assertEquals(rows.head.toOption.get.props("mentionCount"), Prop.L(2))
    assertEquals(
      node(sparkNodes.head.copy(id = "not-an-id")).left.map(_.reasonCode),
      Left("INVALID_NODE_ID")
    )
    assert(node(sparkNodes.head.copy(label = "Person")).isLeft)
    assert(institution(sparkInst.copy(label = "Venue")).isLeft)

  test("M1/M2: coauthor_edges keep Spark's edgeId and carry the S3 evidence pointer"):
    val e = coauthorEdge(sparkEdge).toOption.get
    assertEquals(e.id, edgeId, "~id is Spark's edgeId unchanged")
    assertEquals(e.label, EdgeLabel.COAUTHORED_WITH)
    assertEquals(e.props("supportingWorkIds"), Prop.S(work.value))
    assertEquals(e.props("sourceRefs"), Prop.S("ds/rec-1;ds/rec-2"))
    assertEquals(
      e.props("evidenceRef"),
      Prop.S(s"graph/coauthor_edges/v1/run=${ObjectKeys.runHash(run)}/#$edgeId")
    )
    assert(!e.props.contains("evidenceIds"), "storage derives no evidence IDs")
    assertEquals(e.props("jointPublicationCount"), Prop.L(1))
    assertEquals(
      coauthorEdge(sparkEdge).map(_.id),
      coauthorEdge(sparkEdge.copy(sourceRecords = List("ds/rec-9"))).map(_.id),
      "changed evidence keeps the same edge ID"
    )
    assertEquals(edgeLabel("COAUTHORED"), Right(EdgeLabel.COAUTHORED_WITH))
    assertEquals(edgeLabel("AUTHORED"), Right(EdgeLabel.AUTHORED))
    assert(edgeLabel("KNOWS").isLeft)
    val ev = EvidenceId.derive(EvidenceType.SourceRecord, edgeId, "ds", "rec-1", "x").value
    assert(coauthorEdge(sparkEdge.copy(evidenceIds = List(ev))).isRight)
    assert(coauthorEdge(sparkEdge.copy(evidenceIds = List("evidence:bogus"))).isLeft)

  test("M3: Spark coauthor rows with bad edgeId, endpoints, evidence or counts are rejected"):
    assert(coauthorEdge(sparkEdge.copy(edgeId = "coedge:sc:v1:00")).isLeft)
    assert(coauthorEdge(sparkEdge.copy(researcherA = hi.value, researcherB = lo.value)).isLeft)
    assert(coauthorEdge(sparkEdge.copy(sourceRecords = List("no-slash"))).isLeft)
    assert(coauthorEdge(sparkEdge.copy(supportingWorkIds = Nil)).isLeft, "no supporting works")
    assert(coauthorEdge(sparkEdge.copy(jointPublicationCount = 2)).isLeft, "count mismatch")
    assert(coauthorEdge(sparkEdge.copy(firstCollaborationYear = 2021)).isLeft)

  test("M4: Spark authored, work_edges and affiliated_with map to contracted edges"):
    val au = sparkAuthored.map(authored)
    assert(au.forall(_.isRight), au.toString)
    assertEquals(au.head.toOption.get.id, GraphEdgeIds.of(EdgeLabel.AUTHORED, lo.value, work.value))
    assertEquals(au.head.toOption.get.props("position"), Prop.L(0))
    val we = sparkWorkEdges.map(workEdge)
    assertEquals(
      we.map(_.map(_.label)),
      List(Right(EdgeLabel.PUBLISHED_IN), Right(EdgeLabel.HAS_TOPIC))
    )
    val af = affiliatedWith(sparkAff)
    assertEquals(
      af.map(e => (e.from, e.to, e.label)),
      Right((lo.value, inst.value, EdgeLabel.AFFILIATED_WITH))
    )
    assert(authored(sparkAuthored.head.copy(sourceRecords = Nil)).isLeft, "no provenance")
    assert(authored(sparkAuthored.head.copy(workId = venue.value)).isLeft, "wrong endpoint type")
    assert(workEdge(sparkWorkEdges.head.copy(edgeType = "AUTHORED")).isLeft)
    assert(workEdge(sparkWorkEdges.head.copy(toId = topic.value)).isLeft, "PUBLISHED_IN to Topic")
    assert(affiliatedWith(sparkAff.copy(sourceMentionIds = Nil)).isLeft)
    assert(affiliatedWith(sparkAff.copy(workIds = List("bad"))).isLeft)

  test("M4: a full Spark graph loads with no rejects and reloads idempotently"):
    val ns = sparkNodes.flatMap(node(_).toOption) ++ institution(sparkInst).toOption
    val es = (sparkAuthored.map(authored) ++ sparkWorkEdges.map(workEdge) ++
      List(affiliatedWith(sparkAff), coauthorEdge(sparkEdge))).flatMap(_.toOption)
    assertEquals(es.size, 6)
    val g = InMemoryGraph()
    assertEquals(g.upsert(ns, es), Nil)
    assertEquals(g.upsert(ns, es), Nil)
    assertEquals((g.nodeCount, g.edgeCount), (6, 6))
    val dangling = g.upsert(Nil, es)
    assertEquals(dangling.map(_.reasonCode).distinct, List("DANGLING_ENDPOINT"))
