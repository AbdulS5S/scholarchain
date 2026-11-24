package scholarchain.er.normalize

import java.util.Locale
import scholarchain.core.ResearcherId

/** External identifier schemes. `authoritative` schemes (DOI, ORCID, OpenAlex, Semantic Scholar)
  * produce a conflict record when both sides carry different values; the others (arXiv, repository
  * URL) only contribute agreement.
  */
enum IdScheme(val wire: String, val authoritative: Boolean):
  case Doi extends IdScheme("doi", true)
  case Orcid extends IdScheme("orcid", true)
  case OpenAlex extends IdScheme("openalex", true)
  case S2 extends IdScheme("s2", true)
  case Arxiv extends IdScheme("arxiv", false)
  case RepoUrl extends IdScheme("repo_url", false)

object IdScheme:
  def fromWire(s: String): Option[IdScheme] = values.find(_.wire == s)

/** Exact-identifier normalization rules (part of `er-normalize-v1`). Each rule returns the
  * canonical value or a reason code. Two identifiers of one scheme are equal exactly when their
  * normalized values are equal.
  */
object Identifiers:
  private def lower(s: String): String = s.toLowerCase(Locale.ROOT)

  private def stripPrefixCI(s: String, prefixes: Seq[String]): String =
    prefixes.find(p => lower(s).startsWith(p)).fold(s)(p => s.substring(p.length))

  private val DoiPrefixes = Seq(
    "https://doi.org/",
    "http://doi.org/",
    "https://dx.doi.org/",
    "http://dx.doi.org/",
    "doi.org/",
    "doi:"
  )
  private val DoiRe = "^10\\.\\d{4,9}/\\S+$".r

  /** DOI: trim, strip `https://doi.org/`, `http://dx.doi.org/`, `doi:` (case-insensitive), decode
    * `%2F`, lower case (DOIs are case-insensitive), require `10.<4-9 digits>/<suffix>`.
    */
  def doi(raw: String): Either[String, String] =
    val v = lower(stripPrefixCI(raw.trim, DoiPrefixes).trim.replace("%2F", "/").replace("%2f", "/"))
    if DoiRe.matches(v) then Right(v) else Left("invalid-doi")

  private val ArxivNew = "^(\\d{4}\\.\\d{4,5})(v\\d+)?$".r
  private val ArxivOld = "^([a-z-]+(?:\\.[a-z]{2})?/\\d{7})(v\\d+)?$".r
  private val ArxivPrefixes = Seq(
    "https://arxiv.org/abs/",
    "http://arxiv.org/abs/",
    "https://arxiv.org/pdf/",
    "http://arxiv.org/pdf/",
    "arxiv.org/abs/",
    "arxiv:"
  )

  /** arXiv: strip `arXiv:` and abs/pdf URL prefixes, drop `.pdf` and the version suffix (`v2`);
    * accepts new-style `YYMM.NNNNN` and old-style `archive(.XX)/NNNNNNN`.
    */
  def arxiv(raw: String): Either[String, String] =
    val v = lower(stripPrefixCI(raw.trim, ArxivPrefixes).trim).stripSuffix(".pdf")
    v match
      case ArxivNew(id, _) => Right(id)
      case ArxivOld(id, _) => Right(id)
      case _ => Left("invalid-arxiv")

  private val OrcidPrefixes =
    Seq("https://orcid.org/", "http://orcid.org/", "orcid.org/", "orcid:")
  private val Orcid16 = "^\\d{15}[\\dX]$".r

  /** ORCID: strip URL or `orcid:` prefix, remove dashes and spaces, upper case `x`, require 16
    * characters, validate the ISO 7064 MOD 11-2 checksum with core [[ResearcherId]]; canonical form
    * `dddd-dddd-dddd-dddC`.
    */
  def orcid(raw: String): Either[String, String] =
    val compact =
      stripPrefixCI(raw.trim, OrcidPrefixes)
        .replace("-", "")
        .replace(" ", "")
        .toUpperCase(Locale.ROOT)
    if !Orcid16.matches(compact) then Left("invalid-orcid")
    else if !ResearcherId.orcidChecksumValid(compact) then Left("orcid-checksum-invalid")
    else Right(compact.grouped(4).mkString("-"))

  private val OpenAlexPrefixes =
    Seq("https://openalex.org/", "http://openalex.org/", "https://api.openalex.org/", "openalex:")
  private val OpenAlexRe = "^[WAISCPFTV]\\d+$".r

  /** OpenAlex: strip URL or `openalex:` prefix (and an entity path such as `works/`), upper case,
    * require entity letter plus digits (`W123`, `A456`).
    */
  def openAlex(raw: String): Either[String, String] =
    val stripped = stripPrefixCI(raw.trim, OpenAlexPrefixes)
    val v = stripped.split('/').last.toUpperCase(Locale.ROOT)
    if OpenAlexRe.matches(v) then Right(v) else Left("invalid-openalex")

  private val S2Hex = "^[0-9a-f]{40}$".r
  private val S2Corpus = "^corpusid:(\\d+)$".r
  private val S2Digits = "^\\d+$".r

  /** Semantic Scholar: last path segment of a semanticscholar.org URL (query dropped), lower case;
    * a 40-hex paper SHA, `CorpusId:<n>` (canonical `corpusid:<n>`), or a numeric (author) ID.
    */
  def s2(raw: String): Either[String, String] =
    val noQuery = raw.trim.takeWhile(c => c != '?' && c != '#').stripSuffix("/")
    val v = lower(if lower(noQuery).contains("semanticscholar.org") then noQuery.split('/').last
    else noQuery)
      .stripPrefix("s2:")
    v match
      case S2Hex() => Right(v)
      case S2Corpus(n) => Right(s"corpusid:$n")
      case S2Digits() => Right(v)
      case _ => Left("invalid-s2")

  private val UrlRe = "^(?i)(https?)://([^/?#]+)([^?#]*).*$".r

  /** Repository URL: require http(s); lower-case host, drop `www.`; drop query, fragment, trailing
    * `/` and `.git`; for github.com, gitlab.com, and bitbucket.org keep only `owner/repo` and lower
    * case it. Canonical form `host/path` (no scheme, so http and https agree).
    */
  def repoUrl(raw: String): Either[String, String] =
    raw.trim match
      case UrlRe(_, host, path) =>
        val h = lower(host).stripPrefix("www.")
        val p = path.stripSuffix("/").stripSuffix(".git").stripSuffix("/")
        val segs = p.split('/').filter(_.nonEmpty).toList
        if h.isEmpty then Left("invalid-repo-url")
        else if Set("github.com", "gitlab.com", "bitbucket.org").contains(h) then
          if segs.size < 2 then Left("invalid-repo-url")
          else Right(s"$h/${lower(segs(0))}/${lower(segs(1).stripSuffix(".git"))}")
        else Right((h :: segs).mkString("/"))
      case _ => Left("invalid-repo-url")

  def normalize(scheme: IdScheme, raw: String): Either[String, String] = scheme match
    case IdScheme.Doi => doi(raw)
    case IdScheme.Orcid => orcid(raw)
    case IdScheme.OpenAlex => openAlex(raw)
    case IdScheme.S2 => s2(raw)
    case IdScheme.Arxiv => arxiv(raw)
    case IdScheme.RepoUrl => repoUrl(raw)
