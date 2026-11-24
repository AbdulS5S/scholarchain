package scholarchain.tests.hadoop

import scholarchain.core.*
import scholarchain.hadoop.*
import upickle.default.{read, write}

/** Duplicate IDs, cross-source identifier links, common-name block caps, and giant teams. */
class DuplicatesBlocksTeamsSuite extends munit.FunSuite:
  import TestSupport.MemSink

  private val run = TestSupport.runId

  // ------------------------------------------------------------------ duplicates

  test("identical duplicates merge into one record; accounting balances") {
    val w = write(TestSupport.work("k/dup"))
    val sink = new MemSink
    Logic.dedup("works", "k/dup", Iterator(w, w, w), Stages.DblpExtract, run, sink)
    assertEquals(sink.lines("works"), List(w))
    assertEquals(sink.lines(Dirs.Rejects), Nil)
    assertEquals((sink.c(Ctr.Duplicate), sink.c(Ctr.ReduceMerged)), (2L, 2L))
    assert(sink.balanced)
  }

  test("conflicting duplicates keep the smallest payload and reject the loser with its source") {
    val a = write(TestSupport.work("k/c", title = "Alpha"))
    val b = write(TestSupport.work("k/c", title = "Beta"))
    val sorted = List(b, a).sorted
    val outs = (1 to 2).map { _ =>
      val sink = new MemSink
      Logic.dedup("works", "k/c", sorted.iterator, Stages.DblpExtract, run, sink)
      sink
    }
    val sink = outs.head
    assertEquals(sink.lines("works"), List(sorted.head))
    val rj = sink.lines(Dirs.Rejects).map(read[RejectRecordV1](_))
    assertEquals(
      rj.map(r => (r.reasonCode, r.sourceDatasetId, r.sourceRecordId)),
      List((Reasons.ConflictingDuplicate, "dblp", "k/c"))
    )
    assertEquals(sink.c(Ctr.reason(Reasons.ConflictingDuplicate)), 1L)
    assert(sink.balanced)
    assertEquals(outs(0).out, outs(1).out)
  }

  private def doiXids(p: Parsers.Result): List[ExternalIdV1] =
    p.toOption.get.xids.filter(_.scheme == Identifiers.Doi)

  private def identify(xs: List[ExternalIdV1]): (IdentifierKeyV1, MemSink) =
    val keys = xs.map(x => Identifiers.normalize(x.scheme, x.rawValue).get).distinct
    assertEquals(keys.size, 1, keys.toString)
    val sink = new MemSink
    Logic.identifier(
      Identifiers.key(Identifiers.Doi, keys.head),
      xs.map(write(_)).sorted.iterator,
      run,
      sink
    )
    (read[IdentifierKeyV1](sink.lines("identifiers").head), sink)

  test("the same DOI from dblp and Crossref is a cross-source link, not a conflict") {
    val d = Parsers.dblp(
      """<article key="k/doi"><author>A</author><title>T</title><ee>https://doi.org/10.1145/ABC.123</ee></article>""",
      TestSupport.ctx("dblp", Stages.DblpExtract)
    )
    val c =
      Parsers.crossref("""{"DOI":"10.1145/abc.123","title":["T"]}""", TestSupport.ctx("crossref"))
    val dx = doiXids(d)
    val (k, sink) = identify(dx ++ doiXids(c) ++ dx)
    assertEquals(k.key, "doi:10.1145/abc.123")
    assertEquals((k.crossSource, k.conflict, k.distinctEntities), (true, false, 2))
    assertEquals(sink.c(Ctr.CrossSourceLink), 1L)
    assertEquals(sink.c(Ctr.Conflict), 0L)
    assertEquals(sink.c(Ctr.ReduceMerged), 1L)
    assert(sink.balanced)
  }

  test("one DOI on two different works of the same source is flagged as a conflict") {
    val ctx = TestSupport.ctx("dblp", Stages.DblpExtract)
    def rec(k: String) =
      Parsers.dblp(
        s"""<article key="$k"><title>T</title><ee>https://doi.org/10.1145/SAME</ee></article>""",
        ctx
      )
    val (k, sink) = identify(doiXids(rec("k/one")) ++ doiXids(rec("k/two")))
    assertEquals((k.crossSource, k.conflict, k.distinctEntities), (false, true, 2))
    assertEquals(sink.c(Ctr.Conflict), 1L)
  }

  test("a dblp ee that sets WorkRecord.doi also yields a DOI identifier for linking") {
    val p = Parsers
      .dblp(
        """<article key="k/bare"><title>T</title><ee>doi:10.1145/BARE</ee></article>""",
        TestSupport.ctx("dblp", Stages.DblpExtract)
      )
      .toOption
      .get
    assertEquals(p.works.head.doi, Some("10.1145/bare"))
    assertEquals(doiXids(Right(p)).flatMap(x => Identifiers.doi(x.rawValue)), List("10.1145/bare"))
  }

  // ------------------------------------------------------------------ common-name blocks

  private def weiWang(i: Int): BlockMemberV1 =
    val wid = f"dblp:w$i%04d"
    BlockMemberV1(
      HadoopFormats.V1,
      Blocking.Researcher,
      s"mention:$wid#0",
      wid,
      if i % 3 == 0 then "WEI WANG" else if i % 3 == 1 then f"Wei Wang $i%04d" else "wei-wang",
      Some(2000 + i % 20),
      None,
      None,
      None,
      None,
      Nil,
      Prov.of("dblp", wid, Stages.Blocking, run)
    )

  private def runBlock(payloads: List[String], cap: Int): MemSink =
    val sink = new MemSink
    Logic.block("rn:wei wang", payloads.sorted.iterator, cap, run, sink)
    sink

  test("500 'Wei Wang' mentions share one key; block capped at 100, 400 overflow recorded") {
    val members = (0 until 500).map(weiWang).toList
    members.foreach(m => assert(Blocking.researcherKeys(m).contains("rn:wei wang"), m.name))
    val payloads = members.map(write(_))
    val sink = runBlock(payloads, 100)
    val b = read[BlockV1](sink.lines("blocks").head)
    assertEquals(sink.lines("blocks").size, 1)
    assertEquals((b.members.size, b.observedSize, b.overflowCount, b.cap), (100, 500, 400, 100))
    assertEquals(b.members.map(write(_)), payloads.sorted.take(100))
    val rj = sink.lines(Dirs.Rejects).map(read[RejectRecordV1](_))
    assertEquals(rj.size, 400)
    assert(rj.forall(_.reasonCode == Reasons.BlockOverflow))
    assertEquals(
      rj.map(r => "rank (\\d+)".r.findFirstMatchIn(r.detail).get.group(1).toInt),
      (100 until 500).toList
    )
    assertEquals(rj.map(_.sourceRecordId).toSet.size, 400)
    assertEquals(
      (
        sink.c(Ctr.OversizeBlock),
        sink.c(Ctr.BlockOverflowMembers),
        sink.c(Ctr.reason(Reasons.BlockOverflow))
      ),
      (1L, 400L, 400L)
    )
    assert(sink.balanced)
    val shuffled = new scala.util.Random(42L).shuffle(payloads)
    assertEquals(runBlock(shuffled, 100).out, sink.out)
    assertEquals(Logic.coBlocked(b, new MemSink).size.toLong, Pairs.potential(100))
  }

  test(
    "cap boundaries: exactly cap has no overflow, cap + 1 overflows one; duplicates do not count"
  ) {
    val ps = (0 until 101).map(i => write(weiWang(i))).toList
    val atCap = runBlock(ps.take(100), 100)
    assertEquals(atCap.lines(Dirs.Rejects), Nil)
    assertEquals(atCap.c(Ctr.OversizeBlock), 0L)
    val over = runBlock(ps, 100)
    assertEquals(over.lines(Dirs.Rejects).size, 1)
    val dups = runBlock(ps.take(100) ++ ps.take(100), 100)
    assertEquals(dups.lines(Dirs.Rejects), Nil)
    assertEquals(dups.c(Ctr.Duplicate), 100L)
    assert(dups.balanced)
    assertEquals(
      Blocking.cap(List("a", "b", "c", "d", "e"), 2),
      (List("a", "b"), List(("c", 2), ("d", 3), ("e", 4)))
    )
  }

  // ------------------------------------------------------------------ giant teams

  private def teamPayloads(
      key: String,
      n: Int,
      orcids: Map[Int, String]
  ): List[String] =
    val w = TestSupport.work(key)
    (Logic.workPayload(write(w)) :: (0 until n).toList.map(i =>
      Logic.mentionPayload(i, write(TestSupport.mention(w.workId, i, s"Author $i", orcids.get(i))))
    )).sorted

  private def runTeam(
      key: String,
      n: Int,
      cfg: Logic.TeamCfg,
      orcids: Map[Int, String] = Map.empty
  ) =
    val sink = new MemSink
    Logic.team(key, teamPayloads(key, n, orcids).iterator, cfg, run, sink)
    sink

  test("1000-author team: giant record and counter, pairs suppressed by default, exact potential") {
    val sink = runTeam("k/giant", 1000, Logic.TeamCfg(Conf.DefaultGiantThreshold, false, 20))
    val g = sink.lines("giant").map(read[GiantTeamV1](_))
    assertEquals(
      g.map(x => (x.teamSize, x.threshold, x.potentialPairs, x.pairsEmitted)),
      List((1000, 100, 499500L, false))
    )
    assertEquals(sink.lines("pairs"), Nil)
    assertEquals(
      (sink.c(Ctr.OversizeTeam), sink.c(Ctr.PairsSuppressed), sink.c(Ctr.PairsEmitted)),
      (1L, 499500L, 0L)
    )
    assertEquals(read[PublicationTeam](sink.lines("teams").head).researcherIds.distinct.size, 1000)
    assertEquals(sink.lines("authorships").size, 1000)
    val ctxs = sink.lines("contexts").map(read[MentionContextV1](_))
    assertEquals(ctxs.size, 1000)
    assert(ctxs.forall(_.coauthorNames.size <= 20))
    assert(sink.balanced)
  }

  test("giant pairs enabled on a 30-author team: exactly n(n-1)/2 distinct canonical pairs") {
    val sink = runTeam("k/thirty", 30, Logic.TeamCfg(10, true, 20))
    val pairs = sink.lines("pairs").map(read[PairCandidateV1](_))
    assertEquals(pairs.size.toLong, Pairs.potential(30))
    assertEquals(pairs.size, 435)
    val ends = pairs.map(p => (p.candidate.researcherA.value, p.candidate.researcherB.value))
    assertEquals(ends.distinct.size, 435)
    assert(ends.forall((a, b) => a < b))
    assertEquals(read[GiantTeamV1](sink.lines("giant").head).pairsEmitted, true)
    assertEquals(sink.c(Ctr.PairsEmitted), 435L)
    assertEquals(runTeam("k/thirty", 30, Logic.TeamCfg(10, true, 20)).out, sink.out)
  }

  test("team at exactly the threshold is not giant; a repeated ORCID collapses to one member") {
    val at = runTeam("k/ten", 10, Logic.TeamCfg(10, false, 20))
    assertEquals(at.lines("giant"), Nil)
    assertEquals(at.lines("pairs").size, 45)
    val orcid = "0000-0002-1825-0097"
    val dup = runTeam("k/orc", 10, Logic.TeamCfg(10, false, 20), Map(2 -> orcid, 7 -> orcid))
    assertEquals(read[PublicationTeam](dup.lines("teams").head).researcherIds.size, 9)
    assertEquals(dup.lines("pairs").size.toLong, Pairs.potential(9))
    assertEquals(dup.lines("authorships").size, 10)
  }

  test("pair potential is exact for huge and degenerate teams") {
    assertEquals(Pairs.potential(0), 0L)
    assertEquals(Pairs.potential(1), 0L)
    assertEquals(Pairs.potential(100000), 4999950000L)
    assertEquals(Pairs.potential(Int.MaxValue), 2305843005992468481L)
  }
