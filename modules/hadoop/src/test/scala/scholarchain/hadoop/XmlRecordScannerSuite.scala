package scholarchain.hadoop

import java.io.ByteArrayInputStream
import java.nio.charset.StandardCharsets.ISO_8859_1

class XmlRecordScannerSuite extends munit.FunSuite:

  private def scanner(doc: String, start: Long, end: Long): XmlRecordScanner =
    val in = new ByteArrayInputStream(doc.getBytes(ISO_8859_1))
    in.skip(start)
    new XmlRecordScanner(in, start, end, Parsers.DblpRecordTags)

  private def drain(s: XmlRecordScanner): List[(Long, String)] =
    Iterator
      .continually(s.next())
      .takeWhile(_.isDefined)
      .flatten
      .map((o, b) => (o, new String(b, ISO_8859_1)))
      .toList

  private def scan(doc: String, start: Long, end: Long): List[(Long, String)] =
    drain(scanner(doc, start, end))

  private def scanAll(doc: String): List[(Long, String)] = scan(doc, 0, doc.length.toLong)

  private val a = """<article key="k/a"><title>A</title></article>"""
  private val b =
    """<inproceedings key="k/b"><title>B</title><booktitle>X</booktitle></inproceedings>"""
  private val doc = s"<dblp>\n$a\n$b\n</dblp>\n"
  private val offA = doc.indexOf(a).toLong
  private val offB = doc.indexOf(b).toLong

  test("a split that starts mid-record skips that record and returns the next owned one") {
    val mid = offA + 10
    assertEquals(scan(doc, mid, doc.length.toLong), List((offB, b)))
    assertEquals(scan(doc, 0, mid), List((offA, a)))
  }

  test("a record straddling the split end is read whole by the split where it starts") {
    val end = offB + 5
    assertEquals(scan(doc, 0, end), List((offA, a), (offB, b)))
    assertEquals(scan(doc, end, doc.length.toLong), Nil)
    assertEquals(scan(doc, offB, offB + 1), List((offB, b)))
    assertEquals(scan(doc, offB + 1, doc.length.toLong), Nil)
  }

  test("<booktitle> and <bookx> are not <book> records; <book> is") {
    val bk = """<book key="k/c"><title>C</title><booktitle>S</booktitle></book>"""
    val d = s"<dblp>\n<booktitle>stray</booktitle>\n<bookx key=\"no\"></bookx>\n$bk\n</dblp>"
    assertEquals(scanAll(d).map(_._2), List(bk))
  }

  test("CDATA, comments and processing instructions inside a record never end it") {
    val rec =
      """<article key="k/x"><title><![CDATA[x </article> ]]]></title><!-- </article> --><?pi </article> ?><year>1</year></article>"""
    assertEquals(
      scanAll(s"<dblp>$rec<article key=\"k/y\"/></dblp>").map(_._2),
      List(rec, "<article key=\"k/y\"/>")
    )
  }

  test("records inside comments, CDATA and processing instructions outside records are skipped") {
    val d =
      s"""<dblp><!-- $a --><![CDATA[$a]]><?pi $a ?>$b</dblp>"""
    assertEquals(scanAll(d).map(_._2), List(b))
  }

  test("self-closing start tag ends the record; quoted '/' and '>' do not") {
    val sc = """<article key="k/s" mdate="a>b/"/>"""
    val notSc = """<article key="k/n/"><title>N</title></article>"""
    assertEquals(scanAll(s"<dblp>$sc$notSc</dblp>").map(_._2), List(sc, notSc))
  }

  test("a truncated final record is not returned by next() but is reported by truncated") {
    val cut = """<article key="k/t"><title>Trunc"""
    val s = scanner(s"<dblp>\n$a\n$cut", 0, Long.MaxValue)
    assertEquals(drain(s).map(_._2), List(a))
    assertEquals(
      s.truncated.map((o, by) => (o, new String(by, ISO_8859_1))),
      Some((offA + a.length + 1, cut))
    )
    val clean = scanner(doc, 0, doc.length.toLong)
    drain(clean)
    assertEquals(clean.truncated, None)
  }

  test("a record cut inside its start tag is also reported as truncated") {
    val s = scanner("""<dblp><article key="k/""", 0, Long.MaxValue)
    assertEquals(drain(s), Nil)
    assertEquals(s.truncated.map(_._1), Some(6L))
  }
