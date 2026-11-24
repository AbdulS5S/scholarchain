package scholarchain.er.eval

import scala.util.control.NonFatal
import scholarchain.er.model.SourceRef
import scholarchain.er.resolve.{Category, MatchPath, ResolutionV1}

/** A human gold label (schema in `modules/entity-resolution/gold/README.md`). */
final case class GoldLabel(
    candidateId: String,
    kind: String,
    split: String,
    label: String,
    reviewer: String,
    reviewedAt: String
)

final case class GoldFile(labels: List[GoldLabel], unlabeled: Int, errors: List[String])

/** Reads gold JSONL. Lines whose `label` is null are counted as unlabeled; malformed lines and
  * invalid labels are reported as errors, never silently skipped.
  */
object GoldFile:
  val Labels: Set[String] = Set("match", "non_match", "unsure")

  def parse(lines: List[String]): GoldFile =
    val parsed = lines.zipWithIndex.filter(_._1.trim.nonEmpty).map { (line, i) =>
      try
        val o = ujson.read(line).obj
        def s(k: String): Option[String] = o.get(k).flatMap(_.strOpt)
        o.get("label") match
          case None | Some(ujson.Null) => Right(None)
          case Some(ujson.Str(l)) if Labels.contains(l) =>
            (s("candidate_id"), s("kind"), s("split"), s("reviewer"), s("reviewed_at")) match
              case (Some(c), Some(k), Some(sp), Some(r), Some(t))
                  if r.trim.nonEmpty && t.trim.nonEmpty =>
                Right(Some(GoldLabel(c, k, sp, l, r, t)))
              case _ =>
                Left(
                  s"line ${i + 1}: labeled line needs candidate_id, kind, split, reviewer, reviewed_at"
                )
          case Some(other) => Left(s"line ${i + 1}: invalid label ${ujson.write(other)}")
      catch case NonFatal(e) => Left(s"line ${i + 1}: malformed JSON (${e.getClass.getSimpleName})")
    }
    GoldFile(
      parsed.collect { case Right(Some(g)) => g },
      parsed.count(_ == Right(None)),
      parsed.collect { case Left(e) => e }
    )

  /** Joins a BLIND label file (no split) to the analysis sidecar by `candidate_id`. `kind` and
    * `split` always come from the sidecar; a split or kind written in the label file is ignored for
    * split and checked for kind. Label lines with no sidecar entry, sidecar entries with no label
    * line, duplicate IDs, and kind mismatches are reported as errors, never skipped.
    */
  def join(labelLines: List[String], sidecarLines: List[String]): GoldFile =
    val metaErrors = scala.collection.mutable.ListBuffer.empty[String]
    val meta = sidecarLines.zipWithIndex.filter(_._1.trim.nonEmpty).flatMap { (line, i) =>
      try
        val o = ujson.read(line).obj
        (
          o.get("candidate_id").flatMap(_.strOpt),
          o.get("kind").flatMap(_.strOpt),
          o.get("split").flatMap(_.strOpt)
        ) match
          case (Some(c), Some(k), Some(sp)) => List(c -> (k, sp))
          case _ =>
            metaErrors += s"sidecar line ${i + 1}: needs candidate_id, kind, split"; Nil
      catch
        case NonFatal(e) =>
          metaErrors += s"sidecar line ${i + 1}: malformed JSON (${e.getClass.getSimpleName})"; Nil
    }
    val metaMap = meta.toMap
    if metaMap.size != meta.size then metaErrors += "sidecar: duplicate candidate_id"
    val seen = scala.collection.mutable.LinkedHashSet.empty[String]
    val rewritten = labelLines.zipWithIndex.map { (line, i) =>
      if line.trim.isEmpty then Right(line)
      else
        try
          val o = ujson.read(line).obj
          o.get("candidate_id").flatMap(_.strOpt) match
            case None => Left(s"line ${i + 1}: missing candidate_id")
            case Some(c) if !seen.add(c) => Left(s"line ${i + 1}: duplicate candidate_id $c")
            case Some(c) =>
              metaMap.get(c) match
                case None => Left(s"line ${i + 1}: candidate_id $c not in sidecar")
                case Some((k, _)) if o.get("kind").flatMap(_.strOpt).exists(_ != k) =>
                  Left(s"line ${i + 1}: kind differs from sidecar for $c")
                case Some((k, sp)) =>
                  o("kind") = k; o("split") = sp; Right(ujson.write(o))
        catch
          case NonFatal(e) => Left(s"line ${i + 1}: malformed JSON (${e.getClass.getSimpleName})")
    }
    val missing = metaMap.keySet.diff(seen).toList.sorted.map(c => s"sidecar: $c has no label line")
    val base = parse(rewritten.collect { case Right(l) => l })
    base.copy(errors = metaErrors.toList ++ rewritten.collect { case Left(e) =>
      e
    } ++ base.errors ++ missing)

