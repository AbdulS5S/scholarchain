package scholarchain.hadoop

import scala.collection.mutable.ListBuffer
import scholarchain.core.*
import upickle.default.{read, write}

/** Pure reduce-side logic. Each function receives one group's payloads in sorted order and writes
  * through a [[Sink]]; it never holds state across groups.
  */
object Logic:

  /** Best-effort source identity of any stage record (object or list `provenance`). */
  def sourceOf(payload: String): (String, String) =
    scala.util
      .Try {
        val p = ujson.read(payload).obj("provenance") match
          case a: ujson.Arr => a.value.head
          case o => o
        (p.obj("sourceDatasetId").str, p.obj("sourceRecordId").str)
      }
      .getOrElse(("unknown", "unknown"))

  private def conflict(
      dir: String,
      id: String,
      loser: String,
      kept: String,
      stage: Stage,
      runId: RunId,
      sink: Sink
  ): Unit =
    val (ds, rid) = sourceOf(loser)
    sink.count(Ctr.Conflict)
    sink.count(Ctr.ReduceRejected)
    sink.count(Ctr.reason(Reasons.ConflictingDuplicate))
    sink.write(
      Dirs.Rejects,
      write(
        Rejects.of(
          Reasons.ConflictingDuplicate,
          s"$dir key '$id' kept payload sha256 ${StableHash.sha256Hex(kept).take(16)}",
          ds,
          rid,
          loser,
          stage,
          runId
        )
      )
    )

  /** Keyed de-duplication: the smallest payload is written; identical payloads are merged
    * (DUPLICATE); different payloads under the same key are rejected (CONFLICT).
    */
  def dedup(
      dir: String,
      id: String,
      payloads: Iterator[String],
      stage: Stage,
      runId: RunId,
      sink: Sink
  ): Unit =
    var kept: Option[String] = None
    payloads.foreach { p =>
      sink.count(Ctr.ReduceIn)
      kept match
        case None =>
          kept = Some(p)
          sink.write(dir, p)
          sink.count(Ctr.ReduceOut)
        case Some(k) if k == p =>
          sink.count(Ctr.Duplicate)
          sink.count(Ctr.ReduceMerged)
        case Some(k) => conflict(dir, id, p, k, stage, runId, sink)
    }

  /** One identifier key. Refs are de-duplicated by (entityType, entityId). A conflict is two
    * different work or profile entities from the same source dataset sharing the key; mentions
    * sharing an ORCID or author ID are expected (one person, many papers) and are links.
    *
    * Counter semantics: each input ref is REDUCE_IN; a distinct ref kept in the key's `refs` list
    * is REDUCE_OUT and a repeated (entityType, entityId) ref is REDUCE_MERGED. REDUCE_OUT therefore
    * counts refs carried in the output, not lines: the job writes exactly one `identifiers` line
    * per key (one reduce group), holding every kept ref.
    */
  def identifier(key: String, payloads: Iterator[String], runId: RunId, sink: Sink): Unit =
    val refs = ListBuffer.empty[IdentifierRef]
    payloads.foreach { p =>
      sink.count(Ctr.ReduceIn)
      val x = read[ExternalIdV1](p)
      if refs.exists(r => r.entityType == x.entityType && r.entityId == x.entityId) then
        sink.count(Ctr.Duplicate)
        sink.count(Ctr.ReduceMerged)
      else
        refs += IdentifierRef(x.entityType, x.entityId, x.provenance)
        sink.count(Ctr.ReduceOut)
    }
    val rs = refs.toList
    val datasets = rs.map(_.provenance.sourceDatasetId).distinct
    val isConflict = rs
      .filter(_.entityType != "mention")
      .groupBy(r => (r.entityType, r.provenance.sourceDatasetId))
      .exists(_._2.map(_.entityId).distinct.size > 1)
    if datasets.size > 1 then sink.count(Ctr.CrossSourceLink)
    if isConflict then sink.count(Ctr.Conflict)
    val sep = key.indexOf(':')
    sink.write(
      "identifiers",
      write(
        IdentifierKeyV1(
          HadoopFormats.V1,
          key,
          key.take(sep),
          key.drop(sep + 1),
          rs,
          rs.map(r => (r.entityType, r.entityId)).distinct.size,
          datasets.size > 1,
          isConflict,
          rs.map(r => Prov.restage(r.provenance, Stages.Identifiers, runId)).distinct
        )
      )
    )

  final case class TeamCfg(giantThreshold: Int, giantEmitPairs: Boolean, maxCoauthorContext: Int)

  /** Team-job payload encodings: the work sorts first, then mentions by position. */
  def workPayload(json: String): String = "0|" + json
  def mentionPayload(position: Int, json: String): String = f"1|$position%08d|$json"

  /** One work: PublicationTeam, AuthorshipRecords, MentionContexts, pair candidates, giant report.
    */
  def team(
      workKey: String,
      payloads: Iterator[String],
      cfg: TeamCfg,
      runId: RunId,
      sink: Sink
  ): Unit =
    var workJson: Option[String] = None
    val mentions = ListBuffer.empty[(String, AuthorMention)]
    val st = Stages.Teams
    payloads.foreach { p =>
      sink.count(Ctr.ReduceIn)
      if p.startsWith("0|") then
        val j = p.drop(2)
        workJson match
          case None => workJson = Some(j)
          case Some(k) if k == j => sink.count(Ctr.Duplicate); sink.count(Ctr.ReduceMerged)
          case Some(k) => conflict("works", workKey, j, k, st, runId, sink)
      else
        val j = p.drop(11)
        val m = read[AuthorMention](j)
        mentions.lastOption match
          case Some((prev, _)) if prev == j =>
            sink.count(Ctr.Duplicate); sink.count(Ctr.ReduceMerged)
          case Some((_, pm)) if pm.position == m.position =>
            sink.count(Ctr.ReduceRejected)
            sink.count(Ctr.reason(Reasons.DuplicatePosition))
            sink.write(
              Dirs.Rejects,
              write(
                Rejects.of(
                  Reasons.DuplicatePosition,
                  s"position ${m.position} already taken by ${pm.mentionId}",
                  m.provenance.sourceDatasetId,
                  m.provenance.sourceRecordId,
                  j,
                  st,
                  runId
                )
              )
            )
          case _ => mentions += ((j, m))
    }
    workJson.map(s => read[WorkRecord](s)) match
      case None =>
        mentions.foreach { (j, m) =>
          sink.count(Ctr.ReduceRejected)
          sink.count(Ctr.MissingKey)
          sink.count(Ctr.reason(Reasons.MissingWork))
          sink.write(
            Dirs.Rejects,
            write(
              Rejects.of(
                Reasons.MissingWork,
                s"no work record for ${m.workId.value}",
                m.provenance.sourceDatasetId,
                m.provenance.sourceRecordId,
                j,
                st,
                runId
              )
            )
          )
        }
      case Some(w) => emitTeam(w, mentions.toList.map(_._2), cfg, runId, sink)

  private def emitTeam(
      w: WorkRecord,
      ms: List[AuthorMention],
      cfg: TeamCfg,
      runId: RunId,
      sink: Sink
  ): Unit =
    val st = Stages.Teams
    val wp = Prov.restage(w.provenance, st, runId)
    val withIds = ms.map(m => m -> Mentions.researcherId(m))
    val members = withIds
      .foldLeft(Vector.empty[Pairs.Member]) { case (acc, (m, rid)) =>
        if acc.exists(_.researcherId == rid) then
          sink.count(Ctr.Duplicate)
          acc
        else acc :+ Pairs.Member(rid, m.mentionId, m.position)
      }
      .toList
    sink.write(
      "teams",
      write(
        PublicationTeam(SchemaVersions.V1, w.workId, members.map(_.researcherId), w.year, List(wp))
      )
    )
    sink.count(Ctr.ReduceOut)
    withIds.foreach { (m, rid) =>
      val mp = Prov.restage(m.provenance, st, runId)
      sink.write(
        "authorships",
        write(AuthorshipRecord(SchemaVersions.V1, w.workId, rid, m.mentionId, m.position, mp))
      )
      val co = ms.filter(_.mentionId != m.mentionId).take(cfg.maxCoauthorContext).map(_.rawName)
      sink.write(
        "contexts",
        write(
          MentionContextV1(
            HadoopFormats.V1,
            m.mentionId,
            w.workId,
            rid,
            m.position,
            m.rawName,
            co,
            w.year,
            w.venueId,
            m.affiliationRaw,
            m.orcid,
            mp
          )
        )
      )
      sink.count(Ctr.ReduceOut)
    }
    val n = members.size
    val giant = n > cfg.giantThreshold
    if giant then
      sink.count(Ctr.OversizeTeam)
      sink.write(
        "giant",
        write(
          GiantTeamV1(
            HadoopFormats.V1,
            w.workId,
            n,
            cfg.giantThreshold,
            Pairs.potential(n),
            cfg.giantEmitPairs,
            wp
          )
        )
      )
    if giant && !cfg.giantEmitPairs then sink.count(Ctr.PairsSuppressed, Pairs.potential(n))
    else
      val pairs = Pairs.of(members, w.workId, w.year, wp)
      pairs.foreach(p => sink.write("pairs", write(p)))
      sink.count(Ctr.PairsEmitted, pairs.size.toLong)

  /** One block: the first `cap` members (sorted) are kept; the rest are written to `rejects/` with
    * reason `block_overflow` and counted, never silently dropped.
    */
  def block(
      blockKey: String,
      payloads: Iterator[String],
      cap: Int,
      runId: RunId,
      sink: Sink
  ): Unit =
    val kept = ListBuffer.empty[(String, BlockMemberV1)]
    var overflow = 0
    payloads.foreach { p =>
      sink.count(Ctr.ReduceIn)
      if kept.lastOption.exists(_._1 == p) then
        sink.count(Ctr.Duplicate)
        sink.count(Ctr.ReduceMerged)
      else if kept.size < cap then
        kept += ((p, read[BlockMemberV1](p)))
        sink.count(Ctr.ReduceOut)
      else
        val m = read[BlockMemberV1](p)
        sink.count(Ctr.ReduceRejected)
        sink.count(Ctr.BlockOverflowMembers)
        sink.count(Ctr.reason(Reasons.BlockOverflow))
        sink.write(
          Dirs.Rejects,
          write(
            Rejects.of(
              Reasons.BlockOverflow,
              s"block '$blockKey' member ${m.memberId} rank ${cap + overflow} >= cap $cap",
              m.provenance.sourceDatasetId,
              m.provenance.sourceRecordId,
              m.memberId,
              Stages.Blocking,
              runId
            )
          )
        )
        overflow += 1
    }
    if overflow > 0 then sink.count(Ctr.OversizeBlock)
    val ms = kept.toList.map(_._2)
    val kind = if blockKey.startsWith("r") then Blocking.Researcher else Blocking.Work
    sink.write(
      "blocks",
      write(
        BlockV1(
          HadoopFormats.V1,
          blockKey,
          kind,
          ms,
          ms.size + overflow,
          overflow,
          cap,
          ms.map(m => Prov.restage(m.provenance, Stages.Blocking, runId)).distinct
        )
      )
    )

  /** Co-blocked pairs of one block, ordered by member ID; researcher pairs on the same work are
    * coauthors, not duplicates, and are skipped (counted).
    */
  def coBlocked(b: BlockV1, sink: Sink): List[CoBlockedV1] =
    val ms = b.members.sortBy(_.memberId).toVector
    (for
      i <- ms.indices.iterator
      j <- (i + 1 until ms.size).iterator
      if ms(i).memberId != ms(j).memberId
      keep = !(b.kind == Blocking.Researcher && ms(i).workId == ms(j).workId)
      _ = if !keep then sink.count(Ctr.SameWorkSkipped)
      if keep
    yield CoBlockedV1(b.blockKey, ms(i), ms(j))).toList

  /** One candidate pair (one reduce group): the first co-blocked occurrence becomes the single
    * written candidate (REDUCE_OUT); every further occurrence of the pair from another block is
    * folded into its `blockKeys` (REDUCE_MERGED), so REDUCE_OUT equals the lines written.
    */
  def candidate(payloads: Iterator[String], runId: RunId, sink: Sink): Unit =
    val all = payloads.zipWithIndex.map { (p, i) =>
      sink.count(Ctr.ReduceIn)
      sink.count(if i == 0 then Ctr.ReduceOut else Ctr.ReduceMerged)
      read[CoBlockedV1](p)
    }.toList
    all.headOption.foreach { first =>
      val (l, r) = (first.left, first.right)
      sink.write(
        "candidates",
        write(
          MatchCandidateV1(
            HadoopFormats.V1,
            Features.candidateId(l.kind, l.memberId, r.memberId),
            l.kind,
            l.memberId,
            r.memberId,
            all.map(_.blockKey).distinct.sorted,
            Features.of(l, r),
            HadoopFormats.FeatureVersion,
            List(l.provenance, r.provenance).map(Prov.restage(_, Stages.Candidates, runId))
          )
        )
      )
    }

  def memberOf(c: MentionContextV1): BlockMemberV1 =
    BlockMemberV1(
      HadoopFormats.V1,
      Blocking.Researcher,
      c.mentionId,
      c.workId.value,
      c.rawName,
      c.year,
      c.venue,
      c.affiliation,
      c.orcid,
      None,
      c.coauthorNames,
      c.provenance
    )

  def memberOf(w: WorkRecord): BlockMemberV1 =
    BlockMemberV1(
      HadoopFormats.V1,
      Blocking.Work,
      w.workId.value,
      w.workId.value,
      w.title,
      w.year,
      w.venueId,
      None,
      None,
      w.doi,
      Nil,
      w.provenance
    )
