package scholarchain.hadoop

import java.nio.charset.StandardCharsets.UTF_8
import java.util.zip.CRC32
import org.apache.hadoop.conf.Configuration
import org.apache.hadoop.io.{NullWritable, Text, WritableComparable, WritableComparator}
import org.apache.hadoop.mapreduce.{Mapper, Partitioner, Reducer}
import org.apache.hadoop.mapreduce.lib.input.FileSplit
import org.apache.hadoop.mapreduce.lib.output.MultipleOutputs
import scholarchain.core.*

/** Configuration keys (all under `scholarchain.`). */
object Conf:
  val RunIdKey = "scholarchain.run.id"
  val StageName = "scholarchain.stage.name"
  val DblpEncoding = "scholarchain.dblp.encoding"
  val DblpTags = "scholarchain.dblp.recordTags"
  val BlockCap = "scholarchain.blocking.maxBlockSize"
  val GiantThreshold = "scholarchain.teams.giantThreshold"
  val GiantEmitPairs = "scholarchain.teams.giantEmitPairs"
  val MaxCoauthorContext = "scholarchain.teams.maxCoauthorContext"
  val DefaultBlockCap = 100
  val DefaultGiantThreshold = 100
  val DefaultMaxCoauthorContext = 20

  def runId(c: Configuration): RunId =
    RunId
      .parse(c.get(RunIdKey, ""))
      .fold(e => throw new IllegalStateException(s"$RunIdKey: $e"), identity)

/** Counter names (group `scholarchain`). Accounting equations checked after every job:
  * `INPUT = ACCEPTED + REJECTED` (map) and
  * `REDUCE_IN = REDUCE_OUT + REDUCE_REJECTED + REDUCE_MERGED`.
  *
  * PART_REJECTED counts parts of an accepted input that are written to `rejects/` instead of the
  * output (an ORCID work summary without a title); the input itself is ACCEPTED, so these rejects
  * are outside the map equation but each has its `REJECT_<reason>` counter.
  */
object Ctr:
  val Group = "scholarchain"
  val Input = "INPUT"
  val Accepted = "ACCEPTED"
  val Rejected = "REJECTED"
  val PartRejected = "PART_REJECTED"
  val MapEmitted = "MAP_EMITTED"
  val Duplicate = "DUPLICATE"
  val Conflict = "CONFLICT"
  val MissingKey = "MISSING_KEY"
  val SchemaFailure = "SCHEMA_FAILURE"
  val OversizeBlock = "OVERSIZE_BLOCK"
  val BlockOverflowMembers = "BLOCK_OVERFLOW_MEMBERS"
  val OversizeTeam = "OVERSIZE_AUTHOR_TEAM"
  val PairsEmitted = "EMITTED_PAIR"
  val PairsSuppressed = "SUPPRESSED_PAIR"
  val CrossSourceLink = "CROSS_SOURCE_LINK"
  val SameWorkSkipped = "SAME_WORK_PAIR_SKIPPED"
  val ReduceIn = "REDUCE_IN"
  val ReduceOut = "REDUCE_OUT"
  val ReduceRejected = "REDUCE_REJECTED"
  val ReduceMerged = "REDUCE_MERGED"
  def reason(code: String): String = "REJECT_" + code.toUpperCase(java.util.Locale.ROOT)

/** Composite map-output key `group \u0001 payload`, value NullWritable. Sorting the whole key gives
  * every reducer a total, deterministic order of its values (secondary sort on payload);
  * partitioning and grouping use only the group part.
  */
object KeyCodec:
  val Sep: Char = '\u0001'

  /** Fails fast instead of writing a key whose group would be cut at an embedded separator. */
  def key(group: String, payload: String): Text =
    require(group.indexOf(Sep.toInt) < 0, s"map-output group contains U+0001: ${safe(group)}")
    new Text(group + Sep + payload)

  /** Control characters as visible `\\uXXXX` text, for group keys built from untrusted IDs. */
  def safe(s: String): String = Parsers.escapeControl(s)
  def group(t: Text): String = { val s = t.toString; s.substring(0, s.indexOf(Sep.toInt)) }
  def payload(t: Text): String = { val s = t.toString; s.substring(s.indexOf(Sep.toInt) + 1) }
  def groupLength(bytes: Array[Byte], len: Int): Int =
    var i = 0
    while i < len && bytes(i) != 1 do i += 1
    i
  def partition(group: String, n: Int): Int =
    val crc = new CRC32()
    crc.update(group.getBytes(UTF_8))
    (crc.getValue % n).toInt

