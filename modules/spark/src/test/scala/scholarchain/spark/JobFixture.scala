package scholarchain.spark

import java.nio.charset.StandardCharsets
import java.nio.file.{Files, Path}
import scholarchain.core.*
import scholarchain.er.model.Kinds
import scholarchain.er.resolve.{ResolutionV1, Resolver}
import upickle.default.*

/** Shared job fixture laid out like the Hadoop output tree, written with the real core and
  * entity-resolution codecs.
  *
  * W1 (2020): alice#0, bob#1. W2 (2021): alice2#0, carol#1, unresolved#2 (no authorship record).
  * ER: alice#0 ~ alice2#0 match (merged); bob ~ carol non_match (not merged).
  */
object JobFixture:
  val runId = RunManifest(1, "fixture", "h", List("s"), 0L).runId
  def p(rec: String) = Provenance("fixture", rec, "hadoop.teams", "1", runId)
  val w1 = WorkId.fromSource("dblp", "fx/w1").toOption.get
  val w2 = WorkId.fromSource("dblp", "fx/w2").toOption.get
  def m(w: WorkId, i: Int) = MentionId.derive(w, i)
  def rid(w: WorkId, i: Int) = ResearcherId.derive(m(w, i))

  def writeLines(dir: Path, lines: Seq[String]): Unit =
    Files.createDirectories(dir)
    val _ = Files.writeString(
      dir.resolve("part-r-00000"),
      lines.mkString("", "\n", "\n"),
      StandardCharsets.UTF_8
    )

  val aliceId = Seq(rid(w1, 0).value, rid(w2, 0).value).min
  val affiliation =
    Map((w1, 0) -> "Uni X", (w1, 1) -> "Uni X", (w2, 1) -> " -- ") // " -- " is blank: no ID

  def fixture(title: String = "Title"): (Path, Path) =
    val root = Files.createTempDirectory("sc-spark-job")
    val h = root.resolve("hadoop")
    val names = Map(
      (w1, 0) -> "Alice",
      (w1, 1) -> "Bob",
      (w2, 0) -> "A. Alice",
      (w2, 1) -> "Carol",
      (w2, 2) -> "Dan"
    )
    writeLines(
      h.resolve("graph-export-v1/works"),
      Seq(w1 -> 2020, w2 -> 2021).map((w, y) =>
        write(
          WorkRecord(
            1,
            w,
            s"$title ${w.value}",
            Some(y),
            Option.when(w == w1)("conf/fx"),
            None,
            SourceType.Dblp,
            if w == w1 then List("topic:fx") else Nil,
            p(w.value)
          )
        )
      )
    )
    writeLines(
      h.resolve("graph-export-v1/mentions"),
      names.toSeq.sortBy(_._2).map { case ((w, i), n) =>
        write(
          AuthorMention(
            1,
            m(w, i),
            w,
            i,
            n,
            None,
            affiliation.get((w, i)),
            p(w.value)
          )
        )
      }
    )
    writeLines(
      h.resolve("teams-v1/authorships"),
      names.keys.toSeq
        .filterNot(_ == (w2, 2))
        .sortBy(_._2)
        .map((w, i) => write(AuthorshipRecord(1, w, rid(w, i), m(w, i), i, p(w.value))))
    )
    val pairs = Seq((w1, 2020, 0, 1), (w2, 2021, 0, 1), (w2, 2021, 0, 2), (w2, 2021, 1, 2))
    writeLines(
      h.resolve("graph-export-v1/pairs"),
      pairs.map((w, y, a, b) =>
        write(
          PairCandidateV1(
            1,
            CoauthorPairCandidate(1, rid(w, a), rid(w, b), w, Some(y), p(w.value)),
            m(w, a),
            m(w, b),
            a,
            b
          )
        )
      )
    )
    def resolution(l: String, r: String, outcome: MatchOutcome) =
      val cand = CandidateId.derive(Kinds.Researcher, l, r)
      ResolutionV1(
        1,
        Resolver.Format,
        "fixture",
        "exact-id",
        cand,
        Kinds.Researcher,
        Nil,
        l,
        r,
        MatchDecision(
          1,
          Resolver.decisionId(cand, "pol", runId),
          l,
          r,
          Nil,
          1.0,
          0.9,
          "pol",
          outcome,
          p(cand)
        ),
        1.0,
        0.9,
        0.1,
        "fv",
        Nil,
        "ufv",
        Nil,
        Nil,
        Nil,
        None,
        None,
        Nil
      )
    val er = root.resolve("er")
    writeLines(
      er,
      Seq(
        write(resolution(m(w1, 0), m(w2, 0), MatchOutcome.Match)),
        write(resolution(m(w1, 1), m(w2, 1), MatchOutcome.NonMatch))
      )
    )
    // Benchmark path pairs: Alice-Bob (1 hop) and Bob-Carol (2 hops via Alice).
    val _ = Files.writeString(
      root.resolve("pairs.csv"),
      s"sourceId,targetId\n$aliceId,${rid(w1, 1).value}\n${rid(w1, 1).value},${rid(w2, 1).value}\n",
      StandardCharsets.UTF_8
    )
    (root, er)

  /** Adds the side files of the Hadoop EMR entrypoint's flat output layout (`EmrPipeline --out`) to
    * `<root>/hadoop`: `_run-manifest.json` (core `RecordedRunManifest`), `_pipeline.json`,
    * `_emr-run.json`, per-stage `_SUCCESS` and `_counters.json`, and stage outputs Spark does not
    * read (`rejects`, other stages). Returns the Hadoop run's core `RunId`.
    */
  def addEmrLayout(root: Path): RunId =
    val h = root.resolve("hadoop")
    val rec = RecordedRunManifest.of(
      RunManifest(1, "scholarchain-hadoop/1", "cfg", List("dblp:sha256:fixture"), 0L)
    )
    def put(rel: String, text: String): Unit =
      val f = h.resolve(rel)
      Files.createDirectories(f.getParent)
      val _ = Files.writeString(f, text, StandardCharsets.UTF_8)
    put("_run-manifest.json", write(rec))
    put("_pipeline.json", "{\"jobs\":[]}\n")
    put("_emr-run.json", s"{\"schema\":\"scholarchain-hadoop-emr-run.v1\",\"runLabel\":\"fx\"}\n")
    Seq("graph-export-v1", "teams-v1", "blocking-v2").foreach { s =>
      put(s"$s/_SUCCESS", "")
      put(s"$s/_counters.json", "{}\n")
    }
    writeLines(h.resolve("graph-export-v1/rejects"), Seq("{}"))
    writeLines(h.resolve("blocking-v2/blocks"), Seq("{}"))
    rec.runId
