package scholarchain.er

import java.nio.file.{Files, Path}
import scala.jdk.CollectionConverters.*
import scholarchain.er.review.{ReviewQueue, SampleLoader}

class ReviewQueueSubsetSuite extends munit.FunSuite:
  private lazy val root: Path =
    SampleLoader.findRepoRoot(Path.of(".")).getOrElse(fail("datasets/samples not found"))
  private lazy val full = ReviewQueue.generate(root)
  private lazy val sub = ReviewQueue.subset(full)
  private def read(rel: String) = Files.readAllLines(root.resolve(rel)).asScala.toList
  private def id(l: String) = ujson.read(l)("candidate_id").str

  test("subset has exactly 200 unique IDs, all present in the v2 queue") {
    val ids = sub.blind.map(id)
    assertEquals(ids.size, ReviewQueue.SubsetSize)
    assertEquals(ids.distinct.size, ids.size)
    assert(ids.toSet.subsetOf(full.blind.map(id).toSet))
  }

  test("blind subset lines are byte-identical to their v2 lines with only the blind keys") {
    val v2 = full.blind.map(l => id(l) -> l).toMap
    sub.blind.foreach { l =>
      assertEquals(l, v2(id(l)))
      val o = ujson.read(l).obj
      assertEquals(o.keys.toList, ReviewQueue.BlindKeys)
      assertEquals(o("label"), ujson.Null)
      assertEquals(o("reviewer"), ujson.Null)
      assertEquals(o("reviewed_at"), ujson.Null)
    }
    assertNotEquals(sub.blind, full.blind.filter(l => sub.blind.toSet(l)))
  }

  test("sidecar matches v2 except queue_version and position") {
    val v2 = full.meta.map(l => id(l) -> ujson.read(l).obj).toMap
    val meta = sub.meta.map(ujson.read(_).obj)
    assertEquals(meta.map(_("candidate_id").str), sub.blind.map(id))
    assertEquals(meta.map(_("position").num.toInt), meta.indices.toList)
    meta.foreach { o =>
      val ref = v2(o("candidate_id").str)
      assertEquals(o.keys.toList, ref.keys.toList)
      assertEquals(o("queue_version").str, ReviewQueue.SubsetVersion)
      (o.keys.toSet -- Set("queue_version", "position")).foreach(k => assertEquals(o(k), ref(k)))
    }
  }

  test("every stratum is represented; reject-band strata capped; kinds roughly proportional") {
    val all = full.entries.groupBy(_.stratum).view.mapValues(_.size).toMap
    val got = sub.entries.groupBy(_.stratum).view.mapValues(_.size).toMap
    assertEquals(got.keySet, all.keySet)
    all.foreach((s, n) => assert(got(s) >= math.min(n, ReviewQueue.SubsetFloor), s))
    got
      .filter(_._1.endsWith("|reject"))
      .foreach((s, n) => assert(n <= ReviewQueue.SubsetRejectCap, s))
    assert(got.filter(_._1.endsWith("|reject")).values.sum < ReviewQueue.SubsetSize / 2)
    val kinds = sub.entries.groupBy(_.resolution.kind).view.mapValues(_.size).toMap
    assertEquals(kinds, Map("researcher" -> 137, "work" -> 63)) // 200 * 365/532, 200 * 167/532
  }

  test("subset is deterministic and seed-dependent") {
    assertEquals(ReviewQueue.subset(ReviewQueue.generate(root)).blind, sub.blind)
    assertNotEquals(ReviewQueue.subset(full, seed = 1L).blind.toSet, sub.blind.toSet)
  }

  test("committed 200-pair files equal the regenerated files") {
    assertEquals(read(ReviewQueue.SubsetPath), sub.blind)
    assertEquals(read(ReviewQueue.SubsetMetaPath), sub.meta)
  }
