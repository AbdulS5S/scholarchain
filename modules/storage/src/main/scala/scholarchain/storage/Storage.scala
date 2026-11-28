package scholarchain.storage

import scholarchain.core.*

/** Storage ports. Pure Scala; AWS SDK v2 adapters live in `scholarchain.storage.aws`. No port
  * exposes a delete operation: destructive operations are out of scope by policy.
  */
final case class RejectedRecord(key: String, reasonCode: String, detail: String)

/** Bounded exponential backoff: attempt n (1-based) waits min(maxDelay, base * 2^(n-1)). */
final case class RetryPolicy(maxAttempts: Int, baseDelayMs: Long, maxDelayMs: Long):
  require(maxAttempts >= 1 && baseDelayMs >= 0 && maxDelayMs >= baseDelayMs)
  def delayMs(attempt: Int): Long =
    math.min(maxDelayMs, baseDelayMs * (1L << math.min(attempt - 1, 20)))
  def run[A](sleep: Long => Unit)(op: => Either[String, A]): Either[String, A] =
    @annotation.tailrec
    def loop(n: Int): Either[String, A] = op match
      case r @ Right(_) => r
      case Left(e) if n >= maxAttempts => Left(s"exhausted $maxAttempts attempts: $e")
      case Left(_) => sleep(delayMs(n)); loop(n + 1)
    loop(1)
object RetryPolicy:
  val Default: RetryPolicy = RetryPolicy(maxAttempts = 5, baseDelayMs = 100, maxDelayMs = 5000)

private[storage] object EitherOps:
  def traverse[A, B](as: List[A])(f: A => Either[String, B]): Either[String, List[B]] =
    as.foldRight[Either[String, List[B]]](Right(Nil))((a, acc) =>
      f(a).flatMap(b => acc.map(b :: _))
    )

  /** Left to right, stopping at the first `Left`: use for side-effecting `f`. */
  def traverseInOrder[A, B](as: List[A])(f: A => Either[String, B]): Either[String, List[B]] =
    @annotation.tailrec
    def loop(rest: List[A], acc: List[B]): Either[String, List[B]] = rest match
      case Nil => Right(acc.reverse)
      case a :: tail =>
        f(a) match
          case Left(e) => Left(e)
          case Right(b) => loop(tail, b :: acc)
    loop(as, Nil)
  def cond(ok: Boolean, err: => String): Either[String, Unit] = if ok then Right(()) else Left(err)

// ---------------------------------------------------------------- S3 object store

enum Zone(val prefix: String):
  case Raw extends Zone("raw")
  case Curated extends Zone("curated")
  case Graph extends Zone("graph")
  case SemanticContext extends Zone("semantic-context")
  case Reports extends Zone("reports")
  case Logs extends Zone("logs")

final case class SourceRef(sourceDatasetId: String, sourceRecordId: String):
  def render: String = s"$sourceDatasetId/$sourceRecordId"
object SourceRef:
  /** Spark's `concat_ws("/", sourceDatasetId, sourceRecordId)` form; the first `/` splits. */
  def parse(s: String): Either[String, SourceRef] = s.indexOf('/') match
    case i if i > 0 && i < s.length - 1 => Right(SourceRef(s.take(i), s.drop(i + 1)))
    case _ => Left(s"malformed source record '$s' (want <dataset>/<record>)")

final case class ObjectMeta(
    key: String,
    contentSha256: String,
    runId: RunId,
    sourceRefs: List[SourceRef]
)

object ObjectKeys:
  /** Lowercase segment; `_` is allowed so Spark table names (`coauthor_edges`) map unchanged. */
  private val Segment = "^[a-z0-9][a-z0-9._-]*$".r

  /** `<zone>/<dataset>/v<schemaVersion>/run=<runId hash>/<name>`; deterministic. */
  def versioned(
      zone: Zone,
      dataset: String,
      schemaVersion: Int,
      runId: RunId,
      name: String
  ): Either[String, String] =
    for
      prefix <- datasetPrefix(zone, dataset, schemaVersion, runId)
      _ <- check("name", name)
    yield prefix + name

  /** `<zone>/<dataset>/v<schemaVersion>/run=<runId hash>/`: the S3 prefix of one dataset output. */
  def datasetPrefix(
      zone: Zone,
      dataset: String,
      schemaVersion: Int,
      runId: RunId
  ): Either[String, String] =
    for
      _ <- check("dataset", dataset)
      _ <- if schemaVersion >= 1 then Right(()) else Left(s"schemaVersion < 1: $schemaVersion")
    yield s"${zone.prefix}/$dataset/v$schemaVersion/run=${runHash(runId)}/"

  def runManifest(runId: RunId): String = s"${Zone.Reports.prefix}/runs/${runHash(runId)}.json"
  def runHash(runId: RunId): String = runId.value.stripPrefix("run:sc:v1:")
  private def check(what: String, s: String) =
    if Segment.matches(s) then Right(()) else Left(s"invalid key $what: '$s'")

enum PutOutcome:
  case Written, Unchanged
  case Conflict(existingSha256: String)

trait ObjectStore:
  /** Idempotent: same key and same content hash is `Unchanged`; different content is `Conflict`
    * (keys are versioned, so objects are never overwritten).
    */
  def putIfAbsent(meta: ObjectMeta, bytes: Array[Byte]): Either[String, PutOutcome]
  def get(key: String): Option[(ObjectMeta, Array[Byte])]
  def list(prefix: String): List[String]

/** Bounded read of an object's bytes by key, without requiring the provenance metadata that
  * [[ObjectStore.get]] expects. For objects written outside [[ObjectStore]] (Spark output files).
  * `Right(None)` means the key does not exist; an object larger than `maxBytes` is refused.
  */
