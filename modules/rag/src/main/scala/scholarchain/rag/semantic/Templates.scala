package scholarchain.rag.semantic

import scholarchain.core.*
import scholarchain.storage.*

/** Versioned template identity, rendered as `<name>.tmpl.v<version>`. Any change to a template's
  * output text (wording, field order, number format, list order, caps) bumps `version`. The id is
  * part of the vector key derivation, so a bumped template never reuses a key.
  */
final case class TemplateId(name: String, version: Int):
  def render: String = s"$name.tmpl.v$version"

/** Run and source version for a rendering pass. `sourceVersion` names the graph/metric snapshot the
  * inputs were read from; it is part of the key, never part of the text.
  */
final case class RenderContext(runId: RunId, sourceVersion: String)

/** A researcher as named by the graph store. */
final case class NamedResearcher(id: ResearcherId, name: String)

/** Community record from the graph/metric store (Spark community detection output). */
final case class CommunityFacts(
    communityId: String,
    algorithm: String,
    window: TimeWindow,
    memberCount: Long,
    internalEdgeCount: Long,
    members: List[NamedResearcher],
    topics: List[Topic],
    institutions: List[Institution],
    provenance: List[Provenance]
)

/** A collaboration path from the graph store: `researchers(i)` and `researchers(i + 1)` are the
  * endpoints of `hops(i)`.
  */
final case class PathFacts(
    pathId: String,
    researchers: List[NamedResearcher],
    hops: List[CoauthorEdge],
    provenance: List[Provenance]
)

/** A representative paper; `authors` are (position, researcher) pairs from the graph store. */
final case class PaperFacts(
    work: WorkRecord,
    authors: List[(Int, NamedResearcher)],
    venueName: Option[String],
    citationCount: Option[Long],
    topics: List[Topic]
)

final case class ResearcherFacts(
    researcher: CanonicalResearcher,
    metrics: ResearcherMetrics,
    topics: List[Topic],
    institutions: List[Institution],
    representativeWorks: List[WorkRecord]
)

final case class TopicFacts(
    topic: Topic,
    window: TimeWindow,
    workCount: Long,
    researcherCount: Long,
    topResearchers: List[NamedResearcher],
    institutions: List[Institution],
    provenance: List[Provenance]
)

final case class InstitutionFacts(
    institution: Institution,
    window: TimeWindow,
    workCount: Long,
    researcherCount: Long,
    topTopics: List[Topic],
    provenance: List[Provenance]
)

/** Template output, before it becomes a storage [[SemanticDocument]]. */
final case class RenderedDocument(
    templateId: TemplateId,
    index: VectorIndex,
    docType: String,
    entityType: String,
    entityId: String,
    text: String,
    sourceRefs: List[SourceRef],
    researcherId: Option[ResearcherId],
    communityId: Option[String],
    timeWindow: Option[TimeWindow],
    topicIds: List[TopicId],
    institutionIds: List[InstitutionId],
    sourceDatasetId: String,
    runId: RunId,
    sourceVersion: String
):
  /** Key = core `ProfileId` over (entity, template id + source version, doc type, text hash): new
    * text always means a new key, so a key is never rebound (storage `KEY_REBIND`).
    */
  def key: ProfileId =
    ProfileId.derive(entityId, s"${templateId.render}|$sourceVersion", docType, None, text)

  def toSemanticDocument: SemanticDocument = SemanticDocument(
    key = key.value,
    index = index,
    docType = docType,
    text = text,
    sourceRefs = sourceRefs,
    entityId = entityId,
    entityType = entityType,
    researcherId = researcherId,
    communityId = communityId,
    timeWindow = timeWindow,
    topicIds = topicIds,
    institutionIds = institutionIds,
    sourceDatasetId = sourceDatasetId,
    runId = runId
  )

