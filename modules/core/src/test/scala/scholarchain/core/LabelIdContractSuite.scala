package scholarchain.core

import upickle.default.*

class LabelIdContractSuite extends munit.FunSuite:

  test("name-derived IDs follow the documented v1 derivation and are deterministic") {
    assertEquals(
      InstitutionId.fromName("MIT").value,
      "institution:sc:v1:" + StableHash.digest("institution:v1", Seq("mit"))
    )
    assertEquals(
      VenueId.fromName("Nature").value,
      "venue:sc:v1:" + StableHash.digest("venue:v1", Seq("nature"))
    )
    assertEquals(
      TopicId.fromName("Graph Theory").value,
      "topic:sc:v1:" + StableHash.digest("topic:v1", Seq("graph theory"))
    )
    assertEquals(VenueId.derive(None, "Nature"), VenueId.derive(None, "Nature"))
  }

  test("names are normalized before hashing") {
    assertEquals(
      InstitutionId.derive(None, "  Univ. of  OXFORD "),
      InstitutionId.derive(None, "univ of oxford")
    )
    assertEquals(VenueId.derive(None, "J. Graph-Theory"), VenueId.derive(None, "j graph theory"))
    assertEquals(
      TopicId.derive(None, "Machine Learning!"),
      TopicId.derive(None, "machine learning")
    )
    assertNotEquals(VenueId.derive(None, "Nature"), VenueId.derive(None, "Science"))
  }

  test("prefixes separate labels for the same name") {
    val ids = Set(
      InstitutionId.fromName("x").value,
      VenueId.fromName("x").value,
      TopicId.fromName("x").value
    )
    assertEquals(ids.size, 3)
    assert(InstitutionId.fromName("x").value.startsWith("institution:sc:v1:"))
    assert(VenueId.fromName("x").value.startsWith("venue:sc:v1:"))
    assert(TopicId.fromName("x").value.startsWith("topic:sc:v1:"))
    assert(InstitutionId.parse(VenueId.fromName("x").value).isLeft)
    assert(VenueId.parse(TopicId.fromName("x").value).isLeft)
    assert(TopicId.parse(InstitutionId.fromName("x").value).isLeft)
  }

  test("authoritative IDs are preferred when valid, name hash otherwise") {
    assertEquals(
      InstitutionId.derive(Some("https://ror.org/042nb2s44"), "MIT").value,
      "institution:ror:042nb2s44"
    )
    assertEquals(InstitutionId.derive(Some("042NB2S44"), "x").value, "institution:ror:042nb2s44")
    assertEquals(InstitutionId.derive(Some("not-a-ror"), "MIT"), InstitutionId.fromName("MIT"))
    assertEquals(VenueId.derive(Some("0028-0836"), "Nature").value, "venue:issn:0028-0836")
    assertEquals(VenueId.derive(Some("ISSN:2434-561x"), "y").value, "venue:issn:2434-561X")
    assertEquals(VenueId.derive(Some("0028-0837"), "Nature"), VenueId.fromName("Nature"))
    assertEquals(
      TopicId.derive(Some("openalex" -> "T10001"), "AI").value,
      "topic:openalex:T10001"
    )
    assertEquals(TopicId.derive(Some("sc" -> "T1"), "AI"), TopicId.fromName("AI"))
    assertEquals(TopicId.derive(Some("openalex" -> "a b"), "AI"), TopicId.fromName("AI"))
  }

  test("parse and JSON round-trip; malformed rejected") {
    val ids = Seq(
      write(InstitutionId.fromName("a")) -> read[InstitutionId](write(InstitutionId.fromName("a"))),
      write(VenueId.fromName("a")) -> read[VenueId](write(VenueId.fromName("a"))),
      write(TopicId.fromName("a")) -> read[TopicId](write(TopicId.fromName("a")))
    )
    ids.foreach((json, back) => assertEquals(write(back.toString), json))
    assert(InstitutionId.parse("institution:ror:142nb2s44").isLeft)
    assert(VenueId.parse("venue:issn:0028-0837").isLeft)
    assert(TopicId.parse("topic:sc:abc").isLeft)
    intercept[Exception](read[VenueId]("\"venue:bad\""))
  }
