package scholarchain.er.normalize

import java.text.Normalizer
import scholarchain.core.StableHash

/** Entity-resolution text normalization (version `er-normalize-v2`).
  *
  * Builds on the core matching normalization [[StableHash.normalizeTextV3]] (format characters such
  * as soft hyphen and ZWSP removed, NFKC, ROOT lower case, punctuation and whitespace collapsed to
  * single spaces) and adds, in this order:
  *
  *   1. Diacritic folding: NFKC, then NFD, then combining marks are removed only when they follow a
  *      Latin, Greek, or Cyrillic base letter (so Indic vowel signs survive, matching the core v2
  *      intent), then a fixed table of non-decomposable letters (`ø`, `ł`, `đ`, `ß`, `æ`, `œ`, `ı`,
  *      ...) is transliterated.
  *   2. Title markup removal ([[stripMarkup]]): HTML/MathML/XML tags, common HTML entities, LaTeX
  *      accent commands, other LaTeX commands, braces, and `$`.
  */
object Text:
  /** v1 used core `normalizeTextV2`; v2 (Phase 11 repair 09) pins core `normalizeTextV3`, so a
    * format character (`\p{Cf}`) no longer splits a token. Keys differ from v1 only for text that
    * contains such a character.
    */
  val Version: String = "er-normalize-v2"

  private val Special: Map[Char, String] = Map(
    'ø' -> "o",
    'Ø' -> "O",
    'ł' -> "l",
    'Ł' -> "L",
    'đ' -> "d",
    'Đ' -> "D",
    'ð' -> "d",
    'Ð' -> "D",
    'þ' -> "th",
    'Þ' -> "Th",
    'ß' -> "ss",
    'æ' -> "ae",
    'Æ' -> "AE",
    'œ' -> "oe",
    'Œ' -> "OE",
    'ı' -> "i"
  )

  private val FoldScripts: Set[Character.UnicodeScript] = Set(
    Character.UnicodeScript.LATIN,
    Character.UnicodeScript.GREEK,
    Character.UnicodeScript.CYRILLIC
  )

  /** Diacritic folding (step 1 above). Deterministic and locale-independent. */
  def foldDiacritics(s: String): String =
    val nfd =
      Normalizer.normalize(Normalizer.normalize(s, Normalizer.Form.NFKC), Normalizer.Form.NFD)
    val out = new StringBuilder
    var lastBaseFoldable = false
    var i = 0
    while i < nfd.length do
      val cp = nfd.codePointAt(i)
      val tpe = Character.getType(cp)
      val isMark = tpe == Character.NON_SPACING_MARK || tpe == Character.COMBINING_SPACING_MARK ||
        tpe == Character.ENCLOSING_MARK
      if isMark then { if !lastBaseFoldable then out.appendAll(Character.toChars(cp)) }
      else
        lastBaseFoldable = FoldScripts.contains(Character.UnicodeScript.of(cp))
        val chars = Character.toChars(cp)
        if chars.length == 1 then out.append(Special.getOrElse(chars(0), chars(0).toString))
        else out.appendAll(chars)
      i += Character.charCount(cp)
    Normalizer.normalize(out.toString, Normalizer.Form.NFC)

  /** Matching key: diacritic folding, then core [[StableHash.normalizeTextV3]] (pinned, not the
    * moving `normalizeText` alias, so a core alias change cannot silently change
    * `er-normalize-v2`).
    */
  def key(s: String): String = StableHash.normalizeTextV3(foldDiacritics(s))

  def tokens(s: String): List[String] =
    val k = key(s)
    if k.isEmpty then Nil else k.split(' ').toList

  private val Tag = "<[^<>]*>".r
  private val NumericEntity = "&#(x?)([0-9a-fA-F]+);".r
  private val NamedEntities: Map[String, String] = Map(
    "&amp;" -> "&",
    "&lt;" -> "<",
    "&gt;" -> ">",
    "&quot;" -> "\"",
    "&apos;" -> "'",
    "&nbsp;" -> " "
  )
  private val LatexAccent = "\\\\[`'^\"~=.uvHc]\\{?([A-Za-z])\\}?".r
  private val LatexCommand = "\\\\[A-Za-z]+\\*?".r

  /** Removes title markup (HTML/MathML tags, entities, LaTeX). Tags become spaces. */
  def stripMarkup(s: String): String =
    val noTags = Tag.replaceAllIn(s, " ")
    val named = NamedEntities.foldLeft(noTags) { case (acc, (k, v)) => acc.replace(k, v) }
    val numeric = NumericEntity.replaceAllIn(
      named,
      m =>
        val radix = if m.group(1).nonEmpty then 16 else 10
        scala.util
          .Try(Integer.parseInt(m.group(2), radix))
          .toOption
          .filter(Character.isValidCodePoint)
          .map(cp => scala.util.matching.Regex.quoteReplacement(new String(Character.toChars(cp))))
          .getOrElse(" ")
    )
    val accents = LatexAccent.replaceAllIn(numeric, "$1")
    LatexCommand.replaceAllIn(accents, " ").replaceAll("[{}$]", " ")

  /** Title matching key: markup removal, then [[key]]. */
  def titleKey(title: String): String = key(stripMarkup(title))
