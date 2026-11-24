package scholarchain.hadoop

import java.util.Locale
import scholarchain.core.*

/** Exact identifier normalization. Each function returns the canonical bare value or None. */
object Identifiers:
  val Doi = "doi"
  val Arxiv = "arxiv"
  val Orcid = "orcid"
  val OpenAlex = "openalex"
  val SemanticScholar = "s2"
  val Dblp = "dblp"
  val Schemes: Set[String] = Set(Doi, Arxiv, Orcid, OpenAlex, SemanticScholar, Dblp)

  private val DoiRe = "^10\\.\\d{4,9}/\\S+$".r
  private val ArxivNew = "^(\\d{4}\\.\\d{4,5})(v\\d+)?$".r
  private val ArxivOld = "^([a-z][a-z\\-]*(?:\\.[a-z]{2})?/\\d{7})(v\\d+)?$".r
  private val OpenAlexRe = "^([WAISCPFTwaiscpft])(\\d+)$".r
  private val S2Sha = "^[0-9a-f]{40}$".r
  private val S2Corpus = "^corpusid:(\\d+)$".r

  private def stripAny(s: String, prefixes: Seq[String]): String =
    prefixes.find(p => s.toLowerCase(Locale.ROOT).startsWith(p)).fold(s)(p => s.drop(p.length))

  def doi(raw: String): Option[String] =
    val s = stripAny(
      raw.trim,
      Seq(
        "https://doi.org/",
        "http://doi.org/",
        "https://dx.doi.org/",
        "http://dx.doi.org/",
        "doi:"
      )
    ).trim.toLowerCase(Locale.ROOT)
    Option(s).filter(DoiRe.matches)

  def arxiv(raw: String): Option[String] =
    val s = stripAny(
      raw.trim,
      Seq("https://arxiv.org/abs/", "http://arxiv.org/abs/", "https://arxiv.org/pdf/", "arxiv:")
    ).trim.toLowerCase(Locale.ROOT).stripSuffix(".pdf")
    s match
      case ArxivNew(id, _) => Some(id)
      case ArxivOld(id, _) => Some(id)
      case _ => None

  /** Bare `dddd-dddd-dddd-dddC`, checksum validated by core [[ResearcherId.fromOrcid]]. */
  def orcid(raw: String): Option[String] =
    val s = stripAny(raw.trim, Seq("http://orcid.org/", "orcid:"))
    ResearcherId.fromOrcid(s).toOption.map(_.value.stripPrefix("orcid:"))

  def openAlex(raw: String): Option[String] =
    stripAny(raw.trim, Seq("https://openalex.org/", "http://openalex.org/")) match
      case OpenAlexRe(p, n) => Some(p.toUpperCase(Locale.ROOT) + n)
      case _ => None

  def semanticScholar(raw: String): Option[String] =
    val s = stripAny(
      raw.trim,
      Seq("https://www.semanticscholar.org/paper/", "https://api.semanticscholar.org/")
    )
      .toLowerCase(Locale.ROOT)
    val last = s.split('/').lastOption.getOrElse("")
    if S2Sha.matches(last) then Some(last)
    else
      s match
        case S2Corpus(n) => Some("corpus:" + n)
        case _ => None

  def dblp(raw: String): Option[String] =
    Option(raw.trim).filter(s => s.nonEmpty && !s.exists(_.isWhitespace))

  def normalize(scheme: String, raw: String): Option[String] = scheme match
    case Doi => doi(raw)
    case Arxiv => arxiv(raw)
    case Orcid => orcid(raw)
    case OpenAlex => openAlex(raw)
    case SemanticScholar => semanticScholar(raw)
    case Dblp => dblp(raw)
    case _ => None

  def key(scheme: String, value: String): String = s"$scheme:$value"

  /** Classifies an electronic-edition URL (dblp `ee`, Crossref `URL`) into an identifier scheme. */
  def schemeOfUrl(url: String): Option[String] =
    val u = url.trim.toLowerCase(Locale.ROOT)
    if u.contains("doi.org/") then Some(Doi)
    else if u.contains("arxiv.org/") then Some(Arxiv)
    else if u.contains("semanticscholar.org/") then Some(SemanticScholar)
    else None

