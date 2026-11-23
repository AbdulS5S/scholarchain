package scholarchain.core

import Fixtures.*
import Validation.validate

class ValidationContractSuite extends munit.FunSuite:

  private def rejects[A: Validator](a: A, fragment: String)(using munit.Location): Unit =
    val res = validate(a)
    assert(res.left.exists(_.exists(_.contains(fragment))), s"expected '$fragment' in $res")

  test("valid fixtures pass") {
    assert(validate(work).isRight)
    assert(validate(edge).isRight)
    assert(validate(candidate).isRight)
    assert(validate(decision).isRight)
    assert(validate(answer).isRight)
    assert(validate(RecordedRunManifest.of(manifest)).isRight)
  }

  test("missing or empty provenance is rejected") {
    rejects(work.copy(provenance = prov.copy(sourceRecordId = " ")), "provenance.sourceRecordId")
    rejects(work.copy(provenance = prov.copy(stage = "")), "provenance.stage")
    rejects(edge.copy(provenance = Nil), "at least one provenance link")
    rejects(researcher.copy(provenance = List(prov.copy(sourceDatasetId = ""))), "provenance[0]")
  }

  test("match scores and thresholds outside [0,1] are rejected") {
    rejects(decision.copy(score = 1.01), "score must be within [0,1]")
    rejects(decision.copy(threshold = -0.1), "threshold must be within [0,1]")
    rejects(decision.copy(score = Double.NaN), "score")
  }

  test("confidence outside [0,1] is rejected") {
    rejects(item.copy(confidence = 1.5), "confidence must be within [0,1]")
    rejects(claim.copy(confidence = -0.01), "confidence must be within [0,1]")
    assert(validate(decision.copy(score = 0.0, threshold = 1.0)).isRight)
  }

  test("unsupported schema versions are rejected") {
    rejects(work.copy(schemaVersion = 2), "unsupported schemaVersion 2")
    rejects(decision.copy(schemaVersion = 0), "unsupported schemaVersion 0")
  }

  test("pair and edge endpoints must be ordered and distinct") {
    rejects(candidate.copy(researcherA = pair.b, researcherB = pair.a), "unordered")
    rejects(candidate.copy(researcherB = pair.a), "identical")
    rejects(edge.copy(researcherA = pair.b, researcherB = pair.a), "unordered")
    rejects(edge.copy(researcherB = pair.a), "identical")
  }

  test("edge id must match its derivation") {
    rejects(edge.copy(policyVersion = "other-policy"), "edgeId does not match")
  }

  test("time windows with startYear > endYear are rejected") {
    rejects(metrics.copy(window = TimeWindow(2022, 2021)), "startYear 2022 > endYear 2021")
    assert(validate(metrics.copy(window = TimeWindow(2021, 2021))).isRight)
  }

  test("verified claims must cite evidence present in the bundle") {
    rejects(claim.copy(evidenceIds = Nil), "verified claim must cite")
    val other = EvidenceId.derive(EvidenceType.TextChunk, "x", "fictional-dataset", "rec-9", "y")
    rejects(answer.copy(claims = List(claim.copy(evidenceIds = List(other)))), "not in bundle")
    assert(validate(claim.copy(status = VerificationStatus.Unverified, evidenceIds = Nil)).isRight)
  }

  test("recorded run manifest must carry its derived run id") {
    val other = manifest.copy(seed = 99L).runId
    rejects(RecordedRunManifest(manifest, other), "runId does not match")
  }
