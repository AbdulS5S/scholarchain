package scholarchain.er.review

import java.nio.file.Path
import scholarchain.core.*
import scholarchain.er.adjudication.AdjudicationConfig
import scholarchain.er.features.Features
import scholarchain.er.model.{EntityRecord, Kinds}
import scholarchain.er.normalize.{Names, Text}
import scholarchain.er.policy.{Band, Policies}
import scholarchain.er.resolve.*

/** Builds core [[MatchCandidateV1]] pairs from sample records (sample-scale blocking). */
object CandidateBuilder:
  val Exhaustive: String = "sample-exhaustive-v1"

  /** Candidate ID from core [[CandidateId.derive]] (order-canonical), the same formula Hadoop uses
    * for `MatchCandidateV1.candidateId`, so queue and gold IDs join Hadoop candidates. Member IDs
    * are the core mention ID (researcher) or core work ID value (work), as in Hadoop.
    */
  def candidateId(kind: String, a: String, b: String): String = CandidateId.derive(kind, a, b)

  /** Blocking keys shared by both records. Researcher: normalized family name. Work: year and first
    * title token. Because samples are tiny, pairs sharing no key are still emitted with the
    * explicit key [[Exhaustive]] so nothing is hidden from review.
    */
  def blockKeys(l: EntityRecord, r: EntityRecord): List[String] =
    val keys =
      if l.kind == Kinds.Researcher then
        val (a, b) = (Names.parse(l.name).family, Names.parse(r.name).family)
        Option.when(a.nonEmpty && a == b)(s"researcher-family:$a").toList
      else
        val y = for ya <- l.year; yb <- r.year if ya == yb yield s"work-year:$ya"
        val (ta, tb) =
          (Text.tokens(Text.stripMarkup(l.name)), Text.tokens(Text.stripMarkup(r.name)))
        val t = for a <- ta.headOption; b <- tb.headOption if a == b yield s"work-title-first:$a"
        y.toList ++ t.toList
    if keys.isEmpty then List(Exhaustive) else keys

  def build(records: List[EntityRecord]): List[ResolutionInput] =
    Kinds.All.toList.sorted.flatMap { kind =>
      val rs = records.filter(_.kind == kind).sortBy(_.entityId)
      val policy = Policies.forKind(kind)
      for
        (l, i) <- rs.zipWithIndex
        r <- rs.drop(i + 1)
      yield
        val f = Features.compute(
          kind,
          Features.Ctx(
            l,
            EntityRecord.normalizedIds(l),
            policy.reliabilityOf(l.provenance.sourceDatasetId)
          ),
          Features.Ctx(
            r,
            EntityRecord.normalizedIds(r),
            policy.reliabilityOf(r.provenance.sourceDatasetId)
          )
        )
        val cand = MatchCandidateV1(
          SchemaVersions.V1,
          candidateId(kind, l.entityId, r.entityId),
          kind,
          l.entityId,
          r.entityId,
          blockKeys(l, r),
          Features.present(f),
          Features.Version,
          List(l.provenance, r.provenance)
        )
        ResolutionInput(cand, l, r)
    }

/** One review-queue entry: an UNLABELED candidate pair with full source traceability. */
final case class QueueEntry(
    position: Int,
    stratum: String,
    split: String,
    selection: String,
    joinable: Option[String], // None = joinable to Hadoop; Some(reason) = not joinable
    resolution: ResolutionV1,
    left: EntityRecord,
    right: EntityRecord
)

/** Deterministic BLIND review queue (`review-queue-v2`) plus an analysis sidecar.
  *
  * Selection (uses no labels): every pair whose category is not `rejected` or whose score band is
  * not `reject` (so every conflict, accept, and unresolved pair) is `mandatory`. The remaining
  * (rejected, reject-band) pairs supply `filler`: `max(target - mandatory, rejectFloor)` of them,
  * so recall can always be checked against rejected pairs. Per stratum `kind|path|reject`, entries
  * are sorted by candidate ID and Fisher-Yates shuffled with `java.util.Random(seed XOR
  * stratumSeed)`, then taken round-robin over sorted strata.
  *
  * Order (blind): the selected candidate IDs are sorted and Fisher-Yates shuffled with
  * `java.util.Random(seed XOR orderSeed)`. The order depends only on the ID set and the seed, never
  * on stratum, path, or score. Position, stratum, path, score, band, block keys, split, and Hadoop
  * joinability live only in the sidecar keyed by `candidate_id`.
  *
  * Split (Law 6): `calibration` when `digest("er-split:v1", [seed, candidateId])` mod 10 < 3,
  * otherwise `evaluation`.
  */
