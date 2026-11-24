package scholarchain.core

import Fixtures.*

class StableIdContractSuite extends munit.FunSuite:

  test("hash framing is length-prefixed and documented") {
    val framed = new String(StableHash.frame("d", Seq("ab", "c")), "UTF-8")
    assertEquals(framed, "3:1:d2:ab1:c")
    assertNotEquals(StableHash.digest("d", Seq("ab", "c")), StableHash.digest("d", Seq("a", "bc")))
    assertEquals(StableHash.digest("d", Seq("x")).length, StableHash.TruncatedHexLength)
  }

  test("golden derived IDs (v1 derivations are frozen)") {
    assertEquals(runId.value, "run:sc:v1:aafd70f0878e4745a32dfd7067cce016")
    assertEquals(workId.value, "work:sc:v1:6733e070822a26a313249ab56676ecce")
    assertEquals(rb.value, "researcher:sc:v1:b8039c2752b759f11e0846dceb8ab847")
    assertEquals(coEdgeId.value, "coedge:sc:v1:2a769cb389326c217a202b97ad01d83c")
    assertEquals(evidenceId.value, "evidence:sc:v1:352510decf3fc09f81f3d0813c068997")
    assertEquals(graphEdgeId.value, "gedge:sc:v1:373f29fb86bbdad3ed4884b6075257b5")
  }

  test("CandidateId reproduces the Phase 4 Hadoop derivation and canonicalizes pair order") {
    val expected = "cand:hd:v1:000e7230c02defef323da9a729bc0bcf"
    assertEquals(CandidateId.derive("researcher", "m1", "m2"), expected)
    assertEquals(
      CandidateId.derive("researcher", "m1", "m2"),
      "cand:hd:v1:" + StableHash.digest("match-candidate:v1", Seq("researcher", "m1", "m2"))
    )
    assertEquals(CandidateId.derive("researcher", "m2", "m1"), expected)
    assertNotEquals(CandidateId.derive("work", "m1", "m2"), expected)
  }

  test("WorkId prefers authoritative source id, normalizes derived inputs") {
    assertEquals(
      WorkId.preferred(Some("fixture" -> "W0001"), title, None, None).value,
      "work:fixture:W0001"
    )
    assertEquals(
      WorkId.preferred(None, title, Some(2021), Some("Journal of Imaginary Results")),
      workId
    )
    assertEquals(
      WorkId.derive(
        "  a fictional STUDY, of graphs! ",
        Some(2021),
        Some("journal of imaginary results")
      ),
      workId
    )
    assert(WorkId.parse("work:sc:notahash").isLeft)
    assert(WorkId.parse("work:Bad:1").isLeft)
    assert(WorkId.parse("work:fixture:has space").isLeft)
  }

  test("ORCID checksum validation") {
    assert(ResearcherId.fromOrcid("0000-0000-0000-0001").isRight)
    assert(ResearcherId.fromOrcid("https://orcid.org/0000-0000-0000-0001").isRight)
    assert(ResearcherId.fromOrcid("0000-0000-0000-0002").isLeft)
    assert(ResearcherId.parse("orcid:0000-0000-0000").isLeft)
    assert(ResearcherId.parse("researcher:sc:v1:short").isLeft)
  }

  test("pair canonicalization orders lexicographically and rejects identical endpoints") {
    val p1 = ok(CanonicalPair.of(ra, rb))
    val p2 = ok(CanonicalPair.of(rb, ra))
    assertEquals(p1, p2)
    assert(p1.a.value < p1.b.value)
    assertEquals(p1.a, ra)
    assert(CanonicalPair.of(ra, ra).isLeft)
  }

  test("IDs are deterministic and order-insensitive where documented") {
    val m2 = manifest.copy(inputSnapshotIds = List("snap-a", "snap-b", "snap-a"))
    assertEquals(m2.runId, runId)
    assertNotEquals(manifest.copy(seed = 8L).runId, runId)
    assertEquals(
      GraphEdgeId.derive("COAUTHORED_WITH", rb.value, ra.value, false, coPolicy, List(evidenceId)),
      graphEdgeId
    )
    assertNotEquals(
      GraphEdgeId.derive("CITES", "a", "b", true, "p", Nil),
      GraphEdgeId.derive("CITES", "b", "a", true, "p", Nil)
    )
    assertNotEquals(CoauthorEdgeId.derive(pair, TimeWindow(2019, 2022), coPolicy), coEdgeId)
    val c1 = ChunkId.derive("e", "v1", "abstract", Some(0), "text")
    assertEquals(c1, ChunkId.derive("e", "v1", "abstract", Some(0), "text"))
    assertNotEquals(c1, ChunkId.derive("e", "v1", "abstract", None, "text"))
    assert(c1.value.matches("^chunk:sc:v1:[0-9a-f]{32}$"))
    assert(ProfileId.derive("e", "v1", "profile", None, "t").value.startsWith("profile:sc:v1:"))
    assert(ChunkId.parse(c1.value).isRight)
    assert(EvidenceId.parse("evidence:sc:v1:123").isLeft)
    assert(RunId.parse("run:2026-11-23").isLeft)
  }
