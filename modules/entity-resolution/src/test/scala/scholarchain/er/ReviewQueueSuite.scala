package scholarchain.er

import java.nio.file.{Files, Path}
import scala.jdk.CollectionConverters.*
import scholarchain.core.{CandidateId, StableHash}
import scholarchain.er.review.{ReviewQueue, SampleLoader}

class ReviewQueueSuite extends munit.FunSuite:
  private lazy val root: Path =
    SampleLoader.findRepoRoot(Path.of(".")).getOrElse(fail("datasets/samples not found"))
  private lazy val gen = ReviewQueue.generate(root)
  private def read(rel: String) = Files.readAllLines(root.resolve(rel)).asScala.toList

  test("queue generation is deterministic") {
    val b = ReviewQueue.generate(root)
    assertEquals(gen.blind, b.blind)
    assertEquals(gen.meta, b.meta)
  }

  test("committed blind queue and sidecar equal the regenerated files") {
    assertEquals(read(ReviewQueue.OutputPath), gen.blind)
    assertEquals(read(ReviewQueue.MetaPath), gen.meta)
  }

  test("candidate IDs use the core / Hadoop formula and join Hadoop MatchCandidateV1 IDs") {
    // Hadoop formula, restated: "cand:hd:v1:" + digest("match-candidate:v1", [kind, min, max]).
    def hadoop(kind: String, l: String, r: String) =
      val (a, b) = if l <= r then (l, r) else (r, l)
      "cand:hd:v1:" + StableHash.digest("match-candidate:v1", Seq(kind, a, b))
    val joinable = gen.entries.filter(_.joinable.isEmpty)
    assert(joinable.exists(_.resolution.kind == "researcher"))
    assert(joinable.exists(_.resolution.kind == "work"))
    gen.entries.foreach { e =>
      val (k, l, r) = (e.resolution.kind, e.left.entityId, e.right.entityId)
      assertEquals(e.resolution.candidateId, hadoop(k, l, r))
      assertEquals(e.resolution.candidateId, CandidateId.derive(k, r, l))
    }
    joinable.foreach { e =>
      val prefix = if e.resolution.kind == "researcher" then "mention:" else "work:"
      assert(e.left.entityId.startsWith(prefix) && e.right.entityId.startsWith(prefix))
    }
    // Pairs Hadoop never emits are kept and flagged, never silently dropped.
    val non = gen.meta.map(ujson.read(_).obj).filterNot(_("joinable_to_hadoop").bool)
    assert(non.nonEmpty)
    assert(non.forall(o => o("non_joinable_reason").str.nonEmpty))
  }

  test("blind file holds only labeller fields, unlabeled and traceable") {
    val forbidden = Set(
      "stratum",
      "path",
      "score",
      "score_band",
      "category",
      "block_keys",
      "features",
      "split",
      "position",
      "selection",
      "policy_version",
      "joinable_to_hadoop",
      "seed",
      "run_id"
    )
    gen.blind.map(ujson.read(_).obj).foreach { o =>
      assertEquals(o.keys.toList, ReviewQueue.BlindKeys)
      assert(o.keys.toSet.intersect(forbidden).isEmpty)
      assertEquals(o("label"), ujson.Null)
      assertEquals(o("reviewer"), ujson.Null)
      assertEquals(o("reviewed_at"), ujson.Null)
      for side <- List("left", "right") do
        assert(o(side).obj.keys.toSet.intersect(forbidden).isEmpty)
        assert(o(side)("source_dataset_id").str.nonEmpty)
        assert(o(side)("source_record_id").str.nonEmpty)
    }
    gen.blind.foreach(l => assert(!l.contains("\"stratum\"") && !l.contains("\"score")))
  }

  test("sidecar covers exactly the blind candidate IDs and records the seed") {
    val blindIds = gen.blind.map(ujson.read(_)("candidate_id").str)
    val meta = gen.meta.map(ujson.read(_).obj)
    assertEquals(blindIds.distinct.size, blindIds.size)
    assertEquals(meta.map(_("candidate_id").str), blindIds)
    assertEquals(meta.map(_("position").num.toInt), blindIds.indices.toList)
    assert(meta.forall(_("seed").str == ReviewQueue.Seed.toString))
  }

  test("blind order is a seeded shuffle of IDs only and does not follow strata") {
    val ids = gen.entries.map(_.resolution.candidateId)
    assertEquals(ids, ReviewQueue.order(ids.reverse, ReviewQueue.Seed))
    assertNotEquals(ids, ids.sorted)
    val strata = gen.entries.map(_.stratum)
    val k = strata.distinct.size
    // Round-robin would make the first k positions k distinct strata with no adjacent repeats.
    assert(strata.take(k).distinct.size < k)
    assert(strata.zip(strata.tail).count(_ == _) > 0)
    // No stratum is concentrated at the front: each large stratum spans the queue.
    gen.entries.groupBy(_.stratum).values.filter(_.size >= 20).foreach { es =>
      val mean = es.map(_.position).sum.toDouble / es.size
      assert(math.abs(mean - (ids.size - 1) / 2.0) < ids.size * 0.15, s"mean $mean")
    }
    assertNotEquals(ReviewQueue.order(ids, 1L), ids)
  }

  test("selection: every non-rejected or non-reject-band pair, plus seeded reject filler") {
    assertEquals(gen.totalPairs, 766) // 35 researcher records -> 595, 19 works -> 171
    val byKind = gen.entries.groupBy(_.resolution.kind).view.mapValues(_.size).toMap
    assertEquals(byKind, Map("researcher" -> 365, "work" -> 167))
    assert(gen.entries.size >= ReviewQueue.Target)
    val sel = gen.entries.groupBy(_.selection).view.mapValues(_.size).toMap
    assertEquals(sel, Map("mandatory" -> 482, "filler" -> ReviewQueue.RejectFloor))
    gen.entries.filter(_.selection == "filler").foreach { e =>
      assertEquals(e.resolution.category, "rejected")
      assert(e.stratum.endsWith("|reject"))
    }
    assert(gen.entries.exists(_.resolution.category == "conflict"))
    val other = ReviewQueue.generate(root, seed = 1L)
    assertNotEquals(
      other.entries.filter(_.selection == "filler").map(_.resolution.candidateId).toSet,
      gen.entries.filter(_.selection == "filler").map(_.resolution.candidateId).toSet
    )
  }

  test("split is deterministic and two-valued") {
    assertEquals(ReviewQueue.split(1L, "x"), ReviewQueue.split(1L, "x"))
    assertEquals(gen.entries.map(_.split).toSet, Set("calibration", "evaluation"))
  }
