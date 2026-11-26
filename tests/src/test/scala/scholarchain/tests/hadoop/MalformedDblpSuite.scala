package scholarchain.tests.hadoop

import java.io.ByteArrayInputStream
import java.nio.charset.StandardCharsets.ISO_8859_1
import scholarchain.hadoop.*

/** Phase 11 additions for malformed and truncated dblp XML: broken markup, invalid characters and
  * references, nested records, binary junk, and truncation at every byte offset. Complements
  * [[AdversarialXmlSuite]] without repeating its cases.
  */
class MalformedDblpSuite extends munit.FunSuite:

  private def ctx = TestSupport.ctx("dblp", Stages.DblpExtract)

  private def scanAll(doc: String): List[String] =
    val b = doc.getBytes(ISO_8859_1)
    val s = new XmlRecordScanner(new ByteArrayInputStream(b), 0, b.length, Parsers.DblpRecordTags)
    Iterator
      .continually(s.next())
      .takeWhile(_.isDefined)
      .flatten
      .map((_, bytes) => new String(bytes, ISO_8859_1))
      .toList

  private def noLoneSurrogates(s: String): Boolean =
    s.indices.forall { i =>
      val c = s.charAt(i)
      if Character.isHighSurrogate(c) then
        i + 1 < s.length && Character.isLowSurrogate(s.charAt(i + 1))
      else if Character.isLowSurrogate(c) then i > 0 && Character.isHighSurrogate(s.charAt(i - 1))
      else true
    }

  test("broken records reject with a reason code and never throw") {
    val bad = List(
      "",
      "<article",
      "<article key=\"k/1\">",
      "<article key=\"k/2\"><title>T</title>",
      "<article key=\"k/3\"><title>T</titel></article>",
      "<article key=\"k/4\"><title>T</title></inproceedings>",
      "<article key=\"k/5\" key=\"k/6\"><title>T</title></article>",
      "<article key=\"k/7><title>T</title></article>",
      "<article key=\"k/8\"><title>T &bogus; x</title></article>",
      "<article key=\"k/9\"><title>T &#xZZ; x</title></article>",
      "<article key=\"k/10\"><title>T &#0; x</title></article>",
      "<article key=\"k/11\"><title>T &#x110000; x</title></article>",
      "\u0000\u0001ÿþ binary junk"
    )
    bad.foreach { x =>
      val r =
        try Parsers.dblp(x, ctx)
        catch case e: Throwable => fail(s"threw ${e.getClass.getSimpleName} for: $x")
      assert(r.isLeft, s"accepted malformed record: $x -> $r")
    }
  }

  test("surrogate character references never produce lone surrogates in output text") {
    val x =
      "<article key=\"k/s\"><author>A B</author><title>T &#xD800; x</title><year>2020</year></article>"
    Parsers.dblp(x, ctx) match
      case Left(_) => ()
      case Right(out) => out.works.foreach(w => assert(noLoneSurrogates(w.title), w.title))
  }

  test("a record nested inside another record is not emitted twice by the scanner") {
    val d =
      """<dblp>
        |<article key="k/outer"><title>Outer <article key="k/inner"><title>In</title></article></title></article>
        |<article key="k/next"><title>Next</title></article>
        |</dblp>""".stripMargin
    val recs = scanAll(d)
    val keys = recs.flatMap(r => "key=\"([^\"]*)\"".r.findFirstMatchIn(r).map(_.group(1)))
    assert(keys.count(_ == "k/inner") <= 1, keys.toString)
    assert(keys.contains("k/next"), keys.toString)
    assertEquals(keys.distinct, keys, "no record emitted twice")
  }

  test("truncation at every byte offset never emits a record that is not in the full document") {
    val d =
      """<dblp>
        |<article key="k/a"><author>J&ouml;rg</author><title>A</title><year>2020</year></article>
        |<inproceedings key="k/b"><title>B</title><year>2021</year></inproceedings>
        |</dblp>
        |""".stripMargin
    val full = scanAll(d).filterNot(_.startsWith(Parsers.TruncatedPrefix)).toSet
    for cut <- 0 to d.length do
      val part = scanAll(d.take(cut))
      part.foreach { r =>
        assert(
          full.contains(r) || r.startsWith(Parsers.TruncatedPrefix),
          s"cut $cut emitted partial record: $r"
        )
        if r.startsWith(Parsers.TruncatedPrefix) then
          assert(Parsers.dblp(r, ctx).isLeft, s"cut $cut parsed a truncated record")
      }
  }

  test("very long field values and many authors parse deterministically") {
    val authors = (1 to 2000).map(i => s"<author>Author $i</author>").mkString
    val x =
      s"""<article key="k/big">$authors<title>${"T" * 100000}</title><year>2020</year></article>"""
    val a = Parsers.dblp(x, ctx)
    val b = Parsers.dblp(x, ctx)
    assertEquals(a, b)
    a.foreach(out => assertEquals(out.mentions.size, 2000))
  }
