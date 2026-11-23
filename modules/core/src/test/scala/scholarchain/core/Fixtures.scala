package scholarchain.core

/** Obviously fictional sample values. No real dataset records or identifiers. */
object Fixtures:
  def ok[A](e: Either[String, A]): A = e.fold(m => throw new AssertionError(m), a => a)

  val manifest: RunManifest =
    RunManifest(1, "pipeline-0.1.0-test", "cfg-hash-fictional", List("snap-b", "snap-a"), 7L)
  val runId: RunId = manifest.runId
  val prov: Provenance = Provenance("fictional-dataset", "rec-0001", "normalize", "1.0.0", runId)

  val title = "A Fictional Study of Graphs"
  val workId: WorkId = WorkId.derive(title, Some(2021), Some("Journal of Imaginary Results"))
  val ra: ResearcherId = ok(ResearcherId.parse("orcid:0000-0000-0000-0001"))
  val rb: ResearcherId = ResearcherId.derive("mention-fixture-0002")
  val pair: CanonicalPair = ok(CanonicalPair.of(rb, ra))
  val window: TimeWindow = TimeWindow(2019, 2021)
  val coPolicy = "coauthor-policy-v1"
  val coEdgeId: CoauthorEdgeId = CoauthorEdgeId.derive(pair, window, coPolicy)
  val evidenceId: EvidenceId =
    EvidenceId.derive(
      EvidenceType.SourceRecord,
      workId.value,
      "fictional-dataset",
      "rec-0001",
      title
    )
  val graphEdgeId: GraphEdgeId =
    GraphEdgeId.derive("COAUTHORED_WITH", ra.value, rb.value, false, coPolicy, List(evidenceId))

  val work: WorkRecord = WorkRecord(
    1,
    workId,
    title,
    Some(2021),
    Some("venue:fixture:V1"),
    None,
    SourceType.Synthetic,
    List("topic:fixture:T1"),
    prov
  )
  val mention: AuthorMention =
    AuthorMention(
      1,
      "mention-fixture-0001",
      workId,
      0,
      "Ada Fictional",
      None,
      Some("Nowhere Lab"),
      prov
    )
  val researcher: CanonicalResearcher =
    CanonicalResearcher(
      1,
      rb,
      "Bo Imaginary",
      List("mention-fixture-0002"),
      List("inst:fixture:I1"),
      List(prov)
    )
  val authorship: AuthorshipRecord =
    AuthorshipRecord(1, workId, ra, "mention-fixture-0001", 0, prov)
  val team: PublicationTeam = PublicationTeam(1, workId, List(ra, rb), Some(2021), List(prov))
  val candidate: CoauthorPairCandidate =
    CoauthorPairCandidate(1, pair.a, pair.b, workId, Some(2021), prov)
  val edge: CoauthorEdge =
    CoauthorEdge(1, coEdgeId, pair.a, pair.b, window, coPolicy, List(workId), 0.5, List(prov))
  val metrics: ResearcherMetrics = ResearcherMetrics(
    1,
    ra,
    window,
    List(
      MetricValue(CollaborationMetric.Degree, 1.5),
      MetricValue(CollaborationMetric.BridgeScore, 0.25)
    ),
    List(prov)
  )
  val venue: Venue = Venue(1, "venue:fixture:V1", "Journal of Imaginary Results", None, prov)
  val institution: Institution = Institution(1, "inst:fixture:I1", "Nowhere Lab", Some("ZZ"), prov)
  val topic: Topic = Topic(1, "topic:fixture:T1", "Imaginary Graphs", prov)
  val decision: MatchDecision = MatchDecision(
    1,
    "md-fixture-1",
    "mention-fixture-0001",
    "mention-fixture-0002",
    List(MatchFeature("name_jaro", 0.93), MatchFeature("coauthor_overlap", 0.4)),
    0.88,
    0.85,
    "er-policy-v1",
    MatchOutcome.Match,
    prov
  )
  val node: GraphNode =
    GraphNode(1, ra.value, "Researcher", Map("displayName" -> "Ada Fictional"), List(prov))
  val graphEdge: GraphEdge = GraphEdge(
    1,
    graphEdgeId,
    "COAUTHORED_WITH",
    ra.value,
    rb.value,
    false,
    coPolicy,
    List(evidenceId),
    List(prov)
  )
  val item: EvidenceItem =
    EvidenceItem(1, evidenceId, EvidenceType.SourceRecord, workId.value, Some(title), 0.9, prov)
  val bundle: EvidenceBundle = EvidenceBundle(
    1,
    "bundle-fixture-1",
    "plan-fixture-1",
    List(item),
    List(EvidencePath(List(ra.value, rb.value), List(graphEdgeId), List(evidenceId))),
    List(prov)
  )
  val plan: QueryPlan = QueryPlan(
    1,
    "plan-fixture-1",
    "Who coauthored with Ada Fictional?",
    List(QueryStep(QueryOperation.NeighborExpansion, ra.value, Map("depth" -> "1"))),
    prov
  )
  val claim: AnswerClaim = AnswerClaim(
    1,
    "claim-fixture-1",
    "The fictional researchers coauthored one work.",
    VerificationStatus.Verified,
    0.8,
    List(evidenceId),
    List(prov)
  )
  val answer: AnswerResponse =
    AnswerResponse(
      1,
      "answer-fixture-1",
      "Who coauthored with Ada Fictional?",
      List(claim),
      bundle,
      List(prov)
    )
