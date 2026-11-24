package scholarchain.er.review

import java.nio.charset.StandardCharsets
import java.nio.file.Path
import javax.xml.parsers.DocumentBuilderFactory
import scala.jdk.CollectionConverters.*
import scholarchain.core.*
import scholarchain.er.model.{EntityRecord, Kinds}
import org.w3c.dom.{Element, Node, NodeList}

/** Read-only loader for the committed samples under `datasets/samples` (stage `er.sample-load`).
  * Produces work records and researcher records (author mentions plus dblp and ORCID person
  * profiles). Used only to build the review queue; production input comes from the Hadoop stage as
  * core [[BlockMemberV1]] records.
  */
object SampleLoader:
  val Stage: String = "er.sample-load"
  val StageVersion: String = "er-sample-load-v1"

  val Files: List[String] = List(
    "datasets/samples/openalex/openalex-works-sample.jsonl",
    "datasets/samples/crossref/crossref-works-sample.jsonl",
    "datasets/samples/dblp/dblp-sample.xml",
    "datasets/samples/orcid/orcid-record-sample.xml"
  )

  /** Walks up from `start` to the first directory containing `datasets/samples`. */
  def findRepoRoot(start: Path): Option[Path] =
    Iterator
      .iterate(Option(start.toAbsolutePath.normalize))(_.flatMap(p => Option(p.getParent)))
      .takeWhile(_.isDefined)
      .flatten
      .find(p => java.nio.file.Files.isDirectory(p.resolve("datasets/samples")))

  /** `sample:<relative path>:<sha256 of bytes>` for every sample file, sorted. */
  def snapshotIds(root: Path): List[String] =
    Files.map { f =>
      s"sample:$f:${StableHash.sha256Hex(new String(java.nio.file.Files.readAllBytes(root.resolve(f)), StandardCharsets.ISO_8859_1))}"
    }.sorted

  def loadAll(root: Path, runId: RunId): List[EntityRecord] =
    val oa = readLines(root.resolve(Files(0))).flatMap(openAlex(_, runId))
    val cr = readLines(root.resolve(Files(1))).flatMap(crossref(_, runId))
    val db = dblp(root.resolve(Files(2)), runId)
    val oc = orcid(root.resolve(Files(3)), runId)
    (oa ++ cr ++ db ++ oc).sortBy(r => (r.kind, r.entityId))

  private def readLines(p: Path): List[String] =
    java.nio.file.Files
      .readAllLines(p, StandardCharsets.UTF_8)
      .asScala
      .toList
      .filter(_.trim.nonEmpty)

  private def prov(ds: String, rec: String, runId: RunId) =
    Provenance(ds, rec, Stage, StageVersion, runId)

  private def str(v: ujson.Value): Option[String] = v match
    case ujson.Str(s) if s.trim.nonEmpty => Some(s)
    case _ => None
  private def field(o: ujson.Value, k: String): ujson.Value =
    o.objOpt.flatMap(_.get(k)).getOrElse(ujson.Null)
  private def arr(v: ujson.Value): List[ujson.Value] = v.arrOpt.map(_.toList).getOrElse(Nil)

  private def wid(ns: String, id: String): String =
    WorkId.fromSource(ns, id).fold(e => throw new IllegalArgumentException(e), _.value)

  private def mentions(
      workId: String,
      authors: List[(String, Option[String], Option[String], Map[String, String])],
      year: Option[Int],
      venue: Option[String],
      p: Provenance
  ): List[EntityRecord] =
    val names = authors.map(_._1)
    authors.zipWithIndex.map { case ((name, orcid, aff, extra), i) =>
      val mid = WorkId
        .parse(workId)
        .map(w => MentionId.derive(w, i))
        .fold(e => throw new IllegalArgumentException(e), identity)
      EntityRecord(
        Kinds.Researcher,
        mid,
        workId,
        name,
        year,
        venue,
        aff,
        Some(i),
        Some(authors.size),
        names.patch(i, Nil, 1),
        orcid.map("orcid" -> _).toMap ++ extra,
        None,
        p
      )
    }

  def openAlex(line: String, runId: RunId): List[EntityRecord] =
    val o = ujson.read(line)
    str(field(o, "id")).toList.flatMap { rawId =>
      val w = wid("openalex", rawId.split('/').last)
      val p = prov("openalex", rawId, runId)
      val year = field(o, "publication_year").numOpt.map(_.toInt)
      val auths = arr(field(o, "authorships")).map { a =>
        val au = field(a, "author")
        (
          str(field(au, "display_name")).getOrElse(""),
          str(field(au, "orcid")),
          arr(field(a, "institutions")).flatMap(i => str(field(i, "display_name"))).headOption,
          str(field(au, "id")).map("openalex" -> _).toMap
        )
      }
      val title = str(field(o, "title")).orElse(str(field(o, "display_name"))).getOrElse("")
      val work = EntityRecord(
        Kinds.Work,
        w,
        w,
        title,
        year,
        None,
        None,
        None,
        None,
        auths.map(_._1),
        (str(field(o, "doi")).map("doi" -> _).toList :+ ("openalex" -> rawId)).toMap,
        Some(arr(field(o, "referenced_works")).flatMap(str)),
        p
      )
      work :: mentions(w, auths, year, None, p)
    }

  def crossref(line: String, runId: RunId): List[EntityRecord] =
    val m = field(ujson.read(line), "message")
    str(field(m, "DOI")).toList.flatMap { doi =>
      val w = wid("crossref", doi)
      val p = prov("crossref", doi, runId)
      val year = arr(field(field(m, "issued"), "date-parts")).headOption
        .flatMap(dp => arr(dp).headOption)
        .flatMap(_.numOpt)
        .map(_.toInt)
      val venue = arr(field(m, "container-title")).flatMap(str).headOption
      val auths = arr(field(m, "author")).map { a =>
        (
          List(str(field(a, "given")), str(field(a, "family"))).flatten.mkString(" "),
          str(field(a, "ORCID")),
          arr(field(a, "affiliation")).flatMap(x => str(field(x, "name"))).headOption,
          Map.empty[String, String]
        )
      }
      val refs = arr(field(m, "reference")).flatMap(r => str(field(r, "DOI")))
      val work = EntityRecord(
        Kinds.Work,
        w,
        w,
        arr(field(m, "title")).flatMap(str).headOption.getOrElse(""),
        year,
        venue,
        None,
        None,
        None,
        auths.map(_._1),
        Map("doi" -> doi),
        Some(refs),
        p
      )
      work :: mentions(w, auths, year, venue, p)
    }

  private def parseXml(p: Path): org.w3c.dom.Document =
    val f = DocumentBuilderFactory.newInstance()
    f.setNamespaceAware(false)
    f.setExpandEntityReferences(false)
    f.setXIncludeAware(false)
    f.setFeature("http://apache.org/xml/features/nonvalidating/load-external-dtd", false)
    f.setFeature("http://xml.org/sax/features/external-general-entities", false)
    f.setFeature("http://xml.org/sax/features/external-parameter-entities", false)
    val in = java.nio.file.Files.newInputStream(p)
    try f.newDocumentBuilder().parse(in)
    finally in.close()

  private def elems(nl: NodeList): List[Element] =
    (0 until nl.getLength).map(nl.item).collect { case e: Element => e }.toList
  private def children(e: Element, tag: String): List[Element] =
    elems(e.getChildNodes).filter(_.getTagName == tag)
  private def text(n: Node): String = Option(n.getTextContent).getOrElse("").trim

  def dblp(path: Path, runId: RunId): List[EntityRecord] =
    val root = parseXml(path).getDocumentElement
    elems(root.getChildNodes).flatMap { e =>
      val key = e.getAttribute("key")
      val p = prov("dblp", key, runId)
      val authors = children(e, "author").map(a =>
        (text(a), Option(a.getAttribute("orcid")).filter(_.nonEmpty))
      )
      e.getTagName match
        case "www" =>
          authors.headOption.toList.map { (name, orcid) =>
            EntityRecord(
              Kinds.Researcher,
              s"profile:dblp:$key",
              "",
              name,
              None,
              None,
              None,
              None,
              None,
              Nil,
              orcid.map("orcid" -> _).toMap,
              None,
              p
            )
          }
        case "article" | "inproceedings" =>
          val w = wid("dblp", key)
          val year = children(e, "year").headOption.flatMap(y => text(y).toIntOption)
          val venue = (children(e, "journal") ++ children(e, "booktitle")).headOption.map(text)
          val doi = children(e, "ee").map(text).find(_.toLowerCase.contains("doi.org/"))
          val work = EntityRecord(
            Kinds.Work,
            w,
            w,
            children(e, "title").headOption.map(text).getOrElse(""),
            year,
            venue,
            None,
            None,
            None,
            authors.map(_._1),
            doi.map("doi" -> _).toMap,
            None,
            p
          )
          work :: mentions(
            w,
            authors.map((n, o) => (n, o, None, Map.empty[String, String])),
            year,
            venue,
            p
          )
        case _ => Nil
    }

  def orcid(path: Path, runId: RunId): List[EntityRecord] =
    val doc = parseXml(path)
    val root = doc.getDocumentElement
    val id = elems(root.getElementsByTagName("common:path")).headOption.map(text).getOrElse("")
    val p = prov("orcid", id, runId)
    val gn = elems(root.getElementsByTagName("personal-details:given-names")).headOption.map(text)
    val fn = elems(root.getElementsByTagName("personal-details:family-name")).headOption.map(text)
    val person = EntityRecord(
      Kinds.Researcher,
      s"profile:orcid:$id",
      "",
      List(gn, fn).flatten.mkString(" "),
      None,
      None,
      None,
      None,
      None,
      Nil,
      Map("orcid" -> id),
      None,
      p
    )
    val works = elems(root.getElementsByTagName("activities:group")).flatMap { g =>
      val doi = elems(g.getElementsByTagName("common:external-id"))
        .find(x =>
          elems(x.getElementsByTagName("common:external-id-type")).headOption
            .map(text)
            .contains("doi")
        )
        .flatMap(x =>
          elems(x.getElementsByTagName("common:external-id-value")).headOption.map(text)
        )
      elems(g.getElementsByTagName("work:work-summary")).map { s =>
        val putCode = s.getAttribute("put-code")
        val w = wid("orcid", s"$id/$putCode")
        EntityRecord(
          Kinds.Work,
          w,
          w,
          elems(s.getElementsByTagName("common:title")).headOption.map(text).getOrElse(""),
          None,
          None,
          None,
          None,
          None,
          List(gn, fn).flatten.mkString(" ") :: Nil,
          doi.map("doi" -> _).toMap,
          None,
          prov("orcid", s"$id/$putCode", runId)
        )
      }
    }
    person :: works