trait RawObjectReader:
  def readRaw(key: String, maxBytes: Long): Either[String, Option[Array[Byte]]]

final class InMemoryObjectStore extends ObjectStore with RawObjectReader:
  private val data = scala.collection.mutable.TreeMap.empty[String, (ObjectMeta, Array[Byte])]
  def putIfAbsent(meta: ObjectMeta, bytes: Array[Byte]): Either[String, PutOutcome] =
    val sha = ContentHash.of(bytes)
    if sha != meta.contentSha256 then Left(s"content hash mismatch for ${meta.key}")
    else
      synchronized {
        data.get(meta.key) match
          case Some((m, _)) if m.contentSha256 == sha => Right(PutOutcome.Unchanged)
          case Some((m, _)) => Right(PutOutcome.Conflict(m.contentSha256))
          case None => data.update(meta.key, (meta, bytes.clone)); Right(PutOutcome.Written)
      }
  def get(key: String): Option[(ObjectMeta, Array[Byte])] = synchronized(data.get(key))
  def list(prefix: String): List[String] = synchronized(
    data.keys.filter(_.startsWith(prefix)).toList
  )
  def readRaw(key: String, maxBytes: Long): Either[String, Option[Array[Byte]]] =
    synchronized(data.get(key)) match
      case None => Right(None)
      case Some((_, b)) if b.length.toLong > maxBytes =>
        Left(s"OBJECT_TOO_LARGE $key: ${b.length} bytes > $maxBytes")
      case Some((_, b)) => Right(Some(b.clone))

object ContentHash:
  /** Lowercase hex SHA-256 over the raw bytes (the S3 `x-amz-checksum-sha256` digest). The previous
    * ISO-8859-1 round-trip through a UTF-8 string hash was wrong for bytes >= 0x80.
    */
  def of(bytes: Array[Byte]): String =
    digest(bytes).map(b => f"${b & 0xff}%02x").mkString
  def digest(bytes: Array[Byte]): Array[Byte] =
    java.security.MessageDigest.getInstance("SHA-256").digest(bytes)

  /** Base64 of the digest for a hex SHA-256 (the S3 `ChecksumSHA256` wire form). */
  def base64OfHex(hex: String): Either[String, String] =
    if !hex.matches("^[0-9a-f]{64}$") then Left(s"not a hex sha256: '$hex'")
    else
      Right(
        java.util.Base64.getEncoder.encodeToString(
          hex.grouped(2).map(h => Integer.parseInt(h, 16).toByte).toArray
        )
      )

// ---------------------------------------------------------------- Neptune graph

enum NodeLabel:
  case Researcher, Work, Venue, Institution, Topic

enum EdgeLabel:
  case AUTHORED, COAUTHORED_WITH, PUBLISHED_IN, AFFILIATED_WITH, HAS_TOPIC, RESOLVES_TO,
    DERIVED_FROM, SUPPORTED_BY

/** Typed graph property: `L` loads as Neptune `Long`, `S` as `String`. Lists are `;`-joined strings
  * whose items are validated individually.
  */
enum Prop:
  case S(v: String)
  case L(v: Long)
  def render: String = this match
    case S(v) => v
    case L(v) => v.toString

final case class GraphNodeRow(id: String, label: NodeLabel, props: Map[String, Prop])

/** `id` is the Neptune `~id`: Spark's `edgeId` (core `CoauthorEdgeId`) for COAUTHORED_WITH, and
  * [[GraphEdgeIds.of]] for every other label.
  */
final case class GraphEdgeRow(
    id: String,
    from: String,
    to: String,
    label: EdgeLabel,
    props: Map[String, Prop]
)

/** Edge `~id` for labels whose Spark output has no ID column: core `GraphEdgeId.derive` over
  * (label, from, to) only (directed, empty policy version, no evidence), so a change in evidence
  * never mints a second edge.
  */
object GraphEdgeIds:
  def of(label: EdgeLabel, from: String, to: String): String =
    GraphEdgeId.derive(label.toString, from, to, directed = true, policyVersion = "", Nil).value

/** Endpoint contract per loadable label. Labels without an entry are not loadable. */
object EdgeContract:
  val endpoints: Map[EdgeLabel, (NodeLabel, NodeLabel)] = Map(
    EdgeLabel.AUTHORED -> (NodeLabel.Researcher, NodeLabel.Work),
    EdgeLabel.COAUTHORED_WITH -> (NodeLabel.Researcher, NodeLabel.Researcher),
    EdgeLabel.PUBLISHED_IN -> (NodeLabel.Work, NodeLabel.Venue),
    EdgeLabel.AFFILIATED_WITH -> (NodeLabel.Researcher, NodeLabel.Institution),
    EdgeLabel.HAS_TOPIC -> (NodeLabel.Work, NodeLabel.Topic)
  )
  def of(l: EdgeLabel): Either[String, (NodeLabel, NodeLabel)] =
    endpoints.get(l).toRight(s"$l has no endpoint contract; not loadable")

/** Evidence pointer of a COAUTHORED_WITH edge: the versioned S3 prefix of Spark's `coauthor_edges`
  * output for the edge's run, plus `#<edgeId>` (the row's `edgeId` column).
  */
object CoauthorEvidence:
  val Dataset: String = "coauthor_edges"
  val SchemaVersion: Int = 1
  def ref(runId: RunId, edgeId: String): Either[String, String] =
    ObjectKeys.datasetPrefix(Zone.Graph, Dataset, SchemaVersion, runId).map(p => s"$p#$edgeId")