object ReviewQueue:
  val Version: String = "review-queue-v2"
  val Seed: Long = 20261124L
  val Target: Int = 200
  val RejectFloor: Int = 50
  val OutputPath: String = "modules/entity-resolution/gold/review-queue-v2.jsonl"
  val MetaPath: String = "modules/entity-resolution/gold/review-queue-v2.meta.jsonl"
  val GoldPath: String = "modules/entity-resolution/gold/gold-v2.jsonl"
  val SubsetVersion: String = "review-queue-v2-200"
  val SubsetSize: Int = 200
  val SubsetFloor: Int = 5
  val SubsetRejectCap: Int = 25
  val SubsetPath: String = "modules/entity-resolution/gold/review-queue-v2-200.jsonl"
  val SubsetMetaPath: String = "modules/entity-resolution/gold/review-queue-v2-200.meta.jsonl"
  val SubsetGoldPath: String = "modules/entity-resolution/gold/gold-v2-200.jsonl"

  /** Top-level keys of a blind line; nothing else is allowed. */
  val BlindKeys: List[String] =
    List("candidate_id", "kind", "left", "right", "label", "reviewer", "reviewed_at")

  /** Feature version of the frozen, human-labeled v2 queue generation run. Pinned so the queue's
    * `run_id` (recorded in the committed sidecars that the gold labels join to) stays stable when
    * [[Features.Version]] moves; the committed-equals-regenerated tests prove the queue content is
    * unchanged under the current features.
    */
  val QueueFeatureVersion: String = "er-features-v1"

  def runManifest(root: Path, seed: Long): RunManifest =
    RunManifest(
      SchemaVersions.V1,
      s"$Version/${Resolver.StageVersion}/$QueueFeatureVersion",
      StableHash.sha256Hex(
        List(Policies.ResearcherV1.version, Policies.WorkV1.version, seed.toString).mkString("|")
      ),
      SampleLoader.snapshotIds(root),
      seed
    )

  def config(runId: RunId): ResolveConfig =
    ResolveConfig(runId, Policies.ResearcherV1, Policies.WorkV1, AdjudicationConfig.Disabled)

  def split(seed: Long, candidateId: String): String =
    val h = StableHash.digest("er-split:v1", Seq(seed.toString, candidateId))
    if java.lang.Long.parseLong(h.take(8), 16) % 10 < 3 then "calibration" else "evaluation"

  def band(r: ResolutionV1): String = Policies.forKind(r.kind).band(r.decision.score).wire

  def stratum(r: ResolutionV1): String = s"${r.kind}|${r.path}|${band(r)}"

  def mandatory(r: ResolutionV1): Boolean =
    r.category != Category.Rejected.wire || band(r) != Band.Reject.wire

  /** Why Hadoop can never emit this pair (None = same member IDs and formula as Hadoop). */
  def hadoopJoin(l: EntityRecord, r: EntityRecord): Option[String] =
    val prefix = if l.kind == Kinds.Researcher then "mention:" else "work:"
    if !l.entityId.startsWith(prefix) || !r.entityId.startsWith(prefix) then
      Some("member-id-not-hadoop")
    else if l.kind == Kinds.Researcher && l.workId == r.workId then Some("same-work-pair")
    else None

  private def seeded(seed: Long, domain: String, tag: String): java.util.Random =
    new java.util.Random(
      seed ^ java.lang.Long.parseLong(StableHash.digest(domain, Seq(tag)).take(15), 16)
    )

  def shuffle[A](xs: List[A], rnd: java.util.Random): List[A] =
    val a = xs.toArray[Any]
    for i <- a.indices.reverse if i > 0 do
      val j = rnd.nextInt(i + 1)
      val t = a(i); a(i) = a(j); a(j) = t
    a.toList.asInstanceOf[List[A]]

  /** Blind order: a seeded shuffle of the sorted candidate IDs (no other input). */
  def order(ids: List[String], seed: Long, domain: String = "er-queue-order:v2"): List[String] =
    shuffle(ids.sorted, seeded(seed, domain, "order"))

  /** Largest-remainder apportionment of `n` over weights (ties: lower index first). */
  private def apportion(n: Int, weights: List[Int]): List[Int] =
    val total = weights.sum
    if total == 0 then weights.map(_ => 0)
    else
      val exact = weights.map(w => n.toLong * w)
      val base = exact.map(e => (e / total).toInt)
      val extra = exact.zipWithIndex
        .sortBy((e, i) => (-(e % total), i))
        .take(n - base.sum)
        .map(_._2)
        .toSet
      base.zipWithIndex.map((b, i) => if extra(i) then b + 1 else b)

  /** Per-stratum quotas for the subset (uses no labels; strata are system predictions only).
    *
    *   1. Kind quota: `n` apportioned over kinds by queue size (largest remainder).
    *   1. Capacity per stratum: its size, except reject-band strata are capped at `rejectCap`.
    *   1. Floor per stratum: `min(capacity, floor)`.
    *   1. Rest of the kind quota apportioned over strata by `capacity - floor` (largest remainder,
    *      ties by stratum name).
    */
  def subsetQuotas(
      strataSizes: Map[String, Int],
      n: Int,
      floor: Int = SubsetFloor,
      rejectCap: Int = SubsetRejectCap
  ): Map[String, Int] =
    val byKind =
      strataSizes.toList.sortBy(_._1).groupBy(_._1.takeWhile(_ != '|')).toList.sortBy(_._1)
    val kindQ = apportion(n, byKind.map(_._2.map(_._2).sum))
    byKind
      .zip(kindQ)
      .flatMap { case ((_, ss), q) =>
        val cap = ss
          .map((s, k) => if s.endsWith(s"|${Band.Reject.wire}") then math.min(k, rejectCap) else k)
        val fl = cap.map(math.min(_, floor))
        require(cap.sum >= q && fl.sum <= q, s"subset quota $q infeasible for $ss")
        val rest = apportion(q - fl.sum, cap.zip(fl).map(_ - _))
        ss.map(_._1).zip(fl.zip(rest).map(_ + _))
      }
      .toMap

  /** Deterministic stratified subset of a generated queue. Each stratum is sorted by candidate ID,
    * shuffled with `java.util.Random(seed XOR stratumSeed("er-subset:v1"))`, and its quota taken
    * from the front. The blind order is a fresh seeded shuffle of the chosen IDs (domain
    * `er-queue-order:v2-200`). Blind lines are byte-identical to the source queue; sidecar lines
    * differ only in `queue_version` and `position`.
    */
  def subset(g: Generated, n: Int = SubsetSize, seed: Long = Seed): Generated =
    val groups = g.entries.groupBy(_.stratum)
    val quotas = subsetQuotas(groups.view.mapValues(_.size).toMap, n)
    val chosen = groups.toList.sortBy(_._1).flatMap { (s, es) =>
      shuffle(es.sortBy(_.resolution.candidateId), seeded(seed, "er-subset:v1", s)).take(quotas(s))
    }
    val byId = chosen.map(e => e.resolution.candidateId -> e).toMap
    val entries = order(byId.keys.toList, seed, "er-queue-order:v2-200").zipWithIndex.map {
      (id, pos) => byId(id).copy(position = pos)
    }
    Generated(
      entries.map(toJson),
      entries.map(toMetaJson(_, seed, g.runId, SubsetVersion)),
      entries,
      g.totalPairs,
      g.runId
    )

  def build(
      inputs: List[ResolutionInput],
      resolutions: List[ResolutionV1],
      seed: Long,
      target: Int,
      rejectFloor: Int = RejectFloor
  ): List[QueueEntry] =
    val byId = inputs.map(i => i.candidate.candidateId -> i).toMap
    val (must, rest) = resolutions.sortBy(_.candidateId).partition(mandatory)
    val strata = rest.groupBy(stratum).toList.sortBy(_._1).map { (s, rs) =>
      shuffle(rs.sortBy(_.candidateId), seeded(seed, "er-stratum:v1", s))
    }
    val maxLen = strata.map(_.size).maxOption.getOrElse(0)
    val filler = (0 until maxLen).toList
      .flatMap(k => strata.flatMap(_.lift(k)))
      .take(math.max(target - must.size, rejectFloor))
    val selected =
      (must.map(_ -> "mandatory") ++ filler.map(_ -> "filler")).map((r, s) =>
        r.candidateId -> (r, s)
      )
    val sel = selected.toMap
    order(selected.map(_._1), seed).zipWithIndex.map { (id, pos) =>
      val (r, how) = sel(id)
      val in = byId(id)
      QueueEntry(
        pos,
        stratum(r),
        split(seed, id),
        how,
        hadoopJoin(in.left, in.right),
        r,
        in.left,
        in.right
      )
    }

  private def opt[A](o: Option[A])(f: A => ujson.Value): ujson.Value = o.fold(ujson.Null)(f)

  private def side(e: EntityRecord): ujson.Obj = ujson.Obj(
    "entity_id" -> e.entityId,
    "source_dataset_id" -> e.provenance.sourceDatasetId,
    "source_record_id" -> e.provenance.sourceRecordId,
    "name_or_title" -> e.name,
    "work_id" -> e.workId,
    "year" -> opt(e.year)(ujson.Num(_)),
    "venue" -> opt(e.venue)(ujson.Str(_)),
    "affiliation" -> opt(e.affiliation)(ujson.Str(_)),
    "coauthors" -> ujson.Arr.from(e.coauthors.map(ujson.Str(_))),
    "external_ids" -> ujson.Obj.from(
      e.externalIds.toList.sortBy(_._1).map((k, v) => k -> ujson.Str(v))
    )
  )

  /** Blind labelling line: record contents and empty label slot only. */
  def toJson(e: QueueEntry): String =
    val r = e.resolution
    ujson.write(
      ujson.Obj(
        "candidate_id" -> r.candidateId,
        "kind" -> r.kind,
        "left" -> side(e.left),
        "right" -> side(e.right),
        "label" -> ujson.Null,
        "reviewer" -> ujson.Null,
        "reviewed_at" -> ujson.Null
      )
    )

  /** Analysis sidecar line, keyed by `candidate_id`. Never shown to the labeller. */
  def toMetaJson(e: QueueEntry, seed: Long, runId: RunId, version: String = Version): String =
    val r = e.resolution
    ujson.write(
      ujson.Obj(
        "candidate_id" -> r.candidateId,
        "kind" -> r.kind,
        "queue_version" -> version,
        "seed" -> ujson.Str(seed.toString),
        "run_id" -> runId.value,
        "position" -> e.position,
        "selection" -> e.selection,
        "stratum" -> e.stratum,
        "path" -> r.path,
        "category" -> r.category,
        "score_band" -> band(r),
        "score" -> r.decision.score,
        "block_keys" -> ujson.Arr.from(r.blockKeys.map(ujson.Str(_))),
        "policy_version" -> r.decision.policyVersion,
        "split" -> e.split,
        "joinable_to_hadoop" -> e.joinable.isEmpty,
        "non_joinable_reason" -> opt(e.joinable)(ujson.Str(_))
      )
    )

  final case class Generated(
      blind: List[String],
      meta: List[String],
      entries: List[QueueEntry],
      totalPairs: Int,
      runId: RunId
  )

  /** Loads samples, resolves without an adjudicator, and returns the blind and sidecar lines. */
  def generate(root: Path, seed: Long = Seed, target: Int = Target): Generated =
    val manifest = runManifest(root, seed)
    val runId = manifest.runId
    val inputs = CandidateBuilder.build(SampleLoader.loadAll(root, runId))
    val batch = Resolver
      .resolveAll(inputs, config(runId), None, scholarchain.er.adjudication.AdjudicationCache.Empty)
      .fold(e => throw new IllegalStateException(e.mkString("; ")), identity)
    val entries = build(inputs, batch.resolutions, seed, target)
    Generated(
      entries.map(toJson),
      entries.map(toMetaJson(_, seed, runId)),
      entries,
      inputs.size,
      runId
    )

