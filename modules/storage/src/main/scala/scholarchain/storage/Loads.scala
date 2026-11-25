package scholarchain.storage

import scholarchain.core.*

/** Outcome of a checkpointed load. `failedAt` is the first batch index that did not commit; a rerun
  * with the same run ID and the same deterministic batches resumes there.
  */
final case class CheckpointReport(
    skipped: Int,
    committed: Int,
    failedAt: Option[Int],
    error: Option[String]
)

/** Batch checkpoints in the run ledger (`RUN#<runId>` / `STAGE#<stage>#BATCH#<n>`). A batch is
  * skipped only when its ledger row is COMMITTED with the same fingerprint; a row with a different
  * fingerprint means the input changed under the same run ID, which stops the load (determinism
  * violation) instead of overwriting. Loads stop at the first failed batch.
  */
object BatchCheckpoint:
  val Committed: String = "COMMITTED"

  def run[A](
      kv: KeyValueStore,
      runId: RunId,
      stage: String,
      batches: List[List[A]],
      fingerprint: List[A] => String
  )(write: List[A] => Either[String, Unit]): CheckpointReport =
    /** Right(true) skipped, Right(false) written and committed, Left error. */
    def one(b: List[A], i: Int): Either[String, Boolean] =
      val fp = fingerprint(b)
      TableKeys.batch(runId, stage, i).flatMap { (pk, sk) =>
        kv.get(Table.RunLedger, pk, sk) match
          case Some(it)
              if it.attrs.get("status").contains(Committed) &&
                it.attrs.get("batchSha256").contains(fp) =>
            Right(true)
          case Some(_) => Left(s"checkpoint mismatch at batch $i: input changed under run")
          case None =>
            write(b)
              .flatMap(_ =>
                kv.put(
                  Table.RunLedger,
                  Item(
                    pk,
                    sk,
                    Map("status" -> Committed, "batchSha256" -> fp, "size" -> b.size.toString),
                    1
                  ),
                  Condition.NotExists
                )
              )
              .map(_ => false)
      }
    @annotation.tailrec
    def loop(rest: List[(List[A], Int)], skipped: Int, committed: Int): CheckpointReport =
      rest match
        case Nil => CheckpointReport(skipped, committed, None, None)
        case (b, i) :: tail =>
          one(b, i) match
            case Right(true) => loop(tail, skipped + 1, committed)
            case Right(false) => loop(tail, skipped, committed + 1)
            case Left(e) => CheckpointReport(skipped, committed, Some(i), Some(e))
    loop(batches.zipWithIndex, 0, 0)

  def fingerprintOf(keys: Seq[String]): String = StableHash.sha256Hex(keys.mkString("\n"))

/** Loads one bulk-load file end to end (start, then bounded wait); returns the load ID. */
trait BulkFileLoader:
  def loadAndAwait(sourceUri: String): Either[String, String]

/** One bulk-load file: its `s3://` URI and the SHA-256 of its content. */
final case class GraphFile(uri: String, contentSha256: String)

object ResumableLoads:
  /** Validated, de-duplicated vector load with per-batch checkpoints. Batches that fail are not
    * recorded as written; their records are reported as `WRITE_FAILED` so nothing is dropped.
    */
  def vectors(
      w: VectorBatchWriter,
      kv: KeyValueStore,
      runId: RunId,
      index: VectorIndex,
      records: Seq[VectorRecord],
      batchSize: Int
  ): (VectorPutResult, CheckpointReport) =
    val (batches, rejected) = VectorBatching.plan(records, w.dimension, batchSize)
    val report = BatchCheckpoint.run(
      kv,
      runId,
      s"vectors-${index.indexName}",
      batches,
      b => BatchCheckpoint.fingerprintOf(b.map(_.key))
    )(b => w.putBatch(index, b))
    val done = report.failedAt.fold(batches.size)(identity)
    val unwritten = batches
      .drop(done)
      .flatten
      .map(r => RejectedRecord(r.key, "WRITE_FAILED", report.error.getOrElse("not attempted")))
    (VectorPutResult(batches.take(done).map(_.size).sum, rejected ++ unwritten, done), report)

  /** Graph bulk-load files, one checkpoint per file, in the given (deterministic) order. The
    * checkpoint fingerprint is the file's content SHA-256, so a changed file under the same name
    * and run halts the load instead of being skipped.
    */
  def graphFiles(
      loader: BulkFileLoader,
      kv: KeyValueStore,
      runId: RunId,
      stage: String,
      files: List[GraphFile]
  ): CheckpointReport =
    BatchCheckpoint.run(kv, runId, stage, files.map(List(_)), b => b.head.contentSha256)(b =>
      loader.loadAndAwait(b.head.uri).map(_ => ())
    )

