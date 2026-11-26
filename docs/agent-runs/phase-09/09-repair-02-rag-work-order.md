# Phase 9 repair 02: rag-engineer (review findings on work order 01)

Date: 2026-11-25. Routed by: orchestrator. Agent: `rag-engineer`.
Source: `docs/agent-runs/phase-09/08-review-rag-findings.md` (verdict REQUEST-CHANGES).

## Ownership
Write only under `modules/rag/**`. Do not edit storage or core. Storage gaps (for example, `Membership` has no
evidenceRef) are recorded as known failure modes, not worked around.

## Required: write a failing test first for each item, then the fix
1. **B1 (TITLE rule).** A TITLE claim needs non-empty subjects, and its cited semantic items must cover every subject.
   Any number in a TITLE claim's text makes it UNSUPPORTED. Test it with the reviewer's exact claim (kind TITLE, text
   "Alice Qubit has 999 coauthors.", value "Graph poisoning study", subjects [], the mallory `ev:s:` id); it must be
   removed.
2. **B2 (DESCRIPTIVE and numbers).**
   - A DESCRIPTIVE claim is VERIFIED only when its cited graph evidence covers every subject. Otherwise it is
     PARTIALLY_SUPPORTED at best.
   - If a DESCRIPTIVE claim contains collaboration or relation wording (for example coauthored, collaborated,
     path, connected, bridge, or community), it is not verified as descriptive. It must be a typed claim with matching
     evidence, or it is UNSUPPORTED.
   - Mixing semantic and graph citations never upgrades a claim to VERIFIED.
   - `numbersIn` extracts digit runs from every token, including tokens containing `:` and `/`.
   - Add tests for "Alice Qubit coauthored with Mallory Poison" citing Identity evidence, for `coauthors:999`, and for
     `999/1000`.
3. **M1 (uncertainty).** Model `uncertainty` strings must not reach the answer unverified. Either restrict them to a
   closed set of reason codes or screen them (instruction-like text and any number lead to rejection). Add a test with
   hostile uncertainty text.
4. **M2 (resolver).**
   - (a) When a name is resolved by context, the answer and the audit state the basis and list the competing
     candidate ids.
   - (b) Bind the institution only to the name it is attached to in the question. If the binding is unclear, do not
     use it.
   - (c) Do not use coauthor context for SHORTEST_PATH or DIRECT_COAUTHORS.
   - (d) Apply `MinMatchConfidence` to a candidate chosen by context.
   - Add tests for each of (a) to (d).

## Also fix
5. **m1:** make `retrieve` take its reads from `PlanAllowlist.access` (or assert against it at runtime). Add a test that
   fails if a read outside the list is used. `QueryPlan.validate` rejects names on operations that have no Directory
   access.
6. **m2:** a failed audit write fails closed. Return status Failed, or withhold the answer and say the audit failed.
   Add a test.
7. **m3:** render each fact line with its evidence id, or correct the documentation and prompt. Bump the prompt
   version if its text changes.
8. **m4:** fix `fromCandidate`'s runId. Give membership, member, and coauthor-list facts the provenance that is
   available. Make the path summary cite every hop's evidenceRef. List the Membership evidenceRef gap as a known
   failure mode.
9. **m5:** extract `venue` in the rule planner and use it as a vector filter or query term (or document exactly how
   it is used). Hash or remove raw names, topic, and institution in the audited plan, or correct the report.
10. **m6:** report graph plan accuracy over the 15 graph cases only, and print a separate line for the other
    categories.
11. **m7:** the answer text for the weighted measure says it ranks collaboration volume (W_r), not the single strongest
    pair. If cheap, add a strongest-pair answer using edge jointPublicationCount; otherwise document it.
12. **n1, n2:** do not surface raw transport or store error strings in the answer (use fixed reason codes). Record
    `Prompt.sha256` in the audit.

If a prompt or schema changes, bump its version (for example v2) and update the tests. Keep the old versions only if
something still uses them.

## Run
`JAVA_HOME=/Library/Java/JavaVirtualMachines/temurin-17.jdk/Contents/Home PATH=$JAVA_HOME/bin:/Users/abdulswork/Downloads/sbt/bin:$PATH .claude/hooks/run-sbt-check.sh`
Also run `sbt -batch "rag/testOnly *Benchmark*"` with the same JAVA_HOME and report the exact summary lines. Never
commit. Report every report-contract field, each finding's resolution, the new prompt and schema versions, and which
new tests failed before the fix. Work fast.
