package scholarchain.hadoop

import java.io.StringReader
import javax.xml.stream.{XMLInputFactory, XMLStreamConstants, XMLStreamReader}
import scala.collection.mutable.ListBuffer
import scala.util.Try
import scholarchain.core.*

/** Everything one accepted source record produces. `rejects` are parts of the accepted record that
  * are dropped from the output (for example an ORCID work summary without a title); each is written
  * to `rejects/` and counted as PART_REJECTED, never silently filtered.
  */
final case class Parsed(
    works: List[WorkRecord] = Nil,
    mentions: List[AuthorMention] = Nil,
    profiles: List[PersonProfileV1] = Nil,
    details: List[WorkDetailV1] = Nil,
    topics: List[Topic] = Nil,
    institutions: List[Institution] = Nil,
    xids: List[ExternalIdV1] = Nil,
    rejects: List[Rejection] = Nil
):
  /** Every record as (output directory, entity key, JSON). */
  def entries: List[(String, String, String)] =
    import upickle.default.write
    works.map(w => ("works", w.workId.value, write(w))) ++
      mentions.map(m => ("mentions", m.mentionId, write(m))) ++
      profiles.map(p => ("profiles", p.profileId, write(p))) ++
      details.map(d => ("details", d.workId.value, write(d))) ++
      topics.map(t => ("topics", t.topicId, write(t))) ++
      institutions.map(i => ("institutions", i.institutionId, write(i))) ++
      xids.map(x => ("xids", s"${x.entityId}|${x.scheme}|${x.rawValue}", write(x)))

  /** Core contract validation of every record that has a core validator. */
  def validationErrors: List[String] =
    def v[A](as: List[A])(using va: Validator[A]): List[String] = as.flatMap(va.errors)
    v(works) ++ v(mentions) ++ v(topics) ++ v(institutions)

  /** Entity keys that contain control characters. Such keys would corrupt the map-output key codec
    * (separator U+0001) and are never valid identifiers.
    */
  def identifierErrors: List[String] =
    entries.collect {
      case (dir, id, _) if Parsers.hasControl(id) => s"$dir key '${Parsers.escapeControl(id)}'"
    }

final case class Rejection(reason: String, detail: String, recordId: String)

/** Parse context: the source dataset, the stage, the run, and a fallback record ID (file:offset).
  */
final case class ParseCtx(dataset: String, stage: Stage, runId: RunId, fallbackId: String):
  def prov(recordId: String): Provenance = Prov.of(dataset, recordId, stage, runId)
  def xid(entityType: String, entityId: String, scheme: String, raw: String, recordId: String) =
    ExternalIdV1(HadoopFormats.V1, entityType, entityId, scheme, raw, prov(recordId))

