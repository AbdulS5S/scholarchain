package scholarchain.hadoop

import java.io.{ByteArrayOutputStream, InputStream}
import java.nio.charset.Charset
import org.apache.hadoop.fs.Path
import org.apache.hadoop.io.Text
import org.apache.hadoop.io.compress.{CompressionCodecFactory, SplittableCompressionCodec}
import org.apache.hadoop.mapreduce.{InputSplit, JobContext, RecordReader, TaskAttemptContext}
import org.apache.hadoop.mapreduce.lib.input.{FileInputFormat, FileSplit, LineRecordReader}

/** Boundary-correct scanner for top-level XML records such as dblp `<article ...>...</article>`.
  *
  * A split `[start, end)` owns exactly the records whose start tag `<` lies at a byte offset in
  * `[start, end)`; such a record is read to its matching end tag even past `end`. Every record is
  * therefore read by exactly one split. Tag names are ASCII, so byte matching is safe for
  * ISO-8859-1 and UTF-8. Record types do not nest in dblp; `<book` does not match `<booktitle>`
  * because the name must be followed by whitespace, `>` or `/`.
  *
  * Markup that is not element content is honoured: outside a record, comments (`<!-- -->`), CDATA
  * sections and processing instructions (`<? ?>`) are skipped, so a record inside a comment is not
  * emitted; inside a record they are copied verbatim and never end it, so a CDATA section
  * containing `</article>` stays inside its record. A self-closing start tag (`<article .../>`) is
  * a complete record. Quoted attribute values may contain `>` and `/`.
  *
  * A record whose end tag is missing at end of input is never returned by [[next]]; it is available
  * afterwards from [[truncated]] so the caller can count and reject it.
  *
  * Foreign elements: an element outside a record whose name is neither in `tags` nor in `inner`
  * (the root and every name that only occurs inside records, see [[Parsers.DblpInnerTags]]) is a
  * top-level element of an unsupported type, such as dblp `<data>` or `<person>`. It is owned and
  * delimited exactly like a record and returned by [[next]] with [[foreign]] set, so the caller can
  * reject it instead of dropping it silently. Only its first [[XmlRecordScanner.MaxForeignBytes]]
  * bytes are kept (the start tag, which carries the key, comes first); the rest is read and
  * discarded, so memory stays bounded however large the element is.
  *
  * Known limits: a split that starts inside a comment or CDATA section cannot see the opening
  * delimiter; dblp has no such content between records. A split that starts inside a record sees
  * that record's child elements; a child whose name is not in `inner` (not allowed by the dblp DTD)
  * would be returned as a foreign element by that split.
  *
  * @param in
  *   stream positioned at byte `start`
  * @param inner
  *   element names that are never top-level records and are skipped outside records
  */