/** Spark `CollaborationJob` output rows (Parquet columns as written by `modules/spark`), mapped to
  * Neptune rows. Storage derives no evidence IDs. Spark labels the coauthor edge `COAUTHORED`;
  * storage loads it as `COAUTHORED_WITH` (follow-up for spark-engineer to align the label).
  */
object SparkGraphRows:
  import EitherOps.*

  final case class SparkNode(
      id: String,
      label: String,
      name: Option[String],
      year: Option[Int],
      mentionCount: Option[Long],
      doi: Option[String],
      sourceRecord: Option[String],
      runId: String
  )
  final case class SparkInstitution(
      id: String,
      label: String,
      name: Option[String],
      sourceMentionIds: List[String],
      runId: String
  )
  final case class SparkAuthored(
      researcherId: String,
      workId: String,
      position: Option[Int],
      mentionIds: List[String],
      decisionIds: List[String],
      sourceRecords: List[String],
      windowStart: Int,
      windowEnd: Int,
      runId: String
  )
  final case class SparkWorkEdge(
      edgeType: String,
      fromId: String,
      toId: String,
      sourceRecord: Option[String],
      runId: String
  )
  final case class SparkAffiliatedWith(
      researcherId: String,
      institutionId: String,
      sourceMentionIds: List[String],
      workIds: List[String],
      edgeType: String,
      runId: String
  )
  final case class SparkCoauthorEdge(
      researcherA: String,
      researcherB: String,
      jointPublicationCount: Long,
      firstCollaborationYear: Int,
      lastCollaborationYear: Int,
      supportingWorkIds: List[String],
      sourceRecords: List[String],
      windowStart: Int,
      windowEnd: Int,
      policyVersion: String,
      edgeId: String,
      runId: String,
      evidenceIds: List[String] = Nil
  )

  /** Spark's `neptune.json` edge labels; `COAUTHORED` becomes `COAUTHORED_WITH`. */
  def edgeLabel(spark: String): Either[String, EdgeLabel] = spark match
    case "COAUTHORED" => Right(EdgeLabel.COAUTHORED_WITH)
    case other =>
      EdgeLabel.values.find(_.toString == other).toRight(s"unknown edge label '$other'")

  private def joined(xs: List[String]): String = xs.distinct.sorted.mkString(";")
  private def opt[A](k: String, v: Option[A])(f: A => Prop): Map[String, Prop] =
    v.map(a => k -> f(a)).toMap
  private def nonEmptyList(k: String, xs: List[String]): Map[String, Prop] =
    if xs.isEmpty then Map.empty else Map(k -> Prop.S(joined(xs)))
  private def refs(xs: List[String]): Either[String, List[String]] =
    traverse(xs)(SourceRef.parse).map(_.map(_.render))

  def node(n: SparkNode): Either[RejectedRecord, GraphNodeRow] =
    (for
      label <- NodeLabel.values.find(_.toString == n.label).toRight(s"unknown label '${n.label}'")
      _ <- GraphValidation.nodeId(label, n.id)
      _ <- RunId.parse(n.runId)
      src <- traverse(n.sourceRecord.toList)(SourceRef.parse)
    yield GraphNodeRow(
      n.id,
      label,
      opt("name", n.name)(Prop.S(_)) ++ opt("year", n.year)(y => Prop.L(y.toLong)) ++
        opt("mentionCount", n.mentionCount)(Prop.L(_)) ++ opt("doi", n.doi)(Prop.S(_)) ++
        opt("sourceRecord", src.headOption)(r => Prop.S(r.render)) ++
        Map("runId" -> Prop.S(n.runId))
    )).left.map(RejectedRecord(n.id, "INVALID_NODE_ID", _))

  def institution(n: SparkInstitution): Either[RejectedRecord, GraphNodeRow] =
    (for
      _ <- cond(n.label == NodeLabel.Institution.toString, s"label '${n.label}' != Institution")
      _ <- InstitutionId.parse(n.id)
      _ <- RunId.parse(n.runId)
    yield GraphNodeRow(
      n.id,
      NodeLabel.Institution,
      opt("name", n.name)(Prop.S(_)) ++ nonEmptyList("sourceMentionIds", n.sourceMentionIds) ++
        Map("runId" -> Prop.S(n.runId))
    )).left.map(RejectedRecord(n.id, "INVALID_NODE_ID", _))

  private def checked(row: GraphEdgeRow): Either[RejectedRecord, GraphEdgeRow] =
    GraphValidation.edge(row).left.map(RejectedRecord(row.id, "INVALID_EDGE", _))

  def authored(a: SparkAuthored): Either[RejectedRecord, GraphEdgeRow] =
    val id = GraphEdgeIds.of(EdgeLabel.AUTHORED, a.researcherId, a.workId)
    (for
      _ <- RunId.parse(a.runId)
      src <- refs(a.sourceRecords)
      _ <- cond(src.nonEmpty, "AUTHORED edge without sourceRecords")
    yield GraphEdgeRow(
      id,
      a.researcherId,
      a.workId,
      EdgeLabel.AUTHORED,
      opt("position", a.position)(p => Prop.L(p.toLong)) ++
        nonEmptyList("mentionIds", a.mentionIds) ++ nonEmptyList("decisionIds", a.decisionIds) ++
        Map(
          "sourceRefs" -> Prop.S(joined(src)),
          "windowStart" -> Prop.L(a.windowStart.toLong),
          "windowEnd" -> Prop.L(a.windowEnd.toLong),
          "runId" -> Prop.S(a.runId)
        )
    )).left.map(RejectedRecord(id, "INVALID_EDGE", _)).flatMap(checked)

  /** `work_edges`: `PUBLISHED_IN` (Work -> Venue) and `HAS_TOPIC` (Work -> Topic) only. */
  def workEdge(w: SparkWorkEdge): Either[RejectedRecord, GraphEdgeRow] =
    val fallbackId = s"${w.edgeType}:${w.fromId}->${w.toId}"
    (for
      label <- edgeLabel(w.edgeType)
      _ <- cond(
        label == EdgeLabel.PUBLISHED_IN || label == EdgeLabel.HAS_TOPIC,
        s"work_edges label $label not allowed"
      )
      _ <- RunId.parse(w.runId)
      src <- traverse(w.sourceRecord.toList)(SourceRef.parse)
    yield GraphEdgeRow(
      GraphEdgeIds.of(label, w.fromId, w.toId),
      w.fromId,
      w.toId,
      label,
      opt("sourceRefs", src.headOption)(r => Prop.S(r.render)) ++ Map("runId" -> Prop.S(w.runId))
    )).left.map(RejectedRecord(fallbackId, "INVALID_EDGE", _)).flatMap(checked)

  def affiliatedWith(a: SparkAffiliatedWith): Either[RejectedRecord, GraphEdgeRow] =
    val id = GraphEdgeIds.of(EdgeLabel.AFFILIATED_WITH, a.researcherId, a.institutionId)
    (for
      label <- edgeLabel(a.edgeType)
      _ <- cond(label == EdgeLabel.AFFILIATED_WITH, s"affiliated_with label $label")
      _ <- RunId.parse(a.runId)
      _ <- traverse(a.workIds)(WorkId.parse)
      _ <- cond(a.sourceMentionIds.nonEmpty, "AFFILIATED_WITH edge without sourceMentionIds")
    yield GraphEdgeRow(
      id,
      a.researcherId,
      a.institutionId,
      EdgeLabel.AFFILIATED_WITH,
      nonEmptyList("sourceMentionIds", a.sourceMentionIds) ++
        nonEmptyList("workIds", a.workIds) ++ Map("runId" -> Prop.S(a.runId))
    )).left.map(RejectedRecord(id, "INVALID_EDGE", _)).flatMap(checked)

  /** `~id` is Spark's `edgeId` unchanged; the evidence pointer is `supportingWorkIds`, `sourceRefs`
    * (Spark `sourceRecords`), `evidenceRef` ([[CoauthorEvidence.ref]]), and `evidenceIds` only when
    * upstream supplied them.
    */
  def coauthorEdge(e: SparkCoauthorEdge): Either[RejectedRecord, GraphEdgeRow] =
    (for
      run <- RunId.parse(e.runId)
      ref <- CoauthorEvidence.ref(run, e.edgeId)
      src <- refs(e.sourceRecords)
    yield GraphEdgeRow(
      e.edgeId,
      e.researcherA,
      e.researcherB,
      EdgeLabel.COAUTHORED_WITH,
      Map(
        "windowStart" -> Prop.L(e.windowStart.toLong),
        "windowEnd" -> Prop.L(e.windowEnd.toLong),
        "policyVersion" -> Prop.S(e.policyVersion),
        "jointPublicationCount" -> Prop.L(e.jointPublicationCount),
        "firstCollaborationYear" -> Prop.L(e.firstCollaborationYear.toLong),
        "lastCollaborationYear" -> Prop.L(e.lastCollaborationYear.toLong),
        "supportingWorkIds" -> Prop.S(e.supportingWorkIds.mkString(";")),
        "evidenceRef" -> Prop.S(ref),
        "runId" -> Prop.S(e.runId)
      ) ++ nonEmptyList("sourceRefs", src) ++ nonEmptyList("evidenceIds", e.evidenceIds)
    )).left.map(RejectedRecord(e.edgeId, "INVALID_EDGE", _)).flatMap(checked)
