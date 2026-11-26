package scholarchain.hadoop

import org.apache.hadoop.io.{NullWritable, Text}
import scholarchain.core.*

class KeysSuite extends munit.FunSuite:
  import TestSupport.*

  test("DOI normalization") {
    assertEquals(
      Identifiers.doi("https://doi.org/10.5555/Example.0001"),
      Some("10.5555/example.0001")
    )
    assertEquals(Identifiers.doi("doi:10.1000/ABC "), Some("10.1000/abc"))
    assertEquals(Identifiers.doi("http://dx.doi.org/10.1000/x"), Some("10.1000/x"))
    assertEquals(Identifiers.doi("11.1000/x"), None)
    assertEquals(Identifiers.doi("10.1/x"), None)
  }

  test("arXiv normalization strips prefixes and versions") {
    assertEquals(Identifiers.arxiv("https://arxiv.org/abs/2101.01234v3"), Some("2101.01234"))
    assertEquals(Identifiers.arxiv("arXiv:1501.0001"), Some("1501.0001"))
    assertEquals(Identifiers.arxiv("hep-th/9901001v2"), Some("hep-th/9901001"))
    assertEquals(Identifiers.arxiv("not-an-id"), None)
  }

  test("ORCID normalization validates the checksum through core") {
    assertEquals(
      Identifiers.orcid("https://orcid.org/0000-0002-1825-0097"),
      Some("0000-0002-1825-0097")
    )
    assertEquals(Identifiers.orcid("0000-0002-1825-0097"), Some("0000-0002-1825-0097"))
    assertEquals(Identifiers.orcid("0000-0002-1825-0098"), None)
  }

  test("OpenAlex and Semantic Scholar normalization") {
    assertEquals(Identifiers.openAlex("https://openalex.org/W0000000001"), Some("W0000000001"))
    assertEquals(Identifiers.openAlex("a123"), Some("A123"))
    assertEquals(Identifiers.openAlex("X1"), None)
    val sha = "0123456789abcdef0123456789abcdef01234567"
    assertEquals(
      Identifiers.semanticScholar(s"https://www.semanticscholar.org/paper/Some-Title/$sha"),
      Some(sha)
    )
    assertEquals(Identifiers.semanticScholar("CorpusId:42"), Some("corpus:42"))
    assertEquals(Identifiers.semanticScholar("nope"), None)
  }

  test("ee URL classification and identifier keys") {
    assertEquals(Identifiers.schemeOfUrl("https://doi.org/10.1/x"), Some("doi"))
    assertEquals(Identifiers.schemeOfUrl("https://arxiv.org/abs/2101.01234"), Some("arxiv"))
    assertEquals(Identifiers.schemeOfUrl("db/journals/x.html"), None)
    assertEquals(Identifiers.key("doi", "10.1/x"), "doi:10.1/x")
  }

  test("name normalization drops dblp homonym numbers; last name and initials") {
    assertEquals(Names.normalize("Wei Wang 0001"), "wei wang")
    assertEquals(Names.lastName("Jean-Paul  Sartre"), "sartre")
    assertEquals(Names.initials("Jean Paul Sartre"), "jp")
  }

  private def rmember(name: String, coauthors: List[String] = Nil, aff: Option[String] = None) =
    BlockMemberV1(
      1,
      Blocking.Researcher,
      "m1",
      "w1",
      name,
      Some(2024),
      None,
      aff,
      None,
      None,
      coauthors,
      Prov.of("test", "r", Stages.Blocking, runId)
    )

  test("researcher block keys: full name, last+initials, coauthor context, affiliation") {
    val keys =
      Blocking.keys(rmember("Example Author A", List("Example Author B", "Zed Q"), Some("Uni X")))
    assertEquals(keys, List("ra:a|uni x", "rc:a|b", "rc:a|q", "ri:a|ea", "rn:example author a"))
    assertEquals(Blocking.keys(rmember("  ")), Nil)
  }

  test("soft-hyphenated names get V3 keys under blocking and candidates stage v2") {
    assertEquals(Stages.KeyNormalizationVersion, 3)
    assertEquals(Stages.Blocking.version, "2")
    assertEquals(Stages.Candidates.version, "2")
    val soft = "Hans Mül\u00adler"
    assertEquals(Names.normalize(soft), StableHash.normalizeTextV3(soft))
    assertEquals(Names.normalize(soft), "hans müller")
    assertNotEquals(StableHash.normalizeTextV2(soft), "hans müller")
    val m = rmember(soft)
    assertEquals(m.provenance.stageVersion, "2")
    assertEquals(Blocking.keys(m), Blocking.keys(rmember("Hans Müller")))
    assert(Blocking.keys(m).contains("rn:hans müller"))
    assertEquals(Blocking.keys(m), Blocking.keys(rmember(soft)))
  }

  test("coauthor fan-out is bounded") {
    val keys = Blocking.keys(rmember("A B", (1 to 50).map(i => s"X Co$i").toList))
    assertEquals(keys.count(_.startsWith("rc:")), Blocking.MaxCoauthorKeys)
  }

  test("work block keys: title prefix, title+year, venue+year+token") {
    val m = BlockMemberV1(
      1,
      Blocking.Work,
      "w",
      "w",
      "A Synthetic Study of Example Graphs",
      Some(2024),
      Some("Example Journal"),
      None,
      None,
      None,
      Nil,
      Prov.of("t", "r", Stages.Blocking, runId)
    )
    assertEquals(
      Blocking.keys(m),
      List(
        "wt:synthetic study example graphs",
        "wv:example journal|2024|synthetic",
        "wy:synthetic study|2024"
      )
    )
  }

  test("deterministic cap keeps the first members and ranks the overflow") {
    assertEquals(
      Blocking.cap(List("a", "b", "c", "d"), 2),
      (List("a", "b"), List(("c", 2), ("d", 3)))
    )
    assertEquals(Blocking.cap(List("a"), 2), (List("a"), Nil))
  }

  test("composite key codec, partitioner and grouping comparator use only the group") {
    val k1 = KeyCodec.key("teams\tw1", "0|{}")
    val k2 = KeyCodec.key("teams\tw1", "1|00000001|{}")
    val k3 = KeyCodec.key("teams\tw2", "0|{}")
    assertEquals(KeyCodec.group(k1), "teams\tw1")
    assertEquals(KeyCodec.payload(k2), "1|00000001|{}")
    val gc = new GroupComparator
    assertEquals(gc.compare(k1, k2), 0)
    assert(gc.compare(k1, k3) < 0)
    assert(k1.compareTo(k2) < 0, "full key sorts by payload within a group")
    val part = new GroupPartitioner
    (1 to 8).foreach { n =>
      assertEquals(
        part.getPartition(k1, NullWritable.get, n),
        part.getPartition(k2, NullWritable.get, n)
      )
      assertEquals(part.getPartition(k1, NullWritable.get, n), KeyCodec.partition("teams\tw1", n))
    }
    // Group "a" sorts entirely before group "ab": the separator byte is below every printable byte.
    assert(new Text(KeyCodec.key("a", "zzz")).compareTo(KeyCodec.key("ab", "")) < 0)
  }

  test("key codec refuses a group containing U+0001; safe() escapes control characters") {
    intercept[IllegalArgumentException](KeyCodec.key("rejects\tbad\u0001id", "{}"))
    assertEquals(KeyCodec.safe("a\u0001b\tc"), "a\\u0001b\\u0009c")
    val k = KeyCodec.key("rejects\t" + KeyCodec.safe("bad\u0001id"), "{\"x\":1}")
    assertEquals(KeyCodec.group(k), "rejects\tbad\\u0001id")
    assertEquals(KeyCodec.payload(k), "{\"x\":1}")
  }

  test("features are deterministic and in a fixed order") {
    val p = Prov.of("dblp", "r", Stages.Blocking, runId)
    val l = BlockMemberV1(
      1,
      Blocking.Researcher,
      "m1",
      "w1",
      "Example Author B",
      Some(2024),
      Some("J"),
      None,
      Some("0000-0002-1825-0097"),
      None,
      List("Example Author A"),
      p
    )
    val r = l.copy(
      memberId = "m2",
      workId = "w2",
      year = Some(2022),
      coauthors = List("Example Author C"),
      provenance = p.copy(sourceDatasetId = "openalex")
    )
    val f = Features.of(l, r)
    assertEquals(f, Features.of(l, r))
    assertEquals(
      f.map(x => x.name -> x.value),
      List(
        "name_exact" -> 1.0,
        "name_token_jaccard" -> 1.0,
        "last_name_equal" -> 1.0,
        "initials_compatible" -> 1.0,
        "coauthor_jaccard" -> 0.0,
        "affiliation_agreement" -> 0.5,
        "orcid_agreement" -> 1.0,
        "year_gap" -> 2.0,
        "venue_agreement" -> 1.0,
        "same_source" -> 0.0
      )
    )
    assertEquals(
      Features.candidateId("researcher", "m1", "m2"),
      Features.candidateId("researcher", "m1", "m2")
    )
  }

  test("candidate IDs delegate to core CandidateId and keep the Phase 4 values") {
    val phase4 =
      "cand:hd:v1:" + StableHash.digest("match-candidate:v1", Seq("researcher", "m1", "m2"))
    assertEquals(Features.candidateId("researcher", "m1", "m2"), phase4)
    assertEquals(
      Features.candidateId("researcher", "m1", "m2"),
      CandidateId.derive("researcher", "m1", "m2")
    )
    assertEquals(Features.candidateId("researcher", "m2", "m1"), phase4)
  }

  test("mention researcher IDs: valid ORCID, else core singleton derivation") {
    val w = work("k/1")
    assertEquals(
      Mentions.researcherId(mention(w.workId, 0, "X", Some("0000-0002-1825-0097"))).value,
      "orcid:0000-0002-1825-0097"
    )
    val m = mention(w.workId, 1, "Y")
    assertEquals(Mentions.researcherId(m), ResearcherId.derive(m.mentionId))
  }