final class GroupPartitioner extends Partitioner[Text, NullWritable]:
  override def getPartition(key: Text, value: NullWritable, n: Int): Int =
    val len = KeyCodec.groupLength(key.getBytes, key.getLength)
    val crc = new CRC32()
    crc.update(key.getBytes, 0, len)
    (crc.getValue % n).toInt

final class GroupComparator extends WritableComparator(classOf[Text], true):
  override def compare(a: WritableComparable[?], b: WritableComparable[?]): Int =
    val (x, y) = (a.asInstanceOf[Text], b.asInstanceOf[Text])
    WritableComparator.compareBytes(
      x.getBytes,
      0,
      KeyCodec.groupLength(x.getBytes, x.getLength),
      y.getBytes,
      0,
      KeyCodec.groupLength(y.getBytes, y.getLength)
    )

/** Output sink used by pure reduce logic: (directory, json line). */
trait Sink:
  def write(dir: String, json: String): Unit
  def count(name: String, n: Long = 1L): Unit

object Dirs:
  val Rejects = "rejects"

type MapCtx = Mapper[Text, Text, Text, NullWritable]#Context
type RedCtx = Reducer[Text, NullWritable, Text, NullWritable]#Context

/** Base mapper over `(Text, Text)` inputs. Per-task state only. */
abstract class BaseMapper extends Mapper[Text, Text, Text, NullWritable]:
  protected var runId: RunId = scala.compiletime.uninitialized
  protected var ctx: MapCtx = null
  override def setup(c: MapCtx): Unit =
    ctx = c
    runId = Conf.runId(c.getConfiguration)
  protected def count(name: String, n: Long = 1L): Unit =
    ctx.getCounter(Ctr.Group, name).increment(n)
  protected def emit(group: String, payload: String): Unit =
    count(Ctr.MapEmitted)
    ctx.write(KeyCodec.key(group, payload), NullWritable.get)
  protected def reject(r: RejectRecordV1): Unit =
    count(Ctr.Rejected)
    writeReject(r)

  /** A rejected part of an accepted input (see [[Ctr.PartRejected]]). */
  protected def rejectPart(r: RejectRecordV1): Unit =
    count(Ctr.PartRejected)
    writeReject(r)

  private def writeReject(r: RejectRecordV1): Unit =
    count(Ctr.reason(r.reasonCode))
    if r.reasonCode == Reasons.MissingKey then count(Ctr.MissingKey)
    if r.reasonCode == Reasons.SchemaFailure then count(Ctr.SchemaFailure)
    // The record ID is untrusted: the group key carries it with control characters escaped; the
    // reject JSON keeps the exact value.
    emit(Dirs.Rejects + "\t" + KeyCodec.safe(r.sourceRecordId), upickle.default.write(r))

  /** Parent directory name of the current input file (`works`, `mentions`, ...). */
  protected def inputDir: String =
    ctx.getInputSplit.asInstanceOf[FileSplit].getPath.getParent.getName

/** Base reducer: routes `rejects\t...` groups to `rejects/`, delegates the rest in sorted order. */
abstract class BaseReducer extends Reducer[Text, NullWritable, Text, NullWritable]:
  protected var runId: RunId = scala.compiletime.uninitialized
  protected var conf: Configuration = null
  private var mos: MultipleOutputs[Text, NullWritable] = null
  private var rctx: RedCtx = null
  protected val sink: Sink = new Sink:
    def write(dir: String, json: String): Unit =
      mos.write(new Text(json), NullWritable.get, s"$dir/part")
    def count(name: String, n: Long): Unit = rctx.getCounter(Ctr.Group, name).increment(n)

  override def setup(c: RedCtx): Unit =
    rctx = c
    conf = c.getConfiguration
    runId = Conf.runId(conf)
    mos = new MultipleOutputs(c)

  override def cleanup(c: RedCtx): Unit = mos.close()

  override def reduce(key: Text, values: java.lang.Iterable[NullWritable], c: RedCtx): Unit =
    val group = KeyCodec.group(key)
    val it = values.iterator()
    // Hadoop re-deserializes `key` on each step: it carries the payload of the current value.
    val payloads =
      Iterator.continually(it).takeWhile(_.hasNext).map { i => i.next(); KeyCodec.payload(key) }
    val tab = group.indexOf('\t')
    val (kind, id) =
      if tab < 0 then (group, "") else (group.substring(0, tab), group.substring(tab + 1))
    if kind == Dirs.Rejects then
      payloads.foreach { p =>
        sink.count(Ctr.ReduceIn)
        sink.count(Ctr.ReduceRejected)
        sink.write(Dirs.Rejects, p)
      }
    else handle(kind, id, payloads)

  protected def handle(kind: String, id: String, sortedPayloads: Iterator[String]): Unit
