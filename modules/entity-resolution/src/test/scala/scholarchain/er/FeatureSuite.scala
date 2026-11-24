package scholarchain.er

import scholarchain.er.features.Features
import scholarchain.er.features.Features.*
import scholarchain.er.TestFixtures.*

class FeatureSuite extends munit.FunSuite:
  private def r(name: String) = researcher(name, name)
  private def near(a: Option[Double], b: Double)(implicit loc: munit.Location) =
    assert(a.exists(x => math.abs(x - b) < 1e-6), s"$a != $b")

  test("researcher_name_similarity") {
    near(researcherNameSimilarity(ctx(r("John Smith")), ctx(r("Smith, John"))), 1.0)
    near(researcherNameSimilarity(ctx(r("J. Smith")), ctx(r("John Smith"))), 1.0)
    near(researcherNameSimilarity(ctx(r("Smith")), ctx(r("John Smith"))), 0.85)
    assert(researcherNameSimilarity(ctx(r("Alice Brown")), ctx(r("Bob Green"))).exists(_ < 0.6))
    assertEquals(researcherNameSimilarity(ctx(r("")), ctx(r("John Smith"))), None)
  }

  test("initials_compatibility") {
    near(initialsCompatibility(ctx(r("John Smith")), ctx(r("John Smith"))), 1.0)
    near(initialsCompatibility(ctx(r("J. A. Smith")), ctx(r("John Smith"))), 0.75)
    near(initialsCompatibility(ctx(r("John Smith")), ctx(r("Jane Smith"))), 0.0)
    near(initialsCompatibility(ctx(r("A. Smith")), ctx(r("B. Smith"))), 0.0)
    assertEquals(initialsCompatibility(ctx(r("Smith")), ctx(r("John Smith"))), None)
  }

  test("author_order") {
    val a = researcher("a", "x", position = Some(0), teamSize = Some(3))
    val b = researcher("b", "x", position = Some(2), teamSize = Some(3))
    val c = researcher("c", "x", position = Some(0), teamSize = Some(1))
    near(authorOrder(ctx(a), ctx(b)), 0.0)
    near(authorOrder(ctx(a), ctx(c)), 1.0)
    assertEquals(authorOrder(ctx(a), ctx(researcher("d", "x"))), None)
  }

  test("coauthor_overlap") {
    val a = researcher("a", "x", coauthors = List("Smith, John", "Mary Jones"))
    val b = researcher("b", "x", coauthors = List("J. Smith", "Paul Kim"))
    near(nameListOverlap(ctx(a), ctx(b)), 1.0 / 3)
    assertEquals(nameListOverlap(ctx(a), ctx(researcher("c", "x"))), None)
  }

  test("affiliation_compatibility") {
    val a = researcher("a", "x", affiliation = Some("University of Toronto"))
    val b = researcher("b", "x", affiliation = Some("Dept. of CS, Toronto University"))
    near(affiliationCompatibility(ctx(a), ctx(b)), 0.5)
    assertEquals(affiliationCompatibility(ctx(a), ctx(researcher("c", "x"))), None)
  }

  test("external_id_agreement") {
    val a = researcher(
      "a",
      "x",
      ids = Map("orcid" -> "https://orcid.org/0000-0002-1825-0097", "openalex" -> "A1")
    )
    val b = researcher("b", "x", ids = Map("orcid" -> "0000000218250097", "openalex" -> "A2"))
    near(externalIdAgreement(ctx(a), ctx(b)), 0.5)
    assertEquals(externalIdAgreement(ctx(a), ctx(researcher("c", "x"))), None)
  }

  test("title_similarity") {
    val a = work("w1", "<i>Graph</i> Neural Networks.")
    val b = work("w2", "graph neural networks")
    near(titleSimilarity(ctx(a), ctx(b)), 1.0)
    assert(titleSimilarity(ctx(a), ctx(work("w3", "Protein folding"))).exists(_ < 0.3))
    assertEquals(titleSimilarity(ctx(a), ctx(work("w4", "  "))), None)
  }

  test("year_distance") {
    near(
      yearDistance(ctx(work("a", "t", year = Some(2020))), ctx(work("b", "t", year = Some(2021)))),
      2.0 / 3
    )
    near(
      yearDistance(ctx(work("a", "t", year = Some(2020))), ctx(work("b", "t", year = Some(2030)))),
      0.0
    )
    assertEquals(yearDistance(ctx(work("a", "t", year = Some(2020))), ctx(work("b", "t"))), None)
  }

  test("venue_compatibility") {
    val a = work("a", "t", venue = Some("Very Large Data Bases"))
    near(venueCompatibility(ctx(a), ctx(work("b", "t", venue = Some("VLDB")))), 1.0)
    near(
      venueCompatibility(ctx(a), ctx(work("c", "t", venue = Some("Very Large Data Bases")))),
      1.0
    )
    near(
      venueCompatibility(ctx(a), ctx(work("d", "t", venue = Some("Data Bases Journal")))),
      2.0 / 5
    )
    assertEquals(venueCompatibility(ctx(a), ctx(work("e", "t"))), None)
  }

  test("citation_neighborhood_overlap is optional") {
    val a =
      work("a", "t", refs = Some(List("https://doi.org/10.1000/a", "https://openalex.org/W1")))
    val b = work("b", "t", refs = Some(List("10.1000/A", "W2")))
    near(citationNeighborhoodOverlap(ctx(a), ctx(b)), 1.0 / 3)
    assertEquals(citationNeighborhoodOverlap(ctx(a), ctx(work("c", "t"))), None)
  }

  test("source_reliability uses the lower policy reliability") {
    near(
      sourceReliability(ctx(work("a", "t", ds = "crossref")), ctx(work("b", "t", ds = "dblp"))),
      0.9
    )
    near(sourceReliability(ctx(work("a", "t", ds = "unknown")), ctx(work("b", "t"))), 0.5)
  }

  test("compute keeps registry order and marks missing explicitly; values in [0,1]") {
    val vs = Features.compute("work", ctx(work("a", "Title one")), ctx(work("b", "Title two")))
    assertEquals(vs.map(_.name), Features.WorkFeatures.map(_.name))
    assert(vs.flatMap(_.value).forall(v => v >= 0 && v <= 1))
    assertEquals(
      Features.missing(vs).toSet,
      Set(
        "year_distance",
        "venue_compatibility",
        "author_overlap",
        "external_id_agreement",
        "citation_neighborhood_overlap"
      )
    )
  }

  test("jaro-winkler reference value") {
    assertEqualsDouble(jaroWinkler("martha", "marhta"), 0.961111, 1e-5)
    assertEqualsDouble(jaroWinkler("", "x"), 0.0, 0.0)
  }
