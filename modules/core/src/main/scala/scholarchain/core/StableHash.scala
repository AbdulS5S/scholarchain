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

  /** Normalization for free text used in identity hashes: Unicode NFKC, lower case (ROOT locale),
    * every run of non-letter/non-digit characters replaced by one space, trimmed.
    */
  def normalizeText(text: String): String =
    Normalizer
      .normalize(text, Normalizer.Form.NFKC)
      .toLowerCase(Locale.ROOT)
      .replaceAll("[^\\p{L}\\p{N}]+", " ")
      .trim

  private def sha256(bytes: Array[Byte]): Array[Byte] =
    MessageDigest.getInstance("SHA-256").digest(bytes)

  private def hex(bytes: Array[Byte]): String = bytes.map(b => f"${b & 0xff}%02x").mkString