final class XmlRecordScanner(
    in: InputStream,
    start: Long,
    end: Long,
    tags: Set[String],
    inner: String => Boolean
):

  /** Record-only scanner (the pre-foreign behaviour): every non-record element outside a record is
    * skipped and [[foreign]] is never set. [[DblpRecordReader]] does not use it.
    */
  def this(in: InputStream, start: Long, end: Long, tags: Set[String]) =
    this(in, start, end, tags, XmlRecordScanner.SkipAll)

  private var pos: Long = start
  // Initial capacity covers record tags; unread grows it for longer (foreign) element names. At most
  // name.length + 2 bytes are pushed back at once, so the size stays bounded by the longest name.
  private var pushback = new Array[Int](tags.map(_.length).maxOption.getOrElse(0) + 16)
  private var pushed = 0
  private var truncatedRecord: Option[(Long, Array[Byte])] = None
  private var lastForeign = false

  private def read(): Int =
    val b =
      if pushed > 0 then
        pushed -= 1
        pushback(pushed)
      else in.read()
    if b >= 0 then pos += 1
    b

  private def unread(b: Int): Unit =
    if b >= 0 then
      if pushed == pushback.length then
        pushback = java.util.Arrays.copyOf(pushback, pushback.length * 2)
      pushback(pushed) = b
      pushed += 1
      pos -= 1

  private def ascii(s: String): Array[Byte] = s.getBytes("US-ASCII")
  private val CommentOpen = ascii("!--")
  private val CommentClose = ascii("-->")
  private val CdataOpen = ascii("![CDATA[")
  private val CdataClose = ascii("]]>")
  private val PiOpen = ascii("?")
  private val PiClose = ascii("?>")

  /** Consumes `pat` if the next bytes equal it (copying them to `out`); otherwise consumes nothing.
    */
  private def consume(pat: Array[Byte], out: Option[ByteArrayOutputStream]): Boolean =
    val got = new Array[Int](pat.length)
    var i = 0
    var ok = true
    while ok && i < pat.length do
      val b = read()
      got(i) = b
      i += 1
      if b != pat(i - 1) then ok = false
    if ok then out.foreach(_.write(pat))
    else
      var j = i - 1
      while j >= 0 do
        unread(got(j))
        j -= 1
    ok

  /** Reads through the first occurrence of `close` (copying to `out`); false at end of input. */
  private def copyUntil(close: Array[Byte], out: Option[ByteArrayOutputStream]): Boolean =
    val n = close.length
    val tail = new Array[Int](n)
    var seen = 0L
    var done = false
    var ok = false
    while !done do
      val b = read()
      if b < 0 then done = true
      else
        out.foreach(_.write(b))
        tail((seen % n).toInt) = b
        seen += 1
        if seen >= n then
          var k = 0
          var eq = true
          while eq && k < n do
            if tail(((seen - n + k) % n).toInt) != close(k) then eq = false
            k += 1
          if eq then
            done = true
            ok = true
    ok

  private def isNameByte(b: Int): Boolean =
    (b >= 'a' && b <= 'z') || (b >= 'A' && b <= 'Z') || (b >= '0' && b <= '9') || b == '-' || b == '_'

  /** Next owned record as (offset of its `<`, bytes from `<` through the end tag). */
  def next(): Option[(Long, Array[Byte])] =
    var result: Option[(Long, Array[Byte])] = None
    var eof = false
    while result.isEmpty && !eof do
      val b = read()
      if b < 0 then eof = true
      else if b == '<' then
        val tagPos = pos - 1
        if tagPos >= end then eof = true
        else if consume(CommentOpen, None) then eof = !copyUntil(CommentClose, None)
        else if consume(CdataOpen, None) then eof = !copyUntil(CdataClose, None)
        else if consume(PiOpen, None) then eof = !copyUntil(PiClose, None)
        else
          val name = new StringBuilder
          var c = read()
          while c >= 0 && isNameByte(c) do
            name.append(c.toChar)
            c = read()
          unread(c)
          val n = name.toString
          val isRecord = tags(n)
          val isForeign = !isRecord && n.nonEmpty && !inner(n)
          if (isRecord || isForeign) &&
            (c == ' ' || c == '>' || c == '/' || c == '\n' || c == '\r' || c == '\t')
          then
            lastForeign = isForeign
            val out =
              if isForeign then new XmlRecordScanner.CappedBuffer(XmlRecordScanner.MaxForeignBytes)
              else new ByteArrayOutputStream()
            out.write('<')
            out.write(ascii(n))
            val complete = readStartTag(out) match
              case None => false
              case Some(selfClosing) => selfClosing || readToEndTag(n, out)
            if complete then result = Some((tagPos, out.toByteArray))
            else
              truncatedRecord = Some((tagPos, out.toByteArray))
              eof = true
    result

  /** The owned record cut off by end of input, if [[next]] has met one. */
  def truncated: Option[(Long, Array[Byte])] = truncatedRecord

  /** True when the element last returned by [[next]] (or reported by [[truncated]]) is a foreign
    * element rather than a record; its bytes are then capped at
    * [[XmlRecordScanner.MaxForeignBytes]].
    */
  def foreign: Boolean = lastForeign

  /** Reads the rest of a start tag; Some(selfClosing) at its `>`, None at end of input. */
  private def readStartTag(out: ByteArrayOutputStream): Option[Boolean] =
    var quote = 0
    var prev = 0
    var result: Option[Boolean] = None
    var done = false
    while !done do
      val b = read()
      if b < 0 then done = true
      else
        out.write(b)
        if quote != 0 then { if b == quote then quote = 0 }
        else if b == '"' || b == '\'' then quote = b
        else if b == '>' then
          result = Some(prev == '/')
          done = true
        prev = b
    result

  /** Copies the record body through `</name>`, skipping over CDATA, comments and PIs. */
  private def readToEndTag(name: String, out: ByteArrayOutputStream): Boolean =
    val close = ascii(s"/$name>")
    val o = Some(out)
    var done = false
    var ok = false
    while !done do
      val b = read()
      if b < 0 then done = true
      else
        out.write(b)
        if b == '<' then
          if consume(CdataOpen, o) then done = !copyUntil(CdataClose, o)
          else if consume(CommentOpen, o) then done = !copyUntil(CommentClose, o)
          else if consume(PiOpen, o) then done = !copyUntil(PiClose, o)
          else if consume(close, o) then
            done = true
            ok = true
    ok

  def position: Long = pos

