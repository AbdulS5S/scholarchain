package scholarchain.er

import java.nio.charset.StandardCharsets
import java.nio.file.{Files, Path}
import scholarchain.core.*
import scholarchain.er.batch.SampleResolve
import scholarchain.er.resolve.{Resolver, ResolutionV1}
import scholarchain.er.TestFixtures.*
import upickle.default.*

/** SYNTHETIC Hadoop-shaped snapshot: one researcher block, one work block, three candidates (one
  * with a missing member).
  */
class SampleResolveSuite extends munit.FunSuite:
  private def member(
      kind: String,
      id: String,
      work: String,
      name: String,
      orcid: Option[String],
      doi: Option[String]
  ) =
    BlockMemberV1(
      1,
      kind,
      id,
      work,
      name,
      Some(2024),
      Some("Example Journal"),
      None,
      orcid,
      doi,
      List("Co Author"),
      prov("crossref", id)
    )

  private def cand(id: String, kind: String, l: String, r: String) =
    MatchCandidateV1(
      1,
      id,
      kind,
      l,
      r,
      List("k"),
      List(MatchFeature("name_exact", 1.0)),
      "hadoop-features-v1",
      List(prov("crossref", l))
    )

  // Literal Hadoop layout (not SampleResolve constants), so a v1/v2 reader drift fails here.
  private def snapshot(
      candDir: String = "candidates-v2/candidates",
      blockDir: String = "blocking-v2/blocks"
  ): Path =
    val root = Files.createTempDirectory("er-sample-resolve")
    val cd = Files.createDirectories(root.resolve(candDir))
    val bd = Files.createDirectories(root.resolve(blockDir))
    val rs = List(
      member(
        "researcher",
        "mention:work:crossref:10.5555/x.1#0",
        "work:crossref:10.5555/x.1",
        "Ada Lovelace",
        Some("0000-0002-1825-0097"),
        None
      ),
      member(
        "researcher",
        "mention:work:crossref:10.5555/x.2#0",
        "work:crossref:10.5555/x.2",
        "Ada Lovelace",
        Some("0000-0002-1825-0097"),
        None
      )
    )
    val ws = List(
      member(
        "work",
        "work:crossref:10.5555/x.1",
        "work:crossref:10.5555/x.1",
        "A Study",
        None,
        Some("10.5555/x.1")
      ),
      member(
        "work",
        "work:crossref:10.5555/x.3",
        "work:crossref:10.5555/x.3",
        "A Study",
        None,
        Some("10.5555/x.3")
      )
    )
    val blocks = List(
      BlockV1(1, "rn:ada", "researcher", rs, 2, 0, 100, Nil),
      BlockV1(1, "wt:a study", "work", ws, 2, 0, 100, Nil)
    )
    Files.writeString(bd.resolve("part-r-00000"), blocks.map(write(_)).mkString("\n") + "\n")
    val cs = List(
      cand("cand:b", "work", ws(0).memberId, ws(1).memberId),
      cand("cand:a", "researcher", rs(0).memberId, rs(1).memberId),
      cand("cand:c", "researcher", rs(0).memberId, "mention:work:crossref:10.5555/absent#0")
    )
    Files.writeString(cd.resolve("part-r-00000"), cs.map(write(_)).mkString("\n") + "\n")
    root

  test("reads the Hadoop v2 stage layout and rejects the stale v1 layout") {
    assertEquals(SampleResolve.CandidatesDir, "candidates-v2/candidates")
    assertEquals(SampleResolve.BlocksDir, "blocking-v2/blocks")
    assertEquals(SampleResolve.StageVersion, "er-sample-resolve-v2")
    val r = SampleResolve.resolve(snapshot())
    assert(
      r.runManifest.inputSnapshotIds.exists(_.startsWith("hadoop:candidates-v2/part-r-00000:"))
    )
    assert(r.runManifest.inputSnapshotIds.exists(_.startsWith("hadoop:blocking-v2/part-r-00000:")))
    val stale = snapshot("candidates-v1/candidates", "blocking-v1/blocks")
    val e = intercept[Exception](SampleResolve.resolve(stale))
    assert(e.getMessage.contains("candidates-v2/candidates"), e.getMessage)
  }

  test("resolves Hadoop candidates into sorted er-resolution-v1 lines, keeps missing members") {
    val r = SampleResolve.resolve(snapshot())
    assertEquals(r.resolutions.map(_.candidateId), List("cand:a", "cand:b"))
    assert(r.resolutions.forall(_.resolutionFormat == Resolver.Format))
    assert(r.resolutions.forall(_.adjudication.isEmpty))
    // Shared ORCID -> exact-id accept; different DOIs -> authoritative conflict, never merged.
    assertEquals(
      r.resolutions.map(x => (x.kind, x.category)),
      List("researcher" -> "accepted", "work" -> "conflict")
    )
    assertEquals(
      r.unresolvable.map(u => (u.candidateId, u.reasonCode)),
      List("cand:c" -> SampleResolve.MissingMember)
    )
    assertEquals(r.counts("researcher|accepted"), 1)
    assertEquals(r.counts("work|conflict"), 1)
    assertEquals(r.counts.values.sum, 2)
  }

  test("output files are byte-identical across runs and parse back") {
    val snap = snapshot()
    def run(): (Path, String) =
      val out = Files.createTempDirectory("er-sample-out")
      SampleResolve.writeOutput(SampleResolve.resolve(snap), out)
      out -> Files.readString(out.resolve(SampleResolve.ResolutionsFile), StandardCharsets.UTF_8)
    val (o1, a) = run()
    val (_, b) = run()
    assertEquals(a, b)
    val parsed = a.linesIterator.filter(_.nonEmpty).map(read[ResolutionV1](_)).toList
    assertEquals(parsed.size, 2)
    assert(Files.exists(o1.resolve(SampleResolve.SummaryFile)))
    assert(Files.readString(o1.resolve(SampleResolve.UnresolvableFile)).contains("cand:c"))
  }
