package scholarchain.tests.spark

import org.apache.spark.sql.DataFrame
import org.apache.spark.sql.functions.col
import org.apache.spark.sql.types.*
import scholarchain.core.{ResearcherId, TimeWindow}
import scholarchain.spark.*

/** Phase 11 adversarial graph cases: empty and disconnected graphs, hand-computed known graphs for
  * components, shortest paths, bridges and k-core, distinct versus weighted degree, coauthor edges
  * with unresolved or conflicting endpoints, and large-team pair expansion.
  */
class GraphKnownCasesSuite extends SparkSuite:

  private val window = TimeWindow(2019, 2021)
  private val policy = "er-v1"

  private def rid(k: String): String = ResearcherId.derive(s"mention:p11-$k").value

  private val pairSchema = StructType(
    Seq(
      StructField("mentionA", StringType),
      StructField("mentionB", StringType),
      StructField("workId", StringType),
      StructField("year", IntegerType),
      StructField("sourceDatasetId", StringType),
      StructField("sourceRecordId", StringType)
    )
  )
  private def pairs(rows: (String, String, String, Integer)*): DataFrame =
    df(pairSchema, rows.map((a, b, w, y) => Seq(a, b, w, y, "dblp-sample", s"rec-$a-$b-$w")))
  private def mentionMap(rows: (String, String)*): DataFrame =
    df(strings("mentionId", "researcherId"), rows.map((m, r) => Seq(m, r)))

  private def emptyNodes = nodes()
  private def emptyEdges = edges()

  // ------------------------------------------------------------- empty and disconnected

  test("empty graph: components, summary, LPA, k-core, bridges and BFS are empty, not errors") {
    val cc = GraphAlgorithms.connectedComponents(emptyNodes, emptyEdges)
    assertEquals(cc.membership.count(), 0L)
    assert(cc.converged)
    val s = GraphAlgorithms.componentSummary(cc.membership)
    assertEquals(s("nodes"), 0.0)
    assertEquals(s("components"), 0.0)
    assertEquals(s("largestComponentSize"), 0.0)
    assertEquals(s("largestComponentFraction"), 0.0)
    assertEquals(s("singletons"), 0.0)
    assertEquals(GraphAlgorithms.labelPropagation(emptyNodes, emptyEdges).membership.count(), 0L)
    assertEquals(GraphAlgorithms.kCore(emptyNodes, emptyEdges).count(), 0L)
    val comm = df(strings("id", "communityId"), Nil)
    assertEquals(GraphAlgorithms.bridgeMeasures(emptyNodes, emptyEdges, comm).count(), 0L)
    val none = df(strings("sourceId"), Nil)
    assertEquals(GraphAlgorithms.bfs(emptyEdges, none, 3).count(), 0L)
  }

  test("isolated nodes only: every node is its own component with coreness 0 and P = 0") {
    val n = nodes("x", "y", "z")
    val cc = GraphAlgorithms.connectedComponents(n, emptyEdges)
    assertEquals(byId(cc.membership, "componentId"), Map("x" -> "x", "y" -> "y", "z" -> "z"))
    val s = GraphAlgorithms.componentSummary(cc.membership)
    assertEquals((s("components"), s("singletons"), s("largestComponentSize")), (3.0, 3.0, 1.0))
    assertEqualsDouble(s("largestComponentFraction"), 1.0 / 3.0, 1e-12)
    assertEquals(byId(GraphAlgorithms.kCore(n, emptyEdges), "coreness").values.toSet, Set("0"))
    val lpa = GraphAlgorithms.labelPropagation(n, emptyEdges)
    assertEquals(byId(lpa.membership, "communityId"), Map("x" -> "x", "y" -> "y", "z" -> "z"))
    val b = GraphAlgorithms.bridgeMeasures(n, emptyEdges, lpa.membership)
    assertEquals(byId(b, "degree").values.toSet, Set("0"))
    assertEquals(byId(b, "participationCoefficient").values.toSet, Set("0.0"))
  }

  test("shortest path between disconnected components is not_found_within_bound, never a path") {
    val e = edges("a" -> "b", "c" -> "d")
    val p = df(strings("sourceId", "targetId"), Seq(Seq("a", "d"), Seq("a", "b"), Seq("q", "a")))
    val r = GraphAlgorithms
      .boundedShortestPaths(e, p, 5)
      .collect()
      .map(x => (x.getString(0), x.getString(1)) -> x.getString(2))
      .toMap
    assertEquals(
      r,
      Map(
        ("a", "d") -> "not_found_within_bound",
        ("a", "b") -> "found",
        ("q", "a") -> "not_found_within_bound"
      )
    )
  }

  // ------------------------------------------------------------- known graphs

  test("path graph a-b-c-d-e: distances, lexicographic tie-free path, depth bound respected") {
    val e = edges("a" -> "b", "b" -> "c", "c" -> "d", "d" -> "e")
    val p = df(strings("sourceId", "targetId"), Seq(Seq("a", "e"), Seq("a", "a"), Seq("e", "b")))
    def run(depth: Int) = GraphAlgorithms
      .boundedShortestPaths(e, p, depth)
      .collect()
      .map(x =>
        (x.getString(0), x.getString(1)) ->
          (
            x.getString(2),
            Option(x.get(3)).map(_.toString),
            Option(x.getSeq[String](4)).map(_.toList)
          )
      )
      .toMap
    val r4 = run(4)
    assertEquals(r4(("a", "e")), ("found", Some("4"), Some(List("a", "b", "c", "d", "e"))))
    assertEquals(r4(("a", "a")), ("found", Some("0"), Some(List("a"))))
    assertEquals(r4(("e", "b")), ("found", Some("3"), Some(List("e", "d", "c", "b"))))
    val r3 = run(3)
    assertEquals(r3(("a", "e")), ("not_found_within_bound", None, None))
    assertEquals(r3(("e", "b"))._2, Some("3"))
  }

  test("diamond a-{b,c}-d: equal-length paths pick the lexicographically smallest sequence") {
    val e = edges("a" -> "c", "c" -> "d", "a" -> "b", "b" -> "d")
    val p = df(strings("sourceId", "targetId"), Seq(Seq("a", "d"), Seq("d", "a")))
    val r = GraphAlgorithms
      .boundedShortestPaths(e, p, 3)
      .collect()
      .map(x => (x.getString(0), x.getString(1)) -> x.getSeq[String](4).toList)
      .toMap
    assertEquals(r(("a", "d")), List("a", "b", "d"))
    assertEquals(r(("d", "a")), List("d", "b", "a"))
  }

  test("k-core: K4 plus pendant plus triangle tail has hand-computed coreness") {
    // K4 {a,b,c,d}: coreness 3. Triangle {e,f,g} hanging off a by edge a-e: coreness 2.
    // Pendant h on g: coreness 1. Isolated i: 0.
    val n = nodes("a", "b", "c", "d", "e", "f", "g", "h", "i")
    val e = edges(
      "a" -> "b",
      "a" -> "c",
      "a" -> "d",
      "b" -> "c",
      "b" -> "d",
      "c" -> "d",
      "a" -> "e",
      "e" -> "f",
      "f" -> "g",
      "e" -> "g",
      "g" -> "h"
    )
    assertEquals(
      byId(GraphAlgorithms.kCore(n, e), "coreness"),
      Map(
        "a" -> "3",
        "b" -> "3",
        "c" -> "3",
        "d" -> "3",
        "e" -> "2",
        "f" -> "2",
        "g" -> "2",
        "h" -> "1",
        "i" -> "0"
      )
    )
  }

  test("duplicate and reversed edge rows do not inflate degree, coreness or components") {
    val n = nodes("a", "b", "c")
    val clean = edges("a" -> "b", "b" -> "c")
    val dirty = edges("a" -> "b", "b" -> "a", "a" -> "b", "b" -> "c", "c" -> "b")
    assertEquals(
      byId(GraphAlgorithms.kCore(n, dirty), "coreness"),
      byId(GraphAlgorithms.kCore(n, clean), "coreness")
    )
    assertEquals(byId(GraphAlgorithms.kCore(n, dirty), "coreness").values.toSet, Set("1"))
    val comm = df(strings("id", "communityId"), Seq(Seq("a", "X"), Seq("b", "X"), Seq("c", "Y")))
    val b = GraphAlgorithms.bridgeMeasures(n, dirty, comm)
    assertEquals(byId(b, "degree"), Map("a" -> "1", "b" -> "2", "c" -> "1"))
    assertEquals(byId(b, "crossCommunityDegree"), Map("a" -> "0", "b" -> "1", "c" -> "1"))
  }

  test("bridge measures on two triangles joined by c-d with fixed communities are exact") {
    val n = nodes("a", "b", "c", "d", "e", "f", "i")
    val e =
      edges("a" -> "b", "b" -> "c", "a" -> "c", "d" -> "e", "e" -> "f", "d" -> "f", "c" -> "d")
    val comm = df(
      strings("id", "communityId"),
      Seq("a", "b", "c").map(Seq(_, "L")) ++ Seq("d", "e", "f").map(Seq(_, "R")) :+ Seq("i", "I")
    )
    val b = GraphAlgorithms.bridgeMeasures(n, e, comm).collect()
    val row = b.map(r => r.getString(0) -> r).toMap
    assertEquals(row("c").getAs[Long]("degree"), 3L)
    assertEquals(row("c").getAs[Long]("crossCommunityDegree"), 1L)
    assertEquals(row("c").getAs[Long]("adjacentForeignCommunities"), 1L)
    assertEqualsDouble(row("c").getAs[Double]("participationCoefficient"), 4.0 / 9.0, 1e-12)
    assertEqualsDouble(row("a").getAs[Double]("participationCoefficient"), 0.0, 1e-12)
    assertEquals(row("i").getAs[Long]("degree"), 0L)
    assertEqualsDouble(row("i").getAs[Double]("participationCoefficient"), 0.0, 1e-12)
    val cross = GraphAlgorithms.crossCommunityEdges(e, comm).collect()
    assertEquals(cross.map(r => (r.getString(0), r.getString(1))).toList, List(("c", "d")))
  }

  test("components are deterministic and independent of edge row order") {
    val n = nodes("a", "b", "c", "d", "e")
    val e1 = edges("a" -> "b", "c" -> "d", "d" -> "e")
    val e2 = edges("e" -> "d", "d" -> "c", "b" -> "a")
    val c1 = byId(GraphAlgorithms.connectedComponents(n, e1).membership, "componentId")
    val c2 = byId(GraphAlgorithms.connectedComponents(n, e2).membership, "componentId")
    assertEquals(c1, c2)
    assertEquals(c1, Map("a" -> "a", "b" -> "a", "c" -> "c", "d" -> "c", "e" -> "c"))
  }

  // ------------------------------------------------------------- coauthor endpoints

  test("distinct versus weighted degree: three joint works with b plus one with c is C=2, W=4") {
    val (a, b, c) = (rid("a"), rid("b"), rid("c"))
    val mm = mentionMap(
      "m1a" -> a,
      "m1b" -> b,
      "m2a" -> a,
      "m2b" -> b,
      "m3a" -> a,
      "m3b" -> b,
      "m3c" -> c
    )
    // Pair rows in both mention orders: w1 appears twice (reversed duplicate, same source
    // dataset dblp-sample) and must count once.
    val p = pairs(
      ("m1a", "m1b", "w1", 2019),
      ("m1b", "m1a", "w1", 2019),
      ("m2b", "m2a", "w2", 2020),
      ("m3a", "m3b", "w3", 2021),
      ("m3a", "m3c", "w3", 2021),
      ("m3b", "m3c", "w3", 2021)
    )
    val co = Coauthorship.build(p, mm, window, policy)
    val es = co.edges.collect().map(r => (r.getString(0), r.getString(1)) -> r).toMap
    val ab = es((List(a, b).min, List(a, b).max))
    assertEquals(ab.getAs[Long]("jointPublicationCount"), 3L)
    assertEquals(ab.getAs[Int]("firstCollaborationYear"), 2019)
    assertEquals(ab.getAs[Int]("lastCollaborationYear"), 2021)
    assertEquals(es.size, 3)
    assertEquals(co.rejected.count(), 0L)
    val authored = df(
      strings("researcherId", "workId"),
      Seq(Seq(a, "w1"), Seq(b, "w1"), Seq(a, "w2"), Seq(b, "w2"), Seq(a, "w3"), Seq(b, "w3"))
        :+ Seq(c, "w3")
    )
    val works = df(
      StructType(Seq(StructField("workId", StringType), StructField("year", IntegerType))),
      Seq(Seq("w1", 2019), Seq("w2", 2020), Seq("w3", 2021))
    )
    val st = ResearcherStats.compute(authored, works, co.edges, window).collect()
    val sa = st.find(_.getString(0) == a).get
    assertEquals(sa.getAs[Long]("distinctCoauthorCount"), 2L)
    assertEquals(sa.getAs[Long]("weightedDegree"), 4L)
    assertEquals(sa.getAs[Long]("publicationCount"), 3L)
    assertEquals(sa.getAs[Long]("totalCoauthorOccurrences"), 4L)
    val sc = st.find(_.getString(0) == c).get
    assertEquals(
      (sc.getAs[Long]("distinctCoauthorCount"), sc.getAs[Long]("weightedDegree")),
      (2L, 2L)
    )
  }

  test("unresolved, self-paired, malformed and out-of-window endpoints are rejected with codes") {
    val (a, b) = (rid("a"), rid("b"))
    val mm = mentionMap("m1" -> a, "m2" -> b, "m3" -> a, "bad" -> "researcher:not-an-id")
    val p = pairs(
      ("m1", "ghost", "w1", 2020),
      ("m1", "m3", "w2", 2020),
      ("m1", "bad", "w3", 2020),
      ("m1", "m2", "w4", 2015),
      ("m1", "m2", "w5", null),
      ("m1", "m2", "w6", 2020)
    )
    val co = Coauthorship.build(p, mm, window, policy)
    val rj =
      co.rejected.collect().map(r => r.getAs[String]("workId") -> r.getAs[String]("reasonCode"))
    assertEquals(
      rj.toMap,
      Map(
        "w1" -> "unresolved_endpoint",
        "w2" -> "self_pair_after_resolution",
        "w3" -> "invalid_edge_id",
        "w4" -> "outside_window_or_missing_year",
        "w5" -> "outside_window_or_missing_year"
      )
    )
    assert(co.rejected.collect().forall(_.getAs[String]("sourceRecordId").startsWith("rec-")))
    assertEquals(co.edges.count(), 1L)
  }

  test("conflicting match decisions: one mention is never authored by two researchers silently") {
    val (r1, r2) = (rid("conf-1"), rid("conf-2"))
    val mentions = df(
      StructType(
        Seq(
          StructField("mentionId", StringType),
          StructField("workId", StringType),
          StructField("position", IntegerType),
          StructField("sourceDatasetId", StringType),
          StructField("sourceRecordId", StringType)
        )
      ),
      Seq(Seq("m-conf", "w1", 0, "dblp", "k/1"))
    )
    val links = df(
      strings("mentionId", "researcherId", "decisionId", "outcome"),
      Seq(Seq("m-conf", r1, "d1", "match"), Seq("m-conf", r2, "d2", "match"))
    )
    val researchers = df(strings("researcherId"), Seq(Seq(r1), Seq(r2)))
    val works = df(
      StructType(Seq(StructField("workId", StringType), StructField("year", IntegerType))),
      Seq(Seq("w1", 2020))
    )
    val res = Authorship.build(mentions, links, researchers, works)
    val authoredBy = res.authored
      .select(col("researcherId"))
      .collect()
      .map(_.getString(0))
      .toList
    val flagged = res.violations.filter(col("mentionId") === "m-conf").count() +
      res.unresolved.filter(col("mentionId") === "m-conf").count()
    assert(
      authoredBy.size <= 1 || flagged > 0,
      s"mention m-conf produced AUTHORED edges for $authoredBy with no violation recorded"
    )
  }

  test("conflicting mention map: each input pair row is accounted for exactly once") {
    val (a, b, c) = (rid("a"), rid("b"), rid("c"))
    // m2 is mapped to two researchers (a conflicting endpoint).
    val mm = mentionMap("m1" -> a, "m2" -> b, "m2" -> c)
    val p = pairs(("m1", "m2", "w1", 2020))
    val co = Coauthorship.build(p, mm, window, policy)
    val supported = co.edges.collect().map(_.getAs[Long]("jointPublicationCount")).sum
    val rejected = co.rejected.count()
    assertEquals(
      supported + rejected,
      1L,
      s"one pair row became $supported edge supports and $rejected rejects"
    )
  }

  // ------------------------------------------------------------- large teams

  test("large team: 40 resolved authors on one work expand to exactly 780 distinct edges") {
    val n = 40
    val ids = (0 until n).map(i => rid(f"team-$i%02d"))
    val mm = mentionMap((0 until n).map(i => s"t$i" -> ids(i))*)
    val rows = for
      i <- 0 until n
      j <- i + 1 until n
    yield (s"t$i", s"t$j", "w-team", Integer.valueOf(2020))
    val co = Coauthorship.build(pairs(rows*), mm, window, policy)
    assertEquals(co.edges.count(), (n * (n - 1) / 2).toLong)
    assertEquals(co.edges.select("edgeId").distinct().count(), (n * (n - 1) / 2).toLong)
    assert(co.edges.collect().forall(r => r.getString(0) < r.getString(1)))
    val authored = df(strings("researcherId", "workId"), ids.map(Seq(_, "w-team")))
    val works = df(
      StructType(Seq(StructField("workId", StringType), StructField("year", IntegerType))),
      Seq(Seq("w-team", 2020))
    )
    val st = ResearcherStats.compute(authored, works, co.edges, window).collect()
    assertEquals(st.length, n)
    st.foreach { r =>
      assertEquals(r.getAs[Long]("distinctCoauthorCount"), (n - 1).toLong)
      assertEquals(r.getAs[Long]("maximumCoauthorsOnOnePaper"), (n - 1).toLong)
    }
  }

  test("common-name researchers stay distinct nodes: same display name, different ids") {
    // Two distinct canonical researchers (same name 'Wei Wang') coauthor with one person each.
    val (w1, w2, x, y) = (rid("wei-wang-1"), rid("wei-wang-2"), rid("x"), rid("y"))
    val mm = mentionMap("a1" -> w1, "a2" -> x, "b1" -> w2, "b2" -> y)
    val co = Coauthorship.build(
      pairs(("a1", "a2", "w1", 2020), ("b1", "b2", "w2", 2020)),
      mm,
      window,
      policy
    )
    val n = nodes(w1, w2, x, y)
    val cc = GraphAlgorithms.connectedComponents(n, Support.graphEdges(co.edges))
    val comp = byId(cc.membership, "componentId")
    assertNotEquals(comp(w1), comp(w2), "same-name researchers must not be joined")
    assertEquals(GraphAlgorithms.componentSummary(cc.membership)("components"), 2.0)
  }