object XmlRecordScanner:

  /** `inner` predicate that treats every non-record name as inner (no foreign elements). */
  val SkipAll: String => Boolean = _ => true

  /** Bytes kept of a foreign element: enough for its start tag and a reject excerpt. */
  val MaxForeignBytes: Int = 4096

  /** Keeps the first `cap` bytes written and discards the rest. */
  final class CappedBuffer(cap: Int) extends ByteArrayOutputStream(256):
    override def write(b: Int): Unit = if count < cap then super.write(b)
    override def write(b: Array[Byte], off: Int, len: Int): Unit =
      val n = math.min(len, cap - count)
      if n > 0 then super.write(b, off, n)

/** dblp input: splittable when uncompressed (boundary-correct scanner), whole-file whenever a
  * compression codec applies (dblp.xml.gz, and also splittable codecs such as bzip2, because the
  * reader decompresses from the start of the file and does not honour codec split boundaries). Key =
  * `file:offset`, value = record text decoded with `scholarchain.dblp.encoding` (default
  * ISO-8859-1). A record cut off by end of input is delivered once, after every complete record, as
  * [[Parsers.TruncatedPrefix]] followed by its bytes, so the mapper counts and rejects it. A
  * foreign top-level element (see [[XmlRecordScanner]]) is delivered as [[Parsers.ForeignPrefix]]
  * followed by its capped bytes, and is rejected as `unsupported_record_type`.
  */
final class DblpInputFormat extends FileInputFormat[Text, Text]:
  override protected def isSplitable(context: JobContext, file: Path): Boolean =
    new CompressionCodecFactory(context.getConfiguration).getCodec(file) == null

  override def createRecordReader(
      split: InputSplit,
      ctx: TaskAttemptContext
  ): RecordReader[Text, Text] =
    new DblpRecordReader