object GraphValidation:
  import EitherOps.*

  /** Node IDs must parse as the matching `core` stable ID, exactly as Spark emits them. */
  def nodeId(label: NodeLabel, id: String): Either[String, String] = (label match
    case NodeLabel.Researcher => ResearcherId.parse(id)
    case NodeLabel.Work => WorkId.parse(id)
    case NodeLabel.Venue => VenueId.parse(id)
    case NodeLabel.Institution => InstitutionId.parse(id)
    case NodeLabel.Topic => TopicId.parse(id)
  ).map(_ => id)

  def list(s: String): List[String] = s.split(';').toList.filter(_.nonEmpty)

  private def str(e: GraphEdgeRow, k: String): Either[String, String] = e.props.get(k) match
    case Some(Prop.S(v)) => Right(v)
    case Some(_) => Left(s"prop $k must be a String")
    case None => Left(s"missing prop $k")
  private def num(e: GraphEdgeRow, k: String): Either[String, Long] = e.props.get(k) match
    case Some(Prop.L(v)) => Right(v)
    case Some(_) => Left(s"prop $k must be a Long")
    case None => Left(s"missing prop $k")
  private def optList(e: GraphEdgeRow, k: String): Either[String, List[String]] =
    if e.props.contains(k) then
      str(e, k).map(list).flatMap(l => cond(l.nonEmpty, s"$k present but empty").map(_ => l))
    else Right(Nil)

  val CoauthorRequired: List[String] = List(
    "windowStart",
    "windowEnd",
    "policyVersion",
    "jointPublicationCount",
    "firstCollaborationYear",
    "lastCollaborationYear",
    "supportingWorkIds",
    "evidenceRef",
    "runId"
  )

  /** Every edge: the label has an endpoint contract and both endpoints parse as the contracted node
    * types. COAUTHORED_WITH additionally passes [[coauthor]]; every other label must carry
    * `~id == GraphEdgeIds.of(label, from, to)`.
    */
  def edge(e: GraphEdgeRow): Either[String, GraphEdgeRow] =
    for
      ends <- EdgeContract.of(e.label)
      _ <- nodeId(ends._1, e.from).left.map(m => s"${e.label} from must be ${ends._1}: $m")
      _ <- nodeId(ends._2, e.to).left.map(m => s"${e.label} to must be ${ends._2}: $m")
      _ <-
        if e.label == EdgeLabel.COAUTHORED_WITH then coauthor(e)
        else cond(e.id == GraphEdgeIds.of(e.label, e.from, e.to), "~id is not GraphEdgeIds.of")
    yield e

  /** COAUTHORED_WITH: canonical `from < to`; `~id` is the core CoauthorEdgeId of (pair, window,
    * policy); non-empty, distinct, valid `supportingWorkIds` with `jointPublicationCount` equal to
    * their number; `windowStart <= firstCollaborationYear <= lastCollaborationYear <= windowEnd`;
    * `evidenceRef` is [[CoauthorEvidence.ref]] for the edge's run; optional `sourceRefs` and
    * `evidenceIds` (upstream-supplied only) must be valid when present.
    */
  def coauthor(e: GraphEdgeRow): Either[String, Unit] =
    for
      a <- ResearcherId.parse(e.from)
      b <- ResearcherId.parse(e.to)
      _ <- cond(a.value < b.value, "coauthor endpoints not canonical (a<b)")
      pair <- CanonicalPair.of(a, b)
      missing = CoauthorRequired.filterNot(e.props.contains)
      _ <- cond(missing.isEmpty, s"missing props: ${missing.mkString(",")}")
      ws <- num(e, "windowStart")
      we <- num(e, "windowEnd")
      _ <- cond(ws <= we, "windowStart > windowEnd")
      pv <- str(e, "policyVersion")
      _ <- cond(pv.nonEmpty, "empty policyVersion")
      expected = CoauthorEdgeId.derive(pair, TimeWindow(ws.toInt, we.toInt), pv).value
      _ <- cond(e.id == expected, "~id is not the core CoauthorEdgeId of (pair, window, policy)")
      works <- str(e, "supportingWorkIds").map(list)
      _ <- cond(works.nonEmpty, "supportingWorkIds empty")
      _ <- traverse(works)(WorkId.parse)
      _ <- cond(works.distinct.size == works.size, "supportingWorkIds has duplicates")
      n <- num(e, "jointPublicationCount")
      _ <- cond(n == works.size, s"jointPublicationCount $n != ${works.size} supportingWorkIds")
      f <- num(e, "firstCollaborationYear")
      l <- num(e, "lastCollaborationYear")
      _ <- cond(f <= l, "firstCollaborationYear > lastCollaborationYear")
      _ <- cond(ws <= f && l <= we, "collaboration years outside the window")
      run <- str(e, "runId").flatMap(RunId.parse)
      ref <- str(e, "evidenceRef")
      want <- CoauthorEvidence.ref(run, e.id)
      _ <- cond(ref == want, "evidenceRef is not the coauthor_edges output pointer for this edge")
      refs <- optList(e, "sourceRefs")
      _ <- traverse(refs)(SourceRef.parse)
      ev <- optList(e, "evidenceIds")
      _ <- traverse(ev)(EvidenceId.parse)
    yield ()

/** Validation, de-duplication, and dangling-endpoint checks shared by every [[GraphLoader]]. Each
  * call is self-contained: an edge endpoint must be a valid node of the contracted label in the
  * same call, otherwise the edge is rejected `DANGLING_ENDPOINT` (never loaded half-attached).
  */