object Parsers:
  type Result = Either[Rejection, Parsed]

  /** Prefix the dblp reader puts before a record cut off by end of input (see [[DblpInputFormat]]).
    * Real records start with `<`, so the prefix never collides with one.
    */
  val TruncatedPrefix: String = "\u0000truncated\u0000"

  /** Prefix the dblp reader puts before a top-level element that is not a record tag (dblp
    * `<data>`, `<person>`, or an unknown element). The text after it is capped (see
    * [[XmlRecordScanner]]) and is rejected as `unsupported_record_type`, never parsed.
    */
  val ForeignPrefix: String = "\u0000foreign\u0000"

  def hasControl(s: String): Boolean = s.exists(Character.isISOControl)

  /** Control characters as visible `\\uXXXX` text (for details and map-output group keys). */
  def escapeControl(s: String): String =
    s.flatMap(c => if Character.isISOControl(c) then f"\\u${c.toInt}%04x" else c.toString)

  /** Validates the parsed output against core contracts; a failure rejects the whole record. Entity
    * keys with control characters reject the whole record as `invalid_identifier`.
    */
  def checked(ctx: ParseCtx, recordId: String)(r: => Result): Result =
    Try(r).toEither.left
      .map(e =>
        Rejection(
          Reasons.SchemaFailure,
          s"parser error: ${e.getClass.getSimpleName}: ${e.getMessage}",
          recordId
        )
      )
      .flatten
      .flatMap(p =>
        p.validationErrors match
          case Nil => Right(p)
          case es => Left(Rejection(Reasons.SchemaFailure, es.mkString("; "), recordId))
      )
      .flatMap(p =>
        p.identifierErrors match
          case Nil => Right(p)
          case es =>
            Left(
              Rejection(
                Reasons.InvalidIdentifier,
                s"control character in ${es.mkString("; ")}".take(300),
                recordId
              )
            )
      )
      .left
      .map(rj => if rj.recordId.isEmpty then rj.copy(recordId = ctx.fallbackId) else rj)

  // ---------------------------------------------------------------- XML support

  /** HTML 4 Latin-1 entity names for code points 160..255, as declared by `dblp.dtd`. */
  private val Latin1Names: Vector[String] = Vector(
    "nbsp",
    "iexcl",
    "cent",
    "pound",
    "curren",
    "yen",
    "brvbar",
    "sect",
    "uml",
    "copy",
    "ordf",
    "laquo",
    "not",
    "shy",
    "reg",
    "macr",
    "deg",
    "plusmn",
    "sup2",
    "sup3",
    "acute",
    "micro",
    "para",
    "middot",
    "cedil",
    "sup1",
    "ordm",
    "raquo",
    "frac14",
    "frac12",
    "frac34",
    "iquest",
    "Agrave",
    "Aacute",
    "Acirc",
    "Atilde",
    "Auml",
    "Aring",
    "AElig",
    "Ccedil",
    "Egrave",
    "Eacute",
    "Ecirc",
    "Euml",
    "Igrave",
    "Iacute",
    "Icirc",
    "Iuml",
    "ETH",
    "Ntilde",
    "Ograve",
    "Oacute",
    "Ocirc",
    "Otilde",
    "Ouml",
    "times",
    "Oslash",
    "Ugrave",
    "Uacute",
    "Ucirc",
    "Uuml",
    "Yacute",
    "THORN",
    "szlig",
    "agrave",
    "aacute",
    "acirc",
    "atilde",
    "auml",
    "aring",
    "aelig",
    "ccedil",
    "egrave",
    "eacute",
    "ecirc",
    "euml",
    "igrave",
    "iacute",
    "icirc",
    "iuml",
    "eth",
    "ntilde",
    "ograve",
    "oacute",
    "ocirc",
    "otilde",
    "ouml",
    "divide",
    "oslash",
    "ugrave",
    "uacute",
    "ucirc",
    "uuml",
    "yacute",
    "thorn",
    "yuml"
  )
  private val Latin1: Map[String, String] =
    Latin1Names.zipWithIndex.map((n, i) => n -> s"&#${160 + i};").toMap
  private val XmlBuiltin = Set("amp", "lt", "gt", "quot", "apos")
  private val EntityRe = "&([A-Za-z][A-Za-z0-9]*);".r

  /** Replaces DTD-declared Latin-1 entities with character references; unknown names fail. */
  def resolveEntities(xml: String): Either[String, String] =
    val unknown = EntityRe
      .findAllMatchIn(xml)
      .map(_.group(1))
      .filterNot(n => XmlBuiltin(n) || Latin1.contains(n))
      .toList
    if unknown.nonEmpty then Left(unknown.distinct.sorted.mkString(","))
    else
      Right(
        EntityRe.replaceAllIn(
          xml,
          m => java.util.regex.Matcher.quoteReplacement(Latin1.getOrElse(m.group(1), m.matched))
        )
      )

  private def xmlReader(xml: String, namespaces: Boolean): XMLStreamReader =
    val f = XMLInputFactory.newInstance()
    f.setProperty(XMLInputFactory.SUPPORT_DTD, false)
    f.setProperty(XMLInputFactory.IS_SUPPORTING_EXTERNAL_ENTITIES, false)
    f.setProperty(XMLInputFactory.IS_NAMESPACE_AWARE, namespaces)
    f.setProperty(XMLInputFactory.IS_COALESCING, true)
    f.createXMLStreamReader(new StringReader(xml))

  /** Collects the text of the current element including nested inline markup (`<i>`, `<sub>`). */
  private def elementText(r: XMLStreamReader): String =
    val sb = new StringBuilder
    var depth = 1
    while depth > 0 do
      r.next() match
        case XMLStreamConstants.START_ELEMENT => depth += 1
        case XMLStreamConstants.END_ELEMENT => depth -= 1
        case XMLStreamConstants.CHARACTERS | XMLStreamConstants.CDATA => sb.append(r.getText)
        case _ => ()
    sb.toString.replaceAll("\\s+", " ").trim

  // ---------------------------------------------------------------- dblp

  val DblpWorkTypes: Set[String] =
    Set(
      "article",
      "inproceedings",
      "proceedings",
      "book",
      "incollection",
      "phdthesis",
      "mastersthesis"
    )
  val DblpRecordTags: Set[String] = DblpWorkTypes + "www"

  /** Element names that never start a top-level dblp record: the root and every field and inline
    * markup name of the dblp DTD (`%field;` and `%titlecontents;`). Any other element outside a
    * record is a foreign top-level element and is rejected, not skipped.
    */
  val DblpInnerTags: Set[String] =
    Set(
      "dblp",
      "author",
      "editor",
      "title",
      "booktitle",
      "pages",
      "year",
      "address",
      "journal",
      "volume",
      "number",
      "month",
      "url",
      "ee",
      "cdrom",
      "cite",
      "publisher",
      "note",
      "crossref",
      "isbn",
      "series",
      "school",
      "chapter",
      "publnr",
      "stream",
      "rel",
      "sub",
      "sup",
      "i",
      "tt",
      "ref"
    )

  private val StartTagName = "^<([A-Za-z0-9_-]+)".r
  private val KeyAttr = """^<[^>]*?\skey\s*=\s*(?:"([^"]*)"|'([^']*)')""".r

  private final case class DblpRaw(
      tag: String,
      key: Option[String],
      authors: List[(String, Option[String])],
      fields: Map[String, List[String]]
  ):
    def first(n: String): Option[String] = fields.getOrElse(n, Nil).headOption.filter(_.nonEmpty)
    def all(n: String): List[String] = fields.getOrElse(n, Nil).filter(_.nonEmpty)

  private def readDblp(xml: String): DblpRaw =
    val r = xmlReader(xml, namespaces = false)
    while r.next() != XMLStreamConstants.START_ELEMENT do ()
    val tag = r.getLocalName
    val key = Option(r.getAttributeValue(null, "key")).map(_.trim).filter(_.nonEmpty)
    val authors = ListBuffer.empty[(String, Option[String])]
    val fields = scala.collection.mutable.LinkedHashMap.empty[String, ListBuffer[String]]
    var done = false
    while !done && r.hasNext do
      r.next() match
        case XMLStreamConstants.START_ELEMENT =>
          val name = r.getLocalName
          val orcid = Option(r.getAttributeValue(null, "orcid")).map(_.trim).filter(_.nonEmpty)
          val text = elementText(r)
          if name == "author" then authors += ((text, orcid))
          else fields.getOrElseUpdate(name, ListBuffer.empty) += text
        case XMLStreamConstants.END_ELEMENT => done = true
        case _ => ()
    DblpRaw(tag, key, authors.toList, fields.view.mapValues(_.toList).toMap)

  /** One dblp record (the bytes from `<tag ...>` to `</tag>`, decoded). A value that starts with
    * [[TruncatedPrefix]] is a record cut off by end of input and is rejected as `truncated_record`.
    */
  def dblp(xml: String, ctx: ParseCtx): Result =
    if xml.startsWith(TruncatedPrefix) then
      val rest = xml.drop(TruncatedPrefix.length)
      Left(
        Rejection(
          Reasons.TruncatedRecord,
          s"record without end tag at end of input (${rest.length} chars)",
          ctx.fallbackId
        )
      )
    else if xml.startsWith(ForeignPrefix) then
      val rest = xml.drop(ForeignPrefix.length)
      val name = StartTagName.findFirstMatchIn(rest).fold("?")(_.group(1))
      val key = KeyAttr
        .findFirstMatchIn(rest)
        .map(m => Option(m.group(1)).getOrElse(m.group(2)).trim)
        .filter(_.nonEmpty)
      Left(
        Rejection(
          Reasons.UnsupportedType,
          s"top-level element <$name> is not a supported record type",
          key.getOrElse(ctx.fallbackId)
        )
      )
    else dblpComplete(xml, ctx)

  private def dblpComplete(xml: String, ctx: ParseCtx): Result =
    resolveEntities(xml) match
      case Left(names) =>
        Left(Rejection(Reasons.UnknownEntity, s"undeclared entities: $names", ctx.fallbackId))
      case Right(resolved) =>
        Try(readDblp(resolved)).toEither.left
          .map(e => Rejection(Reasons.MalformedXml, String.valueOf(e.getMessage), ctx.fallbackId))
          .flatMap(raw => checked(ctx, raw.key.getOrElse(ctx.fallbackId))(dblpRecord(raw, ctx)))

  private def dblpRecord(raw: DblpRaw, ctx: ParseCtx): Result =
    raw.key match
      case None => Left(Rejection(Reasons.MissingKey, s"<${raw.tag}> without key", ctx.fallbackId))
      case Some(key) if !DblpRecordTags(raw.tag) =>
        Left(Rejection(Reasons.UnsupportedType, s"record type <${raw.tag}>", key))
      case Some(key) if raw.tag == "www" =>
        val orcid = raw.authors.flatMap(_._2).headOption
        val id = "dblp-person:" + key
        Right(
          Parsed(
            profiles = List(
              PersonProfileV1(
                HadoopFormats.V1,
                id,
                SourceType.Dblp,
                raw.authors.map(_._1),
                orcid.flatMap(Identifiers.orcid),
                raw.all("url"),
                Nil,
                ctx.prov(key)
              )
            ),
            xids = ctx.xid("profile", id, Identifiers.Dblp, key, key) ::
              orcid.map(o => ctx.xid("profile", id, Identifiers.Orcid, o, key)).toList
          )
        )
      case Some(key) =>
        raw.first("title").map(_.stripSuffix(".")) match
          case None => Left(Rejection(Reasons.MissingTitle, s"<${raw.tag}> without title", key))
          case Some(title) =>
            WorkId.fromSource("dblp", key) match
              case Left(e) => Left(Rejection(Reasons.MissingKey, e, key))
              case Right(workId) =>
                val ee = raw.all("ee")
                val doi = ee.flatMap(Identifiers.doi).headOption
                val p = ctx.prov(key)
                val mentions = raw.authors.zipWithIndex.map { case ((name, orcid), i) =>
                  AuthorMention(
                    SchemaVersions.V1,
                    Mentions.id(workId, i),
                    workId,
                    i,
                    name,
                    orcid.flatMap(Identifiers.orcid),
                    None,
                    p
                  )
                }
                // Every ee that yields WorkRecord.doi (including a bare `doi:10...`) is also a DOI
                // identifier, so the identifiers job can link it.
                val eeIds = ee.flatMap(u =>
                  (if Identifiers.doi(u).isDefined then Some(Identifiers.Doi)
                   else Identifiers.schemeOfUrl(u))
                    .map(s => ctx.xid("work", workId.value, s, u, key))
                )
                val orcidIds = raw.authors.zipWithIndex.flatMap { case ((_, o), i) =>
                  o.map(ctx.xid("mention", Mentions.id(workId, i), Identifiers.Orcid, _, key))
                }
                Right(
                  Parsed(
                    works = List(
                      WorkRecord(
                        SchemaVersions.V1,
                        workId,
                        title,
                        raw.first("year").flatMap(_.toIntOption),
                        raw.first("journal").orElse(raw.first("booktitle")),
                        doi,
                        SourceType.Dblp,
                        Nil,
                        p
                      )
                    ),
                    mentions = mentions,
                    details = List(
                      WorkDetailV1(HadoopFormats.V1, workId, raw.tag, ee ++ raw.all("url"), None, p)
                    ),
                    xids =
                      ctx.xid("work", workId.value, Identifiers.Dblp, key, key) :: eeIds ++ orcidIds
                  )
                )

  // ---------------------------------------------------------------- JSON support

  private def str(v: ujson.Value): Option[String] = v match
    case ujson.Str(s) if s.trim.nonEmpty => Some(s.trim)
    case _ => None
  private def obj(v: ujson.Value, k: String): ujson.Value = v match
    case o: ujson.Obj => o.value.getOrElse(k, ujson.Null)
    case _ => ujson.Null
  private def arr(v: ujson.Value): List[ujson.Value] = v match
    case a: ujson.Arr => a.value.toList
    case _ => Nil
  private def int(v: ujson.Value): Option[Int] = v match
    case ujson.Num(n) if n.isWhole => Some(n.toInt)
    case _ => None
  private def path(v: ujson.Value, ks: String*): ujson.Value = ks.foldLeft(v)(obj)

  private def json(line: String, ctx: ParseCtx): Either[Rejection, ujson.Obj] =
    Try(ujson.read(line)).toEither.left
      .map(e =>
        Rejection(Reasons.MalformedJson, String.valueOf(e.getMessage).take(200), ctx.fallbackId)
      )
      .flatMap {
        case o: ujson.Obj => Right(o)
        case _ =>
          Left(Rejection(Reasons.MalformedJson, "top-level value is not an object", ctx.fallbackId))
      }

  /** OpenAlex inverted index to text: words ordered by position. */
  def abstractFromInvertedIndex(v: ujson.Value): Option[String] = v match
    case o: ujson.Obj =>
      val words = o.value.toList.flatMap((w, ps) => arr(ps).flatMap(int).map(_ -> w)).sortBy(_._1)
      Option(words.map(_._2).mkString(" ")).filter(_.nonEmpty)
    case _ => None

  // ---------------------------------------------------------------- OpenAlex

  def openAlex(line: String, ctx: ParseCtx): Result =
    json(line, ctx).flatMap { o =>
      val rawId = str(obj(o, "id"))
      val recordId = rawId.getOrElse(ctx.fallbackId)
      checked(ctx, recordId) {
        rawId.flatMap(Identifiers.openAlex) match
          case None =>
            Left(
              Rejection(
                Reasons.MissingKey,
                s"no valid OpenAlex id (${rawId.getOrElse("absent")})",
                recordId
              )
            )
          case Some(wid) =>
            str(obj(o, "title")).orElse(str(obj(o, "display_name"))) match
              case None => Left(Rejection(Reasons.MissingTitle, "no title", recordId))
              case Some(title) => openAlexWork(o, wid, title, recordId, ctx)
      }
    }

  private def openAlexWork(
      o: ujson.Obj,
      wid: String,
      title: String,
      recordId: String,
      ctx: ParseCtx
  ): Result =
    val workId =
      WorkId.fromSource("openalex", wid).fold(e => throw new IllegalArgumentException(e), identity)
    val p = ctx.prov(recordId)
    val auths = arr(obj(o, "authorships"))
    if auths.exists(a =>
        str(path(a, "author", "display_name")).orElse(str(obj(a, "raw_author_name"))).isEmpty
      )
    then Left(Rejection(Reasons.MissingAuthorName, "authorship without display_name", recordId))
    else
      val topicVals = arr(obj(o, "topics")) ++ arr(obj(o, "concepts"))
      val topics = topicVals
        .flatMap { t =>
          for
            id <- str(obj(t, "id")).flatMap(Identifiers.openAlex);
            label <- str(obj(t, "display_name"))
          yield Topic(SchemaVersions.V1, "openalex:" + id, label, ctx.prov(id))
        }
        .distinctBy(_.topicId)
      val insts = ListBuffer.empty[Institution]
      val xids = ListBuffer.empty[ExternalIdV1]
      xids += ctx.xid("work", workId.value, Identifiers.OpenAlex, wid, recordId)
      str(obj(o, "doi")).foreach(d =>
        xids += ctx.xid("work", workId.value, Identifiers.Doi, d, recordId)
      )
      val ids = obj(o, "ids")
      List("arxiv" -> Identifiers.Arxiv, "s2" -> Identifiers.SemanticScholar).foreach((k, s) =>
        str(obj(ids, k)).foreach(v => xids += ctx.xid("work", workId.value, s, v, recordId))
      )
      val mentions = auths.zipWithIndex.map { (a, i) =>
        val mid = Mentions.id(workId, i)
        val name = str(path(a, "author", "display_name"))
          .orElse(str(obj(a, "raw_author_name")))
          .getOrElse("")
        val orcidRaw = str(path(a, "author", "orcid"))
        str(path(a, "author", "id")).foreach(v =>
          xids += ctx.xid("mention", mid, Identifiers.OpenAlex, v, recordId)
        )
        orcidRaw.foreach(v => xids += ctx.xid("mention", mid, Identifiers.Orcid, v, recordId))
        val instNames = arr(obj(a, "institutions")).flatMap { in =>
          val name = str(obj(in, "display_name"))
          for id <- str(obj(in, "id")).flatMap(Identifiers.openAlex); n <- name do
            insts += Institution(
              SchemaVersions.V1,
              "openalex:" + id,
              n,
              str(obj(in, "country_code")),
              ctx.prov(id)
            )
          name
        }
        val rawAff = arr(obj(a, "raw_affiliation_strings")).flatMap(str)
        val aff = (if rawAff.nonEmpty then rawAff else instNames).mkString("; ")
        AuthorMention(
          SchemaVersions.V1,
          mid,
          workId,
          i,
          name,
          orcidRaw.flatMap(Identifiers.orcid),
          Option(aff).filter(_.nonEmpty),
          p
        )
      }
      val venue = str(path(o, "primary_location", "source", "display_name"))
        .orElse(str(path(o, "host_venue", "display_name")))
      Right(
        Parsed(
          works = List(
            WorkRecord(
              SchemaVersions.V1,
              workId,
              title,
              int(obj(o, "publication_year")),
              venue,
              str(obj(o, "doi")).flatMap(Identifiers.doi),
              SourceType.OpenAlex,
              topics.map(_.topicId),
              p
            )
          ),
          mentions = mentions,
          details = List(
            WorkDetailV1(
              HadoopFormats.V1,
              workId,
              str(obj(o, "type")).getOrElse("unknown"),
              str(obj(o, "doi")).toList,
              abstractFromInvertedIndex(obj(o, "abstract_inverted_index")),
              p
            )
          ),
          topics = topics,
          institutions = insts.toList.distinctBy(_.institutionId),
          xids = xids.toList
        )
      )

  // ---------------------------------------------------------------- Crossref

  /** Crossref works message (wrapped `{"message-type":"work","message":{...}}` or bare). Abstracts
    * are dropped by dataset policy (publisher or author copyright, see the manifest).
    */
  def crossref(line: String, ctx: ParseCtx): Result =
    json(line, ctx).flatMap { o =>
      val wrapped = o.value.contains("message")
      val mtype = str(obj(o, "message-type"))
      val m = if wrapped then obj(o, "message") else o
      val rawDoi = str(obj(m, "DOI"))
      val recordId = rawDoi.getOrElse(ctx.fallbackId)
      checked(ctx, recordId) {
        if wrapped && !mtype.contains("work") then
          Left(
            Rejection(
              Reasons.UnsupportedType,
              s"message-type ${mtype.getOrElse("absent")}",
              recordId
            )
          )
        else
          rawDoi.flatMap(Identifiers.doi) match
            case None =>
              Left(
                Rejection(
                  Reasons.MissingKey,
                  s"no valid DOI (${rawDoi.getOrElse("absent")})",
                  recordId
                )
              )
            case Some(doi) =>
              arr(obj(m, "title")).flatMap(str).headOption match
                case None => Left(Rejection(Reasons.MissingTitle, "no title", recordId))
                case Some(title) => crossrefWork(m, doi, title, recordId, ctx)
      }
    }

  private def crossrefWork(
      m: ujson.Value,
      doi: String,
      title: String,
      recordId: String,
      ctx: ParseCtx
  ): Result =
    val workId =
      WorkId.fromSource("crossref", doi).fold(e => throw new IllegalArgumentException(e), identity)
    val p = ctx.prov(recordId)
    val authors = arr(obj(m, "author"))
    def name(a: ujson.Value): Option[String] =
      str(obj(a, "name")).orElse(
        Option((str(obj(a, "given")).toList ++ str(obj(a, "family")).toList).mkString(" "))
          .filter(_.nonEmpty)
      )
    if authors.exists(a => name(a).isEmpty) then
      Left(Rejection(Reasons.MissingAuthorName, "author without name", recordId))
    else
      val xids = ListBuffer(ctx.xid("work", workId.value, Identifiers.Doi, doi, recordId))
      val mentions = authors.zipWithIndex.map { (a, i) =>
        val mid = Mentions.id(workId, i)
        val orcidRaw = str(obj(a, "ORCID"))
        orcidRaw.foreach(v => xids += ctx.xid("mention", mid, Identifiers.Orcid, v, recordId))
        val aff = arr(obj(a, "affiliation")).flatMap(af => str(obj(af, "name"))).mkString("; ")
        AuthorMention(
          SchemaVersions.V1,
          mid,
          workId,
          i,
          name(a).getOrElse(""),
          orcidRaw.flatMap(Identifiers.orcid),
          Option(aff).filter(_.nonEmpty),
          p
        )
      }
      val year = List("issued", "published-print", "published-online")
        .flatMap(k =>
          arr(path(m, k, "date-parts")).headOption.flatMap(dp => arr(dp).headOption).flatMap(int)
        )
        .headOption
      Right(
        Parsed(
          works = List(
            WorkRecord(
              SchemaVersions.V1,
              workId,
              title,
              year,
              arr(obj(m, "container-title")).flatMap(str).headOption,
              Some(doi),
              SourceType.Crossref,
              Nil,
              p
            )
          ),
          mentions = mentions,
          details = List(
            WorkDetailV1(
              HadoopFormats.V1,
              workId,
              str(obj(m, "type")).getOrElse("unknown"),
              str(obj(m, "URL")).toList,
              None,
              p
            )
          ),
          xids = xids.toList
        )
      )

  // ---------------------------------------------------------------- ORCID

  private final case class OrcidWork(
      putCode: String,
      title: Option[String],
      year: Option[Int],
      venue: Option[String],
      wtype: Option[String],
      extIds: List[(String, String)]
  )

  /** One ORCID v3.0 record XML document (whole file). */
  def orcid(xml: String, ctx: ParseCtx): Result =
    Try(readOrcid(xml)).toEither.left
      .map(e => Rejection(Reasons.MalformedXml, String.valueOf(e.getMessage), ctx.fallbackId))
      .flatMap { (pathOpt, names, works) =>
        val recordId = pathOpt.getOrElse(ctx.fallbackId)
        checked(ctx, recordId) {
          pathOpt.flatMap(Identifiers.orcid) match
            case None =>
              Left(
                Rejection(
                  Reasons.MissingKey,
                  s"no valid ORCID iD (${pathOpt.getOrElse("absent")})",
                  recordId
                )
              )
            case Some(orcid) => Right(orcidRecord(orcid, names, works, recordId, ctx))
        }
      }

  private def orcidRecord(
      orcid: String,
      names: List[String],
      works: List[OrcidWork],
      recordId: String,
      ctx: ParseCtx
  ): Parsed =
    val p = ctx.prov(recordId)
    val profileId = "orcid:" + orcid
    val (kept, untitled) = works.partition(_.title.isDefined)
    val untitledRejects = untitled.map(w =>
      Rejection(Reasons.MissingTitle, s"work-summary put-code ${w.putCode} without title", recordId)
    )
    val records = kept.map { w =>
      val workId = WorkId
        .fromSource("orcid", s"$orcid/${w.putCode}")
        .fold(e => throw new IllegalArgumentException(e), identity)
      val doi = w.extIds.collectFirst { case ("doi", v) => v }.flatMap(Identifiers.doi)
      val xs = w.extIds.collect {
        case (t, v) if Identifiers.Schemes(t) => ctx.xid("work", workId.value, t, v, recordId)
        case ("semantic-scholar", v) =>
          ctx.xid("work", workId.value, Identifiers.SemanticScholar, v, recordId)
      }
      (
        WorkRecord(
          SchemaVersions.V1,
          workId,
          w.title.getOrElse(""),
          w.year,
          w.venue,
          doi,
          SourceType.Orcid,
          Nil,
          p
        ),
        WorkDetailV1(HadoopFormats.V1, workId, w.wtype.getOrElse("unknown"), Nil, None, p),
        xs
      )
    }
    Parsed(
      works = records.map(_._1),
      details = records.map(_._2),
      profiles = List(
        PersonProfileV1(
          HadoopFormats.V1,
          profileId,
          SourceType.Orcid,
          Option(names.mkString(" ")).filter(_.nonEmpty).toList,
          Some(orcid),
          Nil,
          records.map(_._1.workId),
          p
        )
      ),
      xids =
        ctx.xid("profile", profileId, Identifiers.Orcid, orcid, recordId) :: records.flatMap(_._3),
      rejects = untitledRejects
    )

  private def readOrcid(xml: String): (Option[String], List[String], List[OrcidWork]) =
    val r = xmlReader(xml, namespaces = true)
    var orcidPath: Option[String] = None
    var givenName: Option[String] = None
    var family: Option[String] = None
    val works = ListBuffer.empty[OrcidWork]
    var groupIds = List.empty[(String, String)]
    var inIdentifier = false
    var current: Option[OrcidWork] = None
    var extType: Option[String] = None
    while r.hasNext do
      r.next() match
        case XMLStreamConstants.START_ELEMENT =>
          r.getLocalName match
            case "orcid-identifier" => inIdentifier = true
            case "path" if inIdentifier => orcidPath = Some(elementText(r))
            case "given-names" => givenName = Some(elementText(r))
            case "family-name" => family = Some(elementText(r))
            case "group" => groupIds = Nil
            case "work-summary" =>
              current = Some(
                OrcidWork(
                  Option(r.getAttributeValue(null, "put-code")).getOrElse("0"),
                  None,
                  None,
                  None,
                  None,
                  Nil
                )
              )
            case "title" if current.isDefined =>
              current = current.map(_.copy(title = Some(elementText(r)).filter(_.nonEmpty)))
            case "journal-title" => current = current.map(_.copy(venue = Some(elementText(r))))
            case "type" if current.isDefined =>
              current = current.map(_.copy(wtype = Some(elementText(r))))
            case "year" =>
              val y = elementText(r).toIntOption; current = current.map(_.copy(year = y))
            case "external-id-type" =>
              extType = Some(elementText(r).toLowerCase(java.util.Locale.ROOT))
            case "external-id-value" =>
              val v = elementText(r)
              extType.foreach { t =>
                current match
                  case Some(w) => current = Some(w.copy(extIds = w.extIds :+ (t -> v)))
                  case None => groupIds = groupIds :+ (t -> v)
              }
            case _ => ()
        case XMLStreamConstants.END_ELEMENT =>
          r.getLocalName match
            case "orcid-identifier" => inIdentifier = false
            case "work-summary" =>
              current.foreach(w => works += w.copy(extIds = (groupIds ++ w.extIds).distinct))
              current = None
            case _ => ()
        case _ => ()
    (orcidPath, (givenName.toList ++ family.toList).filter(_.nonEmpty), works.toList)
