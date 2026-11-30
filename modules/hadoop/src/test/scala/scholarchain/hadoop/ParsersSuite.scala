package scholarchain.hadoop

import java.io.ByteArrayInputStream
import java.nio.charset.StandardCharsets.ISO_8859_1
import scholarchain.core.*

class ParsersSuite extends munit.FunSuite:
  import TestSupport.*

  private def dblpRecords: List[String] =
    val bytes = sample("dblp/dblp-sample.xml").getBytes(ISO_8859_1)
    val s = new XmlRecordScanner(
      new ByteArrayInputStream(bytes),
      0,
      bytes.length.toLong,
      Parsers.DblpRecordTags,
      Parsers.DblpInnerTags
    )
    Iterator
      .continually(s.next())
      .takeWhile(_.isDefined)
      .flatten
      .map(r => new String(r._2, ISO_8859_1))
      .toList

  private def ok(r: Parsers.Result): Parsed = r.fold(e => fail(s"unexpected reject: $e"), identity)

  test(
    "dblp article: key, title (trailing dot removed), ordered authors, year, venue, ee, url, type"
  ) {
    val p = ok(Parsers.dblp(dblpRecords.head, ctx("dblp", Stages.DblpExtract)))
    val w = p.works.single
    assertEquals(w.workId.value, "work:dblp:journals/exj/AuthorA24")
    assertEquals(w.title, "A Synthetic Study of Example Graphs")
    assertEquals(w.year, Some(2024))
    assertEquals(w.venueId, Some("Example Journal"))
    assertEquals(w.doi, Some("10.5555/example.0001"))
    assertEquals(
      p.mentions.map(m => (m.position, m.rawName, m.orcid)),
      List((0, "Example Author A", None), (1, "Example Author B", Some("0000-0002-1825-0097")))
    )
    assertEquals(p.mentions.map(_.mentionId).head, "mention:work:dblp:journals/exj/AuthorA24#0")
    val d = p.details.single
    assertEquals(d.recordType, "article")
    assertEquals(
      d.urls,
      List("https://doi.org/10.5555/example.0001", "db/journals/exj/exj1.html#AuthorA24")
    )
    assertEquals(p.xids.map(_.scheme).sorted, List("dblp", "doi", "orcid"))
    assert(
      p.works.forall(
        _.provenance == Prov.of("dblp", "journals/exj/AuthorA24", Stages.DblpExtract, runId)
      )
    )
  }

  test("dblp inproceedings uses booktitle as venue; www becomes a person profile") {
    val recs = dblpRecords
    val inp = ok(Parsers.dblp(recs(1), ctx("dblp", Stages.DblpExtract)))
    assertEquals(inp.works.single.venueId, Some("ExConf"))
    assertEquals(inp.mentions.size, 2)
    val www = ok(Parsers.dblp(recs(2), ctx("dblp", Stages.DblpExtract)))
    assertEquals(www.works, Nil)
    assertEquals(www.profiles.single.profileId, "dblp-person:homepages/00/0001")
    assertEquals(www.profiles.single.names, List("Example Author A"))
    assertEquals(www.profiles.single.urls, List("https://example.org/author-a"))
  }

  test("dblp entities: declared Latin-1 entities decode; undeclared ones reject") {
    val good =
      """<article key="x/1"><author>J&ouml;rg M&uuml;ller</author><title>T&amp;U.</title><year>2020</year></article>"""
    val p = ok(Parsers.dblp(good, ctx("dblp", Stages.DblpExtract)))
    assertEquals(p.mentions.single.rawName, "Jörg Müller")
    assertEquals(p.works.single.title, "T&U")
    val bad = """<article key="x/2"><title>&bogus;</title></article>"""
    assertEquals(Parsers.dblp(bad, ctx("dblp")).left.map(_.reason), Left(Reasons.UnknownEntity))
  }

  test("dblp rejects: missing key, missing title, unsupported type, malformed xml") {
    def reason(x: String) = Parsers.dblp(x, ctx("dblp")).left.map(_.reason)
    assertEquals(reason("<article><title>T</title></article>"), Left(Reasons.MissingKey))
    assertEquals(
      reason("<article key=\"k/1\"><year>1</year></article>"),
      Left(Reasons.MissingTitle)
    )
    assertEquals(reason("<data key=\"k/2\"><title>T</title></data>"), Left(Reasons.UnsupportedType))
    assertEquals(reason("<article key=\"k/3\"><title>T</article>"), Left(Reasons.MalformedXml))
    assertEquals(
      Parsers.dblp("<article><title>T</title></article>", ctx("dblp")).left.map(_.recordId),
      Left("dblp@test:0")
    )
  }

  test("openalex sample: work ids, author ids, orcid, positions") {
    val lines = sampleUtf8("openalex/openalex-works-sample.jsonl").linesIterator.toList
    val p = ok(Parsers.openAlex(lines.head, ctx("openalex")))
    assertEquals(p.works.single.workId.value, "work:openalex:W0000000001")
    assertEquals(p.works.single.doi, Some("10.5555/example.0001"))
    assertEquals(p.mentions.map(_.orcid), List(None, Some("0000-0002-1825-0097")))
    assertEquals(
      p.xids.filter(_.scheme == "openalex").map(_.rawValue),
      List(
        "W0000000001",
        "https://openalex.org/A0000000001",
        "https://openalex.org/A0000000002"
      )
    )
  }

  test("openalex topics, institutions, affiliations and abstract are kept") {
    val line = """{"id":"https://openalex.org/W9","title":"T","publication_year":2021,"abstract_inverted_index":{"world":[1],"hello":[0]},
      |"topics":[{"id":"https://openalex.org/T5","display_name":"Graphs"}],
      |"authorships":[{"author":{"id":"https://openalex.org/A1","display_name":"X Y"},"institutions":[{"id":"https://openalex.org/I7","display_name":"Uni","country_code":"DE"}]}]}""".stripMargin
      .replace("\n", "")
    val p = ok(Parsers.openAlex(line, ctx("openalex")))
    assertEquals(p.topics.map(_.topicId), List("openalex:T5"))
    assertEquals(p.works.single.topicIds, List("openalex:T5"))
    assertEquals(
      p.institutions.map(i => (i.institutionId, i.countryCode)),
      List(("openalex:I7", Some("DE")))
    )
    assertEquals(p.mentions.single.affiliationRaw, Some("Uni"))
    assertEquals(p.details.single.abstractText, Some("hello world"))
  }

  test("openalex rejects: malformed json, missing id, missing author name") {
    def reason(x: String) = Parsers.openAlex(x, ctx("openalex")).left.map(_.reason)
    assertEquals(reason("{not json"), Left(Reasons.MalformedJson))
    assertEquals(reason("[1,2]"), Left(Reasons.MalformedJson))
    assertEquals(reason("""{"title":"T"}"""), Left(Reasons.MissingKey))
    assertEquals(
      reason("""{"id":"W1","title":"T","authorships":[{"author":{}}]}"""),
      Left(Reasons.MissingAuthorName)
    )
  }

  test("crossref sample: DOI work, given+family names, ORCID; non-work message rejected") {
    val lines = sampleUtf8("crossref/crossref-works-sample.jsonl").linesIterator.toList
    val p = ok(Parsers.crossref(lines(1), ctx("crossref")))
    assertEquals(p.works.single.workId.value, "work:crossref:10.5555/example.0002")
    assertEquals(p.works.single.year, Some(2024))
    assertEquals(p.works.single.venueId, Some("Journal of Fictional Examples"))
    assertEquals(p.mentions.map(_.rawName), List("Example Author B", "Example Author C"))
    assertEquals(p.mentions.head.orcid, Some("0000-0002-1825-0097"))
    assertEquals(p.details.single.abstractText, None)
    val other = """{"status":"ok","message-type":"member","message":{"DOI":"10.1/x"}}"""
    assertEquals(
      Parsers.crossref(other, ctx("crossref")).left.map(_.reason),
      Left(Reasons.UnsupportedType)
    )
    assertEquals(
      Parsers
        .crossref("""{"message-type":"work","message":{"title":["T"]}}""", ctx("crossref"))
        .left
        .map(_.reason),
      Left(Reasons.MissingKey)
    )
  }

  test("orcid sample: profile with ORCID, claimed work with DOI") {
    val p = ok(Parsers.orcid(sampleUtf8("orcid/orcid-record-sample.xml"), ctx("orcid")))
    val prof = p.profiles.single
    assertEquals(prof.profileId, "orcid:0000-0002-1825-0097")
    assertEquals(prof.names, List("Example Author B"))
    val w = p.works.single
    assertEquals(w.workId.value, "work:orcid:0000-0002-1825-0097/1")
    assertEquals(w.doi, Some("10.5555/example.0001"))
    assertEquals(w.title, "A Synthetic Study of Example Graphs")
    assertEquals(prof.claimedWorkIds, List(w.workId))
    assertEquals(
      p.xids.map(x => (x.scheme, x.rawValue)).sorted,
      List(("doi", "10.5555/example.0001"), ("orcid", "0000-0002-1825-0097"))
    )
  }

  test("orcid rejects: invalid checksum is a missing key") {
    val xml = sampleUtf8("orcid/orcid-record-sample.xml").replace(
      "<common:path>0000-0002-1825-0097",
      "<common:path>0000-0002-1825-0098"
    )
    assertEquals(Parsers.orcid(xml, ctx("orcid")).left.map(_.reason), Left(Reasons.MissingKey))
  }

  test("orcid: a work summary without a title is rejected as missing_title, not dropped") {
    val sample = sampleUtf8("orcid/orcid-record-sample.xml")
    val untitled = sample.replace(
      "<work:title><common:title>A Synthetic Study of Example Graphs</common:title></work:title>",
      ""
    )
    assert(untitled != sample)
    val p = ok(Parsers.orcid(untitled, ctx("orcid")))
    assertEquals(p.works, Nil)
    assertEquals(p.profiles.single.claimedWorkIds, Nil)
    assertEquals(
      p.rejects.map(r => (r.reason, r.recordId, r.detail)),
      List((Reasons.MissingTitle, "0000-0002-1825-0097", "work-summary put-code 1 without title"))
    )
    assertEquals(ok(Parsers.orcid(sample, ctx("orcid"))).rejects, Nil)
  }

  test("identifiers with control characters reject the whole record as invalid_identifier") {
    val doi = "10.5555/bad\u0001id"
    val cr =
      Parsers.crossref("{\"DOI\":\"10.5555/bad\\u0001id\",\"title\":[\"T\"]}", ctx("crossref"))
    assertEquals(cr.left.map(r => (r.reason, r.recordId)), Left((Reasons.InvalidIdentifier, doi)))
    assert(cr.left.exists(_.detail.contains("\\u0001")), cr.toString)
    val oa = Parsers.openAlex(
      "{\"id\":\"https://openalex.org/W1\",\"title\":\"T\",\"authorships\":" +
        "[{\"author\":{\"id\":\"A\\u00011\",\"display_name\":\"N\"}}]}",
      ctx("openalex")
    )
    assertEquals(oa.left.map(_.reason), Left(Reasons.InvalidIdentifier))
    val clean = Parsers.crossref("""{"DOI":"10.5555/ok","title":["T"]}""", ctx("crossref"))
    assert(clean.isRight, clean.toString)
  }

  test("dblp: a bare doi: ee sets WorkRecord.doi and yields a DOI identifier") {
    val p = ok(
      Parsers.dblp(
        """<article key="k/bare"><title>T</title><ee>doi:10.1145/BARE</ee><ee>https://example.org/x</ee></article>""",
        ctx("dblp", Stages.DblpExtract)
      )
    )
    assertEquals(p.works.single.doi, Some("10.1145/bare"))
    assertEquals(
      p.xids.filter(_.scheme == Identifiers.Doi).map(_.rawValue),
      List("doi:10.1145/BARE")
    )
    assertEquals(p.xids.map(_.scheme).sorted, List("dblp", "doi"))
  }

  test("dblp: a reader-flagged foreign element is rejected as unsupported_record_type") {
    def rej(x: String) =
      Parsers
        .dblp(Parsers.ForeignPrefix + x, ctx("dblp", Stages.DblpExtract))
        .left
        .map(r => (r.reason, r.recordId, r.detail))
    assertEquals(
      rej("""<data mdate="2024-01-01" key="data/10/1"><title>T</title></data>"""),
      Left(
        (
          Reasons.UnsupportedType,
          "data/10/1",
          "top-level element <data> is not a supported record type"
        )
      )
    )
    // Capped text (no end tag) is still rejected by name; without a key the ID is file:offset.
    assertEquals(
      rej("<mystery a='1'><title>cut off"),
      Left(
        (
          Reasons.UnsupportedType,
          "dblp@test:0",
          "top-level element <mystery> is not a supported record type"
        )
      )
    )
    assertEquals(rej("<person key='homepages/p/1'/>").left.map(_._2), Left("homepages/p/1"))
  }

  test("dblp: a reader-flagged truncated record is rejected as truncated_record") {
    val r = Parsers.dblp(
      Parsers.TruncatedPrefix + """<article key="k/t"><title>Tr""",
      ctx("dblp", Stages.DblpExtract)
    )
    assertEquals(
      r.left.map(x => (x.reason, x.recordId)),
      Left((Reasons.TruncatedRecord, "dblp@test:0"))
    )
  }

  extension [A](xs: List[A])
    def single: A =
      assertEquals(xs.size, 1, s"expected one element, got $xs")
      xs.head