/** Name normalization for blocking. */
object Names:
  private val HomonymSuffix = "\\s+\\d{4}$".r

  /** NFKC, lower case, punctuation collapsed (core [[StableHash.normalizeText]]); dblp homonym
    * numbers (`Name 0001`) removed.
    */
  def normalize(raw: String): String =
    StableHash.normalizeText(HomonymSuffix.replaceFirstIn(raw.trim, ""))

  def tokens(raw: String): List[String] = normalize(raw).split(' ').filter(_.nonEmpty).toList

  def lastName(raw: String): String = tokens(raw).lastOption.getOrElse("")

  def initials(raw: String): String = tokens(raw).dropRight(1).flatMap(_.headOption).mkString

object Blocking:
  val Researcher = "researcher"
  val Work = "work"

  /** Bounded coauthor fan-out per mention (at most this many `rc:` keys). */
  val MaxCoauthorKeys: Int = 10

  /** Researcher keys: normalized full name, last name + initials, last name + coauthor last name,
    * last name + affiliation. All keys are prefixed so researcher and work blocks never mix.
    */
  def researcherKeys(m: BlockMemberV1): List[String] =
    val last = Names.lastName(m.name)
    if last.isEmpty then Nil
    else
      val full = List("rn:" + Names.normalize(m.name))
      val init = List(s"ri:$last|${Names.initials(m.name)}")
      val co = m.coauthors
        .map(Names.lastName)
        .filter(_.nonEmpty)
        .distinct
        .sorted
        .take(MaxCoauthorKeys)
        .map(c => s"rc:$last|$c")
      val aff =
        m.affiliation.map(StableHash.normalizeText).filter(_.nonEmpty).map(a => s"ra:$last|$a")
      (full ++ init ++ co ++ aff.toList).distinct.sorted

  /** Work keys: first four title tokens, first two title tokens + year, venue + year + first token.
    */
  def workKeys(m: BlockMemberV1): List[String] =
    val t = Names.tokens(m.name).filter(_.length > 2)
    if t.isEmpty then Nil
    else
      val title = List("wt:" + t.take(4).mkString(" "))
      val year = m.year.map(y => s"wy:${t.take(2).mkString(" ")}|$y")
      val venue = for
        v <- m.venue.map(StableHash.normalizeText).filter(_.nonEmpty)
        y <- m.year
      yield s"wv:$v|$y|${t.head}"
      (title ++ year.toList ++ venue.toList).distinct.sorted

  def keys(m: BlockMemberV1): List[String] =
    if m.kind == Researcher then researcherKeys(m) else workKeys(m)

  /** Deterministic cap: members arrive sorted; the first `cap` are retained, the rest overflow. */
  def cap[A](sorted: List[A], cap: Int): (List[A], List[(A, Int)]) =
    val (kept, over) = sorted.splitAt(cap)
    (kept, over.zipWithIndex.map((a, i) => (a, cap + i)))

