# Phase 5 repair 01: domain-engineer report (verbatim)

STATUS: FAILED. The full `sbt check` failed in a hadoop test that my change does not touch. The core part of the work order is done and `core/test` passes.

OWNER: domain-engineer
WORK ORDER: Phase 5 repair 01, MAJOR-1: move the match candidate ID derivation into core.

FILES CREATED: None
FILES MODIFIED:
- /Users/abdulswork/Desktop/scholarchain/modules/core/src/main/scala/scholarchain/core/Ids.scala (added `object CandidateId` at the end)
- /Users/abdulswork/Desktop/scholarchain/modules/core/src/test/scala/scholarchain/core/StableIdContractSuite.scala (added one test)

Exact signature:
```scala
object CandidateId:
  def derive(kind: String, left: String, right: String): String =
    val (a, b) = if left <= right then (left, right) else (right, left)
    "cand:hd:v1:" + StableHash.digest("match-candidate:v1", Seq(kind, a, b))
```

Ordering rule: `derive` puts the pair in order itself. If `left > right` (plain String ordering) it swaps them, so callers can pass either order. This leaves Hadoop's output unchanged. `Logic.coBlocked` sorts block members with `sortBy(_.memberId)` (the same String ordering), drops pairs with equal member IDs, and builds pairs as (ms(i), ms(j)) with i < j. `Logic.candidate` then passes `l.memberId, r.memberId` in that order, so Hadoop always calls with left < right. The prefix (`cand:hd:v1:`), digest domain (`match-candidate:v1`) and part order (kind, left, right) are the same as before. The return type stays String, so the `MatchCandidateV1` wire format does not change and no migration is needed. The doc comment records all of this.

Test name: `StableIdContractSuite` / "CandidateId reproduces the Phase 4 Hadoop derivation and canonicalizes pair order". It checks:
- `CandidateId.derive("researcher","m1","m2") == "cand:hd:v1:000e7230c02defef323da9a729bc0bcf"`. I worked this value out outside sbt with `shasum -a 256` on the framed bytes `4:18:match-candidate:v110:researcher2:m12:m2`, cut to 32 hex characters.
- The result equals the literal Hadoop formula `"cand:hd:v1:" + StableHash.digest("match-candidate:v1", Seq("researcher","m1","m2"))`. The `("researcher","m1","m2")` inputs are the ones `KeysSuite` already uses.
- Reversed input order gives the same ID.
- A different kind gives a different ID.

COMMANDS RUN:
- `JAVA_HOME=.../temurin-17.jdk/Contents/Home sbt -batch core/test`
- `JAVA_HOME=.../temurin-17.jdk/Contents/Home .claude/hooks/run-sbt-check.sh`

TEST RESULTS:
- `core/test`: "[info] Passed: Total 63, Failed 0, Errors 0, Passed 63" (StableIdContractSuite 7/7).
- `run-sbt-check.sh`, exact line: "run-sbt-check: sbt check FAILED with exit 1; report the output above as FAILED." Before it: "[error] Failed: Total 56, Failed 1, Errors 0, Passed 55" with failing suite `scholarchain.hadoop.PipelineIntegrationSuite`.
- The failing test is "mappers count and reject a truncated dblp record, an untitled ORCID work and a control-char ID" at PipelineIntegrationSuite.scala:159. It expected job counters List(4,3,1,1) and got List(10,9,1,1).

VALIDATION RESULTS: The core contract test passes. The full check fails only in that hadoop test.

ASSUMPTIONS: The hadoop failure has nothing to do with this change. Nothing in hadoop calls `CandidateId` yet, and the change only adds code to core. The hadoop module already had uncommitted edits (Keys.scala, Model.scala) before this work order started, and the failure is in mapper counters, not candidate IDs. I did not run the check on a tree without my change to confirm it fails there too.

RISKS:
- Downstream users who will adopt this (not edited):
  - modules/hadoop: `Keys.scala:209` (`Features.candidateId`), `Logic.scala:365`, `KeysSuite.scala:194`.
  - modules/entity-resolution: `review/ReviewQueue.scala:16` uses `"ercand:v1:"` with domain `er-candidate:v1`. Switching it to `CandidateId.derive` will change its review-queue IDs, including in `modules/entity-resolution/gold/review-queue-v1.jsonl`. Entity resolution needs its own versioning or migration decision for that.
- The prefix is `cand:hd:v1`, not the `<prefix>:sc:v1:` pattern used for other core IDs. I kept it frozen on purpose to keep IDs unchanged. There is no `parse` or opaque type.

MANUAL ACTION REQUIRED: None
BLOCKED-ON OWNER: hadoop-engineer, for the failing `PipelineIntegrationSuite` counter test.
BLOCKED-ON EVIDENCE: `.claude/state/sbt-check.log` line 121, counter expected List(4,3,1,1), obtained List(10,9,1,1).
NEXT GATE: hadoop-engineer fixes the counter test and switches `Features.candidateId` to `CandidateId.derive`. Entity-resolution-engineer moves ReviewQueue onto the core ID (or gets a new versioned core scheme). Then a full `run-sbt-check.sh` and code review.

---
Orchestrator note: the hadoop failure was caused by dataset-engineer's concurrent sample additions; resolved by hadoop-engineer in this repair (see `05-repair-01-hadoop-engineer-report.md`).
