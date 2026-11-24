package scholarchain.datasets

import java.nio.file.{Files, Path, Paths}
import java.security.MessageDigest

class DatasetManifestContractSuite extends munit.FunSuite:

  private val root: Path =
    Iterator
      .iterate(Paths.get("").toAbsolutePath)(_.getParent)
      .takeWhile(_ != null)
      .find(p => Files.exists(p.resolve("datasets/dataset-manifest.yaml")))
      .getOrElse(fail("datasets/dataset-manifest.yaml not found from working directory"))

  private val manifestLines: List[String] =
    Files.readString(root.resolve("datasets/dataset-manifest.yaml")).linesIterator.toList

  private val requiredFields = List(
    "id",
    "source_url",
    "license",
    "license_record",
    "snapshot",
    "format",
    "size_estimate",
    "s3_prefixes",
    "checksums",
    "subset_rule",
    "schema",
    "linkage_keys",
    "update_method",
    "limitations",
    "privacy_notes",
    "validation_commands"
  )

  /** Dataset blocks: each starts at a line "  - id: x". */
  private val blocks: List[List[String]] =
    val starts = manifestLines.zipWithIndex.collect { case (l, i) if l.startsWith("  - id: ") => i }
    starts.zip(starts.drop(1) :+ manifestLines.size).map((a, b) => manifestLines.slice(a, b))

  private def topKeys(block: List[String]): Map[String, String] =
    block.flatMap { l =>
      val s = if l.startsWith("  - ") then "    " + l.drop(4) else l
      if s.startsWith("    ") && !s.startsWith("     ") && s.contains(":") then
        val (k, v) = s.trim.splitAt(s.trim.indexOf(':'))
        Some(k -> v.drop(1).trim)
      else None
    }.toMap

  private def samples(block: List[String]): List[(String, String)] =
    val paths =
      block.map(_.trim).filter(_.startsWith("- path: ")).map(_.stripPrefix("- path: ").trim)
    val shas =
      block.map(_.trim).filter(_.startsWith("sha256: ")).map(_.stripPrefix("sha256: ").trim)
    assertEquals(paths.size, shas.size, "every sample path needs a sha256")
    paths.zip(shas)

  private def sha256(p: Path): String =
    MessageDigest
      .getInstance("SHA-256")
      .digest(Files.readAllBytes(p))
      .map("%02x".format(_))
      .mkString

  test("manifest declares manifest_version and at least dblp as primary") {
    assert(manifestLines.exists(_.matches("""manifest_version: \d+""")))
    assert(blocks.map(b => topKeys(b)("id")).contains("dblp"))
  }

  test("every dataset has every required non-empty field") {
    assert(blocks.nonEmpty)
    blocks.foreach { b =>
      val keys = topKeys(b)
      requiredFields.foreach { f =>
        assert(keys.contains(f), s"dataset ${keys.getOrElse("id", "?")} missing $f")
        val listOrNested = Set("s3_prefixes", "checksums")
        if !listOrNested(f) then assert(keys(f).nonEmpty, s"${keys("id")}.$f empty")
      }
    }
  }

  test("referenced schema, license record, and sample paths exist under datasets/") {
    blocks.foreach { b =>
      val keys = topKeys(b)
      val paths = List(keys("schema"), keys("license_record")) ++ samples(b).map(_._1)
      paths.foreach { p =>
        assert(p.startsWith("datasets/"), s"$p not under datasets/")
        assert(Files.isRegularFile(root.resolve(p)), s"missing $p")
      }
    }
  }

  test("every dataset has a committed sample whose sha256 matches the manifest") {
    blocks.foreach { b =>
      val s = samples(b)
      assert(s.nonEmpty, s"${topKeys(b)("id")} has no sample")
      s.foreach((p, sha) => assertEquals(sha256(root.resolve(p)), sha, p))
    }
  }

  test("samples are at most 64 KiB and marked synthetic") {
    blocks.flatMap(samples).foreach { (p, _) =>
      assert(Files.size(root.resolve(p)) <= 64L * 1024, s"$p exceeds 64 KiB")
    }
    assert(manifestLines.count(_.trim == "synthetic: true") >= blocks.size)
  }

  test("manifest records and bytes match the committed samples") {
    val recordTags = """<(article|inproceedings|www|record:record)[\s>]""".r
    blocks.foreach { b =>
      val trimmed = b.map(_.trim)
      samples(b).foreach { (p, _) =>
        val at = trimmed.indexOf(s"- path: $p")
        def value(k: String): Long =
          trimmed.drop(at + 1).find(_.startsWith(s"$k: ")).get.stripPrefix(s"$k: ").toLong
        val file = root.resolve(p)
        val actual =
          if p.endsWith(".jsonl") then
            Files.readAllLines(file).toArray.count(_.toString.trim.nonEmpty).toLong
          else recordTags.findAllIn(new String(Files.readAllBytes(file), "ISO-8859-1")).size.toLong
        assertEquals(actual, value("records"), s"$p records")
        assertEquals(Files.size(file), value("bytes"), s"$p bytes")
      }
    }
  }

  test("entity-resolution hard cases: original records stay first, only the fictional ORCID iD") {
    val oa =
      Files.readAllLines(root.resolve("datasets/samples/openalex/openalex-works-sample.jsonl"))
    assert(oa.get(0).contains("\"https://openalex.org/W0000000001\""))
    assert(oa.size >= 6)
    val dblp = new String(
      Files.readAllBytes(root.resolve("datasets/samples/dblp/dblp-sample.xml")),
      "ISO-8859-1"
    )
    assert(dblp.endsWith("</dblp>\n"))
    assert(dblp.indexOf("journals/exj/AuthorA24") < dblp.indexOf("conf/fcds/FictitiaE23"))
    assert(dblp.contains("Zoë Exampleström"), "raw Latin-1 diacritics")
    val orcidLike = """\d{4}-\d{4}-\d{4}-\d{3}[\dX]""".r
    List(
      "datasets/samples/openalex/openalex-works-sample.jsonl",
      "datasets/samples/crossref/crossref-works-sample.jsonl",
      "datasets/samples/dblp/dblp-sample.xml",
      "datasets/samples/orcid/orcid-record-sample.xml"
    ).foreach { p =>
      val text = new String(Files.readAllBytes(root.resolve(p)), "ISO-8859-1")
      orcidLike.findAllIn(text).foreach(id => assertEquals(id, "0000-0002-1825-0097", p))
    }
  }

  test("s3 prefixes are templated with placeholders, never literal buckets") {
    val s3 = manifestLines.map(_.trim).filter(_.startsWith("- s3://"))
    assert(s3.nonEmpty)
    s3.foreach(l => assert(l.startsWith("- s3://${SCHOLARCHAIN_RAW_BUCKET}/"), l))
  }

  test("openalex sample lines are JSON objects with id and doi") {
    val lines =
      Files.readAllLines(root.resolve("datasets/samples/openalex/openalex-works-sample.jsonl"))
    assert(lines.size > 0)
    lines.forEach { l =>
      val obj = ujson.read(l).obj
      assert(obj("id").str.startsWith("https://openalex.org/W"))
      assert(obj("doi").str.startsWith("https://doi.org/"))
    }
  }

  test("crossref sample lines are works messages with 10.5555 DOIs and no abstract") {
    val lines =
      Files.readAllLines(root.resolve("datasets/samples/crossref/crossref-works-sample.jsonl"))
    assert(lines.size > 0)
    lines.forEach { l =>
      val env = ujson.read(l).obj
      assertEquals(env("message-type").str, "work")
      assertEquals(env("_synthetic").bool, true)
      val m = env("message").obj
      assert(m("DOI").str.startsWith("10.5555/"), m("DOI").str)
      assert(m("title").arr.nonEmpty)
      assert(m("container-title").arr.nonEmpty)
      assert(m("issued").obj("date-parts").arr.head.arr.nonEmpty)
      assert(m.contains("reference"))
      assert(!m.contains("abstract"), "abstracts are excluded by license")
      m("author").arr.foreach { a =>
        assert(a.obj.contains("given") && a.obj.contains("family"))
        a.obj
          .get("ORCID")
          .foreach(o => assertEquals(o.str, "https://orcid.org/0000-0002-1825-0097"))
      }
    }
    assert(lines.toArray.exists(_.toString.contains("\"ORCID\"")), "sample must exercise ORCID")
  }

  test("crossref manifest entry drops abstracts and download script supports it") {
    val keys = blocks.map(topKeys).find(_("id") == "crossref").getOrElse(fail("no crossref entry"))
    assert(keys("subset_rule").contains("abstract"))
    assert(keys("license").contains("abstracts excluded"))
    val script = Files.readString(root.resolve("datasets/scripts/download.sh"))
    assert(script.contains("crossref)"))
    assert(script.contains("--url is required for crossref"))
    assert(!script.matches("(?s).*mailto=[A-Za-z0-9._%+-]+@.*"), "no hardcoded email")
  }

  test("download script fetches over the network only behind --full and caps bytes") {
    val script = Files.readString(root.resolve("datasets/scripts/download.sh"))
    val lines = script.linesIterator.toList
    val curlAt = lines.indexWhere(l => l.contains("curl ") && !l.trim.startsWith("#"))
    val dryRunExitAt = lines.indexWhere(_.contains("""if [ "$FULL" -ne 1 ]; then"""))
    assert(dryRunExitAt >= 0, "missing --full guard")
    assert(
      lines.drop(dryRunExitAt).take(4).exists(_.trim == "exit 0"),
      "dry run must exit before fetch"
    )
    assert(curlAt > dryRunExitAt, "network fetch must come after the --full guard")
    assert(
      lines(curlAt).contains("head -c \"$((MAX_BYTES + 1))\""),
      "fetch must read one byte past the cap"
    )
    assert(
      script.contains("if [ \"$SIZE\" -gt \"$MAX_BYTES\" ]; then"),
      "truncation must be decided from the byte count, not curl's exit status"
    )
    assert(
      script.contains("head -c \"$MAX_BYTES\" \"$TMP\" > \"$TMP.cut\""),
      "an oversized body must be cut to the cap"
    )
    assert(script.contains("mailto=<redacted>"), "printed URLs must redact mailto")
    assert(script.contains("set -euo pipefail"))
    assert(!script.contains("wget "), "only the guarded curl may fetch")
    assert(lines.count(l => l.contains("curl ") && !l.trim.startsWith("#")) == 1)
    val sampler = Files.readString(root.resolve("datasets/scripts/make-samples.sh"))
    assert(sampler.contains("set -euo pipefail"))
    assert(!sampler.contains("curl ") && !sampler.contains("wget "), "sampler must not use network")
  }
