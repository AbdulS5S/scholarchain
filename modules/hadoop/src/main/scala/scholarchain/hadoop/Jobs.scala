package scholarchain.hadoop

import org.apache.hadoop.io.Text
import scholarchain.core.*
import upickle.default.{read, ReadWriter}

// ------------------------------------------------------------------ jobs 1 and 2: source parsing

/** Source mapper: one input record -> its normalized records (plus a reject per dropped part,
  * counted PART_REJECTED), or one reject.
  */
abstract class SourceMapper(
    dataset: String,
    stage: Stage,
    parse: (String, ParseCtx) => Parsers.Result
) extends BaseMapper:
  override def map(key: Text, value: Text, c: MapCtx): Unit =
    count(Ctr.Input)
    val raw = value.toString
    val pctx = ParseCtx(dataset, stage, runId, s"$dataset@${key.toString}")
    val excerpt = excerptOf(raw)
    parse(raw, pctx) match
      case Left(r) =>
        reject(Rejects.of(r.reason, r.detail, dataset, r.recordId, excerpt, stage, runId))
      case Right(p) =>
        count(Ctr.Accepted)
        p.entries.foreach((dir, id, json) => emit(s"$dir\t$id", json))
        p.rejects.foreach(r =>
          rejectPart(Rejects.of(r.reason, r.detail, dataset, r.recordId, excerpt, stage, runId))
        )

  /** The raw text kept in a reject excerpt. */
  protected def excerptOf(raw: String): String = raw

final class DblpMapper extends SourceMapper("dblp", Stages.DblpExtract, Parsers.dblp):
  override protected def excerptOf(raw: String): String =
    raw.stripPrefix(Parsers.TruncatedPrefix).stripPrefix(Parsers.ForeignPrefix)

final class OpenAlexMapper
    extends SourceMapper("openalex", Stages.ExternalNormalize, Parsers.openAlex)
final class CrossrefMapper
    extends SourceMapper("crossref", Stages.ExternalNormalize, Parsers.crossref)
final class OrcidMapper extends SourceMapper("orcid", Stages.ExternalNormalize, Parsers.orcid)

/** Keyed de-duplication into `<dir>/part-r-*` (jobs 1, 2, and 7). */
final class DedupReducer extends BaseReducer:
  override protected def handle(kind: String, id: String, payloads: Iterator[String]): Unit =
    val stage = Stages.all.find(_.name == conf.get(Conf.StageName)).getOrElse(Stages.Export)
    Logic.dedup(kind, id, payloads, stage, runId, sink)

/** Typed decode with core validation where a validator exists; a failure becomes a reject. */
abstract class StageMapper(stage: Stage) extends BaseMapper:
  protected def decodeOr[A: ReadWriter](line: String, key: Text)(
      validate: A => List[String]
  ): Option[A] =
    scala.util
      .Try(read[A](line))
      .toEither
      .left
      .map(e => List(String.valueOf(e.getMessage)))
      .flatMap { a =>
        validate(a) match
          case Nil => Right(a)
          case es => Left(es)
      } match
      case Right(a) => Some(a)
      case Left(es) =>
        count(Ctr.Input)
        val (ds, rid) = Logic.sourceOf(line)
        val recordId = if rid == "unknown" then s"$inputDir@${key.toString}" else rid
        reject(
          Rejects.of(
            Reasons.SchemaFailure,
            es.mkString("; ").take(300),
            ds,
            recordId,
            line,
            stage,
            runId
          )
        )
        None
  protected def accept(): Unit =
    count(Ctr.Input)
    count(Ctr.Accepted)
  protected def none[A]: A => List[String] = _ => Nil

// ------------------------------------------------------------------ job 3: identifiers

final class IdentifierMapper extends StageMapper(Stages.Identifiers):
  override def map(key: Text, value: Text, c: MapCtx): Unit =
    val line = value.toString
    decodeOr[ExternalIdV1](line, key)(none).foreach { x =>
      Identifiers.normalize(x.scheme, x.rawValue) match
        case None =>
          count(Ctr.Input)
          reject(
            Rejects.of(
              Reasons.InvalidIdentifier,
              s"${x.scheme} value '${x.rawValue}' on ${x.entityId}",
              x.provenance.sourceDatasetId,
              x.provenance.sourceRecordId,
              line,
              Stages.Identifiers,
              runId
            )
          )
        case Some(v) =>
          accept()
          emit("identifiers\t" + Identifiers.key(x.scheme, v), line)
    }

final class IdentifierReducer extends BaseReducer:
  override protected def handle(kind: String, id: String, payloads: Iterator[String]): Unit =
    Logic.identifier(id, payloads, runId, sink)

// ------------------------------------------------------------------ job 6: publication teams

