package scholarchain.er

import scholarchain.er.adjudication.*
import scholarchain.er.adjudication.AdjudicationResponse.Reasons
import scholarchain.er.TestFixtures.*

class AdjudicationSuite extends munit.FunSuite:
  private val enabled = AdjudicationConfig(enabled = true, maxCalls = 10)
  private val allowed = Set("cand", "left-id", "doi:10.1000/x")

  private def obj(fields: (String, ujson.Value)*): String = ujson.write(ujson.Obj.from(fields))

  test("default model and prompt versions; prompt resource loads") {
    assertEquals(AdjudicationConfig.DefaultModelVersion, "claude-opus-5-5")
    assertEquals(enabled.modelVersion, "claude-opus-5-5")
    assertEquals(enabled.promptVersion, "er-adjudication-prompt-v1")
    val t = Prompt.load("er-adjudication-prompt-v1").toOption.get
    assert(t.startsWith("prompt-version: er-adjudication-prompt-v1"))
    assert(t.contains("{{candidate_json}}") && t.contains("{{allowed_evidence_ids}}"))
    assert(Prompt.load("er-adjudication-prompt-v999").isLeft)
    assert(enabled.copy(promptVersion = "nope").validate.isLeft)
  }

  test("strict schema: valid responses parse") {
    val ok = obj(
      "decision" -> "reject",
      "rationale" -> "r",
      "evidence_ids" -> ujson.Arr("cand", "doi:10.1000/x")
    )
    assertEquals(
      AdjudicationResponse.parse(ok, allowed),
      Right(ParsedResponse("reject", "r", List("cand", "doi:10.1000/x")))
    )
    val abstain = obj("decision" -> "abstain", "rationale" -> "", "evidence_ids" -> ujson.Arr())
    assert(AdjudicationResponse.parse(abstain, allowed).isRight)
  }

  test("strict schema: violations become reason codes") {
    def reason(raw: String) = AdjudicationResponse.parse(raw, allowed).left.toOption
    val ev = ujson.Arr("cand")
    assertEquals(
      reason(
        obj("decision" -> "accept", "rationale" -> "r", "evidence_ids" -> ev, "confidence" -> 0.9)
      ),
      Some(Reasons.ExtraField)
    )
    assertEquals(
      reason(obj("decision" -> "accept", "rationale" -> "r")),
      Some(Reasons.MissingField)
    )
    assertEquals(
      reason(obj("decision" -> "maybe", "rationale" -> "r", "evidence_ids" -> ev)),
      Some(Reasons.UnknownDecision)
    )
    assertEquals(
      reason(
        obj("decision" -> "accept", "rationale" -> "r", "evidence_ids" -> ujson.Arr("invented-id"))
      ),
      Some(Reasons.UnknownEvidenceId)
    )
    assertEquals(
      reason(obj("decision" -> "accept", "rationale" -> "r", "evidence_ids" -> ujson.Arr())),
      Some(Reasons.NoEvidence)
    )
    assertEquals(
      reason(obj("decision" -> "accept", "rationale" -> 1, "evidence_ids" -> ev)),
      Some(Reasons.InvalidType)
    )
    assertEquals(
      reason(obj("decision" -> "accept", "rationale" -> "r", "evidence_ids" -> ujson.Arr(1))),
      Some(Reasons.InvalidType)
    )
    assertEquals(reason("accept, obviously"), Some(Reasons.MalformedJson))
    assertEquals(reason("[1]"), Some(Reasons.NotObject))
  }

  test("adjudicator is called only inside the band and decides there") {
    val fake = FakeAdjudicator(accepting)
    val outOfBand =
      input(researcher("x1", "Alice Brown"), researcher("x2", "Bob Green", coauthors = Nil))
    val out = resolve(List(inBandPair("1"), outOfBand), enabled, Some(fake)).resolutions
    assertEquals(fake.calls, List("cand-l1-r1"))
    val inBand = out.find(_.candidateId == "cand-l1-r1").get
    assertEquals((inBand.category, inBand.path), ("accepted", "llm-adjudicated"))
    assertEquals(inBand.adjudication.map(_.modelVersion), Some("claude-opus-5-5"))
    assertEquals(inBand.adjudication.map(_.promptVersion), Some("er-adjudication-prompt-v1"))
    assertNotEquals(out.find(_.candidateId != "cand-l1-r1").get.path, "llm-adjudicated")
  }

  test("max-calls bound: later in-band candidates stay unresolved with a reason") {
    val fake = FakeAdjudicator(accepting)
    val ins = (1 to 4).map(i => inBandPair(i.toString)).toList
    val res = resolve(ins, enabled.copy(maxCalls = 2), Some(fake))
    assertEquals(res.adjudicatorCalls, 2)
    assertEquals(fake.calls, List("cand-l1-r1", "cand-l2-r2"))
    val rest = res.resolutions.filterNot(r => fake.calls.contains(r.candidateId))
    assert(
      rest.forall(r =>
        r.category == "unresolved" && r.reasonCodes.contains(Reasons.BudgetExhausted)
      )
    )
  }

  test("disabled config or no adjudicator: no calls, unresolved") {
    val fake = FakeAdjudicator(accepting)
    val r = resolve(List(inBandPair("1")), AdjudicationConfig.Disabled, Some(fake)).resolutions.head
    assertEquals(fake.calls, Nil)
    assertEquals(r.category, "unresolved")
    assert(r.reasonCodes.contains(Reasons.Disabled))
  }

  test("abstain and invalid responses stay unresolved with reason codes") {
    val abstain = FakeAdjudicator(_ =>
      obj("decision" -> "abstain", "rationale" -> "unclear", "evidence_ids" -> ujson.Arr())
    )
    val a = resolve(List(inBandPair("1")), enabled, Some(abstain)).resolutions.head
    assertEquals((a.category, a.path), ("unresolved", "llm-adjudicated"))
    assert(a.reasonCodes.contains(Reasons.Abstain))
    val liar = FakeAdjudicator(_ =>
      obj(
        "decision" -> "accept",
        "rationale" -> "r",
        "evidence_ids" -> ujson.Arr("orcid:0000-0000-0000-0000")
      )
    )
    val b = resolve(List(inBandPair("1")), enabled, Some(liar)).resolutions.head
    assertEquals(b.category, "unresolved")
    assertEquals(b.adjudication.map(_.decision), Some("abstain"))
    assertEquals(b.adjudication.flatMap(_.reasonCode), Some(Reasons.UnknownEvidenceId))
    val thrower = FakeAdjudicator(_ => throw new RuntimeException("boom"))
    val c = resolve(List(inBandPair("1")), enabled, Some(thrower)).resolutions.head
    assertEquals(c.adjudication.flatMap(_.reasonCode), Some(Reasons.Error))
  }

  test("adjudicator receives an immutable view; source records are unchanged") {
    val in = inBandPair("1")
    var seen: Option[AdjudicationRequest] = None
    val fake = FakeAdjudicator { req => seen = Some(req); accepting(req) }
    val before = in.copy()
    val _ = resolve(List(in), enabled, Some(fake))
    assertEquals(in, before)
    val req = seen.get
    assertEquals(req.left.entityId, in.left.entityId)
    assert(req.allowedEvidenceIds.contains("cand-l1-r1"))
    assert(req.allowedEvidenceIds.contains(in.left.provenance.sourceRecordId))
  }

  test("cache key is deterministic and covers every component") {
    val k = AdjudicationCache.key("h", "p1", "m1", "pol1")
    assertEquals(k, AdjudicationCache.key("h", "p1", "m1", "pol1"))
    val variants = List(
      AdjudicationCache.key("h2", "p1", "m1", "pol1"),
      AdjudicationCache.key("h", "p2", "m1", "pol1"),
      AdjudicationCache.key("h", "p1", "m2", "pol1"),
      AdjudicationCache.key("h", "p1", "m1", "pol2")
    )
    assert(variants.forall(_ != k))
    assertEquals(variants.distinct.size, 4)
    assertEquals(requestHash, requestHash)
  }

  test("cache hit avoids a call and reproduces the decision") {
    val fake = FakeAdjudicator(accepting)
    val first = resolve(List(inBandPair("1")), enabled, Some(fake))
    val fake2 = FakeAdjudicator(_ => sys.error("must not be called"))
    val second = resolve(List(inBandPair("1")), enabled, Some(fake2), first.cache)
    assertEquals(fake2.calls, Nil)
    assertEquals(second.adjudicatorCalls, 0)
    val (a, b) = (first.resolutions.head, second.resolutions.head)
    assertEquals(a.category, b.category)
    assertEquals(b.adjudication.map(_.fromCache), Some(true))
    assertEquals(a.adjudication.map(_.cacheKey), b.adjudication.map(_.cacheKey))
  }

  private def requestHash: String =
    val in = inBandPair("1")
    val p = scholarchain.er.policy.Policies.ResearcherV1
    val ctxs = (ctx(in.left), ctx(in.right))
    val values = scholarchain.er.features.Features.compute("researcher", ctxs._1, ctxs._2)
    scholarchain.er.resolve.Resolver
      .request(in, "researcher", p, values, p.score(values)._1)
      .inputHash
