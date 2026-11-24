# Phase 4 code-reviewer re-review after repair-01

Verdict: **APPROVE** for the Phase 4 gate. The approval is conditional on the human recording MAJOR-3 (a precondition for Phase 5) and MAJOR-4 as gated follow-ups. The verbatim report is in the session transcript.

Verified fixed: MAJOR-1, MAJOR-2, MINOR-5, MINOR-6, MINOR-9, the scanner rewrite and truncated-record handling, and the bare `doi:` ee. Core: no stable ID changes (WorkId pinned to normalizeTextV1; golden vector passes); the migration note is adequate.

Open findings (non-blocking):
1. MINOR: an unclosed record swallows the records after it, and the result depends on how the file is split (InputFormats.scala:168-185). Follow-up for hadoop-engineer.
2. MINOR: a split that starts inside a comment or CDATA section can emit a commented-out record (documented limit, InputFormats.scala:28-29).
3. MINOR: the sbt check log for seq=132 was missing from the evidence. Now filed: 02-command-output/sbt-check-repair01-seq132.txt.
4. NIT: the StableHash.scala:53-54 wording should read "after NFKC and lowercasing".
5. NIT: consider bumping HadoopFormats.FeatureVersion if any pre-repair output was kept.

Deferred: MAJOR-3 (core promotion and MentionId; blocks Phase 5, domain-engineer) and MAJOR-4 (JDK 17 pin, build-engineer).
