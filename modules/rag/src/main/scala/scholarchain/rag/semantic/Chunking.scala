package scholarchain.rag.semantic

import scholarchain.core.*
import scholarchain.storage.*

/** Whether a text may be stored and embedded. Only `Permitted` text is ever chunked. */
enum TextPermission:
  case Permitted(licenseId: String)
  case NotPermitted(reason: String)
  case Unknown

/** An abstract or longer text attached to a work, with its license decision. */
final case class LongText(
    work: WorkRecord,
    text: String,
    permission: TextPermission,
    topics: List[Topic]
)

/** Deterministic whitespace-token windows. Tokenization (`chunk-policy.v3`): format characters
  * (`\p{Cf}`, for example U+200B and U+2060) are removed, every Unicode space separator (`\p{Z}`,
  * for example U+00A0 and U+3000) and every control character (`\p{Cc}`: C0, DEL and C1, for
  * example U+0085) is a token boundary, so a text of only such characters has no tokens and is
  * rejected as `EMPTY_TEXT`. (`chunk-policy.v2` used Java's ASCII-only `\p{Cntrl}`, so C1 controls
  * stayed inside tokens; `chunk-policy.v1` split only on ASCII space after control-character
  * flattening.) A token longer than `maxTokenChars` is hard-split into pieces of `maxTokenChars`
  * chars first. Window `i` covers tokens `[i * step, i * step + maxTokens)` with
  * `step = maxTokens - overlapTokens`; the last window ends at the last token.
  *
  * Version bump rule: any change to the parameters, tokenization, header text, or window rule is a
  * new `version`; the version is part of every chunk key.
  */
final case class ChunkPolicy(
    version: String = "chunk-policy.v3",
    maxTokens: Int = 200,
    overlapTokens: Int = 40,
    maxTokenChars: Int = 64,
    maxChunksPerText: Int = 50
):
  require(maxTokens >= 2, "maxTokens >= 2")
  require(overlapTokens >= 0 && overlapTokens < maxTokens, "0 <= overlapTokens < maxTokens")
  require(maxTokenChars >= 1 && maxChunksPerText >= 1)
  val step: Int = maxTokens - overlapTokens

final case class ChunkResult(documents: List[SemanticDocument], rejected: List[RejectedRecord])

object Chunking:
  val DocType: String = "paper_abstract_chunk"

  /** Rejection reason codes. */
  val NotPermittedCode: String = "TEXT_NOT_PERMITTED"
  val LicenseUnknownCode: String = "LICENSE_UNKNOWN"
  val EmptyTextCode: String = "EMPTY_TEXT"
  val TooManyChunksCode: String = "TOO_MANY_CHUNKS"
  val InvalidInputCode: String = "INVALID_INPUT"

  def tokens(text: String, policy: ChunkPolicy): Vector[String] =
    text
      .replaceAll("\\p{Cf}+", "")
      .split("[\\p{Z}\\p{Cc}]+")
      .toVector
      .filter(_.nonEmpty)
      .flatMap(t => if t.length <= policy.maxTokenChars then Vector(t) else splitLong(t, policy))

  /** Splits on code points so surrogate pairs stay whole. */
  private def splitLong(t: String, policy: ChunkPolicy): Vector[String] =
    t.codePoints.toArray.toVector
      .grouped(policy.maxTokenChars)
      .map(cps => new String(cps.toArray, 0, cps.size))
      .toVector

  /** Token windows as (start, end) half-open ranges. */
  def windows(n: Int, policy: ChunkPolicy): List[(Int, Int)] =
    if n == 0 then Nil
    else
      Iterator
        .iterate(0)(_ + policy.step)
        .map(s => (s, math.min(n, s + policy.maxTokens)))
        .takeWhile((s, _) => s == 0 || s + policy.overlapTokens < n)
        .toList

  /** Chunks one text, or rejects it with a reason code (never embedded when not permitted). */
  def chunk(
      t: LongText,
      ctx: RenderContext,
      policy: ChunkPolicy = ChunkPolicy()
  ): Either[RejectedRecord, List[SemanticDocument]] =
    val w = t.work
    def rej(code: String, detail: String) = Left(RejectedRecord(w.workId.value, code, detail))
    t.permission match
      case TextPermission.NotPermitted(reason) => rej(NotPermittedCode, Fmt.clean(reason).take(120))
      case TextPermission.Unknown => rej(LicenseUnknownCode, "no license decision recorded")
      case TextPermission.Permitted(license) =>
        val toks = tokens(t.text, policy)
        val ws = windows(toks.size, policy)
        if toks.isEmpty then rej(EmptyTextCode, "blank text")
        else if ws.size > policy.maxChunksPerText then
          rej(TooManyChunksCode, s"${ws.size} chunks > ${policy.maxChunksPerText}")
        else
          Ids.topics(t.topics) match
            case Left(e) => rej(InvalidInputCode, e)
            case Right(topicIds) =>
              val refs = Fmt.refs(w.provenance :: t.topics.map(_.provenance))
              val n = ws.size
              Right(ws.zipWithIndex.map { case ((s, e), i) =>
                val body = toks.slice(s, e).mkString(" ")
                val text = List(
                  s"Paper abstract chunk [${policy.version}] ${i + 1}/$n",
                  s"Title: ${Fmt.clean(w.title)}",
                  s"Work: ${w.workId.value}; year ${w.year.fold("n.d.")(_.toString)}; " +
                    s"license ${Fmt.clean(license)}",
                  body
                ).mkString("\n")
                SemanticDocument(
                  key = chunkKey(w.workId, ctx.sourceVersion, policy, i, text).value,
                  index = VectorIndex.PaperAbstract,
                  docType = DocType,
                  text = text,
                  sourceRefs = refs,
                  entityId = w.workId.value,
                  entityType = "work",
                  researcherId = None,
                  communityId = None,
                  timeWindow = w.year.map(y => TimeWindow(y, y)),
                  topicIds = topicIds,
                  institutionIds = Nil,
                  sourceDatasetId = Fmt.datasets(List(w.provenance)),
                  runId = ctx.runId
                )
              })

  /** Core `ChunkId` over (work id, policy version + source version, doc type, ordinal, text). */
  def chunkKey(
      work: WorkId,
      sourceVersion: String,
      policy: ChunkPolicy,
      ordinal: Int,
      text: String
  ): ChunkId =
    ChunkId.derive(work.value, s"${policy.version}|$sourceVersion", DocType, Some(ordinal), text)

  def chunkAll(
      texts: List[LongText],
      ctx: RenderContext,
      policy: ChunkPolicy = ChunkPolicy()
  ): ChunkResult =
    val (rej, ok) =
      texts.sortBy(_.work.workId.value).map(chunk(_, ctx, policy)).partitionMap(identity)
    ChunkResult(ok.flatten, rej)
