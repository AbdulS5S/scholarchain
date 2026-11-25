package scholarchain.rag.semantic

import scholarchain.core.*

/** Small fixed corpus for template, chunking, and retrieval smoke tests (not an evaluation set). */
object SemanticFixtures:
  val run: RunId = RunManifest(1, "p8", "cfg", List("snap-p8"), 7L).runId
  val ctx: RenderContext = RenderContext(run, "graph-snap-1")

  def prov(ds: String, rec: String): Provenance = Provenance(ds, rec, "spark-graph", "v1", run)

  def topic(ext: String, label: String): Topic =
    Topic(1, TopicId.fromSource("openalex", ext).toOption.get.value, label, prov("openalex", ext))
  def inst(name: String): Institution =
    Institution(1, InstitutionId.fromName(name).value, name, Some("US"), prov("openalex", name))
  def work(ext: String, title: String, year: Int, topics: List[Topic]): WorkRecord = WorkRecord(
    1,
    WorkId.fromSource("openalex", ext).toOption.get,
    title,
    Some(year),
    None,
    None,
    SourceType.values.head,
    topics.map(_.topicId),
    prov("openalex", ext)
  )

  final case class Person(
      key: String,
      name: String,
      topics: List[Topic],
      institution: Institution,
      works: List[WorkRecord]
  ):
    val id: ResearcherId = ResearcherId.derive(s"mention:$key")
    def named: NamedResearcher = NamedResearcher(id, name)
    def facts(degree: Double, betweenness: Double): ResearcherFacts = ResearcherFacts(
      CanonicalResearcher(
        1,
        id,
        name,
        List(s"mention:$key"),
        List(institution.institutionId),
        List(prov("dblp", key))
      ),
      ResearcherMetrics(
        1,
        id,
        TimeWindow(2018, 2022),
        List(
          MetricValue(CollaborationMetric.Degree, degree),
          MetricValue(CollaborationMetric.Betweenness, betweenness)
        ),
        List(prov("metrics", key))
      ),
      topics,
      List(institution),
      works
    )

  val tQec: Topic = topic("T1", "Quantum error correction")
  val tSurface: Topic = topic("T2", "Surface codes")
  val tFold: Topic = topic("T3", "Protein folding")
  val tMd: Topic = topic("T4", "Molecular dynamics")
  val tReef: Topic = topic("T5", "Coral reef ecology")
  val tAcid: Topic = topic("T6", "Ocean acidification")
  val tGnn: Topic = topic("T7", "Graph neural networks")
  val tCite: Topic = topic("T8", "Citation networks")
  val allTopics: List[Topic] = List(tQec, tSurface, tFold, tMd, tReef, tAcid, tGnn, tCite)

  val iQuantum: Institution = inst("Institute of Quantum Computing")
  val iBio: Institution = inst("Biophysics Research Center")
  val iMarine: Institution = inst("Marine Science Laboratory")
  val iData: Institution = inst("Data Systems University")

  val alice: Person = Person(
    "alice",
    "Alice Qubit",
    List(tQec, tSurface),
    iQuantum,
    List(
      work("W1", "Surface code decoders for quantum error correction", 2021, List(tQec, tSurface))
    )
  )
  val bob: Person = Person(
    "bob",
    "Bob Fold",
    List(tFold, tMd),
    iBio,
    List(work("W2", "Protein folding pathways from molecular dynamics", 2020, List(tFold, tMd)))
  )
  val carol: Person = Person(
    "carol",
    "Carol Reef",
    List(tReef, tAcid),
    iMarine,
    List(work("W3", "Coral bleaching under ocean acidification", 2019, List(tReef, tAcid)))
  )
  val dan: Person = Person(
    "dan",
    "Dan Graph",
    List(tGnn, tCite),
    iData,
    List(work("W4", "Graph neural networks for citation recommendation", 2022, List(tGnn, tCite)))
  )
  val people: List[Person] = List(alice, bob, carol, dan)

  def community(id: String, ps: List[Person]): CommunityFacts = CommunityFacts(
    id,
    "label-propagation",
    TimeWindow(2018, 2022),
    ps.size.toLong,
    (ps.size * (ps.size - 1) / 2).toLong,
    ps.map(_.named),
    ps.flatMap(_.topics),
    ps.map(_.institution),
    List(prov("communities", id))
  )

  val communities: List[CommunityFacts] = List(
    community("comm-quantum", List(alice)),
    community("comm-biophysics", List(bob)),
    community("comm-marine", List(carol)),
    community("comm-graph", List(dan))
  )

  def topicFacts(t: Topic, p: Person): TopicFacts =
    TopicFacts(
      t,
      TimeWindow(2018, 2022),
      12,
      3,
      List(p.named),
      List(p.institution),
      List(prov("metrics", t.topicId))
    )
  val topicSummaries: List[TopicFacts] =
    people.flatMap(p => p.topics.map(topicFacts(_, p)))
  def instFacts(p: Person): InstitutionFacts =
    InstitutionFacts(
      p.institution,
      TimeWindow(2018, 2022),
      40,
      9,
      p.topics,
      List(prov("metrics", p.key))
    )

  def edge(a: Person, b: Person, works: Int): CoauthorEdge =
    val pair = CanonicalPair.of(a.id, b.id).toOption.get
    val w = TimeWindow(2019, 2021)
    CoauthorEdge(
      1,
      CoauthorEdgeId.derive(pair, w, "coauthor.v1"),
      pair.a,
      pair.b,
      w,
      "coauthor.v1",
      (1 to works).toList.map(i => WorkId.fromSource("openalex", s"E$i").toOption.get),
      works.toDouble * 0.5,
      List(prov("dblp", s"edge-${a.key}-${b.key}"))
    )
