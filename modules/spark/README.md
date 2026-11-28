# modules/spark: collaboration graph analytics

Owner: `spark-engineer`. Stack: spark-sql 3.5 DataFrames only (no GraphFrames, no
typed Datasets: Scala 3 has no Spark encoders). Depends on `core` and
`entity-resolution` only.

## Entry point

`scholarchain.spark.CollaborationJob`. Run it locally with
`sbt "sparkAnalytics/Test/runMain scholarchain.spark.CollaborationJob --local --hadoop <snapshot dir> --out <dir> [--resolutions <er-resolution-v1 file or dir>] [--checkpoint <dir>] [--start Y --end Y] [--shuffle-partitions N]"`.
It uses `Test/runMain` because Spark is `Provided`, and `Compile/runMain` does not put Spark
on its classpath.

On EMR (cluster mode) the state machine runs
`spark-submit --deploy-mode cluster --class scholarchain.spark.CollaborationJob <jar> --hadoop <s3 URI> --out <s3 URI> [--run-label <label>]`.
`--hadoop` is exactly the Hadoop EMR entrypoint's `--out` (flat layout:
`_run-manifest.json`, `graph-export-v1/`, `teams-v1/`; other stages and `_*` files are ignored).
The master is set only by `--local`. Arguments are parsed strictly (`CollaborationJob.parseArgs`):
unknown, duplicate or valueless flags fail the driver with the usage text. `--run-label`
(`^[a-z0-9][a-z0-9-]{0,63}$`, as for Hadoop) is recorded in `_run-manifest.json` (`inputs.runLabel`)
and in every load manifest (`runLabel`). It never enters the config hash, the core `RunId` or any row.
A cluster run without `--checkpoint` checkpoints to `/tmp/scholarchain/spark-checkpoints` on the
cluster default file system (HDFS on EMR) and removes its own subdirectory after a successful run.
All reads, writes, hashes and side files use Spark or the Hadoop FileSystem API, never `java.io`.

Inputs: Hadoop `graph-export-v1/{mentions,works,pairs}` and
`teams-v1/authorships` (core `AuthorMention`, `WorkRecord`,
`PairCandidateV1`, `AuthorshipRecord`). Optionally, entity-resolution
`ResolutionV1` lines. Accepted researcher matches cluster mentions, and each cluster
takes its smallest Hadoop researcher ID. Non-matches never merge.

## Outputs (`<out>/`)

| Table | Partitioned by | Content |
|---|---|---|
| `nodes` | `label` | Researcher, Work (title, year, doi, source record), Venue, Topic |
| `work_edges` | `edgeType` | `PUBLISHED_IN`, `HAS_TOPIC` |
| `affiliations` | none | mention-level raw affiliations (core has no institution ID, so the job creates no Institution nodes) |
| `windows` | none | every window with its inclusion rule |
| `authored` | window | AUTHORED edges with mention IDs, decision IDs, source records |
| `coauthor_edges` | window | canonical pairs with core `CoauthorEdgeId`, counts, years, supporting works |
| `metrics` | window | P, C, T, A, M, W and the M work IDs per researcher |
| `components`, `communities` (with coreness), `community_summary`, `bridges` | window | graph measures |
| `path_evidence`, `path_hops`, `path_length_estimates` | window (full only) | bounded paths, per-hop edge IDs and works, sampled path length |
| `temporal_deltas` | from/to window start | per-researcher changes between consecutive yearly windows |
| `semantic_summaries` | `documentType` | text built from computed columns and source IDs, keyed by core `ProfileId` |
| `rejected` | `rejectStage`, `reasonCode` | integrity violations only, once per run: unresolved mentions, dangling or malformed IDs, unresolved endpoints, self-pairs, `invalid_edge_id` |
| `window_filter_counts` | none | per window and reason, pairs excluded by window filtering (not violations) |
| `institutions` | none | Institution nodes keyed by core `InstitutionId`, with source mention IDs |
| `affiliated_with` | none | AFFILIATED_WITH researcher -> institution edges with source mention and work IDs |

Also written: `_run-manifest.json` (core `RecordedRunManifest`, config, windows,
algorithm parameters, row counts, invariant counts), `_stage-metrics.json`
(SparkListener), `_plans/<table>.txt` (`explain formatted`), `_load-manifests/{neptune,dynamodb,s3-vectors,s3}.json`,
and `<table>/_schema.json`. An empty table has no Parquet files, so `_schema.json` is how a reader recovers its schema.

JSON Lines copies (phase 14, orchestrator decision 02): every table in the `neptune`
(`nodes`, `authored`, `coauthor_edges`, `work_edges`, `institutions`, `affiliated_with`) and
`dynamodb` (`metrics`, `communities`, `bridges`, `path_evidence`) load manifests is also written as
one uncompressed file `<out>/jsonl/<table>.jsonl`: the same rows and columns as the Parquet table
(partition columns are ordinary fields; null fields are omitted), one JSON object per line, sorted
by partition columns, then the table's sort keys, then the whole row as JSON, so the bytes are
identical for identical input. Each manifest entry keeps `path`/`format`/`rowCount` for Parquet
and adds `jsonLinesPath`, `jsonLinesFormat` (`jsonl`), `jsonLinesRowCount` and `jsonLinesOrder`.
The job counts the lines it wrote (`jsonl.<table>` in `_run-manifest.json` counts) and fails if
they differ from the Parquet row count. Each copy is a single file written by one task, so very
large tables are written serially.

## Partitioning and shuffle boundaries

