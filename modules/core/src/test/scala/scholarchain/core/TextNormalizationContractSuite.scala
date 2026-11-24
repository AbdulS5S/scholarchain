package scholarchain.core

import java.text.Normalizer

/** Contract for [[StableHash.normalizeText]] (text normalization v2) and the frozen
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
    assertEquals(StableHash.normalizeText("Wei​Wang"), "wei wang")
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
