# Phase 9 work order 00 — storage-engineer final report (verbatim)

Note: an earlier run of this work order was stopped by the orchestrator before writing any file (usage limit);
`git status` afterwards showed only `docs/agent-runs/phase-09/`. The report below is from the second, complete run.

STATUS: COMPLETE

OWNER: storage-engineer

WORK ORDER: docs/agent-runs/phase-09/00-storage-work-order.md (Phase 9 runtime read ports for the collaboration-analysis workflow)

FILES CREATED:
- /Users/abdulswork/Desktop/scholarchain/modules/storage/src/main/scala/scholarchain/storage/RuntimePorts.scala
- /Users/abdulswork/Desktop/scholarchain/modules/storage/src/test/scala/scholarchain/storage/RuntimePortsSuite.scala

FILES MODIFIED:
- /Users/abdulswork/Desktop/scholarchain/modules/storage/src/main/scala/scholarchain/storage/Storage.scala. Changes: `CypherQuery` gains `timeoutMs`. `CypherQueries.coauthorsOf` now delegates to the template, and its text is unchanged. `GraphReader.run` added. `InMemoryGraph.query` now goes through the template catalogue and refuses anything else. `TableKeys.audit` added. The Table key-design doc now covers the new entity types.
- /Users/abdulswork/Desktop/scholarchain/modules/storage/src/main/scala/scholarchain/storage/aws/Neptune.scala. `NeptuneGraphReader` now sends the timeout hint through `withTimeoutHint`. The read-only guard still checks the fixed text.
- /Users/abdulswork/Desktop/scholarchain/modules/storage/src/test/scala/scholarchain/storage/aws/AwsAdapterSuite.scala. Added one assertion that the sent openCypher text is `"USING QUERY:TIMEOUTMILLISECONDS 5000 " + q.text`.

