package scholarchain.core

import java.io.ByteArrayOutputStream
import java.nio.charset.StandardCharsets
import java.security.MessageDigest
import java.text.Normalizer
import java.util.Locale

/** Deterministic hashing for stable identifiers.
  *
  * Framing (unambiguous, version 1): the input is the sequence `domain +: parts`. It is encoded as
  * the decimal element count, `:`, then for every element its UTF-8 byte length in decimal, `:`,
  * and its UTF-8 bytes. Example: `Seq("ab", "c")` with domain `d` encodes as `3:1:d2:ab1:c`. No
  * separator can be forged by field content because every element is length-prefixed.
  *
  * The digest is SHA-256 over the framed bytes, rendered as lowercase hex and truncated to the
  * first [[TruncatedHexLength]] (32) hex characters, that is 128 bits.
  */
object StableHash:
  val TruncatedHexLength: Int = 32

  def sha256Hex(text: String): String = hex(sha256(text.getBytes(StandardCharsets.UTF_8)))

  def frame(domain: String, parts: Seq[String]): Array[Byte] =
    val out = new ByteArrayOutputStream()
    val all = domain +: parts
    out.writeBytes(s"${all.size}:".getBytes(StandardCharsets.UTF_8))
    all.foreach { p =>
      val bytes = p.getBytes(StandardCharsets.UTF_8)
      out.writeBytes(s"${bytes.length}:".getBytes(StandardCharsets.UTF_8))
      out.writeBytes(bytes)
    }
    out.toByteArray

  /** Truncated (128-bit) SHA-256 hex digest of the framed `domain +: parts`. */
  def digest(domain: String, parts: Seq[String]): String =
    hex(sha256(frame(domain, parts))).take(TruncatedHexLength)

  /** Current text normalization (version 2) for matching and blocking keys.
    *
    * Steps: Unicode NFKC; lower case (ROOT locale); remove U+0307 COMBINING DOT ABOVE directly
    * after `i` (the redundant dot that ROOT lowercasing of Turkish `İ` produces, since `i` is
    * soft-dotted); NFC; then the output is the maximal tokens `[\p{L}\p{N}][\p{L}\p{N}\p{M}]*`
    * joined by single spaces. Combining marks (`\p{M}`: Mn, Mc, Me) stay inside the token of the
    * letter or digit they follow; marks with no base letter or digit act as separators.
    *
    * NFC and NFD spellings of the same text produce the same output. On ASCII and precomposable
    * Latin input the output equals [[normalizeTextV1]].
    *
    * Migration note (v1 -> v2): v1 replaced every combining mark that survives NFKC with a space,
    * which split Devanagari, other Indic scripts, and `İ` into extra tokens. v2 is a new version;
    * stable identifier scheme v1 (`WorkId.derive`) keeps [[normalizeTextV1]], so no existing
    * identifier changes. Keys built with `normalizeText` (for example hadoop blocking keys) change
    * only for text that contains a combining mark after NFKC.
    */
  def normalizeText(text: String): String = normalizeTextV2(text)

  /** Version 2 normalization; see [[normalizeText]]. */
  def normalizeTextV2(text: String): String =
    val lowered = Normalizer
      .normalize(text, Normalizer.Form.NFKC)
      .toLowerCase(Locale.ROOT)
      .replace("i\u0307", "i")
    TokenV2.findAllIn(Normalizer.normalize(lowered, Normalizer.Form.NFC)).mkString(" ")

  private val TokenV2 = "[\\p{L}\\p{N}][\\p{L}\\p{N}\\p{M}]*".r

  /** Frozen version 1 normalization, the text input of stable identifier scheme v1 (`WorkId`):
    * Unicode NFKC, lower case (ROOT locale), every run of non-letter/non-digit characters
    * (including combining marks) replaced by one space, trimmed. Never change this function; it is
    * part of the v1 identifier derivation. New uses take [[normalizeText]].
    */
  def normalizeTextV1(text: String): String =
    Normalizer
      .normalize(text, Normalizer.Form.NFKC)
      .toLowerCase(Locale.ROOT)
      .replaceAll("[^\\p{L}\\p{N}]+", " ")
      .trim

  private def sha256(bytes: Array[Byte]): Array[Byte] =
    MessageDigest.getInstance("SHA-256").digest(bytes)

  private def hex(bytes: Array[Byte]): String = bytes.map(b => f"${b & 0xff}%02x").mkString
