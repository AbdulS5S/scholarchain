# Phase 9 repair 05: rag-engineer (review 17, small fix)

Date: 2026-11-26. Routed by: orchestrator. Agent: `rag-engineer`.
Source: `docs/agent-runs/phase-09/17-re-review-3-rag-findings.md` (REQUEST-CHANGES: 1 MAJOR, 1 MINOR).
The human asked for small changes only.

## Scope (only these items)
1. **MAJOR 1 (paper-title field confusion).** Delete the profile-section title parse (`fromProfile`, together with the
   `ProfileSection` and `ProfileWork` patterns). Researcher profiles carry no work ids, so it can never verify there,
   and it is unsafe on paper documents. Restrict the remaining `Title:` parse to items whose doc type is the
   representative-paper type (`paper_summary`). Keep the existing check that the work id must be in `item.entityIds`.
2. **Test for MAJOR 1 (write it first and record that it fails before the fix).** A representative-paper document
   whose Venue, Topic or author field contains a fake "Representative papers ... - 2021 <invented text> (work:w1)"
   line. A TITLE claim with that invented text as its value is UNSUPPORTED, and the invented text never appears in the
   answer. The existing positive TITLE test (R3-P1) must still verify.
3. **Test for MINOR 2.** A DESCRIPTIVE claim whose subject is not covered by the cited semantic items' entity ids is
   UNSUPPORTED. Also assert the case where the claim cites no semantic item. Assert the status, not only the absence
   of text. Fold in NIT 3 if it is a one-line change: empty subjects must not pass coverage.

Do not touch anything else. Do not bump versions unless a prompt or schema text changes. A verifier rule change is
fine as claim-verification.v4, unless you judge it changes the contract, in which case bump it to v5 and say so.

## Run (once each, after the fixes)
`JAVA_HOME=/Library/Java/JavaVirtualMachines/temurin-17.jdk/Contents/Home PATH=$JAVA_HOME/bin:/Users/abdulswork/Downloads/sbt/bin:$PATH .claude/hooks/run-sbt-check.sh`.
It runs the benchmark suite too; report its summary lines from that log. Write only under `modules/rag/**`. Never
commit. Report every report-contract field, the failing-first record, and the exact check result.