No file outside modules/storage/** was written. Nothing was committed. No AWS calls were made.

## Exact port signatures (package scholarchain.storage)

```scala
final case class CypherQuery(text: String, params: Map[String, String],
    intParams: Map[String, Int] = Map.empty, timeoutMs: Int = GraphQueryLimits.DefaultTimeoutMs)

trait GraphReader:
  def query(q: CypherQuery): Either[String, List[Map[String, String]]]
  final def run(t: GraphQueryTemplate): Either[String, List[Map[String, String]]]  // validate, then query(render)

sealed trait GraphQueryTemplate:
  def timeoutMs: Int; def render: CypherQuery; def validate: Either[String, Unit]
object GraphQueryTemplate:
  CoauthorsOf(researcherId: ResearcherId, window: TimeWindow, policyVersion: String, runId: Option[RunId], limit: Int, timeoutMs: Int = 5000)
  ShortestCoauthorPath(a: ResearcherId, b: ResearcherId, window: TimeWindow, policyVersion: String, runId: RunId, maxDepth: Int, timeoutMs: Int = 5000)  // validate: a != b
  ComponentOf(researcherId: ResearcherId, runId: RunId, timeoutMs: Int = 5000)
  CommunityOf(researcherId: ResearcherId, runId: RunId, timeoutMs: Int = 5000)
  CommunityMembers(communityId: String, runId: RunId, limit: Int, timeoutMs: Int = 5000)      // validate: non-blank, <= 256 chars
  CrossCommunityEdges(communityId: String, runId: RunId, limit: Int, timeoutMs: Int = 5000)   // same
  ResearcherCandidatesByName(normalizedName: String, limit: Int, timeoutMs: Int = 5000)       // same

final class CollaborationGraph(reader: GraphReader):   // typed decoding; one bad row fails the whole call
  def coauthorsOf(t: CoauthorsOf): Either[String, List[CoauthorHit]]
  def shortestCoauthorPath(t: ShortestCoauthorPath): Either[String, List[PathHop]]   // Nil = no path within the cap
  def componentOf(t: ComponentOf): Either[String, Option[Membership]]
  def communityOf(t: CommunityOf): Either[String, Option[Membership]]
  def communityMembers(t: CommunityMembers): Either[String, List[CommunityMember]]
  def crossCommunityEdges(t: CrossCommunityEdges): Either[String, List[CrossCommunityEdge]]
PathHop(hop: Int, fromId: ResearcherId, toId: ResearcherId, edgeId: String, weight: Long, supportingWorkIds: List[String], firstYear: Int, lastYear: Int, evidenceRef: String)
Membership(researcherId: ResearcherId, groupId: String, groupSize: Option[Long], coreness: Option[Long])
CommunityMember(researcherId: ResearcherId, displayName: String, coreness: Option[Long])
CrossCommunityEdge(fromId: ResearcherId, toId: ResearcherId, otherCommunityId: String, edgeId: String, weight: Long, window: TimeWindow, supportingWorkIds: List[String], evidenceRef: String)
CoauthorHit(researcherId: ResearcherId, edgeId: String, supportingWorkIds: List[String], evidenceRef: String)

trait MetricReader:
  def get(researcherId: ResearcherId, runId: RunId, window: TimeWindow, metricVersion: String): Either[String, Option[ResearcherMetricRecord]]
  def topK(metric: String, runId: RunId, window: TimeWindow, metricVersion: String, k: Int): Either[String, MetricRanking]  // k clamped 1..100; unknown metric is Left
ResearcherMetricRecord(researcherId: ResearcherId, runId: RunId, window: TimeWindow, metricVersion: String, values: Map[String, Double], labels: Map[String, String], evidenceRef: String)
RankedMetric(rank: Int, researcherId: ResearcherId, value: Double)
MetricRanking(runId: RunId, window: TimeWindow, metricVersion: String, metric: String, entries: List[RankedMetric], evidenceRef: String)
final class ArtifactRegistryMetricReader(kv: KeyValueStore) extends MetricReader
final class InMemoryMetricReader(records: List[ResearcherMetricRecord]) extends MetricReader
object MetricArtifacts: recordKey, rankingKey, recordItem, rankingItem, rank, decodeRecord, decodeRanking, evidenceRef

trait ResearcherDirectory:
  def candidates(normalizedName: String, limit: Int): Either[String, List[ResearcherCandidate]]  // never picks one; limit 1..100
object ResearcherDirectory: def normalize(raw: String): String = StableHash.normalizeTextV2(raw)
ResearcherCandidate(researcherId: ResearcherId, displayName: String, sourceIds: List[String], affiliations: List[String], topCoauthorIds: List[ResearcherId], matchConfidence: Option[Double], policyVersion: Option[String])
final class GraphResearcherDirectory(reader: GraphReader, timeoutMs: Int = 5000) extends ResearcherDirectory
final class InMemoryResearcherDirectory(byName: Map[String, List[ResearcherCandidate]]) extends ResearcherDirectory

trait AuditSink: def put(record: AuditRecord): Either[String, AuditOutcome]
AuditRecord(sessionId: String, turn: Int, schemaVersion: String, payloadJson: String)
enum AuditOutcome: Written, AlreadyRecorded
final class KeyValueAuditSink(kv: KeyValueStore) extends AuditSink
```

## Caps (object GraphQueryLimits)
- Depth: `MaxDepth = 4`, clamped to 1..4. A depth outside the range selects the depth-1 or depth-4 text.
- Limit: `MaxLimit = 100`, clamped to 1..100.
- Timeout: `DefaultTimeoutMs = 5000`, clamped to 100..30000 ms.
- User strings: `MaxParamChars = 256`. A blank or longer value is refused before any call.
- Coauthors per resolution candidate: `TopCoauthors = 10`.
- Metric top-k: `MetricNames.MaxTopK = 100`.
- Audit payload: `AuditSink.MaxPayloadBytes = 300000`.
- Values outside a range are clamped, never refused, so a caller cannot widen a query.

## Template texts (object CypherTexts; the catalogue has exactly 11 texts: 7 plus 4 shortest-path depths)
- CoauthorsOfAnyRun (unchanged): `MATCH (a:Researcher {`~id`: $rid})-[e:COAUTHORED_WITH]-(b:Researcher) WHERE e.windowStart = $ws AND e.windowEnd = $we AND e.policyVersion = $pv RETURN id(b) AS id, id(e) AS edgeId, e.supportingWorkIds AS supportingWorkIds, e.evidenceRef AS evidenceRef ORDER BY id LIMIT $limit`
- CoauthorsOfRun: the same text with ` AND e.runId = $run` before ` RETURN`.
- shortestPath(D), D = 1..4: `MATCH p = (a:Researcher {`~id`: $a})-[:COAUTHORED_WITH*1..D]-(b:Researcher {`~id`: $b}) WHERE all(e IN relationships(p) WHERE e.windowStart = $ws AND e.windowEnd = $we AND e.policyVersion = $pv AND e.runId = $run) WITH p, [n IN nodes(p) | id(n)] AS ids ORDER BY length(p), ids LIMIT 1 UNWIND range(0, length(p) - 1) AS i WITH i, ids, relationships(p)[i] AS e RETURN i AS hop, ids[i] AS fromId, ids[i + 1] AS toId, id(e) AS edgeId, e.jointPublicationCount AS weight, e.supportingWorkIds AS supportingWorkIds, e.firstCollaborationYear AS firstYear, e.lastCollaborationYear AS lastYear, e.evidenceRef AS evidenceRef ORDER BY hop`
- ComponentOf: `MATCH (r:Researcher {`~id`: $rid}) WHERE r.runId = $run RETURN id(r) AS id, r.componentId AS componentId, r.componentSize AS componentSize LIMIT 1`
- CommunityOf: `MATCH (r:Researcher {`~id`: $rid}) WHERE r.runId = $run RETURN id(r) AS id, r.communityId AS communityId, r.communitySize AS communitySize, r.coreness AS coreness LIMIT 1`
- CommunityMembers: `MATCH (r:Researcher) WHERE r.communityId = $cid AND r.runId = $run RETURN id(r) AS id, r.name AS displayName, r.coreness AS coreness ORDER BY id LIMIT $limit`
- CrossCommunityEdges: `MATCH (a:Researcher)-[e:COAUTHORED_WITH]-(b:Researcher) WHERE a.communityId = $cid AND a.runId = $run AND b.runId = $run AND e.runId = $run AND b.communityId <> $cid RETURN id(a) AS fromId, id(b) AS toId, b.communityId AS otherCommunityId, id(e) AS edgeId, e.jointPublicationCount AS weight, e.windowStart AS windowStart, e.windowEnd AS windowEnd, e.supportingWorkIds AS supportingWorkIds, e.evidenceRef AS evidenceRef ORDER BY edgeId, fromId LIMIT $limit`
- ResearcherCandidatesByName: `MATCH (r:Researcher) WHERE r.normalizedName = $name WITH r ORDER BY id(r) LIMIT $limit OPTIONAL MATCH (r)-[:AFFILIATED_WITH]->(i:Institution) WITH r, collect(DISTINCT id(i)) AS affiliations OPTIONAL MATCH (r)-[e:COAUTHORED_WITH]-(c:Researcher) WITH r, affiliations, c, sum(e.jointPublicationCount) AS w ORDER BY w DESC, id(c) WITH r, affiliations, collect(id(c))[0..$coauthors] AS topCoauthorIds RETURN id(r) AS id, r.name AS displayName, r.sourceIds AS sourceIds, affiliations, topCoauthorIds, r.matchConfidence AS matchConfidence, r.policyVersion AS policyVersion ORDER BY id`

Neptune adapter: it sends `USING QUERY:TIMEOUTMILLISECONDS <clamped timeoutMs> <fixed text>`. The prefix is built from an Int, never from user text. `InMemoryGraph` recognizes queries by exact text match against `CypherTexts.catalogue` and answers every template. Anything else, including a catalogue text with a suffix appended, is refused as unsupported. Shortest path in the fake works in two steps. A BFS from `b`, capped at the depth, records distances. A greedy walk from `a` then always takes the neighbour with the smallest ID. This gives the shortest path with the lexicographically smallest node-ID sequence, the same tie-break as the Cypher `ORDER BY length(p), ids`.

## Storage layouts
- Metrics use the existing ArtifactRegistry table; no new table was added.
  - Record: `RUN#<runId>` / `ARTIFACT#metrics.<metricVersion>.<ws>-<we>.<researcherId>`.
  - Ranking: `RUN#<runId>` / `ARTIFACT#metric-rank.<metricVersion>.<ws>-<we>.<metric>`, holding the top 100 computed at load time, ordered by value descending, then researcher ID ascending.
  - Attributes: `schemaVersion=1`, `payload` (JSON), `evidenceRef = graph/metrics/v1/run=<hash>/#<researcherId>` (or `#rank:<metric>`).
  - Allowed metric names (Spark columns): publicationCount, distinctCoauthorCount, totalCoauthorOccurrences, averageCoauthorsPerPaper, maximumCoauthorsOnOnePaper, weightedDegree, degree, crossCommunityDegree, adjacentForeignCommunities, participationCoefficient, coreness, componentSize, communitySize. Labels: componentId, communityId.
- Audit uses the QuerySession key design, as a second entity type in that table: `SESSION#<sessionId>` / `AUDIT#<turn %06d>`. It does not collide with `TURN#` rows.
  - The put is conditional (`NotExists`). Attributes: `kind=audit`, `schemaVersion`, `payload`, `payloadSha256`.
  - Resending an identical record returns `AlreadyRecorded`. A different record at the same key returns `Left` and the stored record is not overwritten.
  - The payload must be a JSON object of at most 300000 bytes. Error messages never echo the payload.

COMMANDS RUN:
- `sbt -batch "storage/testOnly scholarchain.storage.RuntimePortsSuite scholarchain.storage.StorageContractSuite scholarchain.storage.aws.AwsAdapterSuite"` (Java 17). The first run failed to compile: for-comprehension tuple patterns need `withFilter`, so I fixed them. The second run had 2 test failures, both in my own fixtures, and I fixed them. One template has no string parameter. One upsert had no nodes and its edges were rejected as `DANGLING_ENDPOINT`.
- `sbt -batch "storage/scalafmtAll" "storage/testOnly scholarchain.storage.RuntimePortsSuite"`: Passed: Total 7, Failed 0, Errors 0, Passed 7.
- `JAVA_HOME=/Library/Java/JavaVirtualMachines/temurin-17.jdk/Contents/Home PATH=$JAVA_HOME/bin:/Users/abdulswork/Downloads/sbt/bin:$PATH .claude/hooks/run-sbt-check.sh`

TEST RESULTS:
- RuntimePortsSuite: 7/7 passed.
  - P9-T1: every template renders a catalogue text. The hostile name is built by concatenation and contains a quote/brace breakout, a detach-delete clause, a `//` comment marker, a backtick and `$rid`. It appears only in `params`. Every catalogue text passes `NeptuneGraphReader.readOnly`.
  - P9-T2: depth, limit and timeout are clamped, and oversized or blank strings are refused.
  - P9-T3: the fake answers every template and refuses text outside the catalogue.
  - P9-T4: shortest path respects the depth cap. A 4-hop path is found at depth 4, returns Nil at depth 3, and depth 9 clamps to 4. Each hop carries its evidence and the tie-break is deterministic.
  - P9-T5: an ambiguous name returns both candidates.
  - P9-T6: the ArtifactRegistry reader and the in-memory reader return the same exact values, top-k ties and caps.
  - P9-T7: the audit sink refuses to overwrite and does not echo the payload.
- StorageContractSuite 13/13 and AwsAdapterSuite 19/19 still pass, including the existing `coauthorsOf` tests (M1) with unchanged text.

VALIDATION RESULTS: `run-sbt-check: sbt check PASSED; result recorded at .claude/state/sbt-check-last` (exit code 0). The per-project lines in that run all show Failed 0, for example `Passed: Total 70, Failed 0, Errors 0, Passed 70`.

ASSUMPTIONS:
1. Graph properties. The membership and resolution templates read Researcher node properties that the current Spark node export does not emit: `runId`, `normalizedName`, `sourceIds`, `matchConfidence`, `policyVersion`, `componentId`, `componentSize`, `communityId`, `communitySize`, `coreness`. Today Spark emits only `name`, `mentionCount`, `year`, `doi` and `sourceRecord`. Until the node export or loader adds these properties, the live graph returns empty or None. The fakes are seeded with them.
2. Signatures without a window. `componentOf`, `communityOf`, `communityMembers` and `crossCommunityEdges` keep the work-order signatures, which have no window. They read run-scoped node properties, so they assume one membership per run (for example the full window). Per-window membership would need a template change.
3. Metric version. `metricVersion` is supplied by the caller and is part of the artifact key. Spark output has no metricVersion column.
4. Shortest-path texts. Variable-length bounds cannot be parameters in openCypher, so shortest path has one fixed text per depth, 1 to 4.

RISKS:
- UNVERIFIED API details. The `mcp__aws-docs` tool was not available in this session, so no documentation page is cited. These are unchecked:
  - the Neptune openCypher `USING QUERY:TIMEOUTMILLISECONDS` hint syntax;
  - support for list slicing with a parameter (`collect(...)[0..$coauthors]`);
  - support for ordering by a list (`ORDER BY length(p), ids`).
- Variable-length path matching on Neptune can be expensive. It is bounded only by depth 4 and the timeout hint.
- No metric loader exists yet. `MetricArtifacts.recordItem` and `rankingItem` build the items, but nothing writes them into ArtifactRegistry yet.
- The bounded load test was not run, because throughput and batching did not change.

MANUAL ACTION REQUIRED: None. The human reviews and commits.

BLOCKED-ON OWNER: None

BLOCKED-ON EVIDENCE: None

NEXT GATE: The orchestrator routes the Researcher node properties named in assumption 1 (spark-engineer for the node export; storage-engineer for a later metric loader if wanted), then starts rag-engineer work order 01 against these ports. Code review of this diff and a live check of the Neptune details listed under RISKS (Phase 14) are also pending.
