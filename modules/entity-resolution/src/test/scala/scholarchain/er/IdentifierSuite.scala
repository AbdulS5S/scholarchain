package scholarchain.er

import scholarchain.er.normalize.Identifiers.*

class IdentifierSuite extends munit.FunSuite:
  test("DOI prefixes and case normalize to one value") {
    val expected = Right("10.1000/xyz.123")
    List(
      "10.1000/XYZ.123",
      "https://doi.org/10.1000/xyz.123",
      "http://dx.doi.org/10.1000/xyz.123",
      "doi:10.1000/xyz.123",
      "DOI: 10.1000/xyz.123",
      " https://doi.org/10.1000%2Fxyz.123 "
    ).foreach(v => assertEquals(doi(v), expected, v))
    assertEquals(doi("11.1000/x"), Left("invalid-doi"))
    assertEquals(doi("10.1000/"), Left("invalid-doi"))
  }

  test("arXiv new and old style, prefixes, versions") {
    assertEquals(arxiv("arXiv:2101.00001v3"), Right("2101.00001"))
    assertEquals(arxiv("https://arxiv.org/abs/2101.00001"), Right("2101.00001"))
    assertEquals(arxiv("https://arxiv.org/pdf/2101.00001v2.pdf"), Right("2101.00001"))
    assertEquals(arxiv("hep-th/9901001v1"), Right("hep-th/9901001"))
    assertEquals(arxiv("math.GT/0309136"), Right("math.gt/0309136"))
    assertEquals(arxiv("not-an-id"), Left("invalid-arxiv"))
  }

  test("ORCID forms and checksum") {
    val ok = Right("0000-0002-1825-0097")
    List(
      "0000-0002-1825-0097",
      "https://orcid.org/0000-0002-1825-0097",
      "0000000218250097",
      "orcid:0000-0002-1825-0097"
    )
      .foreach(v => assertEquals(orcid(v), ok, v))
    assertEquals(orcid("0000-0002-1694-233x"), Right("0000-0002-1694-233X"))
    assertEquals(orcid("0000-0002-1825-0098"), Left("orcid-checksum-invalid"))
    assertEquals(orcid("0000-0002-1825"), Left("invalid-orcid"))
  }

  test("OpenAlex IDs") {
    assertEquals(openAlex("https://openalex.org/W0000000001"), Right("W0000000001"))
    assertEquals(openAlex("https://api.openalex.org/works/w123"), Right("W123"))
    assertEquals(openAlex("openalex:A42"), Right("A42"))
    assertEquals(openAlex("X12"), Left("invalid-openalex"))
  }

  test("Semantic Scholar IDs") {
    val sha = "649def34f8be52c8b66281af98ae884c09aef38b"
    assertEquals(
      s2(s"https://www.semanticscholar.org/paper/Some-Title/${sha.toUpperCase}"),
      Right(sha)
    )
    assertEquals(s2("CorpusId:12345"), Right("corpusid:12345"))
    assertEquals(s2("https://api.semanticscholar.org/CorpusID:12345"), Right("corpusid:12345"))
    assertEquals(s2("1741101"), Right("1741101"))
    assertEquals(s2("zzz"), Left("invalid-s2"))
  }

  test("repository URLs") {
    val ok = Right("github.com/owner/repo")
    List(
      "https://github.com/Owner/Repo",
      "http://www.github.com/owner/repo.git",
      "https://github.com/owner/repo/tree/main?tab=x#readme",
      "https://github.com/owner/repo/"
    ).foreach(v => assertEquals(repoUrl(v), ok, v))
    assertEquals(repoUrl("https://example.org/code/proj/"), Right("example.org/code/proj"))
    assertEquals(repoUrl("ftp://github.com/a/b"), Left("invalid-repo-url"))
    assertEquals(repoUrl("https://github.com/owner"), Left("invalid-repo-url"))
  }
