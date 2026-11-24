package scholarchain.spark

import java.util.concurrent.ConcurrentLinkedQueue
import org.apache.spark.scheduler.{SparkListener, SparkListenerStageCompleted}
import scala.jdk.CollectionConverters.*

/** Records completed-stage metrics (stages, tasks, partitions, shuffle read/write bytes and
  * records). Listener events are delivered asynchronously, so stages completing in the last moments
  * before the snapshot can be missing; the snapshot records how many stages it saw.
  */
final class StageMetricsListener extends SparkListener:
  private val stages = new ConcurrentLinkedQueue[ujson.Obj]()

  override def onStageCompleted(e: SparkListenerStageCompleted): Unit =
    val s = e.stageInfo
    val m = Option(s.taskMetrics)
    def num(f: org.apache.spark.executor.TaskMetrics => Long) = ujson.Num(m.fold(0L)(f).toDouble)
    val _ = stages.add(
      ujson.Obj(
        "stageId" -> s.stageId,
        "attempt" -> s.attemptNumber(),
        "name" -> s.name,
        "numTasks" -> s.numTasks,
        "partitions" -> s.rddInfos.map(_.numPartitions).maxOption.getOrElse(0),
        "failed" -> s.failureReason.isDefined,
        "durationMs" -> ujson.Num(
          (for a <- s.submissionTime; b <- s.completionTime yield b - a).getOrElse(0L).toDouble
        ),
        "inputRecords" -> num(_.inputMetrics.recordsRead),
        "outputRecords" -> num(_.outputMetrics.recordsWritten),
        "shuffleReadBytes" -> num(_.shuffleReadMetrics.totalBytesRead),
        "shuffleReadRecords" -> num(_.shuffleReadMetrics.recordsRead),
        "shuffleWriteBytes" -> num(_.shuffleWriteMetrics.bytesWritten),
        "shuffleWriteRecords" -> num(_.shuffleWriteMetrics.recordsWritten)
      )
    )

  /** Snapshot sorted by stage ID and attempt, with totals. */
  def snapshot(): ujson.Obj =
    val all = stages.asScala.toList.sortBy(o => (o("stageId").num, o("attempt").num))
    def total(k: String) = ujson.Num(all.map(_(k).num).sum)
    ujson.Obj(
      "stagesObserved" -> all.size,
      "totals" -> ujson.Obj(
        "tasks" -> total("numTasks"),
        "shuffleReadBytes" -> total("shuffleReadBytes"),
        "shuffleReadRecords" -> total("shuffleReadRecords"),
        "shuffleWriteBytes" -> total("shuffleWriteBytes"),
        "shuffleWriteRecords" -> total("shuffleWriteRecords")
      ),
      "stages" -> ujson.Arr.from(all)
    )