- `Authorship.build`: 1 shuffle join on `mentionId`, 1 aggregation on
  `(researcherId, workId)`, 2 semi joins and 2 anti joins on node IDs.
- `Coauthorship.build`: 2 joins on `mentionA` and `mentionB`, 1 aggregation on
  the canonical pair.
- `ResearcherStats`: a join on `workId`, a team-size aggregation by `workId`,
  an aggregation by `researcherId`, and a join with the incident-edge aggregation.
- Iterative algorithms: each round is one join of edges and labels on the node ID plus one
  aggregation (for LPA, one window `row_number` partitioned by node). Each round ends with a checkpoint.
- Writes: `repartition(<partition columns>)` followed by
  `sortWithinPartitions(<keys>)`. That gives one file per partition value and a deterministic row order.
- `spark.sql.shuffle.partitions` is set by `--shuffle-partitions` (default 8).
  The exact stage, task, and shuffle numbers for a run are in `_stage-metrics.json`.

## Checkpointing

`Support.checkpoint` uses a reliable `checkpoint` when a checkpoint directory is
set (`--checkpoint`; required on clusters) and `localCheckpoint` otherwise.
Checkpoints cut the lineage after every iteration of connected components, LPA,
k-core and BFS, and before every table write.

## Driver-collection policy

No node, edge, or path table is collected. The driver only sees:
- per-iteration change counts;
- component summary scalars;
- the list of distinct years (small);
- row counts.

## Algorithms, parameters, limits

- Connected components: min-label propagation, `maxIter` 100. The component ID is
  the smallest member ID.
- Communities: synchronous label propagation weighted by `jointPublicationCount`.
  Each node also votes for its own current label, weighted by its heaviest incident
  edge (1 for isolated nodes), and ties go to the smallest label. The loop stops at convergence or at `maxIter` (20); iteration counts
  are in the manifest. The result is deterministic. Synchronous LPA can still
  oscillate on some structures, which is why `maxIter` exists.
- k-core: iterative peeling. The cost is O(max core × peel rounds) Spark jobs.
- Paths: bounded multi-source BFS, run only from the selected sources (the
  first `pathSampleSize` researcher IDs and all pairs among them). Among equal-length
  shortest paths it keeps the lexicographically smallest. There is never an all-pairs computation.
- Path length: for each component, the `samplesPerComponent` nodes with the
  smallest `xxhash64(id, seed)` are BFS sources. The output is the mean distance and the exact 90th
  percentile (`effectiveDiameter90`). `depthBoundReached` marks a possible
  truncation; when it is set, the values are lower bounds.
- Bridge measures (relative to the LPA communities, unweighted degree):
  - `crossCommunityDegree`: neighbours in other communities;
  - `adjacentForeignCommunities`: distinct other communities among neighbours;
  - `participationCoefficient` = 1 − Σ_s (k_is / k_i)² (Guimerà and Amaral, 2005).

  Limits: these measures are local and depend on the LPA result. They are not betweenness, so they
  do not count the shortest paths a node carries, and weak ties count the same as strong ones.
- Temporal: one window per year present plus the full window, all with the same
  inclusion rule. Node sets differ between windows. Component and community labels are
  recomputed in each window, so equal labels across windows mean the same anchor node, not
  the same membership. Works without a year are in no window. C_r and W_r come from
  pair candidates, which Hadoop does not emit for giant teams.

## Tests

The tests under `src/test/scala/scholarchain/spark` use hand-checkable fixtures.
`CollaborationJobSuite` runs the whole job on a contract-format fixture and checks every
table's row count and the side files. `CollaborationJobEmrSuite` checks the strict argument parser
with the state machine's `s3://` command line, runs the job over `file://` URIs on the Hadoop EMR
flat layout (`JobFixture.addEmrLayout`), and checks the run label and the JSON Lines copies
(same rows as Parquet, counts in the manifests, byte-identical on rerun).

## Provenance, identity and inputs (review repair 03)

- Every output table has the columns `runId`, `stage` (`spark-graph`) and
  `stageVersion` (`spark-graph-v1`). In `rejected`, the rejecting sub-stage is
  in its own column, `rejectStage`.
- The run ID is a core `RunId` over the config hash, the seed and the input snapshot IDs:
  - the Hadoop run ID, when one exists;
  - a SHA-256 over every Hadoop data file in `graph-export-v1` and `teams-v1` (relative name plus raw bytes);
  - the ER resolutions content hash;
  - the benchmark path-pair file content hash.
  Different inputs give different run IDs.
- Every side file (`_plans`, `_schema.json`, `_run-manifest.json`,
  `_stage-metrics.json`, `_load-manifests`) and every input hash goes through the Hadoop
  FileSystem API, so `file:`, `hdfs:` and `s3://` paths all work.
- Venue, Topic and Institution node IDs are core `VenueId`, `TopicId` and
  `InstitutionId`, derived through UDFs. A name that is blank or punctuation-only is dropped before
  derivation, because such names would all collide on one hash. A topic string that
  already is a core `TopicId` is kept as it is.
- Benchmark paths: `--path-pairs <csv with header sourceId,targetId>`. When no file is given, the
  documented fallback takes all pairs among the first `pathSampleSize` researcher IDs
  of the full window.
- The manifest has `converged.*` flags for connected components and LPA in each window,
  and `invariant.notConverged.*` must be 0. Other invariants: `danglingEdgeEndpoints`,
  `nullEdgeIds`, `duplicateEdges`.
- Team-size limitation: T_r, A_r and M_r count only resolved canonical researchers.
  Unresolved mentions, which are kept in `rejected`, lower them for every coauthor on that
  work.