final class DblpRecordReader extends RecordReader[Text, Text]:
  private var scanner: XmlRecordScanner = null
  private var stream: InputStream = null
  private var start = 0L
  private var end = 0L
  private var fileName = ""
  private var charset: Charset = null
  private var truncatedDelivered = false
  private val key = new Text()
  private val value = new Text()

  override def initialize(split: InputSplit, ctx: TaskAttemptContext): Unit =
    val fs = split.asInstanceOf[FileSplit]
    val conf = ctx.getConfiguration
    charset = Charset.forName(conf.get(Conf.DblpEncoding, "ISO-8859-1"))
    val tags = conf.getTrimmedStrings(Conf.DblpTags, Parsers.DblpRecordTags.toList.sorted*).toSet
    fileName = fs.getPath.getName
    val in = fs.getPath.getFileSystem(conf).open(fs.getPath)
    val codec = new CompressionCodecFactory(conf).getCodec(fs.getPath)
    if codec != null then
      start = 0L
      end = Long.MaxValue
      stream = new java.io.BufferedInputStream(codec.createInputStream(in))
    else
      start = fs.getStart
      end = fs.getStart + fs.getLength
      in.seek(start)
      stream = new java.io.BufferedInputStream(in)
    scanner = new XmlRecordScanner(stream, start, end, tags, Parsers.DblpInnerTags -- tags)

  override def nextKeyValue(): Boolean =
    scanner.next() match
      case Some((offset, bytes)) =>
        key.set(s"$fileName:$offset")
        val text = new String(bytes, charset)
        value.set(if scanner.foreign then Parsers.ForeignPrefix + text else text)
        true
      case None =>
        scanner.truncated match
          case Some((offset, bytes)) if !truncatedDelivered =>
            truncatedDelivered = true
            key.set(s"$fileName:$offset")
            value.set(Parsers.TruncatedPrefix + new String(bytes, charset))
            true
          case _ => false

  override def getCurrentKey: Text = key
  override def getCurrentValue: Text = value
  override def getProgress: Float =
    if end == Long.MaxValue || end == start then 0f
    else math.min(1f, (scanner.position - start).toFloat / (end - start))
  override def close(): Unit = if stream != null then stream.close()

/** JSON Lines: key = `file:offset`, value = the line. Splittable like TextInputFormat. */
final class PathLineInputFormat extends FileInputFormat[Text, Text]:
  override protected def isSplitable(context: JobContext, file: Path): Boolean =
    val codec = new CompressionCodecFactory(context.getConfiguration).getCodec(file)
    codec == null || codec.isInstanceOf[SplittableCompressionCodec]
  override def createRecordReader(
      split: InputSplit,
      ctx: TaskAttemptContext
  ): RecordReader[Text, Text] =
    new RecordReader[Text, Text]:
      private val lines = new LineRecordReader()
      private var name = ""
      private val key = new Text()
      override def initialize(s: InputSplit, c: TaskAttemptContext): Unit =
        name = s.asInstanceOf[FileSplit].getPath.getName
        lines.initialize(s, c)
      override def nextKeyValue(): Boolean =
        var found = false
        while !found && lines.nextKeyValue() do
          if lines.getCurrentValue.getLength > 0 then
            key.set(s"$name:${lines.getCurrentKey.get}")
            found = true
        found
      override def getCurrentKey: Text = key
      override def getCurrentValue: Text = lines.getCurrentValue
      override def getProgress: Float = lines.getProgress
      override def close(): Unit = lines.close()

/** One record per file (ORCID per-record XML): key = file name, value = UTF-8 content. */
final class WholeFileInputFormat extends FileInputFormat[Text, Text]:
  override protected def isSplitable(context: JobContext, file: Path): Boolean = false
  override def createRecordReader(
      split: InputSplit,
      ctx: TaskAttemptContext
  ): RecordReader[Text, Text] =
    new RecordReader[Text, Text]:
      private var fs: FileSplit = null
      private var conf: org.apache.hadoop.conf.Configuration = null
      private var done = false
      private val key = new Text()
      private val value = new Text()
      override def initialize(s: InputSplit, c: TaskAttemptContext): Unit =
        fs = s.asInstanceOf[FileSplit]
        conf = c.getConfiguration
      override def nextKeyValue(): Boolean =
        if done then false
        else
          val in = fs.getPath.getFileSystem(conf).open(fs.getPath)
          try
            key.set(fs.getPath.getName)
            value.set(new String(in.readAllBytes(), java.nio.charset.StandardCharsets.UTF_8))
          finally in.close()
          done = true
          true
      override def getCurrentKey: Text = key
      override def getCurrentValue: Text = value
      override def getProgress: Float = if done then 1f else 0f
      override def close(): Unit = ()
