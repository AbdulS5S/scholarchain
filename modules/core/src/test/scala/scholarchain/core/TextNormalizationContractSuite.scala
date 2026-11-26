package scholarchain.core

import java.text.Normalizer

/** Contract for [[StableHash.normalizeText]] (text normalization v3), the frozen v2, and the frozen
  * [[StableHash.normalizeTextV1]] used by `WorkId` scheme v1.
  */
class TextNormalizationContractSuite extends munit.FunSuite:

  private def nfc(s: String) = Normalizer.normalize(s, Normalizer.Form.NFC)
  private def nfd(s: String) = Normalizer.normalize(s, Normalizer.Form.NFD)
  private def tokens(s: String) = StableHash.normalizeText(s).split(' ').filter(_.nonEmpty).toList

  test("Devanagari spacing and nonspacing marks stay inside their tokens") {
    // U+093F, U+093E are Mc (spacing); U+094D virama is Mn (nonspacing).
    assertEquals(tokens("अमित शर्मा"), List("अमित", "शर्मा"))
    assertEquals(StableHash.normalizeText("अमित शर्मा"), "अमित शर्मा")
  }

  test("Turkish dotted capital I lowercases to plain i without splitting the token") {
    assertEquals(StableHash.normalizeText("İlker Yılmaz"), "ilker yılmaz")
    assertEquals(tokens("İlker Yılmaz").size, 2)
    assertEquals(StableHash.normalizeText(nfd("İlker")), "ilker")
    assertEquals(StableHash.normalizeText("İlker"), "ilker")
  }

  test("NFC and NFD inputs normalize identically, across scripts") {
    for s <- List(
        "Jörg Müller",
        "Nguyễn Văn An",
        "François Côté",
        "İlker Yılmaz",
        "अमित शर्मा",
        "Νίκος Παπάς",
        "한국어 연구"
      )
    do assertEquals(StableHash.normalizeText(nfc(s)), StableHash.normalizeText(nfd(s)), s)
  }

  test("accented Latin, fullwidth, emoji, and punctuation keep the v1 behavior") {
    assertEquals(StableHash.normalizeText(nfd("Jörg Müller")), "jörg müller")
    assertEquals(StableHash.normalizeText("Ｗｅｉ Ｗａｎｇ"), "wei wang")
    assertEquals(StableHash.normalizeText("Wei 😀 Wang 🎉"), "wei wang")
    assertEquals(StableHash.normalizeText("Wei　Wang"), "wei wang")
    assertEquals(
      StableHash.normalizeText("  a fictional STUDY, of graphs! "),
      "a fictional study of graphs"
    )
    assertEquals(StableHash.normalizeText("😀🎉"), "")
  }

  test("orphan combining marks (no base letter or digit) act as separators") {
    assertEquals(StableHash.normalizeText("ab ́ cd"), "ab cd")
    assertEquals(StableHash.normalizeText("́"), "")
  }

  test("v2 agrees with frozen v1 on ASCII and precomposable Latin input") {
    for s <- List(
        "A Fictional Study of Graphs",
        "Journal of Imaginary Results",
        "  a fictional STUDY, of graphs! ",
        "Jörg Müller",
        nfd("François Côté"),
        "Nguyễn Văn An",
        "Ｗｅｉ Ｗａｎｇ"
      )
    do assertEquals(StableHash.normalizeText(s), StableHash.normalizeTextV1(s), s)
  }

  test("normalizeTextV1 is frozen (WorkId v1 input), including its lossy mark handling") {
    assertEquals(StableHash.normalizeTextV1("अमित शर्मा"), "अम त शर म")
    assertEquals(StableHash.normalizeTextV1("İlker Yılmaz"), "i lker yılmaz")
  }

  test("WorkId v1 derivation is unchanged for non-Latin titles (uses normalizeTextV1)") {
    val v1Equivalent = WorkId.derive("अम त शर म", Some(2020), None)
    assertEquals(WorkId.derive("अमित शर्मा", Some(2020), None), v1Equivalent)
    assertEquals(
      WorkId.derive("İlker", None, Some("Yılmaz")),
      WorkId.derive("i lker", None, Some("Yılmaz"))
    )
  }

  test("v3: format characters never split a token (soft hyphen, ZWSP, ZWNJ, ZWJ, WJ, BOM)") {
    for cp <- List(0x00ad, 0x200b, 0x200c, 0x200d, 0x2060, 0xfeff, 0x200e, 0x200f) do
      val spoiled = s"Hans M\u00fcl${cp.toChar}ler"
      assertEquals(StableHash.normalizeTextV3(spoiled), "hans m\u00fcller", f"U+$cp%04X")
      assertEquals(StableHash.normalizeText(spoiled), "hans m\u00fcller", f"U+$cp%04X")
    assertEquals(StableHash.normalizeTextV3("\u00ad\ufeff"), "")
    assertEquals(StableHash.normalizeTextV3("\u0130\u200dlker"), "ilker")
  }

  test("normalizeText is the v3 alias") {
    for s <- List("Hans Mül\u00adler", "Wei\u200bWang", "İlker Yılmaz", "अमित शर्मा", "a, b!")
    do assertEquals(StableHash.normalizeText(s), StableHash.normalizeTextV3(s), s)
  }

  test("v2 is frozen: format characters still act as separators") {
    assertEquals(StableHash.normalizeTextV2("Hans M\u00fcl\u00adler"), "hans m\u00fcl ler")
    assertEquals(StableHash.normalizeTextV2("Wei\u200bWang"), "wei wang")
    assertEquals(StableHash.normalizeTextV2("İlker Yılmaz"), "ilker yılmaz")
    assertEquals(StableHash.normalizeTextV2("अमित शर्मा"), "अमित शर्मा")
  }

  test("v3 equals v2 on text without format characters") {
    for s <- List(
        "A Fictional Study of Graphs",
        "Jörg Müller",
        nfd("Nguyễn Văn An"),
        "İlker Yılmaz",
        "अमित शर्मा",
        "Ｗｅｉ Ｗａｎｇ",
        "Wei 😀 Wang 🎉",
        "ab \u0301 cd"
      )
    do assertEquals(StableHash.normalizeTextV3(s), StableHash.normalizeTextV2(s), s)
  }

  test("identifier derivations keep their pinned versions under the v3 alias") {
    val soft = "Fictional\u00adInstitute"
    assertEquals(
      InstitutionId.fromName(soft).value,
      "institution:sc:v1:" + StableHash.digest("institution:v1", Seq("fictional institute"))
    )
    assertEquals(VenueId.fromName(soft).value, VenueId.fromName("Fictional Institute").value)
    assertEquals(TopicId.fromName(soft).value, TopicId.fromName("Fictional Institute").value)
    assertEquals(WorkId.derive(soft, None, None), WorkId.derive("fictional institute", None, None))
  }