/** Pure formatting helpers: no clock, no locale, no hash-map iteration order. */
private[rag] object Fmt:
  /** Whole numbers as integers, others with 4 decimals (HALF_EVEN), never scientific notation. */
  def num(d: Double): Either[String, String] =
    if d.isNaN || d.isInfinite then Left("non-finite metric value")
    else if d.isWhole && math.abs(d) < 1e15 then Right(d.toLong.toString)
    else
      Right(BigDecimal(d).setScale(4, BigDecimal.RoundingMode.HALF_EVEN).bigDecimal.toPlainString)

  /** One line of display text: control and line-separator characters become spaces. */
  def clean(s: String): String =
    s.replaceAll("[\\p{Cntrl}\\u2028\\u2029]+", " ").replaceAll(" {2,}", " ").trim

  def window(w: TimeWindow): String = s"${w.startYear}-${w.endYear}"

  def refs(ps: List[Provenance]): List[SourceRef] =
    ps.map(p => SourceRef(p.sourceDatasetId, p.sourceRecordId)).distinct.sortBy(_.render)

  def datasets(ps: List[Provenance]): String =
    ps.map(_.sourceDatasetId).distinct.sorted.mkString("+")

  val MaxListedSources: Int = 10

  def sourcesLine(rs: List[SourceRef]): String =
    val shown = rs.take(MaxListedSources).map(_.render).mkString("; ")
    val more = if rs.size > MaxListedSources then s"; (+${rs.size - MaxListedSources} more)" else ""
    s"Sources (${rs.size} records): $shown$more"

  def listOrNone(xs: List[String]): String =
    if xs.isEmpty then "none recorded" else xs.mkString("; ")

private[rag] object Ids:
  def topics(ts: List[Topic]): Either[String, List[TopicId]] =
    seq(ts.map(t => TopicId.parse(t.topicId))).map(_.distinct.sortBy(_.value))
  def institutions(is: List[Institution]): Either[String, List[InstitutionId]] =
    seq(is.map(i => InstitutionId.parse(i.institutionId))).map(_.distinct.sortBy(_.value))
  def seq[A](xs: List[Either[String, A]]): Either[String, List[A]] =
    xs.foldRight[Either[String, List[A]]](Right(Nil))((x, acc) => x.flatMap(a => acc.map(a :: _)))
  def cond(ok: Boolean, err: => String): Either[String, Unit] = if ok then Right(()) else Left(err)
  private val Plain = "^[A-Za-z0-9][A-Za-z0-9._:/#-]{0,199}$".r
  def plain(what: String, s: String): Either[String, Unit] =
    cond(Plain.matches(s), s"invalid $what")

/** Deterministic rendering templates, one family per required vector index. Every template sorts
  * its lists, formats numbers with [[Fmt.num]], and labels counts and metrics as copied from the
  * graph or metric store. Rendered text is retrieval context only; exact figures for answers come
  * from graph/metric records (see [[GraphFact]]).
  */
