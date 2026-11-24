package scholarchain.spark

/** Hand-checkable graphs.
  *
  * Two triangles joined by a bridge: a-b-c, d-e-f, c-d. Separate pair g-h. Isolated node i.
  */
class GraphAlgorithmsSuite extends SparkSuite:
  private def twoTriangles =
    (
      nodes("a", "b", "c", "d", "e", "f", "g", "h", "i"),
      edges(
        "a" -> "b",
        "b" -> "c",
        "a" -> "c",
        "d" -> "e",
        "e" -> "f",
        "d" -> "f",
        "c" -> "d",
        "g" -> "h"
      )
    )

  test("connected components: min-label IDs, sizes, summary") {
    val (n, e) = twoTriangles
    val cc = GraphAlgorithms.connectedComponents(n, e)
    val comp = byId(cc.membership, "componentId")
    assertEquals(
      comp,
      Map(
        "a" -> "a",
        "b" -> "a",
        "c" -> "a",
        "d" -> "a",
        "e" -> "a",
        "f" -> "a",
        "g" -> "g",
        "h" -> "g",
        "i" -> "i"
      )
    )
    assertEquals(byId(cc.membership, "componentSize")("e"), "6")
    val s = GraphAlgorithms.componentSummary(cc.membership)
    assertEquals(s("components"), 3.0)
    assertEquals(s("largestComponentSize"), 6.0)
    assertEqualsDouble(s("largestComponentFraction"), 6.0 / 9.0, 1e-12)
    assertEquals(s("singletons"), 1.0)
  }

  test("label propagation: two triangles split at the bridge, deterministic") {
    val (n, e) = twoTriangles
    val c1 = byId(GraphAlgorithms.labelPropagation(n, e).membership, "communityId")
    val c2 = byId(GraphAlgorithms.labelPropagation(n, e).membership, "communityId")
    assertEquals(c1, c2)
    // Hand-traced: {a,b,c} -> a, {d,e,f} -> d, {g,h} -> g (self-vote plus min-label tie-break).
    assertEquals(Set("a", "b", "c").map(c1), Set("a"))
    assertEquals(Set("d", "e", "f").map(c1), Set("d"))
    assertEquals(Set("g", "h").map(c1), Set("g"))
    assertEquals(c1("i"), "i")
    val cross = GraphAlgorithms
      .crossCommunityEdges(e, GraphAlgorithms.labelPropagation(n, e).membership)
      .filter("src in ('a','b','c','d','e','f')")
      .collect()
      .map(r => (r.getString(0), r.getString(1)))
      .toSet
    assertEquals(cross, Set("c" -> "d"))
  }

  test("bridge measures: participation coefficient and cross-community degree") {
    val (n, e) = twoTriangles
    val comm = GraphAlgorithms.labelPropagation(n, e).membership
    val b = GraphAlgorithms.bridgeMeasures(n, e, comm)
    val pc = byId(b, "participationCoefficient").view.mapValues(_.toDouble).toMap
    // c: degree 3, 2 neighbours in own community, 1 foreign: 1 - (4/9 + 1/9) = 4/9.
    assertEqualsDouble(pc("c"), 4.0 / 9.0, 1e-12)
    assertEqualsDouble(pc("d"), 4.0 / 9.0, 1e-12)
    assertEqualsDouble(pc("a"), 0.0, 1e-12)
    assertEqualsDouble(pc("i"), 0.0, 1e-12)
    assertEquals(byId(b, "crossCommunityDegree")("c"), "1")
    assertEquals(byId(b, "adjacentForeignCommunities")("c"), "1")
    assertEquals(byId(b, "crossCommunityDegree")("a"), "0")
    assertEquals(byId(b, "degree")("i"), "0")
  }

  test("k-core: K4 with a pendant path and an isolated node") {
    val n = nodes("a", "b", "c", "d", "e", "f", "z")
    val e = edges(
      "a" -> "b",
      "a" -> "c",
      "a" -> "d",
      "b" -> "c",
      "b" -> "d",
      "c" -> "d",
      "d" -> "e",
      "e" -> "f"
    )
    val core = byId(GraphAlgorithms.kCore(n, e), "coreness")
    assertEquals(
      core,
      Map("a" -> "3", "b" -> "3", "c" -> "3", "d" -> "3", "e" -> "1", "f" -> "1", "z" -> "0")
    )
  }

  test("k-core: triangle with a pendant") {
    val n = nodes("a", "b", "c", "p")
    val e = edges("a" -> "b", "b" -> "c", "a" -> "c", "c" -> "p")
    assertEquals(
      byId(GraphAlgorithms.kCore(n, e), "coreness"),
      Map("a" -> "2", "b" -> "2", "c" -> "2", "p" -> "1")
    )
  }

  test("bounded shortest paths: found, tie-broken, and out of bound") {
    val (_, e) = twoTriangles
    val pairs = df(
      strings("sourceId", "targetId"),
      Seq(Seq("a", "f"), Seq("a", "b"), Seq("a", "h"), Seq("b", "e"))
    )
    val res = GraphAlgorithms
      .boundedShortestPaths(e, pairs, maxDepth = 3)
      .collect()
      .map(r =>
        (r.getString(0), r.getString(1)) -> (
          r.getString(2),
          Option(r.get(3)).map(_.toString),
          Option(r.getSeq[String](4)).map(_.toList)
        )
      )
      .toMap
    assertEquals(res("a" -> "f"), ("found", Some("3"), Some(List("a", "c", "d", "f"))))
    assertEquals(res("a" -> "b"), ("found", Some("1"), Some(List("a", "b"))))
    assertEquals(res("a" -> "h"), ("not_found_within_bound", None, None))
    assertEquals(res("b" -> "e"), ("found", Some("3"), Some(List("b", "c", "d", "e"))))
    val short = GraphAlgorithms.boundedShortestPaths(e, pairs, maxDepth = 2)
    assertEquals(short.filter("status = 'found'").count(), 1L)
  }

  test("label propagation converges on a heavy two-node edge (self-vote = heaviest edge)") {
    val n = nodes("g", "h")
    val e = df(
      org.apache.spark.sql.types.StructType(
        Seq(
          org.apache.spark.sql.types.StructField("src", org.apache.spark.sql.types.StringType),
          org.apache.spark.sql.types.StructField("dst", org.apache.spark.sql.types.StringType),
          org.apache.spark.sql.types.StructField("weight", org.apache.spark.sql.types.LongType)
        )
      ),
      Seq(Seq("g", "h", 2L))
    )
    val c = GraphAlgorithms.labelPropagation(n, e)
    assert(c.converged)
    assertEquals(byId(c.membership, "communityId"), Map("g" -> "g", "h" -> "g"))
  }