object GraphLoadPlan:
  def plan(
      nodes: Seq[GraphNodeRow],
      edges: Seq[GraphEdgeRow]
  ): (List[GraphNodeRow], List[GraphEdgeRow], List[RejectedRecord]) =
    val seenN = scala.collection.mutable.Set.empty[String]
    val (okN, rejN) = nodes.toList.partitionMap { n =>
      if !seenN.add(n.id) then Right(RejectedRecord(n.id, "DUPLICATE_KEY", "duplicate node"))
      else
        GraphValidation
          .nodeId(n.label, n.id)
          .left
          .map(RejectedRecord(n.id, "INVALID_NODE_ID", _))
          .map(_ => n)
          .swap
    }
    val labelOf = okN.map(n => n.id -> n.label).toMap
    val seenE = scala.collection.mutable.Set.empty[String]
    val (okE, rejE) = edges.toList.partitionMap { e =>
      if !seenE.add(e.id) then Right(RejectedRecord(e.id, "DUPLICATE_KEY", "duplicate edge"))
      else
        GraphValidation.edge(e) match
          case Left(err) => Right(RejectedRecord(e.id, "INVALID_EDGE", err))
          case Right(_) =>
            val ends = EdgeContract.endpoints(e.label)
            if labelOf.get(e.from).contains(ends._1) && labelOf.get(e.to).contains(ends._2) then
              Left(e)
            else Right(RejectedRecord(e.id, "DANGLING_ENDPOINT", "endpoint not in this load"))
    }
    (okN, okE, rejN ++ rejE)

/** Neptune bulk-loader (Gremlin CSV) rendering; rows sorted by ID for determinism. Property types
  * come from [[Prop]]: `Long` or `String`; a key with mixed types is refused.
  */
object NeptuneCsv:
  def esc(s: String): String =
    if s.exists(c => c == ',' || c == '"' || c == '\n' || c == '\r') then
      "\"" + s.replace("\"", "\"\"") + "\""
    else s

  private def columns(props: Seq[Map[String, Prop]]): Either[String, List[(String, String)]] =
    val keys = props.flatMap(_.keys).distinct.sorted.toList
    EitherOps.traverse(keys) { k =>
      val kinds = props
        .flatMap(_.get(k))
        .map {
          case Prop.S(_) => "String"
          case Prop.L(_) => "Long"
        }
        .distinct
      if kinds.size == 1 then Right(k -> kinds.head) else Left(s"property $k has mixed types")
    }

  private def cells(cols: List[(String, String)], p: Map[String, Prop]): List[String] =
    cols.map((k, _) => p.get(k).fold("")(_.render))

  def nodes(ns: Seq[GraphNodeRow]): Either[String, String] =
    columns(ns.map(_.props)).map { cols =>
      // `(single)` + `updateSingleCardinalityProperties=true` makes a reload replace, not append.
      val header = ("~id" +: "~label" +: cols.map((k, t) => s"$k:$t(single)")).mkString(",")
      val rows = ns
        .sortBy(_.id)
        .map(n => (n.id :: n.label.toString :: cells(cols, n.props)).map(esc).mkString(","))
      (header +: rows).mkString("", "\n", "\n")
    }

  def edges(es: Seq[GraphEdgeRow]): Either[String, String] =
    columns(es.map(_.props)).map { cols =>
      val header =
        ("~id" +: "~from" +: "~to" +: "~label" +: cols.map((k, t) => s"$k:$t")).mkString(",")
      val rows = es
        .sortBy(_.id)
        .map(e =>
          (e.id :: e.from :: e.to :: e.label.toString :: cells(cols, e.props))
            .map(esc)
            .mkString(",")
        )
      (header +: rows).mkString("", "\n", "\n")
    }

final case class BulkLoadManifest(
    runId: RunId,
    nodeFiles: List[String],
    edgeFiles: List[String],
    format: String = "csv",
    parallelism: String = "MEDIUM",
    failOnError: Boolean = true
)

/** Parameterized openCypher: query text is fixed; values travel only as parameters (strings in
  * `params`, integers in `intParams`, serialized as JSON numbers). `timeoutMs` is clamped to
  * [[GraphQueryLimits.MinTimeoutMs]]..[[GraphQueryLimits.MaxTimeoutMs]] (default
  * [[GraphQueryLimits.DefaultTimeoutMs]]) and sent to Neptune as a query hint.
  */
final case class CypherQuery(
    text: String,
    params: Map[String, String],
    intParams: Map[String, Int] = Map.empty,
    timeoutMs: Int = GraphQueryLimits.DefaultTimeoutMs
)
object CypherQueries:
  /** Coauthors of one researcher in one window under one policy (optionally one run), with the edge
    * `~id` and its evidence pointer (`supportingWorkIds`, `evidenceRef`). Same as
    * [[GraphQueryTemplate.CoauthorsOf]].
    */
  def coauthorsOf(
      researcherId: ResearcherId,
      window: TimeWindow,
      policyVersion: String,
      runId: Option[RunId],
      limit: Int
  ): CypherQuery =
    GraphQueryTemplate.CoauthorsOf(researcherId, window, policyVersion, runId, limit).render

trait GraphLoader:
  /** Idempotent keyed upsert by node/edge `~id`; returns rejected records with reason codes. */
  def upsert(nodes: Seq[GraphNodeRow], edges: Seq[GraphEdgeRow]): List[RejectedRecord]

/** Runtime port is read-only. `run` is the only path `rag` should use: it accepts only catalogue
  * templates ([[GraphQueryTemplate]]) and validates their parameters first. Every implementation's
  * `query` refuses text that is not an exact [[CypherTexts.catalogue]] entry, so a hand-built
  * `CypherQuery` cannot run arbitrary text.
  */
trait GraphReader:
  def query(q: CypherQuery): Either[String, List[Map[String, String]]]
  final def run(t: GraphQueryTemplate): Either[String, List[Map[String, String]]] =
    t.validate.flatMap(_ => query(t.render))