object Templates:
  val ResearcherProfile: TemplateId = TemplateId("researcher-profile", 1)
  val CommunityProfile: TemplateId = TemplateId("community-profile", 1)
  val CollaborationPath: TemplateId = TemplateId("collaboration-path", 1)
  val RepresentativePaper: TemplateId = TemplateId("representative-paper", 1)
  val TopicSummary: TemplateId = TemplateId("topic-summary", 1)
  val InstitutionSummary: TemplateId = TemplateId("institution-summary", 1)

  val All: List[TemplateId] = List(
    ResearcherProfile,
    CommunityProfile,
    CollaborationPath,
    RepresentativePaper,
    TopicSummary,
    InstitutionSummary
  )

  val MaxRepresentativeWorks: Int = 5
  val MaxListedMembers: Int = 10
  val GraphFactsHeader: String = "Graph-store and metric-store facts (copied, not inferred):"

  private def topicLabels(ts: List[Topic]) = ts.map(t => Fmt.clean(t.label)).distinct.sorted
  private def instNames(is: List[Institution]) = is.map(i => Fmt.clean(i.name)).distinct.sorted
  private def person(n: NamedResearcher) = s"${Fmt.clean(n.name)} (${n.id.value})"

  def researcherProfile(f: ResearcherFacts, ctx: RenderContext): Either[String, RenderedDocument] =
    val r = f.researcher
    val prov = r.provenance ++ f.metrics.provenance ++ f.topics.map(_.provenance) ++
      f.institutions.map(_.provenance) ++ f.representativeWorks.map(_.provenance)
    for
      _ <- Ids.cond(
        f.metrics.researcherId == r.researcherId,
        "metrics belong to another researcher"
      )
      _ <- Ids.cond(prov.nonEmpty, "no provenance")
      topicIds <- Ids.topics(f.topics)
      instIds <- Ids.institutions(f.institutions)
      metrics <- Ids.seq(
        f.metrics.metrics
          .sortBy(_.metric.wire)
          .map(m => Fmt.num(m.value).map(v => s"- ${m.metric.wire} = $v"))
      )
    yield
      val works = f.representativeWorks
        .sortBy(w => (-w.year.getOrElse(0), Fmt.clean(w.title), w.workId.value))
        .take(MaxRepresentativeWorks)
        .map(w => s"- ${w.year.fold("n.d.")(_.toString)} ${Fmt.clean(w.title)} (${w.workId.value})")
      val refs = Fmt.refs(prov)
      val text = (List(
        s"Researcher profile [${ResearcherProfile.render}]",
        s"Researcher: ${Fmt.clean(r.displayName)} (${r.researcherId.value})",
        s"Window: ${Fmt.window(f.metrics.window)}",
        s"Institutions: ${Fmt.listOrNone(instNames(f.institutions))}",
        s"Topics: ${Fmt.listOrNone(topicLabels(f.topics))}",
        GraphFactsHeader
      ) ++ (if metrics.isEmpty then List("- none recorded") else metrics) ++
        List(
          s"Representative papers (graph store, newest first, at most $MaxRepresentativeWorks):"
        ) ++
        (if works.isEmpty then List("- none recorded") else works) ++
        List(Fmt.sourcesLine(refs))).mkString("\n")
      RenderedDocument(
        ResearcherProfile,
        VectorIndex.ResearcherProfile,
        "researcher_profile",
        "researcher",
        r.researcherId.value,
        text,
        refs,
        Some(r.researcherId),
        None,
        Some(f.metrics.window),
        topicIds,
        instIds,
        Fmt.datasets(prov),
        ctx.runId,
        ctx.sourceVersion
      )

  def communityProfile(c: CommunityFacts, ctx: RenderContext): Either[String, RenderedDocument] =
    val prov = c.provenance ++ c.topics.map(_.provenance) ++ c.institutions.map(_.provenance)
    for
      _ <- Ids.plain("communityId", c.communityId)
      _ <- Ids.cond(prov.nonEmpty, "no provenance")
      _ <- Ids.cond(c.memberCount >= 0 && c.internalEdgeCount >= 0, "negative count")
      topicIds <- Ids.topics(c.topics)
      instIds <- Ids.institutions(c.institutions)
    yield
      val members = c.members.distinct.sortBy(m => (Fmt.clean(m.name), m.id.value))
      val listed = members.take(MaxListedMembers).map(m => s"- ${person(m)}")
      val refs = Fmt.refs(prov)
      val text = (List(
        s"Collaboration community profile [${CommunityProfile.render}]",
        s"Community: ${c.communityId} (algorithm ${Fmt.clean(c.algorithm)})",
        s"Window: ${Fmt.window(c.window)}",
        s"Topics: ${Fmt.listOrNone(topicLabels(c.topics))}",
        s"Institutions: ${Fmt.listOrNone(instNames(c.institutions))}",
        GraphFactsHeader,
        s"- member_count = ${c.memberCount}",
        s"- internal_coauthor_edges = ${c.internalEdgeCount}",
        s"Listed members (graph store, by name, at most $MaxListedMembers):"
      ) ++ (if listed.isEmpty then List("- none recorded") else listed) ++
        List(Fmt.sourcesLine(refs))).mkString("\n")
      RenderedDocument(
        CommunityProfile,
        VectorIndex.CollaborationCommunity,
        "community_profile",
        "community",
        c.communityId,
        text,
        refs,
        None,
        Some(c.communityId),
        Some(c.window),
        topicIds,
        instIds,
        Fmt.datasets(prov),
        ctx.runId,
        ctx.sourceVersion
      )

  /** Structural path check shared by the template and [[GraphFact.fromPath]]: plain path id, at
    * least one hop, hops + 1 researchers, and every hop connects consecutive researchers.
    */
  private[rag] def checkPath(p: PathFacts): Either[String, Unit] =
    val rs = p.researchers
    def connects(i: Int): Boolean =
      val e = p.hops(i)
      Set(e.researcherA, e.researcherB) == Set(rs(i).id, rs(i + 1).id)
    for
      _ <- Ids.plain("pathId", p.pathId)
      _ <- Ids.cond(p.hops.nonEmpty, "empty path")
      _ <- Ids.cond(rs.size == p.hops.size + 1, "path needs hops + 1 researchers")
      _ <- Ids.cond(p.hops.indices.forall(connects), "hop does not connect consecutive researchers")
    yield ()

  def collaborationPath(p: PathFacts, ctx: RenderContext): Either[String, RenderedDocument] =
    val prov = p.provenance ++ p.hops.flatMap(_.provenance)
    val rs = p.researchers
    for
      _ <- checkPath(p)
      _ <- Ids.cond(prov.nonEmpty, "no provenance")
      weights <- Ids.seq(p.hops.map(h => Fmt.num(h.weight)))
    yield
      val steps = p.hops.indices.toList.map { i =>
        val h = p.hops(i)
        s"- step ${i + 1}: ${person(rs(i))} -> ${person(rs(i + 1))}; edge ${h.edgeId.value}; " +
          s"window ${Fmt.window(h.window)}; shared_works = ${h.workIds.distinct.size}; " +
          s"weight = ${weights(i)}"
      }
      val years = p.hops.map(_.window)
      val window = TimeWindow(years.map(_.startYear).min, years.map(_.endYear).max)
      val refs = Fmt.refs(prov)
      val text = (List(
        s"Collaboration path [${CollaborationPath.render}]",
        s"Path: ${p.pathId}",
        s"From: ${person(rs.head)}",
        s"To: ${person(rs.last)}",
        GraphFactsHeader,
        s"- path_length_hops = ${p.hops.size}",
        "Steps (graph store, in path order):"
      ) ++ steps ++ List(Fmt.sourcesLine(refs))).mkString("\n")
      RenderedDocument(
        CollaborationPath,
        VectorIndex.CollaborationPath,
        "collaboration_path",
        "collaboration_path",
        p.pathId,
        text,
        refs,
        Some(rs.head.id),
        None,
        Some(window),
        Nil,
        Nil,
        Fmt.datasets(prov),
        ctx.runId,
        ctx.sourceVersion
      )

  def representativePaper(p: PaperFacts, ctx: RenderContext): Either[String, RenderedDocument] =
    val w = p.work
    val prov = w.provenance :: p.topics.map(_.provenance)
    for
      topicIds <- Ids.topics(p.topics)
      _ <- Ids.cond(p.citationCount.forall(_ >= 0), "negative count")
    yield
      val authors =
        p.authors.sortBy((pos, a) => (pos, a.id.value)).map((pos, a) => s"$pos. ${person(a)}")
      val refs = Fmt.refs(prov)
      val text = (List(
        s"Representative paper [${RepresentativePaper.render}]",
        s"Title: ${Fmt.clean(w.title)}",
        s"Work: ${w.workId.value}",
        s"Year: ${w.year.fold("n.d.")(_.toString)}",
        s"Venue: ${p.venueName.map(Fmt.clean).getOrElse("none recorded")}",
        s"Topics: ${Fmt.listOrNone(topicLabels(p.topics))}",
        s"Authors (graph store, by position): ${Fmt.listOrNone(authors)}",
        GraphFactsHeader,
        s"- citation_count = ${p.citationCount.fold("not recorded")(_.toString)}",
        Fmt.sourcesLine(refs)
      )).mkString("\n")
      RenderedDocument(
        RepresentativePaper,
        VectorIndex.PaperAbstract,
        "paper_summary",
        "work",
        w.workId.value,
        text,
        refs,
        None,
        None,
        w.year.map(y => TimeWindow(y, y)),
        topicIds,
        Nil,
        Fmt.datasets(prov),
        ctx.runId,
        ctx.sourceVersion
      )

  def topicSummary(t: TopicFacts, ctx: RenderContext): Either[String, RenderedDocument] =
    val prov = t.topic.provenance :: (t.provenance ++ t.institutions.map(_.provenance))
    for
      topicIds <- Ids.topics(List(t.topic))
      instIds <- Ids.institutions(t.institutions)
      _ <- Ids.cond(t.workCount >= 0 && t.researcherCount >= 0, "negative count")
    yield
      val top = t.topResearchers.distinct.sortBy(m => (Fmt.clean(m.name), m.id.value))
      val refs = Fmt.refs(prov)
      val text = (List(
        s"Topic summary [${TopicSummary.render}]",
        s"Topic: ${Fmt.clean(t.topic.label)} (${t.topic.topicId})",
        s"Window: ${Fmt.window(t.window)}",
        s"Institutions: ${Fmt.listOrNone(instNames(t.institutions))}",
        s"Researchers (graph store, by name, at most $MaxListedMembers): " +
          Fmt.listOrNone(top.take(MaxListedMembers).map(person)),
        GraphFactsHeader,
        s"- work_count = ${t.workCount}",
        s"- researcher_count = ${t.researcherCount}",
        Fmt.sourcesLine(refs)
      )).mkString("\n")
      RenderedDocument(
        TopicSummary,
        VectorIndex.TopicInstitutionSummary,
        "topic_summary",
        "topic",
        t.topic.topicId,
        text,
        refs,
        None,
        None,
        Some(t.window),
        topicIds,
        instIds,
        Fmt.datasets(prov),
        ctx.runId,
        ctx.sourceVersion
      )

  def institutionSummary(
      i: InstitutionFacts,
      ctx: RenderContext
  ): Either[String, RenderedDocument] =
    val prov = i.institution.provenance :: (i.provenance ++ i.topTopics.map(_.provenance))
    for
      instIds <- Ids.institutions(List(i.institution))
      topicIds <- Ids.topics(i.topTopics)
      _ <- Ids.cond(i.workCount >= 0 && i.researcherCount >= 0, "negative count")
    yield
      val refs = Fmt.refs(prov)
      val text = (List(
        s"Institution summary [${InstitutionSummary.render}]",
        s"Institution: ${Fmt.clean(i.institution.name)} (${i.institution.institutionId})",
        s"Country: ${i.institution.countryCode.map(Fmt.clean).getOrElse("none recorded")}",
        s"Window: ${Fmt.window(i.window)}",
        s"Topics: ${Fmt.listOrNone(topicLabels(i.topTopics))}",
        GraphFactsHeader,
        s"- work_count = ${i.workCount}",
        s"- researcher_count = ${i.researcherCount}",
        Fmt.sourcesLine(refs)
      )).mkString("\n")
      RenderedDocument(
        InstitutionSummary,
        VectorIndex.TopicInstitutionSummary,
        "institution_summary",
        "institution",
        i.institution.institutionId,
        text,
        refs,
        None,
        None,
        Some(i.window),
        topicIds,
        instIds,
        Fmt.datasets(prov),
        ctx.runId,
        ctx.sourceVersion
      )