final class TeamMapper extends StageMapper(Stages.Teams):
  override def map(key: Text, value: Text, c: MapCtx): Unit =
    val line = value.toString
    inputDir match
      case "works" =>
        decodeOr[WorkRecord](line, key)(summon[Validator[WorkRecord]].errors).foreach { w =>
          accept()
          emit("teams\t" + w.workId.value, Logic.workPayload(line))
        }
      case _ =>
        decodeOr[AuthorMention](line, key)(summon[Validator[AuthorMention]].errors).foreach { m =>
          accept()
          emit("teams\t" + m.workId.value, Logic.mentionPayload(m.position, line))
        }

final class TeamReducer extends BaseReducer:
  override protected def handle(kind: String, id: String, payloads: Iterator[String]): Unit =
    val cfg = Logic.TeamCfg(
      conf.getInt(Conf.GiantThreshold, Conf.DefaultGiantThreshold),
      conf.getBoolean(Conf.GiantEmitPairs, false),
      conf.getInt(Conf.MaxCoauthorContext, Conf.DefaultMaxCoauthorContext)
    )
    Logic.team(id, payloads, cfg, runId, sink)

// ------------------------------------------------------------------ job 4: blocking

final class BlockMapper extends StageMapper(Stages.Blocking):
  override def map(key: Text, value: Text, c: MapCtx): Unit =
    val line = value.toString
    val member = inputDir match
      case "works" =>
        decodeOr[WorkRecord](line, key)(summon[Validator[WorkRecord]].errors).map(Logic.memberOf)
      case _ => decodeOr[MentionContextV1](line, key)(none).map(Logic.memberOf)
    member.foreach { m0 =>
      val m = m0.copy(provenance = Prov.restage(m0.provenance, Stages.Blocking, runId))
      Blocking.keys(m) match
        case Nil =>
          count(Ctr.Input)
          reject(
            Rejects.of(
              Reasons.MissingKey,
              s"no blocking key for ${m.kind} ${m.memberId}",
              m.provenance.sourceDatasetId,
              m.provenance.sourceRecordId,
              line,
              Stages.Blocking,
              runId
            )
          )
        case ks =>
          accept()
          val json = upickle.default.write(m)
          ks.foreach(k => emit("blocks\t" + k, json))
    }

final class BlockReducer extends BaseReducer:
  override protected def handle(kind: String, id: String, payloads: Iterator[String]): Unit =
    Logic.block(id, payloads, conf.getInt(Conf.BlockCap, Conf.DefaultBlockCap), runId, sink)

// ------------------------------------------------------------------ job 5: candidates

final class CandidateMapper extends StageMapper(Stages.Candidates):
  private lazy val mapSink: Sink = new Sink:
    def write(dir: String, json: String): Unit = ()
    def count(name: String, n: Long): Unit = CandidateMapper.this.count(name, n)
  override def map(key: Text, value: Text, c: MapCtx): Unit =
    decodeOr[BlockV1](value.toString, key)(none).foreach { b =>
      accept()
      Logic.coBlocked(b, mapSink).foreach { cb =>
        emit(
          s"candidates\t${cb.left.kind}\t${cb.left.memberId}\t${cb.right.memberId}",
          upickle.default.write(cb)
        )
      }
    }

final class CandidateReducer extends BaseReducer:
  override protected def handle(kind: String, id: String, payloads: Iterator[String]): Unit =
    Logic.candidate(payloads, runId, sink)

// ------------------------------------------------------------------ job 7: graph export

/** Re-keys every graph-bound record by (type, id); partitions by a stable hash of that key. */
final class ExportMapper extends StageMapper(Stages.Export):
  override def map(key: Text, value: Text, c: MapCtx): Unit =
    val line = value.toString
    val dir = inputDir
    val id: Option[String] = dir match
      case "works" =>
        decodeOr[WorkRecord](line, key)(summon[Validator[WorkRecord]].errors).map(_.workId.value)
      case "mentions" =>
        decodeOr[AuthorMention](line, key)(summon[Validator[AuthorMention]].errors).map(_.mentionId)
      case "teams" =>
        decodeOr[PublicationTeam](line, key)(summon[Validator[PublicationTeam]].errors)
          .map(_.workId.value)
      case "pairs" =>
        decodeOr[PairCandidateV1](line, key)(p =>
          summon[Validator[CoauthorPairCandidate]].errors(p.candidate)
        )
          .map(p => s"${p.candidate.workId.value}|${p.mentionA}|${p.mentionB}")
      case "topics" => decodeOr[Topic](line, key)(summon[Validator[Topic]].errors).map(_.topicId)
      case "institutions" =>
        decodeOr[Institution](line, key)(summon[Validator[Institution]].errors).map(_.institutionId)
      case other => throw new IllegalStateException(s"export: unexpected input directory '$other'")
    id.foreach { i =>
      accept()
      emit(s"$dir\t$i", line)
    }