/** In-memory graph: answers every [[GraphQueryTemplate]] text exactly; anything else is refused. */
final class InMemoryGraph extends GraphLoader with GraphReader:
  private val ns = scala.collection.mutable.TreeMap.empty[String, GraphNodeRow]
  private val es = scala.collection.mutable.TreeMap.empty[String, GraphEdgeRow]
  def nodeCount: Int = ns.size
  def edgeCount: Int = es.size
  def upsert(nodes: Seq[GraphNodeRow], edges: Seq[GraphEdgeRow]): List[RejectedRecord] =
    synchronized {
      val (okN, okE, rej) = GraphLoadPlan.plan(nodes, edges)
      okN.foreach(n => ns.update(n.id, n))
      okE.foreach(e => es.update(e.id, e))
      rej
    }
  def query(q: CypherQuery): Either[String, List[Map[String, String]]] = synchronized {
    InMemoryTemplates.eval(ns, es, q)
  }

// ---------------------------------------------------------------- DynamoDB tables

/** DynamoDB tables (names are `<configured prefix><tableName>`; created by Terraform). Every table
  * has a String `PK` and a String `SK`; the access patterns below are the only ones the key design
  * supports (no scans, no secondary indexes):
  *
  *   - RunLedger: get stage status (`RUN#<runId>`, `STAGE#<stage>`); get one batch checkpoint
  *     (`RUN#<runId>`, `STAGE#<stage>#BATCH#<n %06d>`); query all checkpoints of a stage in batch
  *     order (`RUN#<runId>`, prefix `STAGE#<stage>#BATCH#`); query every stage row of a run
  *     (`RUN#<runId>`, prefix `STAGE#`).
  *   - EntityLinkCache: get the resolution of one mention under one policy (`MENTION#<escaped
  *     mentionId>`, `POLICY#<policyVersion>`); query all policies for a mention (prefix `POLICY#`).
  *     TTL `expiresAt`.
  *   - QuerySession: get one turn (`SESSION#<sessionId>`, `TURN#<n %06d>`); query a session's turns
  *     in order with a limit (prefix `TURN#`). TTL `expiresAt`.
  *   - EvidenceBundle: get one evidence item (`BUNDLE#<bundleId>`, `EVIDENCE#<evidenceId>`); query
  *     every evidence item of a bundle (prefix `EVIDENCE#`).
  *   - ArtifactRegistry: get one artifact of a run (`RUN#<runId>`, `ARTIFACT#<artifactKey>`); query
  *     all artifacts of a run (prefix `ARTIFACT#`). Second entity type (Phase 8, same key schema,
  *     no new table): the vector-key binding registry, get one binding (`VKEY#<vectorKey>`,
  *     `INDEX#<indexName>`), written only with conditional puts by [[EmbeddingIngestor]]. Third
  *     entity type (Phase 9): Spark metric records and rankings ([[MetricArtifacts]]).
  *   - QuerySession, second entity type (Phase 9, same key schema): append-only audit records
  *     (`SESSION#<sessionId>`, `AUDIT#<n %06d>`), written only by [[KeyValueAuditSink]].
  */
enum Table(val tableName: String, val pk: String, val sk: String, val ttlAttr: Option[String]):
  case RunLedger extends Table("run-ledger", "PK", "SK", None)
  case EntityLinkCache extends Table("entity-link-cache", "PK", "SK", Some("expiresAt"))
  case QuerySession extends Table("query-session", "PK", "SK", Some("expiresAt"))
  case EvidenceBundle extends Table("evidence-bundle", "PK", "SK", None)
  case ArtifactRegistry extends Table("artifact-registry", "PK", "SK", None)

/** Explicit key builders: `PK = <ENTITY>#<id>`, `SK = <KIND>#<qualifier>`. `#` is the separator, so
  * a component containing `#` (or an empty component) is refused. Mention IDs contain `#` by
  * construction (`mention:<workId>#<position>`), so [[entityLink]] percent-escapes `%` and `#`
  * before the check (reversible, deterministic).
  */
object TableKeys:
  type Key = Either[String, (String, String)]

  def component(what: String, s: String): Either[String, String] =
    if s.isEmpty then Left(s"empty key component $what")
    else if s.contains('#') then Left(s"'#' not allowed in key component $what")
    else Right(s)

  def escape(s: String): String = s.replace("%", "%25").replace("#", "%23")

  private def key(pk: (String, String), sk: (String, String), skQualifier: String = ""): Key =
    for
      p <- component(pk._1, pk._2)
      s <- component(sk._1, sk._2)
    yield (s"${pk._1}#$p", s"${sk._1}#$s$skQualifier")

  def runStage(runId: RunId, stage: String): Key = key("RUN" -> runId.value, "STAGE" -> stage)
  def entityLink(mentionId: String, policyVersion: String): Key =
    key("MENTION" -> escape(mentionId), "POLICY" -> policyVersion)
  def session(sessionId: String, turn: Int): Key =
    if turn < 0 then Left(s"negative turn $turn")
    else key("SESSION" -> sessionId, "TURN" -> f"$turn%06d")
  def audit(sessionId: String, turn: Int): Key =
    if turn < 0 then Left(s"negative turn $turn")
    else key("SESSION" -> sessionId, "AUDIT" -> f"$turn%06d")
  def evidence(bundleId: String, evidenceId: EvidenceId): Key =
    key("BUNDLE" -> bundleId, "EVIDENCE" -> evidenceId.value)
  def artifact(runId: RunId, artifactKey: String): Key =
    key("RUN" -> runId.value, "ARTIFACT" -> artifactKey)

  /** Vector-key binding in the artifact registry: `VKEY#<vectorKey>` / `INDEX#<indexName>`. */
  def vectorKey(vectorKey: String, index: VectorIndex): Key =
    key("VKEY" -> vectorKey, "INDEX" -> index.indexName)

  /** Batch checkpoint in the run ledger: `RUN#<runId>` / `STAGE#<stage>#BATCH#<n %06d>`. */
  def batch(runId: RunId, stage: String, n: Int): Key =
    if n < 0 then Left(s"negative batch $n")
    else key("RUN" -> runId.value, "STAGE" -> stage, f"#BATCH#$n%06d")

  /** SK prefix listing every batch checkpoint of one stage, in batch order. */
  def batchPrefix(stage: String): Either[String, String] =
    component("STAGE", stage).map(s => s"STAGE#$s#BATCH#")

