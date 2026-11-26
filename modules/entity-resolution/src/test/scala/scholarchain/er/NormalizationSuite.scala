package scholarchain.er

import scholarchain.er.normalize.*

class NormalizationSuite extends munit.FunSuite:
  test("NFKC and diacritic folding") {
    assertEquals(Text.key("Ｍüller"), "muller")
    assertEquals(Text.key("ﬁnite Ångström"), "finite angstrom")
    assertEquals(Text.key("Łukasz Søren Straße"), "lukasz soren strasse")
    // NFC and NFD spellings agree
    assertEquals(Text.key("école"), Text.key("école"))
  }

  test("Indic combining marks are not folded away") {
    assertEquals(Text.key("हिन्दी"), scholarchain.core.StableHash.normalizeText("हिन्दी"))
  }

  test("punctuation and whitespace collapse") {
    assertEquals(
      Text.key("  Graph--Based\tMethods:\n a  Survey!! "),
      "graph based methods a survey"
    )
  }

  test("title markup: HTML, MathML, entities, LaTeX") {
    assertEquals(
      Text.titleKey("<i>Deep</i> learning &amp; <sub>2</sub>D graphs."),
      "deep learning 2 d graphs"
    )
    assertEquals(
      Text.titleKey("<mml:math><mml:mi>k</mml:mi></mml:math>-means for $\\mathcal{O}(n)$ data"),
      "k means for o n data"
    )
    assertEquals(Text.titleKey("Sch\\\"{o}dinger \\emph{equations}"), "schodinger equations")
    assertEquals(Text.titleKey("A&#8211;B &#x41;"), "a b a")
  }

  test("name order 'Last, First' and plain order agree") {
    assertEquals(Names.parse("Smith, John A."), PersonName(List("john", "a"), "smith"))
    assertEquals(Names.parse("John A. Smith"), PersonName(List("john", "a"), "smith"))
  }

  test("initials: dotted, hyphenated, and full given names agree") {
    assertEquals(Names.parse("J.-P. Sartre").initials, List('j', 'p'))
    assertEquals(Names.parse("Jean-Pierre Sartre").initials, List('j', 'p'))
    assertEquals(Names.parse("Sartre, J.P.").initials, List('j', 'p'))
  }

  test("dblp homonym suffix and particles") {
    assertEquals(Names.parse("Wei Wang 0001"), PersonName(List("wei"), "wang"))
    assertEquals(Names.parse("Ludwig van Beethoven"), PersonName(List("ludwig"), "van beethoven"))
    assertEquals(Names.coauthorKey("Beethoven, Ludwig van"), "van beethoven l")
  }

  test("er-normalize-v2: soft hyphen and ZWSP never split a name (core normalizeTextV3)") {
    assertEquals(Text.Version, "er-normalize-v2")
    assertEquals(Text.key("Hans M\u00FCl\u00ADler"), "hans muller")
    assertEquals(Text.key("Hans M\u00FCl\u200Bler"), "hans muller")
    assertEquals(Text.key("Hans M\u00FCl\u00ADler"), Text.key("Hans M\u00FCller"))
    assertEquals(Names.parse("M\u00FCl\u200Bler, Hans"), Names.parse("Hans M\u00FCller"))
    assertEquals(Names.parse("Hans M\u00FCl\u00ADler"), PersonName(List("hans"), "muller"))
  }

  test("feature version records the normalization that produced the features") {
    assertEquals(scholarchain.er.features.Features.Version, "er-features-v2")
    assertEquals(scholarchain.er.features.Features.NormalizeVersion, Text.Version)
  }
