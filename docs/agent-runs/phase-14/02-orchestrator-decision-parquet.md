# Phase 14 record 02: orchestrator routing decision (Spark output format for the loader)

Date: 2026-11-27. Input: storage-engineer report 01, RISKS 1.

Decision: option (b). spark-engineer adds a JSON Lines staging copy of every table named in the
`neptune` and `dynamodb` load manifests (same rows as the Parquet output, recorded in the manifest), which
`SparkRows.parseJsonLines` already reads. Reason: no new dependency edge, no heavy Parquet/Hadoop stack in the
API image, and the change stays inside one owner's territory. Option (a) stays available if JSON Lines volume
becomes a problem. This is a routing decision, not a human decision; the human may override it.

Deferred (not on the critical path to a first AWS run): semantic vector loading from `semantic_summaries`
(RISKS 2, rag-engineer + spark-engineer). Graph and metric answers work without it; it becomes a later work order.
