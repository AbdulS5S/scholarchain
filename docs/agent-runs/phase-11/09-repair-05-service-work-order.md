# Phase 11 repair 05: service-engineer (D4 owner-scoped evidence; F1 wire format)

Date: 2026-11-26. Routed by: orchestrator. Agent: `service-engineer`. Write only under `modules/services/**`.
Source: `04-review-findings.md` D4, F1; `08-repair-04-rag-agent-report.md` (rag API changes; services currently fails
to compile).
Human direction (given in conversation, 2026-11-26): D4 "Owner-scoped (404)"; F1 "Adopt core in rag now".

## F1 follow-up (services does not compile)
- 4 errors: `AppServices.scala:273, 278, 279` and `Wire.scala:132` reference the deleted `scholarchain.rag.workflow.EvidenceId`.
  Use `scholarchain.core.EvidenceId` (import it directly; an `export` alias does not carry the extension methods).
- Wire format: evidence ids are now `evidence:sc:v2:graph:<32hex>` / `evidence:sc:v2:semantic:<32hex>` (core
  `EvidenceId.parse` also accepts v1 `evidence:sc:v1:` source ids). Update the "ev:[gs]:<32 hex>" validation message,
  and regenerate (do not prefix-rewrite) every example id in `modules/services/src/test/resources/examples/**`
  (`errors.json`, `evidence-and-explain.json`, others). Schema/version strings that changed upstream:
  `answer-claims.v5`, `collab-synthesis.v5`, `semantic-context.v2`, `chunk-policy.v2`.
- If the answer response should expose core's contract, `scholarchain.rag.workflow.CoreEvidence` provides
  `bundle(b, queryPlanId)` and `claim(v, b)`. Keep the current API version unless the wire shape changes; if it
  changes, version it.

## D4 (CONFIRMED; human decision: owner-scoped)
- `AppServices.scala:271-280`: `EvidenceService.get` takes no principal; `Wire.scala:135` exposes the owner's `queryId`.
- Content-addressed ids mean the same evidence can come from several queries; `InMemoryQueryStore.put`
  (`Ports.scala:131`) overwrites `ev(id)` with the latest query, so the second principal's queryId is returned even to
  the first.
- Required: evidence is readable only by a principal whose own query produced it (track the set of owning
  principals/queries per evidence id, not last-writer-wins). Others get the same 404 as an unknown id (no existence
  oracle). The response never contains another principal's queryId; return the caller's own query id(s) or none.
  Match how jobs and explain scope by principal.
- Failing adversarial test: `tests/src/test/scala/scholarchain/tests/services/ApiAdversarialSuite.scala:88-99`.

## Gate
API tests in `modules/services/src/test/**`: cross-principal 404; two principals with the same question each see only
their own query id; examples decode in ContractSuite. Run `.claude/hooks/run-sbt-check.sh`; report exact counts.
Expected remaining failure: `tests/.../hadoop/UnicodeAndMissingFieldsSuite.scala:56` (test-engineer, next).
