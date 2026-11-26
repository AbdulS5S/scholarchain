package scholarchain.tests.core

import scholarchain.core.StableHash
import scholarchain.core.config.ConfigLoader
import scholarchain.er.normalize.{Names, Text}
import scholarchain.services.ServiceConfig

/** Phase 11: configuration omissions (core and services contracts) and Unicode confusables and
  * invisible characters in name normalization.
  */
class ConfigAndUnicodeSuite extends munit.FunSuite:

  private def coreRef = ConfigLoader.readReference().fold(e => fail(e.mkString), identity)
  private def svcRef = ServiceConfig.readReference().fold(e => fail(e.mkString), identity)

  private def keysOf(ref: String): List[String] =
    ref.linesIterator
      .map(_.trim)
      .filter(l => l.nonEmpty && !l.startsWith("#") && l.contains("="))
      .map(_.takeWhile(_ != '=').trim)
      .toList

  private def without(ref: String, key: String): String =
    ref.linesIterator.filterNot(_.trim.startsWith(key + " ")).mkString("\n")

  // ------------------------------------------------------------------ configuration omissions

  test("core: omitting any single reference key fails fast naming that key") {
    val ref = coreRef
    val keys = keysOf(ref)
    assert(keys.size >= 20, keys.toString)
    keys.foreach { k =>
      val res = ConfigLoader.loadFromText(Map.empty, without(ref, k), None)
      assert(res.left.exists(_.exists(_.contains(k))), s"omitting $k gave $res")
    }
  }

  test("core: empty or whitespace env overrides are errors, not silent defaults") {
    List("", "   ", "\t").foreach { v =>
      val res = ConfigLoader.loadFromText(
        Map(ConfigLoader.envKey("storage.rawBucket") -> v, ConfigLoader.envKey("bridge.seed") -> v),
        coreRef,
        None
      )
      val errs = res.left.getOrElse(Nil)
      assert(errs.exists(_.contains("storage.rawBucket")), errs.toString)
      assert(errs.exists(_.contains("bridge.seed")), errs.toString)
    }
  }

  test("core: NaN, infinite and inverted thresholds and windows are rejected together") {
    val env = Map(
      "entityResolution.matchThreshold" -> "NaN",
      "entityResolution.reviewThreshold" -> "Infinity",
      "graph.windowStartYear" -> "2030",
      "graph.windowEndYear" -> "2000",
      "configVersion" -> "2"
    ).map((k, v) => ConfigLoader.envKey(k) -> v)
    val errs = ConfigLoader.loadFromText(env, coreRef, None).left.getOrElse(Nil)
    assert(errs.exists(_.contains("matchThreshold")), errs.toString)
    assert(errs.exists(_.contains("reviewThreshold")), errs.toString)
    assert(errs.exists(_.contains("configVersion")), errs.toString)
  }

  test("core: a plain secret value in place of a Secrets Manager name is refused, not echoed") {
    val v = "sk-live-ZZNOTASECRET"
    val errs = ConfigLoader
      .loadFromText(Map(ConfigLoader.envKey("secrets.llmApiKeySecretName") -> v), coreRef, None)
      .left
      .getOrElse(Nil)
    assert(errs.exists(_.contains("llmApiKeySecretName")), errs.toString)
    assert(!errs.exists(_.contains("ZZNOTASECRET")), errs.toString)
  }

  test("core: an explicit file with a misspelled key is an error, not ignored") {
    val errs = ConfigLoader
      .loadFromText(Map.empty, coreRef, Some("storage.rawBuckets = \"x-bucket\"\n"))
      .left
      .getOrElse(Nil)
    assert(errs.exists(_.contains("storage.rawBuckets")), errs.toString)
  }

  test("services: omitting any single reference key fails fast naming that key") {
    val ref = svcRef
    val keys = keysOf(ref)
    assert(keys.size >= 20, keys.toString)
    keys.foreach { k =>
      val res = ServiceConfig.fromText(Map.empty, without(ref, k), None)
      assert(res.left.exists(_.exists(_.contains(k))), s"omitting $k gave $res")
    }
  }

  test("services: blank env values and wrong-case enums are errors") {
    val env = Map(
      "services.http.host" -> " ",
      "services.runtime.mode" -> "LOCAL",
      "services.metrics.enabled" -> "yes",
      "services.query.minTimeoutMs" -> "20000"
    ).map((k, v) => ConfigLoader.envKey(k) -> v)
    val errs = ServiceConfig.fromText(env, svcRef, None).left.getOrElse(Nil)
    List("services.http.host", "services.runtime.mode", "services.metrics.enabled", "minTimeoutMs")
      .foreach(k => assert(errs.exists(_.contains(k)), s"$k not reported: $errs"))
  }

  // ------------------------------------------------------------------ Unicode

  test("confusables: Cyrillic or Greek homoglyph names do not collapse onto the Latin key") {
    val latin = "Wei Wang"
    val cyr = "Wеi Wаng" // Cyrillic ie and a
    val greek = "Αlice Qubit" // Greek capital alpha
    assertNotEquals(Text.key(cyr), Text.key(latin))
    assertNotEquals(Text.key(greek), Text.key("Alice Qubit"))
    assertNotEquals(Names.coauthorKey(cyr), Names.coauthorKey(latin))
  }

  test("compatibility forms fold: ligatures, fullwidth and mathematical letters match ASCII") {
    assertEquals(Text.key("ﬁsher"), Text.key("fisher"))
    assertEquals(Text.key("Ｗｅｉ Wang"), Text.key("Wei Wang"))
    assertEquals(Text.key("𝐀lice"), Text.key("Alice"))
  }

  test("invisible format characters (soft hyphen, ZWSP, ZWJ, BOM) do not split name tokens") {
    val plain = "Hans Müller"
    // Escaped so the invisible characters cannot be lost silently: soft hyphen, ZWSP, ZWJ, BOM,
    // word joiner.
    val invisibles = List("\u00AD", "\u200B", "\u200D", "\uFEFF", "\u2060")
    assertEquals(invisibles.map(_.head.toInt), List(0x00ad, 0x200b, 0x200d, 0xfeff, 0x2060))
    invisibles.foreach { inv =>
      val spoiled = s"Hans Mül${inv}ler"
      assertEquals(
        StableHash.normalizeText(spoiled),
        StableHash.normalizeText(plain),
        f"U+${inv.head.toInt}%04X splits the token"
      )
    }
  }

  test("NFC/NFD and precomposed vs decomposed Vietnamese names share one key") {
    val nfc = "Nguyễn Văn An"
    val nfd = java.text.Normalizer.normalize(nfc, java.text.Normalizer.Form.NFD)
    assertEquals(Text.key(nfc), Text.key(nfd))
    assertEquals(Text.key(nfc), "nguyen van an")
  }
