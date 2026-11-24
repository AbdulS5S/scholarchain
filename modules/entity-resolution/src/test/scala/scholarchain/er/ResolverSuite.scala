package scholarchain.er

import scholarchain.core.MatchOutcome
import scholarchain.er.features.FeatureValue
import scholarchain.er.policy.{Band, Policies}
import scholarchain.er.resolve.*
import scholarchain.er.TestFixtures.*

class ResolverSuite extends munit.FunSuite:
  private val p = Policies.ResearcherV1

  test("policies validate; versions and thresholds are distinct and ordered") {
    assert(Policies.ResearcherV1.validate.isRight)
    assert(Policies.WorkV1.validate.isRight)
    assertNotEquals(Policies.ResearcherV1.version, Policies.WorkV1.version)
    assert(p.tReject < p.adjudicateLow && p.adjudicateHigh < p.tAccept)
  }

  test("threshold banding is inclusive at both thresholds") {
    assertEquals(p.band(p.tAccept), Band.Accept)
    assertEquals(p.band(p.tAccept - 1e-6), Band.Unresolved)
    assertEquals(p.band(p.tReject), Band.Reject)
    assertEquals(p.band(p.tReject + 1e-6), Band.Unresolved)
    assert(p.inAdjudicationBand(p.adjudicateLow) && p.inAdjudicationBand(p.adjudicateHigh))
    assert(
      !p.inAdjudicationBand(p.adjudicateLow - 1e-6) && !p.inAdjudicationBand(
        p.adjudicateHigh + 1e-6
      )
    )
  }

  test("invalid policies are refused") {
    assert(p.copy(tReject = 0.9).validate.isLeft)
    assert(p.copy(adjudicateLow = p.tReject).validate.isLeft)
    assert(p.copy(adjudicateHigh = p.tAccept).validate.isLeft)
    assert(p.copy(weights = List("nope" -> 1.0)).validate.isLeft)
    assert(
      Resolver
        .resolveAll(
          Nil,
          config().copy(workPolicy = p),
          None,
          scholarchain.er.adjudication.AdjudicationCache.Empty
        )
        .isLeft
    )
  }

  test("score renormalizes over present features; missing is not zero") {
    val (s, cov) = p.score(
      List(
        FeatureValue("researcher_name_similarity", Some(1.0)),
        FeatureValue("coauthor_overlap", None)
      )
    )
    assertEqualsDouble(s, 1.0, 0.0)
    assertEqualsDouble(cov, 0.30, 1e-9)
  }

  test("authoritative ID conflict yields a conflict record and never merges") {
    val l = work(
      "w1",
      "Same Title Here",
      year = Some(2020),
      ids = Map("doi" -> "10.1000/a", "arxiv" -> "2101.00001")
    )
    val r = work(
      "w2",
      "Same Title Here",
      ds = "openalex",
      year = Some(2020),
      ids = Map("doi" -> "10.1000/b", "arxiv" -> "2101.00001")
    )
    val res = resolve(List(input(l, r))).resolutions.head
    assertEquals(res.category, "conflict")
    assertEquals(res.decision.outcome, MatchOutcome.NonMatch)
    assertEquals(res.path, "exact-id")
    assertEquals(res.conflict.map(_.conflicts.map(_.scheme)), Some(List("doi")))
    assert(res.conflict.exists(_.sources.map(_.sourceDatasetId) == List("crossref", "openalex")))
  }

  test("exact-ID agreement accepts only without an authoritative conflict") {
    val a = researcher("a", "J. Smith", ids = Map("orcid" -> "0000-0002-1825-0097"))
    val b = researcher(
      "b",
      "Zed Q. Other",
      ds = "orcid",
      ids = Map("orcid" -> "https://orcid.org/0000-0002-1825-0097")
    )
    val ok = resolve(List(input(a, b))).resolutions.head
    assertEquals(
      (ok.category, ok.path, ok.decision.outcome),
      ("accepted", "exact-id", MatchOutcome.Match)
    )
    assertEquals(ok.reasonCodes, List("exact-id-agreement:orcid"))
    val c = b.copy(externalIds = b.externalIds + ("openalex" -> "A9"))
    val d = a.copy(externalIds = a.externalIds + ("openalex" -> "A8"))
    val bad = resolve(List(input(d, c))).resolutions.head
    assertEquals(bad.category, "conflict")
  }

  test("invalid identifiers are recorded as issues, not used") {
    val a = researcher("a", "J. Smith", ids = Map("orcid" -> "0000-0002-1825-0098"))
    val b = researcher("b", "J. Smith", ids = Map("orcid" -> "0000-0002-1825-0097"))
    val res = resolve(List(input(a, b))).resolutions.head
    assertEquals(res.idIssues, List("left:orcid:orcid-checksum-invalid"))
    assertNotEquals(res.category, "conflict")
  }

  test("deterministic bibliographic path for works and researchers") {
    val w1 =
      work("w1", "A Study of Graphs.", year = Some(2024), authors = List("Ann Lee", "Bo Chen"))
    val w2 = work(
      "w2",
      "a study of <b>graphs</b>",
      ds = "dblp",
      year = Some(2024),
      authors = List("A. Lee", "B. Chen")
    )
    val res = resolve(List(input(w1, w2))).resolutions.head
    assertEquals((res.category, res.path), ("accepted", "deterministic-bibliographic"))
    val r1 = researcher("r1", "Ann Lee", coauthors = List("Bo Chen"))
    val r2 = researcher("r2", "Lee, Ann", ds = "dblp", coauthors = List("B. Chen"))
    val rr = resolve(List(input(r1, r2))).resolutions.head
    assertEquals((rr.category, rr.path), ("accepted", "deterministic-bibliographic"))
  }

  test("probabilistic reject, low coverage stays unresolved") {
    val a = researcher(
      "a",
      "Alice Brown",
      coauthors = List("X Y"),
      affiliation = Some("Alpha"),
      position = Some(0),
      teamSize = Some(2)
    )
    val b = researcher(
      "b",
      "Bob Green",
      coauthors = List("Z W"),
      affiliation = Some("Beta"),
      position = Some(1),
      teamSize = Some(2)
    )
    val rej = resolve(List(input(a, b))).resolutions.head
    assertEquals(
      (rej.category, rej.path, rej.decision.threshold),
      ("rejected", "probabilistic", p.tReject)
    )
    val sparse = resolve(
      List(input(researcher("c", "J. Smith"), researcher("d", "J. Smith")))
    ).resolutions.head
    assertEquals(sparse.category, "unresolved")
    assert(sparse.reasonCodes.contains("insufficient-coverage"))
  }

  test("every decision is a full record with provenance and nothing is dropped") {
    val ins = List(inBandPair("1"), input(work("w1", "x"), work("w2", "y")))
    val bad = input(work("w3", "x"), work("w4", "y")).copy(left = work("other", "x"))
    val out = resolve(bad :: ins).resolutions
    assertEquals(out.size, 3)
    assert(out.exists(r => r.reasonCodes == List("input-mismatch") && r.category == "unresolved"))
    out.foreach { r =>
      assertEquals(r.decision.provenance.stage, "er.resolve")
      assertEquals(r.decision.provenance.stageVersion, "er-resolve-v1")
      assertEquals(r.decision.provenance.runId, runId)
      assertEquals(r.decision.policyVersion, Policies.forKind(r.kind).version)
      assertEquals(r.blockKeys, List("test-block"))
      assertEquals(r.sources.map(_.side), List("left", "right"))
      assert(r.decision.features.nonEmpty)
    }
  }

  test("outputs are deterministic and independent of input order") {
    val ins = List(inBandPair("1"), inBandPair("2"), input(work("w1", "x"), work("w2", "y")))
    val a = resolve(ins).resolutions
    val b = resolve(ins.reverse).resolutions
    assertEquals(a, b)
    assertEquals(upickle.default.write(a), upickle.default.write(b))
  }
