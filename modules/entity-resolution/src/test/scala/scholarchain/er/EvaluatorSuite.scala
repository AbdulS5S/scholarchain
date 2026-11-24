package scholarchain.er

import java.nio.file.{Files, Path}
import scala.jdk.CollectionConverters.*
import scholarchain.er.eval.*
import scholarchain.er.resolve.ResolutionV1
import scholarchain.er.review.SampleLoader
import scholarchain.er.TestFixtures.*

/** Uses a tiny SYNTHETIC labeled fixture. It is NOT the gold set and carries no human labels. */
class EvaluatorSuite extends munit.FunSuite:
  // SYNTHETIC: accepted x2, rejected x2, conflict x1, unresolved x2 (one per gold label).
  private val ins = List(
    input(
      work("w1", "A Study of Graphs", year = Some(2024), ids = Map("doi" -> "10.1000/a")),
      work("w2", "x", ids = Map("doi" -> "10.1000/a"))
    ),
    input(
      work("w3", "B", ids = Map("doi" -> "10.1000/b")),
      work("w4", "y", ids = Map("doi" -> "10.1000/b"))
    ),
    input(
      researcher(
        "a",
        "Alice Brown",
        coauthors = List("X Y"),
        affiliation = Some("Alpha"),
        position = Some(0),
        teamSize = Some(2)
      ),
      researcher(
        "b",
        "Bob Green",
        coauthors = List("Z W"),
        affiliation = Some("Beta"),
        position = Some(1),
        teamSize = Some(2)
      )
    ),
    input(
      researcher(
        "c",
        "Carol White",
        coauthors = List("X Y"),
        affiliation = Some("Alpha"),
        position = Some(0),
        teamSize = Some(2)
      ),
      researcher(
        "d",
        "Dan Black",
        coauthors = List("Z W"),
        affiliation = Some("Beta"),
        position = Some(1),
        teamSize = Some(2)
      )
    ),
    input(
      work("w5", "T", ids = Map("doi" -> "10.1000/c")),
      work("w6", "T", ids = Map("doi" -> "10.1000/d"))
    ),
    input(researcher("e", "J. Smith"), researcher("f", "J. Smith")),
    input(researcher("g", "K. Jones"), researcher("h", "K. Jones"))
  )
  private lazy val res: List[ResolutionV1] = resolve(ins).resolutions
  private def id(l: String) = s"cand-$l"

  private def line(cand: String, kind: String, split: String, label: String) =
    ujson.write(
      ujson.Obj(
        "candidate_id" -> cand,
        "kind" -> kind,
        "split" -> split,
        "label" -> label,
        "reviewer" -> "synthetic",
        "reviewed_at" -> "2026-01-01"
      )
    )

  private val synthetic = List(
    line(id("w1-w2"), "work", "evaluation", "match"), // accepted, TP
    line(id("w3-w4"), "work", "evaluation", "non_match"), // accepted, FP
    line(id("w5-w6"), "work", "evaluation", "match"), // conflict, FN
    line(id("a-b"), "researcher", "evaluation", "non_match"), // rejected, TN
    line(id("c-d"), "researcher", "evaluation", "match"), // rejected, FN
    line(id("e-f"), "researcher", "evaluation", "match"), // unresolved match
    line(id("g-h"), "researcher", "calibration", "non_match"), // calibration only
    """{"candidate_id":"u","kind":"work","split":"evaluation","label":null}""",
    """{"candidate_id":"bad","kind":"work","split":"evaluation","label":"yes","reviewer":"r","reviewed_at":"t"}"""
  )

  test("fixture categories are as designed") {
    assertEquals(
      res.map(r => r.candidateId -> r.category).toMap,
      Map(
        id("w1-w2") -> "accepted",
        id("w3-w4") -> "accepted",
        id("w5-w6") -> "conflict",
        id("a-b") -> "rejected",
        id("c-d") -> "rejected",
        id("e-f") -> "unresolved",
        id("g-h") -> "unresolved"
      )
    )
  }

  test("gold parsing counts unlabeled and reports invalid labels") {
    val g = GoldFile.parse(synthetic)
    assertEquals(g.labels.size, 7)
    assertEquals(g.unlabeled, 1)
    assertEquals(g.errors.size, 1)
  }

  test("per-kind confusion, precision, recall, F1, coverage, unresolved rate") {
    val r = Evaluator.evaluate(res, GoldFile.parse(synthetic))
    val w = r.kinds.find(_.kind == "work").get.confusion
    assertEquals((w.tp, w.fp, w.fn, w.tn), (1, 1, 1, 0))
    assertEquals(w.precision, Some(0.5))
    assertEquals(w.recall, Some(0.5))
    assertEquals(w.f1, Some(0.5))
    val rc = r.kinds.find(_.kind == "researcher").get.confusion
    assertEquals((rc.tp, rc.fp, rc.fn, rc.tn, rc.unresolvedMatch), (0, 0, 1, 1, 1))
    assertEquals(rc.total, 3) // calibration-split pair excluded from headline metrics
    assertEquals(rc.coverage, Some(2.0 / 3))
    assertEquals(rc.unresolvedRate, Some(1.0 / 3))
    assertEquals(rc.precision, None)
  }

  test("per-path metrics, error analysis with traceability, sweep on calibration only") {
    val r = Evaluator.evaluate(res, GoldFile.parse(synthetic))
    val w = r.kinds.find(_.kind == "work").get
    assertEquals(
      w.perPath.map(_._1),
      List("exact-id", "deterministic-bibliographic", "probabilistic", "llm-adjudicated")
    )
    assertEquals(w.perPath.find(_._1 == "exact-id").get._2.total, 3)
    assertEquals(w.falsePositives.map(_.candidateId), List(id("w3-w4")))
    assertEquals(w.falseNegatives.map(_.candidateId), List(id("w5-w6")))
    assertEquals(w.falseNegatives.head.sources.map(_.sourceRecordId), List("rec-w5", "rec-w6"))
    val rs = r.kinds.find(_.kind == "researcher").get
    assertEquals(rs.sweep.map(_.tAccept), Evaluator.SweepGrid)
    assert(rs.sweep.forall(_.confusion.total == 1))
    assert(Evaluator.render(r).exists(_.contains("sweep(calibration)")))
  }

  test("blind labels join the sidecar by candidate_id; split comes only from the sidecar") {
    def blind(cand: String, label: String) = ujson.write(
      ujson.Obj(
        "candidate_id" -> cand,
        "kind" -> (if cand.startsWith("cand-w") then "work" else "researcher"),
        "label" -> label,
        "reviewer" -> "synthetic",
        "reviewed_at" -> "2026-01-01"
      )
    )
    def meta(cand: String, kind: String, split: String) =
      ujson.write(ujson.Obj("candidate_id" -> cand, "kind" -> kind, "split" -> split))
    val labels = List(
      blind(id("w1-w2"), "match"),
      blind(id("w3-w4"), "non_match"),
      blind(id("w5-w6"), "match"),
      blind(id("a-b"), "non_match"),
      blind(id("c-d"), "match"),
      blind(id("e-f"), "match"),
      blind(id("g-h"), "non_match")
    )
    val sidecar = List(
      meta(id("w1-w2"), "work", "evaluation"),
      meta(id("w3-w4"), "work", "evaluation"),
      meta(id("w5-w6"), "work", "evaluation"),
      meta(id("a-b"), "researcher", "evaluation"),
      meta(id("c-d"), "researcher", "evaluation"),
      meta(id("e-f"), "researcher", "evaluation"),
      meta(id("g-h"), "researcher", "calibration")
    )
    val joined = GoldFile.join(labels, sidecar)
    assertEquals(joined.errors, Nil)
    assertEquals(
      Evaluator.evaluate(res, joined),
      Evaluator.evaluate(res, GoldFile.parse(synthetic.take(7)))
    )
    // A split written into the label file is ignored; the sidecar wins.
    val tampered = labels.map(l => ujson.write(ujson.read(l).obj.addOne("split" -> "evaluation")))
    assertEquals(GoldFile.join(tampered, sidecar).labels, joined.labels)
    // Unknown IDs, missing label lines, and kind mismatches are errors, never skipped.
    val bad = GoldFile.join(blind("nope", "match") :: labels.tail, sidecar)
    assert(bad.errors.exists(_.contains("not in sidecar")))
    assert(bad.errors.exists(_.contains(s"${id("w1-w2")} has no label line")))
    val kindBad =
      GoldFile.join(labels, meta(id("w1-w2"), "researcher", "evaluation") :: sidecar.tail)
    assert(kindBad.errors.exists(_.contains("kind differs")))
  }

  test("no labels: render reports BLOCKED") {
    val r = Evaluator.evaluate(res, GoldFile.parse(Nil))
    assert(Evaluator.render(r).last.contains("BLOCKED"))
  }

  test("matching packages never import the evaluator (labels cannot feed scoring)") {
    val root = SampleLoader.findRepoRoot(Path.of(".")).getOrElse(fail("repo root"))
    val main = root.resolve("modules/entity-resolution/src/main/scala/scholarchain/er")
    val offenders = Files
      .walk(main)
      .iterator()
      .asScala
      .toList
      .filter(p => p.toString.endsWith(".scala") && !p.toString.contains("/eval/"))
      .filter(p => Files.readString(p).contains("scholarchain.er.eval"))
    assertEquals(offenders, Nil)
  }