object Features:
  private def round(d: Double): Double = math.rint(d * 1e6) / 1e6
  private def b(x: Boolean): Double = if x then 1.0 else 0.0

  def jaccard(a: Set[String], b: Set[String]): Double =
    if a.isEmpty && b.isEmpty then 0.0 else round((a & b).size.toDouble / (a | b).size)

  /** 1.0 agree, 0.0 disagree, 0.5 when either side is unknown. */
  def agreement(a: Option[String], b: Option[String]): Double = (a, b) match
    case (Some(x), Some(y)) => if x == y then 1.0 else 0.0
    case _ => 0.5

  private def yearGap(a: Option[Int], b: Option[Int]): Double =
    (for x <- a; y <- b yield math.abs(x - y).toDouble).getOrElse(-1.0)

  private def norm(o: Option[String]): Option[String] =
    o.map(StableHash.normalizeText).filter(_.nonEmpty)

  /** Features in a fixed order; values are rounded to 6 decimals. */
  def of(l: BlockMemberV1, r: BlockMemberV1): List[MatchFeature] =
    val common = List(
      "year_gap" -> yearGap(l.year, r.year),
      "venue_agreement" -> agreement(norm(l.venue), norm(r.venue)),
      "same_source" -> b(l.provenance.sourceDatasetId == r.provenance.sourceDatasetId)
    )
    val specific =
      if l.kind == Blocking.Researcher then
        List(
          "name_exact" -> b(Names.normalize(l.name) == Names.normalize(r.name)),
          "name_token_jaccard" -> jaccard(Names.tokens(l.name).toSet, Names.tokens(r.name).toSet),
          "last_name_equal" -> b(Names.lastName(l.name) == Names.lastName(r.name)),
          "initials_compatible" -> {
            val (x, y) = (Names.initials(l.name), Names.initials(r.name))
            b(x.startsWith(y) || y.startsWith(x))
          },
          "coauthor_jaccard" -> jaccard(
            l.coauthors.map(Names.lastName).toSet,
            r.coauthors.map(Names.lastName).toSet
          ),
          "affiliation_agreement" -> agreement(norm(l.affiliation), norm(r.affiliation)),
          "orcid_agreement" -> agreement(l.orcid, r.orcid)
        )
      else
        List(
          "title_exact" -> b(Names.normalize(l.name) == Names.normalize(r.name)),
          "title_token_jaccard" -> jaccard(Names.tokens(l.name).toSet, Names.tokens(r.name).toSet),
          "doi_agreement" -> agreement(l.doi, r.doi)
        )
    (specific ++ common).map((n, v) => MatchFeature(n, v))

  def candidateId(kind: String, left: String, right: String): String =
    "cand:hd:v1:" + StableHash.digest("match-candidate:v1", Seq(kind, left, right))

/** Pre-entity-resolution identities for mentions. */
object Mentions:

  /** Hadoop-stage mention ID convention: `mention:<workId>#<position>`; core defines no MentionId
    * derivation (promotion into core is a domain-engineer follow-up).
    */
  def id(workId: WorkId, position: Int): String = s"mention:${workId.value}#$position"

  /** A valid ORCID gives `orcid:...`; otherwise the singleton-cluster ID
    * `ResearcherId.derive(mentionId)` (core: the anchor is the smallest member mention ID, which
    * for a singleton cluster is the mention itself).
    */
  def researcherId(m: AuthorMention): ResearcherId =
    m.orcid
      .flatMap(o => ResearcherId.fromOrcid(o).toOption)
      .getOrElse(ResearcherId.derive(m.mentionId))

/** Unordered coauthor pairs: n*(n-1)/2 per team of n distinct researchers. */
object Pairs:
  final case class Member(researcherId: ResearcherId, mentionId: String, position: Int)

  def potential(n: Int): Long = n.toLong * (n - 1) / 2

  def of(
      team: List[Member],
      workId: WorkId,
      year: Option[Int],
      prov: Provenance
  ): List[PairCandidateV1] =
    val v = team.toVector
    (for
      i <- v.indices.iterator
      j <- (i + 1 until v.size).iterator
      pair <- CanonicalPair.of(v(i).researcherId, v(j).researcherId).toOption.iterator
    yield
      val (a, b) = if pair.a == v(i).researcherId then (v(i), v(j)) else (v(j), v(i))
      PairCandidateV1(
        HadoopFormats.V1,
        CoauthorPairCandidate(
          SchemaVersions.V1,
          a.researcherId,
          b.researcherId,
          workId,
          year,
          prov
        ),
        a.mentionId,
        b.mentionId,
        a.position,
        b.position
      )
    ).toList
