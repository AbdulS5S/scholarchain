package scholarchain.core

import upickle.default.*
import Fixtures.*

class SerializationContractSuite extends munit.FunSuite:

  private def roundTrip[A: ReadWriter: Validator](name: String, a: A)(using munit.Location): Unit =
    test(s"round-trip $name") {
      assertEquals(read[A](write(a)), a)
      assertEquals(Codec.decode[A](Codec.encode(a)), Right(a))
    }

  roundTrip("RunManifest", RecordedRunManifest.of(manifest))
  roundTrip("WorkRecord", work)
  roundTrip("AuthorMention", mention)
  roundTrip("CanonicalResearcher", researcher)
  roundTrip("AuthorshipRecord", authorship)
  roundTrip("PublicationTeam", team)
  roundTrip("CoauthorPairCandidate", candidate)
  roundTrip("CoauthorEdge", edge)
  roundTrip("ResearcherMetrics", metrics)
  roundTrip("Venue", venue)
  roundTrip("Institution", institution)
  roundTrip("Topic", topic)
  roundTrip("MatchDecision", decision)
  roundTrip("GraphNode", node)
  roundTrip("GraphEdge", graphEdge)
  roundTrip("EvidenceItem", item)
  roundTrip("EvidenceBundle", bundle)
  roundTrip("QueryPlan", plan)
  roundTrip("AnswerClaim", claim)
  roundTrip("AnswerResponse", answer)

  // Frozen wire examples (schema version 1). Changing any of these is a contract break.
  private val provJson =
    """{"sourceDatasetId":"fictional-dataset","sourceRecordId":"rec-0001","stage":"normalize","stageVersion":"1.0.0","runId":"run:sc:v1:aafd70f0878e4745a32dfd7067cce016"}"""

  val workJson: String =
    """{"schemaVersion":1,"workId":"work:sc:v1:6733e070822a26a313249ab56676ecce","title":"A Fictional Study of Graphs","year":2021,"venueId":"venue:fixture:V1","doi":null,"sourceType":"synthetic","topicIds":["topic:fixture:T1"],"provenance":""" + provJson + "}"

  val edgeJson: String =
    """{"schemaVersion":1,"edgeId":"coedge:sc:v1:2a769cb389326c217a202b97ad01d83c","researcherA":"orcid:0000-0000-0000-0001","researcherB":"researcher:sc:v1:b8039c2752b759f11e0846dceb8ab847","window":{"startYear":2019,"endYear":2021},"policyVersion":"coauthor-policy-v1","workIds":["work:sc:v1:6733e070822a26a313249ab56676ecce"],"weight":0.5,"provenance":[""" + provJson + "]}"

  val decisionJson: String =
    """{"schemaVersion":1,"decisionId":"md-fixture-1","leftId":"mention-fixture-0001","rightId":"mention-fixture-0002","features":[{"name":"name_jaro","value":0.93},{"name":"coauthor_overlap","value":0.4}],"score":0.88,"threshold":0.85,"policyVersion":"er-policy-v1","outcome":"match","provenance":""" + provJson + "}"

  val itemJson: String =
    """{"schemaVersion":1,"evidenceId":"evidence:sc:v1:352510decf3fc09f81f3d0813c068997","evidenceType":"source_record","refId":"work:sc:v1:6733e070822a26a313249ab56676ecce","excerpt":"A Fictional Study of Graphs","confidence":0.9,"provenance":""" + provJson + "}"

  val bundleJson: String =
    """{"schemaVersion":1,"bundleId":"bundle-fixture-1","queryPlanId":"plan-fixture-1","items":[""" + itemJson +
      """],"paths":[{"nodeIds":["orcid:0000-0000-0000-0001","researcher:sc:v1:b8039c2752b759f11e0846dceb8ab847"],"edgeIds":["gedge:sc:v1:373f29fb86bbdad3ed4884b6075257b5"],"evidenceIds":["evidence:sc:v1:352510decf3fc09f81f3d0813c068997"]}],"provenance":[""" + provJson + "]}"

  val answerJson: String =
    """{"schemaVersion":1,"answerId":"answer-fixture-1","question":"Who coauthored with Ada Fictional?","claims":[{"schemaVersion":1,"claimId":"claim-fixture-1","text":"The fictional researchers coauthored one work.","status":"verified","confidence":0.8,"evidenceIds":["evidence:sc:v1:352510decf3fc09f81f3d0813c068997"],"provenance":[""" + provJson +
      """]}],"bundle":""" + bundleJson + ""","provenance":[""" + provJson + "]}"

  private def frozen[A: ReadWriter: Validator](name: String, a: A, json: => String)(using
      munit.Location
  ): Unit =
    test(s"frozen wire format $name") {
      assertEquals(write(a), json)
      assertEquals(Codec.decode[A](json), Right(a))
    }

  frozen("WorkRecord", work, workJson)
  frozen("CoauthorEdge", edge, edgeJson)
  frozen("MatchDecision", decision, decisionJson)
  frozen("EvidenceBundle", bundle, bundleJson)
  frozen("AnswerResponse", answer, answerJson)

  test("enum wire strings are stable") {
    assertEquals(write(MatchOutcome.NonMatch), "\"non_match\"")
    assertEquals(write(EvidenceType.TextChunk), "\"text_chunk\"")
    assertEquals(write(CollaborationMetric.ClusteringCoefficient), "\"clustering_coefficient\"")
    assertEquals(write(QueryOperation.PathSearch), "\"path_search\"")
    assertEquals(write(VerificationStatus.Contradicted), "\"contradicted\"")
    assertEquals(write(SourceType.Crossref), "\"crossref\"")
    intercept[Exception](read[MatchOutcome]("\"maybe\""))
  }

  test("unsupported schemaVersion is rejected on decode") {
    val v2 = workJson.replaceFirst("\"schemaVersion\":1", "\"schemaVersion\":2")
    val res = Codec.decode[WorkRecord](v2)
    assert(res.left.exists(_.exists(_.contains("unsupported schemaVersion 2"))), res)
    val e2 = edgeJson.replaceFirst("\"schemaVersion\":1", "\"schemaVersion\":99")
    assert(Codec.decode[CoauthorEdge](e2).isLeft)
  }

  test("malformed stable IDs are rejected on decode") {
    val bad = workJson.replace("work:sc:v1:6733e070822a26a313249ab56676ecce", "work:sc:v1:XYZ")
    assert(Codec.decode[WorkRecord](bad).isLeft)
    val badOrcid = edgeJson.replace("orcid:0000-0000-0000-0001", "orcid:0000-0000-0000-0002")
    assert(Codec.decode[CoauthorEdge](badOrcid).isLeft)
  }
