package scholarchain.tests.storage

import scholarchain.core.*
import scholarchain.services.ServiceFixtures
import scholarchain.services.ServiceFixtures.*
import scholarchain.storage.*
import scholarchain.tests.services.Harness.Rt

/** Phase 11 (no Spark on the tests classpath): coauthor edges with unresolved or conflicting
  * endpoints at the graph-store load contract, and empty or disconnected graphs at the API.
  */
class GraphStoreEdgeCasesSuite extends munit.FunSuite:

  private def node(r: ServiceFixtures.R) =
    GraphNodeRow(r.id.value, NodeLabel.Researcher, Map("name" -> Prop.S(r.name)))

  private def coedge(a: ResearcherId, b: ResearcherId, works: List[Int], n: Option[Int] = None) =
    val pair = CanonicalPair.of(a, b).toOption.get
    val id = CoauthorEdgeId.derive(pair, W, pv).value
    GraphEdgeRow(
      id,
      pair.a.value,
      pair.b.value,
      EdgeLabel.COAUTHORED_WITH,
      Map(
        "windowStart" -> Prop.L(W.startYear.toLong),
        "windowEnd" -> Prop.L(W.endYear.toLong),
        "policyVersion" -> Prop.S(pv),
        "jointPublicationCount" -> Prop.L(n.getOrElse(works.size).toLong),
        "firstCollaborationYear" -> Prop.L(2019),
        "lastCollaborationYear" -> Prop.L(2021),
        "supportingWorkIds" -> Prop.S(works.map(paper(_).value).mkString(";")),
        "evidenceRef" -> Prop.S(CoauthorEvidence.ref(run, id).toOption.get),
        "runId" -> Prop.S(run.value)
      )
    )

  test("a coauthor edge to a researcher not in the load is rejected DANGLING_ENDPOINT") {
    val g = InMemoryGraph()
    val ghost = ResearcherId.derive("mention:p11-ghost")
    val rej = g.upsert(List(node(alice)), List(coedge(alice.id, ghost, List(1))))
    assertEquals(rej.map(_.reasonCode), List("DANGLING_ENDPOINT"))
    assertEquals(g.edgeCount, 0)
  }

  test("reversed endpoints, count mismatch and malformed endpoint ids are INVALID_EDGE") {
    val g = InMemoryGraph()
    val good = coedge(alice.id, bob.id, List(1, 2))
    val reversed = good.copy(from = good.to, to = good.from)
    val badCount = coedge(alice.id, eve.id, List(3), n = Some(5))
    val badId = coedge(bob.id, dan.id, List(4)).copy(to = "researcher:not-an-id")
    val rej = g.upsert(all.map(node), List(reversed, badCount, badId))
    assertEquals(rej.map(_.reasonCode), List("INVALID_EDGE", "INVALID_EDGE", "INVALID_EDGE"))
    assertEquals(g.edgeCount, 0)
  }

  test("conflicting duplicates of one edge id in a load: first kept, second DUPLICATE_KEY") {
    val g = InMemoryGraph()
    val e1 = coedge(alice.id, bob.id, List(1, 2))
    val e2 = coedge(alice.id, bob.id, List(1, 2, 3))
    val rej = g.upsert(all.map(node), List(e1, e2))
    assertEquals(rej.map(_.reasonCode), List("DUPLICATE_KEY"))
    assertEquals(g.edgeCount, 1)
  }

  test("a self-pair edge is never loaded") {
    val g = InMemoryGraph()
    assert(CanonicalPair.of(alice.id, alice.id).isLeft, "core refuses a self pair")
    val e = coedge(alice.id, bob.id, List(1)).copy(to = alice.id.value)
    val rej = g.upsert(List(node(alice)), List(e))
    assertEquals(rej.size, 1)
    assertEquals(g.edgeCount, 0)
  }

  test("empty graph: queries are not answered as fact, node lookups are 404") {
    val rt = Rt(reader = InMemoryGraph())
    val r = rt.post(queryBody())
    assertEquals(r.status, 200, r.body)
    assertNotEquals(ujson.read(r.body)("status").str, "ANSWERED", r.body)
    assertEquals(rt.get(s"/v1/graph/nodes/${alice.id.value}").status, 404)
    val nb = rt.get(s"/v1/graph/nodes/${alice.id.value}/neighbors")
    assert(
      nb.status == 404 || (nb.status == 200 && ujson.read(nb.body)("items").arr.isEmpty),
      nb.body
    )
  }

  test("disconnected researcher: no coauthors is reported as such, not invented") {
    val g = InMemoryGraph()
    assertEquals(g.upsert(all.map(node), Nil), Nil)
    val r = Rt(reader = g).post(queryBody())
    assertEquals(r.status, 200, r.body)
    val b = ujson.read(r.body)
    all
      .filterNot(_ == alice)
      .foreach(o => assert(!b("answer").str.contains(o.name), b("answer").str))
    b("claims").arr.foreach(c => assert(c("evidenceIds").arr.nonEmpty, c.toString))
  }