/** Confusion counts over labeled `match`/`non_match` pairs (`unsure` counted separately). Predicted
  * positive = accepted; predicted negative = rejected or conflict; unresolved is neither and is
  * counted per gold label.
  */
final case class Confusion(
    tp: Int,
    fp: Int,
    fn: Int,
    tn: Int,
    unresolvedMatch: Int,
    unresolvedNonMatch: Int,
    unsure: Int
):
  def total: Int = tp + fp + fn + tn + unresolvedMatch + unresolvedNonMatch
  def precision: Option[Double] = Option.when(tp + fp > 0)(tp.toDouble / (tp + fp))

  /** Recall over every gold match, so unresolved gold matches lower recall. */
  def recall: Option[Double] =
    Option.when(tp + fn + unresolvedMatch > 0)(tp.toDouble / (tp + fn + unresolvedMatch))
  def f1: Option[Double] = for p <- precision; r <- recall if p + r > 0 yield 2 * p * r / (p + r)
  def coverage: Option[Double] = Option.when(total > 0)((tp + fp + fn + tn).toDouble / total)
  def unresolvedRate: Option[Double] =
    Option.when(total > 0)((unresolvedMatch + unresolvedNonMatch).toDouble / total)

object Confusion:
  def of(pairs: List[(String, String)]): Confusion = // (category, label)
    def c(cat: Set[String], lab: String) = pairs.count((k, l) => cat.contains(k) && l == lab)
    val pos = Set(Category.Accepted.wire)
    val neg = Set(Category.Rejected.wire, Category.Conflict.wire)
    val unr = Set(Category.Unresolved.wire)
    Confusion(
      c(pos, "match"),
      c(pos, "non_match"),
      c(neg, "match"),
      c(neg, "non_match"),
      c(unr, "match"),
      c(unr, "non_match"),
      pairs.count(_._2 == "unsure")
    )

final case class ErrorCase(
    candidateId: String,
    kind: String,
    path: String,
    category: String,
    score: Double,
    label: String,
    sources: List[SourceRef]
)

final case class SweepPoint(tAccept: Double, confusion: Confusion)

final case class KindReport(
    kind: String,
    confusion: Confusion,
    perPath: List[(String, Confusion)],
    falsePositives: List[ErrorCase],
    falseNegatives: List[ErrorCase],
    sweep: List[SweepPoint],
    missingPredictions: List[String]
)

final case class EvalReport(
    evaluationSplit: String,
    calibrationSplit: String,
    labeled: Int,
    unlabeled: Int,
    labelErrors: List[String],
    kinds: List[KindReport]
)

/** Gold-set evaluation. This package reads decisions and labels and only reports; nothing here is
  * imported by the matching packages, and no output feeds weights or thresholds.
  *
  * Headline metrics use only the `evaluation` split. The threshold sensitivity sweep uses only the
  * declared `calibration` split (Law 6): it re-bands probabilistic-path scores at alternative
  * accept thresholds (other paths keep their category) and is a report, not a policy change.
  */
