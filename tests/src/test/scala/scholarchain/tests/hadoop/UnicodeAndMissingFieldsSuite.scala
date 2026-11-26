package scholarchain.tests.hadoop

import java.text.Normalizer
import scholarchain.core.*
import scholarchain.hadoop.*

/** Unicode name normalization for blocking, and missing-field handling in every source parser. */
class UnicodeAndMissingFieldsSuite extends munit.FunSuite:

  private def nfc(s: String) = Normalizer.normalize(s, Normalizer.Form.NFC)
  private def nfd(s: String) = Normalizer.normalize(s, Normalizer.Form.NFD)

  private def researcher(name: String): BlockMemberV1 =
    BlockMemberV1(
      HadoopFormats.V1,
      Blocking.Researcher,
      "mention:w#0",
      "w",
      name,
      Some(2020),
      None,
      Some("Université Paris"),
      None,
      None,
      List("Zoë Smith"),
      Prov.of("test", "w", Stages.Blocking, TestSupport.runId)
    )

  // ------------------------------------------------------------------ Unicode

  test("NFC and NFD spellings give the same normalized name and the same blocking keys") {
    for name <- List("Jörg Müller", "Nguyễn Văn An", "François Côté")
    do
      val (c, d) = (nfc(name), nfd(name))
      assertNotEquals(c, d)
      assertEquals(Names.normalize(c), Names.normalize(d))
      assertEquals(Blocking.researcherKeys(researcher(c)), Blocking.researcherKeys(researcher(d)))
    val m = researcher(nfd("Jörg Müller"))
      .copy(affiliation = Some(nfd("Université Paris")), coauthors = List(nfd("Zoë Smith")))
    assertEquals(Blocking.researcherKeys(m), Blocking.researcherKeys(researcher("Jörg Müller")))
  }

  test("dblp entity-encoded name and a decomposed UTF-8 name normalize to the same key") {
    val p = Parsers.dblp(
      """<article key="k/u"><author>J&ouml;rg M&uuml;ller</author><title>T</title></article>""",
      TestSupport.ctx("dblp", Stages.DblpExtract)
    )
    val raw = p.toOption.get.mentions.head.rawName
    assertEquals(Names.normalize(raw), Names.normalize(nfd("Jörg Müller")))
    assertEquals(Names.normalize(raw), "jörg müller")
  }

  test("fullwidth forms and emoji do not change the key; emoji-only names give no key") {
    assertEquals(Names.normalize("Ｗｅｉ Ｗａｎｇ"), "wei wang")
    assertEquals(Names.normalize("Wei 😀 Wang 🎉"), "wei wang")
    // Normalization V3 (D5) strips every \p{Cf}: a zero-width space does not separate tokens.
    assertEquals(Names.normalize("Wei\u200BWang"), "weiwang")
    // A real Unicode space (U+3000 ideographic space) still separates tokens.
    assertEquals(Names.normalize("Wei\u3000Wang"), "wei wang")
    assertEquals(Blocking.researcherKeys(researcher("😀🎉")), Nil)
  }

  test("CJK, Cyrillic, Greek and Arabic names keep their letters and produce keys") {
    assertEquals(Names.tokens("王伟"), List("王伟"))
    assertEquals(Names.lastName("Иван Петров"), "петров")
    assertEquals(Names.initials("Иван Петров"), "и")
    assertEquals(Names.tokens("Νίκος Παπάς").size, 2)
    assertEquals(Names.tokens("محمد علي"), List("محمد", "علي"))
    val keys = Blocking.researcherKeys(researcher("王伟"))
    assert(keys.contains("rn:王伟"), keys.toString)
    assertEquals(keys, Blocking.researcherKeys(researcher("王伟")))
  }

  test("Devanagari names with spacing vowel signs stay whole tokens") {
    // "Amit Sharma": U+093F and U+093E are spacing combining marks (Mc) inside each word.
    val name = "अमित शर्मा"
    assertEquals(Names.tokens(name), List("अमित", "शर्मा"))
  }

  test("Turkish dotted capital I does not split a name into extra tokens") {
    assertEquals(Names.tokens("İlker Yılmaz").size, 2)
  }

  // ------------------------------------------------------------------ missing fields

  private val dctx = TestSupport.ctx("dblp", Stages.DblpExtract)
  private def dblpReason(xml: String) =
    Parsers.dblp(xml, dctx).left.map(r => (r.reason, r.recordId))

  test(
    "dblp: no key, empty key, no title, blank title, empty author name each reject with a code"
  ) {
    assertEquals(
      dblpReason("""<article><title>T</title></article>"""),
      Left((Reasons.MissingKey, dctx.fallbackId))
    )
    assertEquals(
      dblpReason("""<article key="  "><title>T</title></article>"""),
      Left((Reasons.MissingKey, dctx.fallbackId))
    )
    assertEquals(
      dblpReason("""<article key="k/nt"><author>A</author><year>2020</year></article>"""),
      Left((Reasons.MissingTitle, "k/nt"))
    )
    assertEquals(
      dblpReason("""<article key="k/bt"><title>  <i> </i> </title></article>"""),
      Left((Reasons.MissingTitle, "k/bt"))
    )
    assertEquals(
      dblpReason("""<article key="k/ea"><author></author><title>T</title></article>"""),
      Left((Reasons.SchemaFailure, "k/ea"))
    )
    assertEquals(
      dblpReason("""<data key="k/d"><title>T</title></data>"""),
      Left((Reasons.UnsupportedType, "k/d"))
    )
    assertEquals(
      dblpReason("""<article key="k/m"><title>T</article>""").left.map(_._1),
      Left(Reasons.MalformedXml)
    )
  }

  test("dblp: no year and no authors are contract-optional and kept, never silently dropped") {
    val p =
      Parsers.dblp("""<proceedings key="conf/x/2020"><title>Proc</title></proceedings>""", dctx)
    val parsed = p.toOption.get
    assertEquals(parsed.works.map(w => (w.title, w.year)), List(("Proc", None)))
    assertEquals(parsed.mentions, Nil)
    assertEquals(parsed.works.head.provenance.sourceRecordId, "conf/x/2020")
    val bad =
      Parsers.dblp("""<article key="k/y"><title>T</title><year>20x0</year></article>""", dctx)
    assertEquals(bad.map(_.works.head.year), Right(None))
  }

  test("OpenAlex: no id, invalid id, no title, unnamed authorship, non-object, bad JSON reject") {
    val c = TestSupport.ctx("openalex")
    def r(line: String) = Parsers.openAlex(line, c).left.map(_.reason)
    assertEquals(r("""{"title":"T"}"""), Left(Reasons.MissingKey))
    assertEquals(r("""{"id":"https://openalex.org/X1","title":"T"}"""), Left(Reasons.MissingKey))
    assertEquals(r("""{"id":"https://openalex.org/W1","title":"  "}"""), Left(Reasons.MissingTitle))
    assertEquals(
      r("""{"id":"https://openalex.org/W1","title":"T","authorships":[{"author":{}}]}"""),
      Left(Reasons.MissingAuthorName)
    )
    assertEquals(r("""[1,2]"""), Left(Reasons.MalformedJson))
    assertEquals(r("""{"id":"""), Left(Reasons.MalformedJson))
    assertEquals(
      Parsers
        .openAlex("""{"id":"https://openalex.org/W7","title":"T","authorships":[]}""", c)
        .map(p => (p.works.size, p.mentions.size, p.works.head.year)),
      Right((1, 0, None))
    )
  }

  test("Crossref: no DOI, bad DOI, empty title list, unnamed author, wrong message type reject") {
    val c = TestSupport.ctx("crossref")
    def r(line: String) = Parsers.crossref(line, c).left.map(_.reason)
    assertEquals(r("""{"title":["T"]}"""), Left(Reasons.MissingKey))
    assertEquals(r("""{"DOI":"11.1/x","title":["T"]}"""), Left(Reasons.MissingKey))
    assertEquals(r("""{"DOI":"10.1145/x","title":[]}"""), Left(Reasons.MissingTitle))
    assertEquals(
      r("""{"DOI":"10.1145/x","title":["T"],"author":[{}]}"""),
      Left(Reasons.MissingAuthorName)
    )
    assertEquals(
      r("""{"message-type":"work-list","message":{"DOI":"10.1145/x","title":["T"]}}"""),
      Left(Reasons.UnsupportedType)
    )
  }

  test("a mention whose work never arrives is rejected as missing_work with accounting balanced") {
    val wid = WorkId.fromSource("dblp", "k/orphan").toOption.get
    val payloads = (0 until 3)
      .map(i => Logic.mentionPayload(i, upickle.default.write(TestSupport.mention(wid, i, s"A$i"))))
      .sorted
    val sink = new TestSupport.MemSink
    Logic.team(wid.value, payloads.iterator, Logic.TeamCfg(100, false, 20), TestSupport.runId, sink)
    val rejects = sink.lines(Dirs.Rejects).map(upickle.default.read[RejectRecordV1](_))
    assertEquals(rejects.map(_.reasonCode), List.fill(3)(Reasons.MissingWork))
    assertEquals(sink.lines("teams"), Nil)
    assert(sink.balanced)
  }
