# Phase 9 repair 04: rag-engineer (re-review findings on repair 03)

Date: 2026-11-26. Routed by: orchestrator. Agent: `rag-engineer`.
Source: `docs/agent-runs/phase-09/14-re-review-2-rag-findings.md` (verdict REQUEST-CHANGES: 1 BLOCKER, 2 MAJOR).

## Direction (orchestrator)
Finish the structural rule: **no model-authored string reaches the answer.** Apply it to every remaining carrier.

1. **Finding 1 (BLOCKER): evidence ids.**
   - Validate `evidenceIds` at parse time against the evidence-id pattern, with caps on count and length. If any id is
     malformed, the claim is rejected (schema failure, then the bounded retry, then the template fallback).
   - The answer prints only parsed ids that exist in the bundle. Ids that do not exist are reported as a count, never
     as text.
   - Add the reviewer's constructed claim as a failing-first test.
2. **Finding 2 (MAJOR): DESCRIPTIVE prose.**
   - Remove model DESCRIPTIVE prose from the answer entirely. Do not add another screen.
   - Render the "Descriptive context (not verified against the graph)" section deterministically from the semantic
     items the claim cites. Each line shows the index, doc type, entity ids, vector score, source pointer and evidence
     id. Include a TITLE only when it verifies under finding 3. Show no excerpt prose.
   - Require the cited semantic items' entity ids to cover the claim's subjects.
   - Bump answer-claims and the synthesis prompt to v4 if the contract changes (for example, if DESCRIPTIVE `text` is
     now ignored).
   - Add a test with the reviewer's lowercase example. Check that no "mallory" appears in any case.
3. **Finding 3 (MAJOR): TITLE parsing.**
   - Parse titles only from the representative-paper `Title:` field at its fixed position, or from work lines inside
     the "Representative papers" section of a researcher profile.
   - The captured work id must be in `item.entityIds`.
   - Add a test with a poisoned topic label. Normalize both sides of the title comparison the same way (NIT 5).
4. **Finding 4 (MINOR): number screen.** Use code points, `\p{N}` on the raw text before NFKC, and lowercase Roman
   numerals, wherever a number screen still runs, including in the title instruction screen. Add a test.
5. **NITs 6-9:**
   - update the stale v2 text in Synthesis.scala:49 and W17;
   - give the CoauthorList render a separator;
   - apply `Untrusted.clean` to candidate affiliations and source ids in the abstain text;
   - a semantic-only answer with no verified material gets a clear status or label. Keep it Answered with an explicit
     "descriptive context only, no verified graph claims" line, or abstain. Choose one and document it.

Before reporting, list every place a string reaches the answer (`Compose` and everything it calls), with its source
(fixed text, store data, or user text). Confirm that none of them is model-authored.

## Run
`JAVA_HOME=/Library/Java/JavaVirtualMachines/temurin-17.jdk/Contents/Home PATH=$JAVA_HOME/bin:/Users/abdulswork/Downloads/sbt/bin:$PATH .claude/hooks/run-sbt-check.sh`,
then run `sbt -batch "rag/testOnly *Benchmark*"`. Write only under `modules/rag/**`. Never commit. Report every
report-contract field, the failing-first record, each finding's resolution, the version changes, and the
answer-text source list. Work fast.
