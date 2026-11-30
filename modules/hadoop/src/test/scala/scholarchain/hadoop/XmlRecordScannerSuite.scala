package scholarchain.hadoop

import java.io.ByteArrayInputStream
import java.nio.charset.StandardCharsets.ISO_8859_1

class XmlRecordScannerSuite extends munit.FunSuite:

  private def scanner(doc: String, start: Long, end: Long): XmlRecordScanner =
    val in = new ByteArrayInputStream(doc.getBytes(ISO_8859_1))
    in.skip(start)
    new XmlRecordScanner(in, start, end, Parsers.DblpRecordTags, Parsers.DblpInnerTags)

  /** (offset, text, foreign) of every element returned by `next()`. */
  private def drainAll(s: XmlRecordScanner): List[(Long, String, Boolean)] =
    Iterator
      .continually(s.next().map((o, b) => (o, new String(b, ISO_8859_1), s.foreign)))
      .takeWhile(_.isDefined)
      .flatten
      .toList

  private def drain(s: XmlRecordScanner): List[(Long, String)] =
    drainAll(s).map((o, t, _) => (o, t))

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
    val bx = "<bookx key=\"no\"></bookx>"
    val d = s"<dblp>\n<booktitle>stray</booktitle>\n$bx\n$bk\n</dblp>"
    // <booktitle> is a dblp field name and is skipped; <bookx> is a foreign top-level element.
    assertEquals(
      drainAll(scanner(d, 0, d.length.toLong)).map((_, t, f) => (t, f)),
      List((bx, true), (bk, false))
    )
  }

  test("non-record top-level elements are returned flagged foreign, in order, records unchanged") {
    val data = """<data mdate="2024-01-01" key="data/1"><author>D</author><title>T</title></data>"""
    val person = """<person key="homepages/p"><author>P</author></person>"""
    val unknown = """<mystery/>"""
    val d = s"""<?xml version="1.0"?>\n<!DOCTYPE dblp SYSTEM "dblp.dtd">\n<dblp mdate="x">\n""" +
      s"$a\n$data\n$person\n$unknown\n$b\n</dblp>\n"
    assertEquals(
      drainAll(scanner(d, 0, d.length.toLong)),
      List(
        (d.indexOf(a).toLong, a, false),
        (d.indexOf(data).toLong, data, true),
        (d.indexOf(person).toLong, person, true),
        (d.indexOf(unknown).toLong, unknown, true),
        (d.indexOf(b).toLong, b, false)
      )
    )
    // Every split boundary: each element is returned exactly once, by the split where it starts.
    val all = drainAll(scanner(d, 0, d.length.toLong))
    for cut <- 1 until d.length do
      val parts = drainAll(scanner(d, 0, cut.toLong)) ++ drainAll(scanner(d, cut.toLong, d.length))
      assertEquals(parts, all, s"cut at $cut")
  }

  test("the record-only constructor still skips non-record elements and never flags foreign") {
    val d = s"""<dblp>$a<data key="data/1"><title>T</title></data><mystery/>$b</dblp>"""
    val s = new XmlRecordScanner(
      new ByteArrayInputStream(d.getBytes(ISO_8859_1)),
      0L,
      d.length.toLong,
      Parsers.DblpRecordTags
    )
    assertEquals(drainAll(s).map((_, t, f) => (t, f)), List((a, false), (b, false)))
  }

  test(
    "a large foreign element keeps only its first MaxForeignBytes; scanning continues after it"
  ) {
    val big = "<data key=\"data/big\"><note>" + ("x" * 100000) + "</note></data>"
    val d = s"<dblp>$big$a</dblp>"
    val got = drainAll(scanner(d, 0, d.length.toLong))
    assertEquals(got.map(_._3), List(true, false))
    assertEquals(got.head._2, big.take(XmlRecordScanner.MaxForeignBytes))
    assertEquals(got(1)._2, a)
  }

  test("a long foreign name whose child end tag shares its prefix does not overflow pushback") {
    val long = "unknown_element_with_a_long_name_" + ("x" * 20)
    assert(long.length >= 40)
    // `</${long}y>` matches `/$long` and then mismatches, pushing back long.length + 2 bytes.
    val f = s"""<$long key="f/1"><${long}y>t</${long}y></$long>"""
    val d = s"<dblp>$f$a</dblp>"
    assertEquals(
      drainAll(scanner(d, 0, d.length.toLong)).map((_, t, fo) => (t, fo)),
      List((f, true), (a, false))
    )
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