/** `sbt "entityResolution/runMain scholarchain.er.review.ReviewQueueMain"`: writes the blind queue
  * and sidecar.
  */
object ReviewQueueMain:
  def main(args: Array[String]): Unit =
    val root = SampleLoader
      .findRepoRoot(Path.of(args.headOption.getOrElse(".")))
      .getOrElse(throw new IllegalStateException("datasets/samples not found"))
    val g = ReviewQueue.generate(root)
    def write(rel: String, lines: List[String]) =
      java.nio.file.Files.writeString(root.resolve(rel), lines.map(_ + "\n").mkString)
    write(ReviewQueue.OutputPath, g.blind)
    write(ReviewQueue.MetaPath, g.meta)
    val sub = ReviewQueue.subset(g)
    write(ReviewQueue.SubsetPath, sub.blind)
    write(ReviewQueue.SubsetMetaPath, sub.meta)
    println(
      s"review-queue: wrote subset ${sub.entries.size} to ${ReviewQueue.SubsetPath} and ${ReviewQueue.SubsetMetaPath}"
    )
    sub.entries
      .groupBy(_.stratum)
      .toList
      .sortBy(_._1)
      .foreach((s, xs) => println(s"subset stratum $s = ${xs.size}"))
    sub.entries
      .groupBy(_.resolution.kind)
      .toList
      .sortBy(_._1)
      .foreach((s, xs) => println(s"subset kind $s = ${xs.size}"))
    val es = g.entries
    println(
      s"review-queue: wrote ${es.size} of ${g.totalPairs} pairs (target ${ReviewQueue.Target}) to ${ReviewQueue.OutputPath} and ${ReviewQueue.MetaPath}"
    )
    println(s"review-queue: seed=${ReviewQueue.Seed}")
    def counts(label: String, f: QueueEntry => String) =
      es.groupBy(f).toList.sortBy(_._1).foreach((s, xs) => println(s"$label $s = ${xs.size}"))
    counts("kind", _.resolution.kind)
    counts("selection", _.selection)
    counts("stratum", _.stratum)
    counts("split", _.split)
    counts("joinable_to_hadoop", e => e.joinable.fold("true")(r => s"false($r)"))
