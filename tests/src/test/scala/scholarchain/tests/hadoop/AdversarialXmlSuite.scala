package scholarchain.tests.hadoop

import java.io.ByteArrayInputStream
import java.nio.charset.StandardCharsets.ISO_8859_1
import java.nio.file.Files
import scholarchain.hadoop.*

/** Adversarial XML for the dblp record scanner and the dblp / ORCID parsers, all pure functions.
  * Hadoop types are not on the tests classpath (hadoop-client is Provided), so the reader is
  * exercised through its XmlRecordScanner.
  */
class AdversarialXmlSuite extends munit.FunSuite:

  private def scan(
      bytes: Array[Byte],
      start: Long,
      end: Long,
      tags: Set[String] = Parsers.DblpRecordTags
  ): List[(Long, String)] =
    val in = new ByteArrayInputStream(bytes)
    in.skip(start)
    val s = new XmlRecordScanner(in, start, end, tags)
    Iterator
      .continually(s.next())
      .takeWhile(_.isDefined)
      .flatten
      .map((o, b) => (o, new String(b, ISO_8859_1)))
      .toList

  private def scanAll(doc: String): List[(Long, String)] =
    val b = doc.getBytes(ISO_8859_1)
    scan(b, 0, b.length)

  private def ctx = TestSupport.ctx("dblp", Stages.DblpExtract)

  private def keyOf(rec: String): String = "key=\"([^\"]*)\"".r.findFirstMatchIn(rec).get.group(1)

  /** Escaped record tags in text, look-alike tag names (`booktitle`, `wwwx`), inline markup. */
  val doc: String =
    """<?xml version="1.0" encoding="ISO-8859-1"?>
      |<!DOCTYPE dblp SYSTEM "dblp.dtd">
      |<dblp>
      |<article key="journals/x/A1" mdate="2020-01-01">
      |<author>J&ouml;rg M&uuml;ller</author><title>On &lt;article key="fake"&gt; tags.</title><year>2020</year><journal>J</journal></article>
      |<inproceedings key="conf/x/B2"><author>Wei Wang</author><title>Books <i>and</i> booktitles</title><booktitle>Proc. &lt;book&gt;</booktitle><year>2021</year></inproceedings>
      |<booktitle>stray look-alike</booktitle>
      |<wwwx key="bogus">not a record</wwwx>
      |<www key="homepages/w/WeiWang"><author>Wei Wang</author><title>Home Page</title></www>
      |<book key="books/x/C3"><author>A B</author><title>Book</title><booktitle>Series</booktitle><year>2019</year></book>
      |</dblp>
      |""".stripMargin

  val expectedKeys = List("journals/x/A1", "conf/x/B2", "homepages/w/WeiWang", "books/x/C3")

  test("escaped record tags in text and look-alike tags (<booktitle>, <wwwx>) are not records") {
    val recs = scanAll(doc)
    assertEquals(recs.map(r => keyOf(r._2)), expectedKeys)
    recs.foreach((off, r) => assertEquals(doc.substring(off.toInt, off.toInt + r.length), r))
    val parsed = recs.map(r => Parsers.dblp(r._2, ctx))
    assert(parsed.forall(_.isRight), parsed.toString)
    val a1 = parsed.head.toOption.get
    assertEquals(a1.works.head.title, "On <article key=\"fake\"> tags")
    assertEquals(a1.mentions.head.rawName, "Jörg Müller")
    val b2 = parsed(1).toOption.get
    assertEquals(b2.works.head.title, "Books and booktitles")
    assertEquals(b2.works.head.venueId, Some("Proc. <book>"))
  }

  test("every two-way and sampled three-way split yields each record exactly once") {
    val b = doc.getBytes(ISO_8859_1)
    val whole = scan(b, 0, b.length)
    for p <- 0 to b.length do
      assertEquals(scan(b, 0, p) ++ scan(b, p, b.length), whole, s"split at $p")
    for
      p <- 0 to b.length by 5
      q <- p to b.length by 11
    do assertEquals(scan(b, 0, p) ++ scan(b, p, q) ++ scan(b, q, b.length), whole, s"$p/$q")
  }

  test("truncated final record is never emitted as a partial record") {
    val truncated = doc.replace("</dblp>\n", "") + "<article key=\"t/trunc\"><title>Trunc"
    val recs = scanAll(truncated)
    assertEquals(recs.map(r => keyOf(r._2)), expectedKeys)
  }

  test("CDATA containing a record end tag stays inside its record") {
    val rec =
      """<article key="k/cdata"><title><![CDATA[a </article> b]]></title><year>2020</year></article>"""
    val recs = scanAll(s"<dblp>\n$rec\n</dblp>")
    assertEquals(recs.map(_._2), List(rec))
    assertEquals(Parsers.dblp(rec, ctx).map(_.works.head.title), Right("a </article> b"))
  }

  test("a record inside an XML comment is not emitted") {
    val d =
      """<dblp>
        |<!-- <article key="k/ghost"><title>Ghost</title></article> -->
        |<article key="k/real"><title>Real</title></article>
        |</dblp>""".stripMargin
    assertEquals(scanAll(d).map(r => keyOf(r._2)), List("k/real"))
  }

  test("a self-closing record does not swallow the following record") {
    val d =
      """<dblp>
        |<article key="k/empty"/>
        |<article key="k/next"><title>Next</title></article>
        |</dblp>""".stripMargin
    val recs = scanAll(d)
    assertEquals(recs.map(r => keyOf(r._2)), List("k/empty", "k/next"))
    assertEquals(Parsers.dblp(recs.head._2, ctx).left.map(_.reason), Left(Reasons.MissingTitle))
  }

  test("entity references: Latin-1 names, numeric refs, double escapes; unknown names reject") {
    val ok = Parsers.dblp(
      """<article key="k/e"><author>M&uuml;ller &#246; &#x00E9;</author><title>A &amp;lt; B</title></article>""",
      ctx
    )
    assertEquals(ok.map(_.mentions.head.rawName), Right("Müller ö é"))
    assertEquals(ok.map(_.works.head.title), Right("A &lt; B"))
    val bad = Parsers.dblp("""<article key="k/u"><title>x &bogus; y</title></article>""", ctx)
    assertEquals(
      bad.left.map(r => (r.reason, r.recordId)),
      Left((Reasons.UnknownEntity, ctx.fallbackId))
    )
  }

  private def withSecret[A](f: String => A): A =
    val tmp = Files.createTempFile("sc-xxe-", ".txt")
    try
      Files.writeString(tmp, "XXE-SECRET-MARKER")
      f(tmp.toUri.toString)
    finally { Files.deleteIfExists(tmp); () }

  private def leaks(r: Parsers.Result): Boolean =
    r.fold(_.toString, _.entries.map(_._3).mkString).contains("XXE-SECRET-MARKER")

  test("XXE in a dblp record: external entities never resolve, even under a Latin-1 name") {
    withSecret { uri =>
      val plain = Parsers.dblp(
        s"""<!DOCTYPE article [<!ENTITY xxe SYSTEM "$uri">]><article key="k/x"><title>&xxe;</title></article>""",
        ctx
      )
      assertEquals(plain.left.map(_.reason), Left(Reasons.UnknownEntity))
      assert(!leaks(plain))
      val shadow = Parsers.dblp(
        s"""<!DOCTYPE article [<!ENTITY nbsp SYSTEM "$uri">]><article key="k/y"><title>a&nbsp;b</title></article>""",
        ctx
      )
      assert(!leaks(shadow), shadow.toString)
      val param = Parsers.dblp(
        s"""<!DOCTYPE article [<!ENTITY % p SYSTEM "$uri"> %p;]><article key="k/z"><title>t</title></article>""",
        ctx
      )
      assert(!leaks(param), param.toString)
    }
  }

  test("XXE and entity expansion in an ORCID record never resolve") {
    withSecret { uri =>
      def rec(dtd: String, givenName: String) =
        s"""<?xml version="1.0"?>$dtd<record:record xmlns:record="http://www.orcid.org/ns/record" xmlns:common="http://www.orcid.org/ns/common" xmlns:pd="http://www.orcid.org/ns/personal-details"><common:orcid-identifier><common:path>0000-0002-1825-0097</common:path></common:orcid-identifier><pd:given-names>$givenName</pd:given-names></record:record>"""
      val oc = TestSupport.ctx("orcid")
      val xxe = Parsers.orcid(rec(s"""<!DOCTYPE r [<!ENTITY xxe SYSTEM "$uri">]>""", "&xxe;"), oc)
      assert(!leaks(xxe), xxe.toString)
      val lol = (1 to 9)
        .map(i => s"""<!ENTITY l$i "${s"&l${i - 1};" * 10}">""")
        .mkString("""<!DOCTYPE r [<!ENTITY l0 "lol">""", "", "]>")
      val bomb = Parsers.orcid(rec(lol, "&l9;"), oc)
      assert(
        bomb.fold(_ => true, _.profiles.flatMap(_.names).mkString.length < 1000),
        bomb.toString
      )
    }
  }
