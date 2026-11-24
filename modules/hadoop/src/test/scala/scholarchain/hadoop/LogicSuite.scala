package scholarchain.hadoop

import scholarchain.core.*
import upickle.default.{read, write}

class LogicSuite extends munit.FunSuite:
  import TestSupport.*

  private val w = work("conf/x/P1")
  private val cfg =
    Logic.TeamCfg(giantThreshold = 4, giantEmitPairs = false, maxCoauthorContext = 20)

  private def teamOf(
      n: Int,
      c: Logic.TeamCfg = cfg,
      ms: Option[List[AuthorMention]] = None
  ): MemSink =
    val mentions = ms.getOrElse((0 until n).map(i => mention(w.workId, i, s"Author $i")).toList)
    val payloads = (Logic.workPayload(write(w)) :: mentions.map(m =>
      Logic.mentionPayload(m.position, write(m))
    )).sorted
    val s = new MemSink
    Logic.team(w.workId.value, payloads.iterator, c, runId, s)
    s

  private def pairSet(s: MemSink): Set[Set[Int]] =
    s.lines("pairs").map(read[PairCandidateV1](_)).map(p => Set(p.positionA, p.positionB)).toSet

  test("pair generation: 1 author -> 0 pairs") {
    val s = teamOf(1)
    assertEquals(s.lines("pairs"), Nil)
    assertEquals(s.c(Ctr.PairsEmitted), 0L)
    assertEquals(read[PublicationTeam](s.lines("teams").head).researcherIds.size, 1)
  }

  test("pair generation: 2 authors -> exactly {0,1}") {
    assertEquals(pairSet(teamOf(2)), Set(Set(0, 1)))
  }

  test("pair generation: 3 authors -> {0,1} {0,2} {1,2}") {
    val s = teamOf(3)
    assertEquals(s.c(Ctr.PairsEmitted), 3L)
    assertEquals(pairSet(s), Set(Set(0, 1), Set(0, 2), Set(1, 2)))
  }

  test("pair generation: 4 authors (at threshold) -> 6 pairs, n*(n-1)/2") {
    val s = teamOf(4)
    assertEquals(s.lines("pairs").size, 6)
    assertEquals(pairSet(s), (for i <- 0 until 4; j <- i + 1 until 4 yield Set(i, j)).toSet)
  }

  test("pairs are canonical (researcherA < researcherB), carry work, year, positions, provenance") {
    teamOf(4).lines("pairs").map(read[PairCandidateV1](_)).foreach { p =>
      assert(Validation.validate(p.candidate).isRight, p)
      assertEquals(p.candidate.workId, w.workId)
      assertEquals(p.candidate.year, Some(2024))
      assertEquals(p.candidate.provenance.sourceRecordId, "conf/x/P1")
      assertEquals(p.candidate.provenance.stage, Stages.Teams.name)
      assertEquals(Mentions.id(w.workId, p.positionA), p.mentionA)
    }
  }

  test(
    "giant team above threshold: counted, reported, pairs suppressed (and emitted when enabled)"
  ) {
    val s = teamOf(6)
    assertEquals(s.c(Ctr.OversizeTeam), 1L)
    assertEquals(s.c(Ctr.PairsSuppressed), 15L)
    assertEquals(s.lines("pairs"), Nil)
    val g = read[GiantTeamV1](s.lines("giant").head)
    assertEquals((g.teamSize, g.threshold, g.potentialPairs, g.pairsEmitted), (6, 4, 15L, false))
    val e = teamOf(6, cfg.copy(giantEmitPairs = true))
    assertEquals(e.lines("pairs").size, 15)
    assertEquals(e.c(Ctr.PairsEmitted), 15L)
  }

  test("team: authorships keyed by mention+work, contexts list coauthors, accounting balances") {
    val s = teamOf(3)
    val as = s.lines("authorships").map(read[AuthorshipRecord](_))
    assertEquals(
      as.map(a => (a.mentionId, a.position)),
      (0 until 3).map(i => (Mentions.id(w.workId, i), i)).toList
    )
    val ctx0 = read[MentionContextV1](s.lines("contexts").head)
    assertEquals(ctx0.coauthorNames, List("Author 1", "Author 2"))
    assertEquals(s.c(Ctr.ReduceIn), 4L)
    assert(s.balanced)
  }

  test("team: the same ORCID twice is one team member, two authorships, no self pair") {
    val o = Some("0000-0002-1825-0097")
    val ms =
      List(mention(w.workId, 0, "A", o), mention(w.workId, 1, "B"), mention(w.workId, 2, "A2", o))
    val s = teamOf(3, ms = Some(ms))
    assertEquals(read[PublicationTeam](s.lines("teams").head).researcherIds.size, 2)
    assertEquals(s.lines("authorships").size, 3)
    assertEquals(s.lines("pairs").size, 1)
    assertEquals(s.c(Ctr.Duplicate), 1L)
  }

  test("team: mentions without a work are rejected with missing_work") {
    val m = mention(w.workId, 0, "A")
    val s = new MemSink
    Logic.team(w.workId.value, Iterator(Logic.mentionPayload(0, write(m))), cfg, runId, s)
    assertEquals(
      s.lines(Dirs.Rejects).map(read[RejectRecordV1](_).reasonCode),
      List(Reasons.MissingWork)
    )
    assert(s.balanced)
  }

  test("dedup: identical payloads merge, different payloads conflict into rejects") {
    val a = write(w)
    val b = write(w.copy(title = "Other", provenance = w.provenance.copy(sourceRecordId = "other")))
    val s = new MemSink
    Logic.dedup(
      "works",
      w.workId.value,
      List(a, a, b).sorted.iterator,
      Stages.DblpExtract,
      runId,
      s
    )
    assertEquals(s.lines("works"), List(List(a, b).min))
    assertEquals(s.c(Ctr.Duplicate), 1L)
    assertEquals(s.c(Ctr.Conflict), 1L)
    assertEquals(
      s.lines(Dirs.Rejects).map(read[RejectRecordV1](_).reasonCode),
      List(Reasons.ConflictingDuplicate)
    )
    assert(s.balanced)
  }

  private def member(id: String, workId: String) =
    BlockMemberV1(
      1,
      Blocking.Researcher,
      id,
      workId,
      "Example Author",
      Some(2024),
      None,
      None,
      None,
      None,
      Nil,
      Prov.of("dblp", s"rec-$id", Stages.Blocking, runId)
    )

  test(
    "block cap: first members kept in sorted order, overflow written as block_overflow rejects"
  ) {
    val ms = (1 to 5).map(i => write(member(s"m$i", s"w$i"))).toList.sorted
    val s = new MemSink
    Logic.block("rn:example author", ms.iterator, 3, runId, s)
    val b = read[BlockV1](s.lines("blocks").head)
    assertEquals(b.members.map(_.memberId), List("m1", "m2", "m3"))
    assertEquals((b.observedSize, b.overflowCount, b.cap), (5, 2, 3))
    assertEquals(s.c(Ctr.OversizeBlock), 1L)
    assertEquals(
      s.lines(Dirs.Rejects).map(read[RejectRecordV1](_)).map(r => (r.reasonCode, r.sourceRecordId)),
      List((Reasons.BlockOverflow, "rec-m4"), (Reasons.BlockOverflow, "rec-m5"))
    )
    assert(s.balanced)
  }

  test("co-blocked pairs skip coauthors on the same work; candidates merge block keys") {
    val b = BlockV1(
      1,
      "rn:x",
      Blocking.Researcher,
      List(member("m1", "w1"), member("m2", "w1"), member("m3", "w2")),
      3,
      0,
      10,
      Nil
    )
    val s = new MemSink
    val pairs = Logic.coBlocked(b, s)
    assertEquals(
      pairs.map(p => (p.left.memberId, p.right.memberId)),
      List(("m1", "m3"), ("m2", "m3"))
    )
    assertEquals(s.c(Ctr.SameWorkSkipped), 1L)
    val cs = new MemSink
    val other = pairs.head.copy(blockKey = "ri:x|e")
    Logic.candidate(List(write(pairs.head), write(other)).sorted.iterator, runId, cs)
    val c = read[MatchCandidateV1](cs.lines("candidates").head)
    assertEquals(c.blockKeys, List("ri:x|e", "rn:x"))
    assertEquals((c.leftId, c.rightId), ("m1", "m3"))
    assertEquals(c.provenance.map(_.sourceRecordId), List("rec-m1", "rec-m3"))
    assert(cs.balanced)
    assertEquals(cs.lines("candidates").size, 1)
    assertEquals(
      (cs.c(Ctr.ReduceIn), cs.c(Ctr.ReduceOut), cs.c(Ctr.ReduceMerged)),
      (2L, cs.lines("candidates").size.toLong, 1L)
    )
  }

  test("identifier key: cross-source link, same-source work conflict, duplicate refs merged") {
    def x(ds: String, et: String, id: String, raw: String) =
      write(ExternalIdV1(1, et, id, "doi", raw, Prov.of(ds, id, Stages.DblpExtract, runId)))
    val vals = List(
      x("dblp", "work", "work:dblp:a", "https://doi.org/10.5555/x"),
      x("dblp", "work", "work:dblp:a", "10.5555/X"),
      x("dblp", "work", "work:dblp:b", "10.5555/x"),
      x("crossref", "work", "work:crossref:10.5555/x", "10.5555/x")
    ).sorted
    val s = new MemSink
    Logic.identifier("doi:10.5555/x", vals.iterator, runId, s)
    val k = read[IdentifierKeyV1](s.lines("identifiers").head)
    assertEquals(
      (k.scheme, k.value, k.distinctEntities, k.crossSource, k.conflict),
      ("doi", "10.5555/x", 3, true, true)
    )
    assertEquals((s.c(Ctr.Duplicate), s.c(Ctr.Conflict), s.c(Ctr.CrossSourceLink)), (1L, 1L, 1L))
    assert(s.balanced)
  }

  test("mentions sharing an ORCID are a link, not a conflict") {
    def x(id: String) =
      write(
        ExternalIdV1(
          1,
          "mention",
          id,
          "orcid",
          "0000-0002-1825-0097",
          Prov.of("dblp", id, Stages.DblpExtract, runId)
        )
      )
    val s = new MemSink
    Logic.identifier("orcid:0000-0002-1825-0097", List(x("m1"), x("m2")).iterator, runId, s)
    assertEquals(read[IdentifierKeyV1](s.lines("identifiers").head).conflict, false)
  }