final case class Item(pk: String, sk: String, attrs: Map[String, String], version: Long)

enum Condition:
  case NotExists
  case VersionIs(v: Long)

trait KeyValueStore:
  /** Conditional put; `Left` on condition failure (no blind overwrite). */
  def put(table: Table, item: Item, cond: Condition): Either[String, Unit]
  def get(table: Table, pk: String, sk: String): Option[Item]

  /** Items of one partition whose SK starts with `skPrefix` (empty: all), in SK order, at most
    * `limit` (clamped to 1..[[KeyValueStore.MaxQueryLimit]]). Strongly consistent.
    */
  def query(table: Table, pk: String, skPrefix: String, limit: Int): Either[String, List[Item]]

object KeyValueStore:
  val MaxQueryLimit: Int = 1000
  def clamp(limit: Int): Int = math.max(1, math.min(limit, MaxQueryLimit))

final class InMemoryKeyValueStore extends KeyValueStore:
  private val data = scala.collection.mutable.Map.empty[(Table, String, String), Item]
  def put(table: Table, item: Item, cond: Condition): Either[String, Unit] = synchronized {
    if table.ttlAttr.isEmpty && item.attrs.contains("expiresAt") then
      Left(s"${table.tableName} has no TTL; expiresAt not allowed")
    else
      val k = (table, item.pk, item.sk)
      (cond, data.get(k)) match
        case (Condition.NotExists, None) => data.update(k, item); Right(())
        case (Condition.VersionIs(v), Some(cur)) if cur.version == v && item.version == v + 1 =>
          data.update(k, item); Right(())
        case _ => Left(s"ConditionalCheckFailed ${table.tableName} ${item.pk}/${item.sk}")
  }
  def get(table: Table, pk: String, sk: String): Option[Item] = synchronized(
    data.get((table, pk, sk))
  )
  def query(table: Table, pk: String, skPrefix: String, limit: Int): Either[String, List[Item]] =
    synchronized {
      Right(
        data.toList
          .collect { case ((t, p, s), it) if t == table && p == pk && s.startsWith(skPrefix) => it }
          .sortBy(_.sk)
          .take(KeyValueStore.clamp(limit))
      )
    }

// ---------------------------------------------------------------- S3 Vectors

enum VectorIndex(val indexName: String):
  case ResearcherProfile extends VectorIndex("researcher-profile-v1")
  case CollaborationCommunity extends VectorIndex("collaboration-community-v1")
  case PaperAbstract extends VectorIndex("paper-abstract-v1")
  case CollaborationPath extends VectorIndex("collaboration-path-v1")
  case TopicInstitutionSummary extends VectorIndex("topic-institution-summary-v1")

/** Typed vector metadata value: numeric fields are stored as numbers so range filters work;
  * `StrList` is a JSON array of strings (only for [[VectorMetadata.ListKeys]]).
  */
enum MetaValue:
  case Str(v: String)
  case Num(v: Long)
  case StrList(vs: List[String])

final case class VectorRecord(key: String, data: Vector[Float], metadata: Map[String, MetaValue])

