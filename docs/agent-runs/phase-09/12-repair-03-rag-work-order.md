# Phase 9 repair 03: rag-engineer (re-review findings on repair 02)

Date: 2026-11-26. Routed by: orchestrator. Agent: `rag-engineer`.
Source: `docs/agent-runs/phase-09/11-re-review-rag-findings.md` (verdict REQUEST-CHANGES: 3 BLOCKER, 1 MAJOR).

## Direction (orchestrator)
Two repair rounds have patched individual examples. The reviewer has shown that the attack class remains open: the
model's free prose reaches the user labelled VERIFIED. Close it structurally, not with more keyword rules:

- **The model's prose is never presented as verified.** For every typed kind (IDENTITY, COUNT, TEAM_SIZE, PATH_HOP,
  COMMUNITY, BRIDGE, TIME_WINDOW, TITLE), the text the user sees is rendered deterministically by rag from the
  verified structured fields (kind, subjects, attribute, value, window) and the cited evidence, in the way
  `TemplateSynthesizer` already renders text. The model's `text` field is either ignored for typed claims or removed
  from the schema. Bump answer-claims and the synthesis prompt to v3.
- **PATH_HOP** requires exactly the two endpoint subjects of the cited edge or hop. Its attribute and value are
  checked against that edge's facts (for example jointPublicationCount and years).
- **TITLE** is rendered as a fixed template, for example `Representative paper for <subject>: "<title>"`. Its `value`
  must equal a title field of the cited semantic item exactly, not a substring of an excerpt. The cited item's
  entity ids must cover the subjects. A VERIFIED TITLE never counts as material for a graph question (finding 6).
- **DESCRIPTIVE** model prose may still be shown, but only in a separate, clearly labelled section ("Descriptive
  context (not verified against the graph)"). It is never VERIFIED and never counts as material. It still goes
  through the screens. Any number, including after NFKC normalization (non-ASCII digits and English number words),
  and any person name or researcher id outside its subjects cause it to be removed.
- **Numbers are backed only by evidence values** that match the specific attribute of the claim. A claim's own
  `value` or window never backs a number (findings 2 and 7). The verbatim-id skip applies only to whole evidence
  strings or `;`-separated components, never to an all-digit token (finding 5).

## Required tests (write failing-first, record which fail before the fix)
- Every constructed claim in findings 1a, 1b, 1c, the DESCRIPTIVE example, 2, both examples in 3, 4 (fullwidth
  digits and "nine hundred"), 5 and 7. Each must end up removed or labelled, and no invented edge or number may appear
  in the final answer text.
- A positive test: a legitimate TITLE claim is VERIFIED and rendered from the template.
- A positive test: a legitimate PATH_HOP claim is rendered with its edge's real weight and years.

## Also fix
- Finding 6: a TITLE claim is not material for `needsGraph`.
- Finding 8: bump `template-synthesizer` to v2.
- NITs 9-13: stale v1 doc references; W20 also checks the uncertainty enum; the duplicate scaladoc; the evidenceRef
  gap noted at `fromMembership`; audit name hashes use the `sha256:` prefix. Unsalted hashing is acceptable; note it as
  a known limitation and do not add a secret.
- NIT 10 (optional): a recording-reader test that the reads actually observed stay within the allowlist.

Update the benchmark if needed. Its gates must still pass, and the summary lines are reported exactly.

## Run
`JAVA_HOME=/Library/Java/JavaVirtualMachines/temurin-17.jdk/Contents/Home PATH=$JAVA_HOME/bin:/Users/abdulswork/Downloads/sbt/bin:$PATH .claude/hooks/run-sbt-check.sh`,
then run `sbt -batch "rag/testOnly *Benchmark*"`. Write only under `modules/rag/**`. Never commit. Report every
report-contract field, each finding's resolution, the version changes, and the failing-first record. Work fast.
