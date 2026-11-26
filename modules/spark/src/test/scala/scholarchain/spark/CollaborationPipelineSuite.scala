package scholarchain.spark

import org.apache.spark.sql.DataFrame
import org.apache.spark.sql.functions.*
import org.apache.spark.sql.types.*
import scholarchain.core.{CanonicalPair, CoauthorEdgeId, ResearcherId, TimeWindow}

/** Known-graph fixture.
  *
  * Works: W1 (2020) R1 R2 R3 + m1d -> R5 (not a canonical researcher); W2 (2021) R1 twice (m2a,
  * m2c, merged by identity resolution) R2 + unresolved m2d; W3 (2019) R1 R4; W4 (not a canonical
  * work) R1. Window 2020-2021.
  */
class CollaborationPipelineSuite extends SparkSuite:
  private val Seq(r1, r2, r3, r4, r5) =
    Seq("a", "b", "c", "d", "e").map(x => ResearcherId.derive(s"mention:fixture#$x").value)
  private val Seq(w1, w2, w3, w4) = Seq(1, 2, 3, 4).map(i => s"work:dblp:fixture/w$i")
  private val window = TimeWindow(2020, 2021)
  private val policy = "er-policy-fixture"

  private val mentionRows = Seq(
    ("m1a", w1, 1, r1),
    ("m1b", w1, 2, r2),
    ("m1c", w1, 3, r3),
    ("m1d", w1, 4, r5),
    ("m2a", w2, 1, r1),
    ("m2b", w2, 2, r2),
    ("m2c", w2, 3, r1),
    ("m2d", w2, 4, null),
    ("m3a", w3, 1, r1),
    ("m3b", w3, 2, r4),
    ("m4a", w4, 1, r1)
  )

  private def mentions: DataFrame = df(
    StructType(
      Seq(
        StructField("mentionId", StringType),
        StructField("workId", StringType),
        StructField("position", IntegerType),
        StructField("sourceDatasetId", StringType),
        StructField("sourceRecordId", StringType)
      )
    ),
    mentionRows.map((m, w, p, _) => Seq(m, w, p, "dblp-sample", s"rec-$m"))
  )

  private def links: DataFrame = df(
    strings("mentionId", "researcherId", "decisionId", "outcome"),
    mentionRows.map((m, _, _, r) =>
      if r == null then Seq(m, r1, s"dec-$m", "review") else Seq(m, r, s"dec-$m", "match")
    )
  )

  private def researchers = df(strings("researcherId"), Seq(r1, r2, r3, r4).map(Seq(_)))
  private def works = df(
    StructType(Seq(StructField("workId", StringType), StructField("year", IntegerType))),
    Seq(Seq(w1, 2020), Seq(w2, 2021), Seq(w3, 2019))
  )
  private val yearOf = Map(w1 -> 2020, w2 -> 2021, w3 -> 2019, w4 -> 2022)

  private def pairs: DataFrame =
    val byWork = mentionRows.groupBy(_._2).view.mapValues(_.map(_._1).sorted).toMap
    val rows = for
      (w, ms) <- byWork.toSeq.sortBy(_._1)
      i <- ms.indices
      j <- ms.indices if i < j
      if w != w4
    yield Seq(ms(i), ms(j), w, yearOf(w), "dblp-sample", s"pair-${ms(i)}-${ms(j)}")
    df(
      StructType(
        Seq(
          StructField("mentionA", StringType),
          StructField("mentionB", StringType),
          StructField("workId", StringType),
          StructField("year", IntegerType),
          StructField("sourceDatasetId", StringType),
          StructField("sourceRecordId", StringType)
        )
      ),
      rows
    )

  private lazy val auth = Authorship.build(mentions, links, researchers, works)
  private lazy val co =
    Coauthorship.build(pairs, Authorship.mentionMap(auth.authored), window, policy)

  test("authorship: dangling edges rejected, unresolved preserved, counts reconcile") {
    assertEquals(auth.authored.count(), 7L)
    assertEquals(
      auth.violations
        .select("mentionId", "reasonCode")
        .collect()
        .map(r => r.getString(0) -> r.getString(1))
        .toSet,
      Set("m1d" -> "dangling_researcher", "m4a" -> "dangling_work")
    )
    assertEquals(
      auth.unresolved.select("mentionId").collect().map(_.getString(0)).toSet,
      Set("m2d")
    )
    val authoredMentions = auth.authored.select(explode(col("mentionIds"))).count()
    assertEquals(
      authoredMentions + auth.unresolved.count() + auth.violations.count(),
      mentions.count()
    )
    // Merged duplicate: one AUTHORED edge for R1 on W2 keeping both mentions and decisions.
    val r1w2 = auth.authored.filter(col("researcherId") === r1 && col("workId") === w2).head()
    assertEquals(r1w2.getAs[Int]("position"), 1)
    assertEquals(r1w2.getSeq[String](3).toList, List("m2a", "m2c"))
    assertEquals(r1w2.getSeq[String](4).toList, List("dec-m2a", "dec-m2c"))
    // Invariant: every AUTHORED endpoint exists.
    assertEquals(auth.authored.join(researchers, Seq("researcherId"), "left_anti").count(), 0L)
    assertEquals(auth.authored.join(works, Seq("workId"), "left_anti").count(), 0L)
  }

  test("coauthor edges: canonical, self-pair-free, aggregated, windowed, core edge IDs") {
    val e = co.edges
    val got = e
      .select(
        "researcherA",
        "researcherB",
        "jointPublicationCount",
        "firstCollaborationYear",
        "lastCollaborationYear",
        "supportingWorkIds",
        "windowStart",
        "windowEnd"
      )
      .collect()
      .map(r =>
        Set(r.getString(0), r.getString(1)) -> (
          r.getLong(2),
          r.getInt(3),
          r.getInt(4),
          r.getSeq[String](5).toList,
          r.getInt(6),
          r.getInt(7)
        )
      )
      .toMap
    assertEquals(
      got,
      Map(
        Set(r1, r2) -> (2L, 2020, 2021, List(w1, w2), 2020, 2021),
        Set(r1, r3) -> (1L, 2020, 2020, List(w1), 2020, 2021),
        Set(r2, r3) -> (1L, 2020, 2020, List(w1), 2020, 2021)
      )
    )
    assertEquals(e.filter(col("researcherA") >= col("researcherB")).count(), 0L)
    assertEquals(e.groupBy("researcherA", "researcherB").count().filter("count > 1").count(), 0L)
    assertEquals(e.filter(col("edgeId").isNull).count(), 0L)
    assertEquals(e.select("edgeId").distinct().count(), e.count())
    val pair12 = CanonicalPair
      .of(ResearcherId.parse(r1).toOption.get, ResearcherId.parse(r2).toOption.get)
      .toOption
      .get
    val expectedId = CoauthorEdgeId.derive(pair12, window, policy).value
    assertEquals(
      e.filter(col("researcherA") === pair12.a.value && col("researcherB") === pair12.b.value)
        .select("edgeId")
        .head()
        .getString(0),
      expectedId
    )
    // Endpoints exist as researcher nodes.
    val ids = researchers.select(col("researcherId").as("id"))
    assertEquals(e.join(ids, e("researcherA") === ids("id"), "left_anti").count(), 0L)
    assertEquals(e.join(ids, e("researcherB") === ids("id"), "left_anti").count(), 0L)
  }

  test("coauthor rejections carry reason codes and reconcile with input pairs") {
    val reasons = co.rejected
      .groupBy("reasonCode")
      .count()
      .collect()
      .map(r => r.getString(0) -> r.getLong(1))
      .toMap
    assertEquals(
      reasons,
      Map(
        "unresolved_endpoint" -> 6L,
        "self_pair_after_resolution" -> 1L,
        "outside_window_or_missing_year" -> 1L
      )
    )
    val acceptedRows = co.edges.select(explode(col("sourceRecords"))).count()
    assertEquals(acceptedRows + co.rejected.count(), pairs.count())
  }

  test("researcher stats: P, C, T, A, M, W and M work IDs") {
    val s = ResearcherStats.compute(auth.authored, works, co.edges, window)
    val got = s
      .collect()
      .map(r =>
        r.getAs[String]("researcherId") -> (
          r.getAs[Long]("publicationCount"),
          r.getAs[Long]("distinctCoauthorCount"),
          r.getAs[Long]("totalCoauthorOccurrences"),
          r.getAs[Double]("averageCoauthorsPerPaper"),
          r.getAs[Long]("maximumCoauthorsOnOnePaper"),
          r.getAs[Long]("weightedDegree"),
          r.getSeq[String](r.fieldIndex("maxTeamWorkIds")).toList,
          r.getAs[Int]("windowStart"),
          r.getAs[Int]("windowEnd")
        )
      )
      .toMap
    assertEquals(
      got,
      Map(
        r1 -> (2L, 2L, 3L, 1.5, 2L, 3L, List(w1), 2020, 2021),
        r2 -> (2L, 2L, 3L, 1.5, 2L, 3L, List(w1), 2020, 2021),
        r3 -> (1L, 2L, 2L, 2.0, 2L, 2L, List(w1), 2020, 2021)
      )
    )
  }

  test("graph algorithms run on the built coauthor graph") {
    val n = researchers.select(col("researcherId").as("id"))
    val cc = GraphAlgorithms.connectedComponents(n, Support.graphEdges(co.edges))
    val s = GraphAlgorithms.componentSummary(cc.membership)
    assertEquals(s("components"), 2.0)
    assertEquals(s("singletons"), 1.0)
    assertEqualsDouble(s("largestComponentFraction"), 0.75, 1e-12)
  }

  test("pairs whose endpoints fail core ResearcherId.parse are rejected as invalid_edge_id") {
    val badOrcid = "orcid:0000-0000-0000-0000" // right shape, wrong checksum (expected ...0001)
    assert(ResearcherId.parse(badOrcid).isLeft)
    val mm = df(strings("mentionId", "researcherId"), Seq(Seq("x1", r1), Seq("x2", badOrcid)))
    val p = df(
      StructType(
        Seq(
          StructField("mentionA", StringType),
          StructField("mentionB", StringType),
          StructField("workId", StringType),
          StructField("year", IntegerType),
          StructField("sourceDatasetId", StringType),
          StructField("sourceRecordId", StringType)
        )
      ),
      Seq(Seq("x1", "x2", w1, 2020, "dblp-sample", "pair-x"))
    )
    val res = Coauthorship.build(p, mm, window, policy)
    assertEquals(res.edges.count(), 0L)
    assertEquals(
      res.rejected.select("reasonCode").collect().map(_.getString(0)).toList,
      List("invalid_edge_id")
    )
  }

  test("conflicting resolution: a mention matched to two researchers is withheld and recorded") {
    val m = df(
      StructType(
        Seq(
          StructField("mentionId", StringType),
          StructField("workId", StringType),
          StructField("position", IntegerType),
          StructField("sourceDatasetId", StringType),
          StructField("sourceRecordId", StringType)
        )
      ),
      Seq(Seq("mc", w1, 1, "dblp-sample", "rec-mc"), Seq("mok", w1, 2, "dblp-sample", "rec-mok"))
    )
    val l = df(
      strings("mentionId", "researcherId", "decisionId", "outcome"),
      Seq(
        Seq("mc", r2, "d2", "match"),
        Seq("mc", r1, "d1", "match"),
        Seq("mok", r3, "d3", "match")
      )
    )
    val res = Authorship.build(m, l, researchers, works)
    assertEquals(
      res.authored.select("researcherId").collect().map(_.getString(0)).toList,
      List(r3)
    )
    val v = res.violations.collect()
    assertEquals(v.length, 1)
    assertEquals(v.head.getAs[String]("mentionId"), "mc")
    assertEquals(v.head.getAs[String]("reasonCode"), "conflicting_resolution")
    assertEquals(v.head.getAs[String]("researcherId"), null)
    assertEquals(
      v.head.getSeq[String](v.head.fieldIndex("candidateResearcherIds")).toList,
      List(r1, r2).sorted
    )
    assertEquals(v.head.getSeq[String](v.head.fieldIndex("decisionIds")).toList, List("d1", "d2"))
    assertEquals(res.unresolved.count(), 0L)
    val authoredMentions = res.authored.select(explode(col("mentionIds"))).count()
    assertEquals(authoredMentions + res.unresolved.count() + res.violations.count(), m.count())
  }

  test("conflicting mention map: one pair row is rejected once, never fanned out") {
    val mm =
      df(strings("mentionId", "researcherId"), Seq(Seq("x1", r1), Seq("x2", r2), Seq("x2", r3)))
    val p = df(
      StructType(
        Seq(
          StructField("mentionA", StringType),
          StructField("mentionB", StringType),
          StructField("workId", StringType),
          StructField("year", IntegerType),
          StructField("sourceDatasetId", StringType),
          StructField("sourceRecordId", StringType)
        )
      ),
      Seq(Seq("x1", "x2", w1, 2020, "dblp-sample", "pair-x"))
    )
    val res = Coauthorship.build(p, mm, window, policy)
    assertEquals(res.edges.count(), 0L)
    assertEquals(
      res.rejected.select("reasonCode").collect().map(_.getString(0)).toList,
      List("conflicting_resolution")
    )
  }