object VectorMetadata:
  /** Required on every vector; text bodies never go in metadata, only an `s3Ref`. */
  val Required: List[String] = List("entityId", "entityType", "runId", "schemaVersion", "s3Ref")

  /** Filterable fields defined for retrieval (in addition to entityId, entityType, runId,
    * schemaVersion).
    */
  val Filterable: List[String] = List(
    "researcherId",
    "yearStart",
    "yearEnd",
    "source",
    "topicId",
    "institutionId",
    "communityId",
    "documentType",
    "modelVersion",
    "topicIds",
    "institutionIds"
  )

  /** Keys that must be declared `nonFilterableMetadataKeys` on every index (Terraform, at index
    * creation). They do not count toward the 2 KB filterable budget and cannot be filtered on.
    */
  val NonFilterable: List[String] = List("s3Ref", "textSha256", "sourceRefs", "vectorKey")

  /** Fields stored as numbers. `year` is allowed metadata but not a defined filter field. */
  val Numeric: Set[String] = Set("schemaVersion", "year", "yearStart", "yearEnd")

  /** Fields stored as string arrays; a filter `$eq`/`$in` on them matches any element. */
  val ListKeys: Set[String] = Set("topicIds", "institutionIds")

  /** Metadata key allowlist; any other key is rejected `UNKNOWN_METADATA_KEY`. */
  val Allowed: Set[String] = Required.toSet ++ Filterable ++ NonFilterable ++ Set("year")

  /** Keys a query filter may name. Non-filterable keys (`s3Ref`, ...) are refused. */
  val FilterKeys: Set[String] =
    Filterable.toSet ++ Set("entityId", "entityType", "runId", "schemaVersion")

  /** Per string value (per element for lists) of a filterable key. */
  val MaxValueChars: Int = 256

  /** Per value of a non-filterable key. */
  val MaxNonFilterableValueChars: Int = 8192

  /** Filterable metadata per vector: 2 KB (S3 Vectors limits page; UNVERIFIED this run). */
  val MaxTotalBytes: Int = 2048

  /** All metadata per vector, filterable and non-filterable: 40 KB (UNVERIFIED this run). */
  val MaxAllBytes: Int = 40960

  /** Dimension range 1..4096 (S3 Vectors limits page; UNVERIFIED this run). */
  val MaxDimension: Int = 4096

  private def size(k: String, v: MetaValue): Int = k.length + (v match
    case MetaValue.Str(s) => s.getBytes("UTF-8").length
    case MetaValue.Num(_) => 8
    case MetaValue.StrList(vs) => vs.map(_.getBytes("UTF-8").length).sum)

  def validate(r: VectorRecord, dimension: Int): Either[RejectedRecord, VectorRecord] =
    def rej(code: String, d: String) = Left(RejectedRecord(r.key, code, d))
    val md = r.metadata
    def s(k: String): Option[String] = md.get(k).collect { case MetaValue.Str(v) => v }
    def n(k: String): Option[Long] = md.get(k).collect { case MetaValue.Num(v) => v }
    val missing = Required.filterNot(md.contains)
    val unknown = md.keySet.diff(Allowed).toList.sorted
    def l(k: String): List[String] =
      md.get(k).toList.collect { case MetaValue.StrList(v) => v }.flatten
    val mistyped = md.toList.sortBy(_._1).collect {
      case (k, MetaValue.Str(_)) if Numeric(k) || ListKeys(k) => k
      case (k, MetaValue.Num(_)) if !Numeric(k) => k
      case (k, MetaValue.StrList(vs)) if !ListKeys(k) || vs.isEmpty => k
    }
    val nonFilterable = NonFilterable.toSet
    val total = md.iterator.filterNot((k, _) => nonFilterable(k)).map(size).sum
    val all = md.iterator.map(size).sum
    def tooLong(k: String, v: MetaValue): Boolean =
      val cap = if nonFilterable(k) then MaxNonFilterableValueChars else MaxValueChars
      v match
        case MetaValue.Str(x) => x.length > cap
        case MetaValue.StrList(xs) => xs.exists(_.length > cap)
        case MetaValue.Num(_) => false
    val badIds = List(
      s("researcherId").filter(ResearcherId.parse(_).isLeft).map(_ => "researcherId"),
      s("topicId").filter(TopicId.parse(_).isLeft).map(_ => "topicId"),
      s("institutionId").filter(InstitutionId.parse(_).isLeft).map(_ => "institutionId"),
      Option.when(l("topicIds").exists(TopicId.parse(_).isLeft))("topicIds"),
      Option.when(l("institutionIds").exists(InstitutionId.parse(_).isLeft))("institutionIds"),
      s("textSha256").filterNot(_.matches("^[0-9a-f]{64}$")).map(_ => "textSha256"),
      s("vectorKey").filter(_ != r.key).map(_ => "vectorKey")
    ).flatten
    if ChunkId.parse(r.key).isLeft && ProfileId.parse(r.key).isLeft then
      rej("INVALID_KEY", "key must be a core ChunkId or ProfileId")
    else if r.data.length != dimension then rej("DIMENSION_MISMATCH", s"${r.data.length}")
    else if r.data.exists(f => f.isNaN || f.isInfinite) then rej("NON_FINITE", "NaN/Inf")
    else if unknown.nonEmpty then rej("UNKNOWN_METADATA_KEY", unknown.mkString(","))
    else if missing.nonEmpty then rej("MISSING_METADATA", missing.mkString(","))
    else if mistyped.nonEmpty then
      rej("MALFORMED_METADATA", s"wrong type: ${mistyped.mkString(",")}")
    else if !s("s3Ref").exists(_.startsWith(s"${Zone.SemanticContext.prefix}/")) then
      rej("MALFORMED_METADATA", "s3Ref must point under semantic-context/")
    else if !s("runId").exists(RunId.parse(_).isRight) then rej("MALFORMED_METADATA", "runId")
    else if badIds.nonEmpty then rej("MALFORMED_METADATA", s"invalid id: ${badIds.mkString(",")}")
    else if n("yearStart").zip(n("yearEnd")).exists(_ > _) then
      rej("MALFORMED_METADATA", "yearStart > yearEnd")
    else if md.exists(tooLong) then
      rej("METADATA_TOO_LONG", s"value > $MaxValueChars chars; store text in S3 and reference it")
    else if total > MaxTotalBytes then rej("METADATA_TOO_LARGE", s"$total filterable bytes")
    else if all > MaxAllBytes then rej("METADATA_TOO_LARGE", s"$all total bytes")
    else Right(r)

/** Metadata filter: `$eq`, `$in` (any filter key, value type must match the field), `$gte`, `$lte`
  * (numeric fields only), and `$and`.
  */
enum VectorFilter:
  case Eq(field: String, value: MetaValue)
  case In(field: String, values: List[MetaValue])
  case Gte(field: String, value: Long)
  case Lte(field: String, value: Long)
  case And(terms: List[VectorFilter])