object Evaluator:
  val EvaluationSplit: String = "evaluation"
  val CalibrationSplit: String = "calibration"
  val MaxErrors: Int = 10
  val SweepGrid: List[Double] = (10 to 19).map(_ * 0.05).map(d => math.rint(d * 100) / 100).toList

  def evaluate(resolutions: List[ResolutionV1], gold: GoldFile): EvalReport =
    val byId = resolutions.map(r => r.candidateId -> r).toMap
    val kinds = gold.labels.map(_.kind).distinct.sorted.map { kind =>
      val labs = gold.labels.filter(_.kind == kind)
      val evalLabs = labs.filter(_.split == EvaluationSplit)
      val joined = evalLabs.flatMap(g => byId.get(g.candidateId).map(_ -> g))
      val missing = evalLabs.filterNot(g => byId.contains(g.candidateId)).map(_.candidateId).sorted
      val conf = Confusion.of(joined.map((r, g) => (r.category, g.label)))
      val perPath = MatchPath.values.toList.map { p =>
        p.wire -> Confusion.of(
          joined.filter(_._1.path == p.wire).map((r, g) => (r.category, g.label))
        )
      }
      def err(r: ResolutionV1, g: GoldLabel) =
        ErrorCase(r.candidateId, r.kind, r.path, r.category, r.decision.score, g.label, r.sources)
      val sortedJoined = joined.sortBy(_._1.candidateId)
      val fps = sortedJoined
        .filter((r, g) => r.category == Category.Accepted.wire && g.label == "non_match")
        .take(MaxErrors)
        .map(err)
      val fns = sortedJoined
        .filter((r, g) =>
          (r.category == Category.Rejected.wire || r.category == Category.Conflict.wire) && g.label == "match"
        )
        .take(MaxErrors)
        .map(err)
      val calib =
        labs.filter(_.split == CalibrationSplit).flatMap(g => byId.get(g.candidateId).map(_ -> g))
      val sweep = SweepGrid.map { t =>
        SweepPoint(
          t,
          Confusion.of(calib.map { (r, g) =>
            val cat =
              if r.path != MatchPath.Probabilistic.wire || r.reasonCodes
                  .contains("input-mismatch") ||
                r.reasonCodes.contains("insufficient-coverage")
              then r.category
              else if r.decision.score >= t then Category.Accepted.wire
              else if r.decision.score <= r.tReject then Category.Rejected.wire
              else Category.Unresolved.wire
            (cat, g.label)
          })
        )
      }
      KindReport(kind, conf, perPath, fps, fns, sweep, missing)
    }
    EvalReport(
      EvaluationSplit,
      CalibrationSplit,
      gold.labels.size,
      gold.unlabeled,
      gold.errors,
      kinds
    )

  private def fmt(o: Option[Double]): String = o.fold("n/a")(d => f"$d%.4f")

  private def confLine(c: Confusion): String =
    s"tp=${c.tp} fp=${c.fp} fn=${c.fn} tn=${c.tn} unresolved_match=${c.unresolvedMatch} " +
      s"unresolved_non_match=${c.unresolvedNonMatch} unsure=${c.unsure} precision=${fmt(c.precision)} " +
      s"recall=${fmt(c.recall)} f1=${fmt(c.f1)} coverage=${fmt(c.coverage)} unresolved_rate=${fmt(c.unresolvedRate)}"

  /** Plain-text rendering, stable for recorded command output. */
  def render(r: EvalReport): List[String] =
    val head = List(
      s"eval: labeled=${r.labeled} unlabeled=${r.unlabeled} label_errors=${r.labelErrors.size}",
      s"eval: evaluation_split=${r.evaluationSplit} calibration_split=${r.calibrationSplit}"
    ) ++ r.labelErrors.map("label-error: " + _)
    if r.labeled == 0 then head :+ "eval: BLOCKED - no human labels; metrics not computed"
    else
      head ++ r.kinds.flatMap { k =>
        List(s"[${k.kind}] overall ${confLine(k.confusion)}") ++
          k.perPath.map((p, c) => s"[${k.kind}] path=$p ${confLine(c)}") ++
          k.falsePositives.map(e =>
            s"[${k.kind}] FP ${e.candidateId} path=${e.path} score=${e.score} ${e.sources.map(s => s"${s.side}=${s.sourceDatasetId}/${s.sourceRecordId}").mkString(" ")}"
          ) ++
          k.falseNegatives.map(e =>
            s"[${k.kind}] FN ${e.candidateId} path=${e.path} score=${e.score} ${e.sources.map(s => s"${s.side}=${s.sourceDatasetId}/${s.sourceRecordId}").mkString(" ")}"
          ) ++
          k.sweep.map(s =>
            s"[${k.kind}] sweep(calibration) t_accept=${s.tAccept} ${confLine(s.confusion)}"
          ) ++
          k.missingPredictions.map(m => s"[${k.kind}] missing-prediction $m")
      }