object VectorFilter:
  import VectorMetadata.{FilterKeys, Numeric}

  private def typed(field: String, v: MetaValue): Either[String, Unit] = v match
    case MetaValue.Num(_) if Numeric(field) => Right(())
    case MetaValue.Str(_) if !Numeric(field) => Right(())
    case _ => Left(s"filter value type does not match field $field")

  /** A scalar filter value against a stored value; a stored list matches when any element does. */
  private def hit(stored: MetaValue, v: MetaValue): Boolean = (stored, v) match
    case (MetaValue.StrList(xs), MetaValue.Str(x)) => xs.contains(x)
    case _ => stored == v

  private def known(field: String): Either[String, Unit] =
    EitherOps.cond(FilterKeys(field), s"field $field is not filterable")

  def validate(f: VectorFilter): Either[String, VectorFilter] = (f match
    case Eq(k, v) => known(k).flatMap(_ => typed(k, v))
    case In(k, vs) =>
      for
        _ <- known(k)
        _ <- EitherOps.cond(vs.nonEmpty, s"empty $$in for $k")
        _ <- EitherOps.traverse(vs)(typed(k, _))
      yield ()
    case Gte(k, _) => known(k).flatMap(_ => EitherOps.cond(Numeric(k), s"$$gte on non-numeric $k"))
    case Lte(k, _) => known(k).flatMap(_ => EitherOps.cond(Numeric(k), s"$$lte on non-numeric $k"))
    case And(ts) =>
      EitherOps
        .cond(ts.nonEmpty, "empty $and")
        .flatMap(_ => EitherOps.traverse(ts)(validate).map(_ => ()))
  ).map(_ => f)

  def matches(f: VectorFilter, md: Map[String, MetaValue]): Boolean = f match
    case Eq(k, v) => md.get(k).exists(hit(_, v))
    case In(k, vs) => md.get(k).exists(s => vs.exists(hit(s, _)))
    case Gte(k, v) => md.get(k).exists { case MetaValue.Num(x) => x >= v; case _ => false }
    case Lte(k, v) => md.get(k).exists { case MetaValue.Num(x) => x <= v; case _ => false }
    case And(ts) => ts.forall(matches(_, md))

final case class VectorPutResult(written: Int, rejected: List[RejectedRecord], batches: Int)

trait VectorStore:
  def put(index: VectorIndex, records: Seq[VectorRecord]): VectorPutResult

  /** `Left` for an invalid filter (checked before any call) or a failed query. */
  def query(
      index: VectorIndex,
      q: Vector[Float],
      topK: Int,
      filter: Option[VectorFilter]
  ): Either[String, List[(String, Double)]]

object VectorBatching:
  val DefaultBatchSize: Int = 100

  /** PutVectors accepts at most 500 vectors per call (UNVERIFIED this run). */
  val MaxBatchSize: Int = 500

  /** Conservative topK clamp; the documented maximum is 30 or higher (UNVERIFIED this run). */
  val MaxTopK: Int = 30

  /** Rejects duplicates within a load (first wins, deterministic order), then batches. */
  def plan(
      records: Seq[VectorRecord],
      dimension: Int,
      batchSize: Int
  ): (List[List[VectorRecord]], List[RejectedRecord]) =
    require(batchSize >= 1 && batchSize <= MaxBatchSize, s"batchSize must be 1..$MaxBatchSize")
    val seen = scala.collection.mutable.Set.empty[String]
    val (ok, rej) = records.toList.partitionMap { r =>
      if !seen.add(r.key) then Right(RejectedRecord(r.key, "DUPLICATE_KEY", "duplicate in batch"))
      else VectorMetadata.validate(r, dimension).swap
    }
    (ok.grouped(batchSize).toList, rej)

/** Metadata read-back for query hits (S3 Vectors `GetVectors` with `returnMetadata`). Keys that do
  * not exist are absent from the result.
  */
trait VectorMetadataReader:
  def getMetadata(
      index: VectorIndex,
      keys: List[String]
  ): Either[String, Map[String, Map[String, MetaValue]]]

/** One already-validated batch write; used by checkpointed loads. */
trait VectorBatchWriter:
  def dimension: Int
  def putBatch(index: VectorIndex, batch: List[VectorRecord]): Either[String, Unit]

final class InMemoryVectorStore(
    val dimension: Int,
    batchSize: Int = VectorBatching.DefaultBatchSize
) extends VectorStore
    with VectorBatchWriter
    with VectorMetadataReader:
  def getMetadata(
      index: VectorIndex,
      keys: List[String]
  ): Either[String, Map[String, Map[String, MetaValue]]] = synchronized {
    val m = data.getOrElse(index, Map.empty)
    Right(keys.flatMap(k => m.get(k).map(r => k -> r.metadata)).toMap)
  }
  def record(index: VectorIndex, key: String): Option[VectorRecord] =
    synchronized(data.getOrElse(index, Map.empty).get(key))
  def putBatch(index: VectorIndex, batch: List[VectorRecord]): Either[String, Unit] =
    synchronized {
      data.update(index, data.getOrElse(index, Map.empty) ++ batch.map(r => r.key -> r))
      Right(())
    }
  private val data = scala.collection.mutable.Map.empty[VectorIndex, Map[String, VectorRecord]]
  def count(index: VectorIndex): Int = synchronized(data.getOrElse(index, Map.empty).size)
  def put(index: VectorIndex, records: Seq[VectorRecord]): VectorPutResult = synchronized {
    val (batches, rejected) = VectorBatching.plan(records, dimension, batchSize)
    batches.foreach(b =>
      data.update(index, data.getOrElse(index, Map.empty) ++ b.map(r => r.key -> r))
    )
    VectorPutResult(batches.map(_.size).sum, rejected, batches.size)
  }
  def query(
      index: VectorIndex,
      q: Vector[Float],
      topK: Int,
      filter: Option[VectorFilter]
  ): Either[String, List[(String, Double)]] =
    filter.fold(Right(None))(f => VectorFilter.validate(f).map(Some(_))).map { f =>
      synchronized {
        data
          .getOrElse(index, Map.empty)
          .values
          .filter(r => f.forall(VectorFilter.matches(_, r.metadata)))
          .map(r => r.key -> r.data.zip(q).map((a, b) => a.toDouble * b).sum)
          .toList
          .sortBy((k, s) => (-s, k))
          .take(math.max(1, math.min(topK, VectorBatching.MaxTopK)))
      }
    }
