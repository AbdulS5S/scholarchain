# Orchestrator correction 01

Date: 2026-11-26. Refers to `10-repair-06-test-agent-report.md`.

The orchestrator note in that file ("in the agent's message the N1 escapes were rendered as the raw characters;
they are shown here as the `\uXXXX` escapes the report describes") was wrong. The re-review (`13-re-review-findings.md`
R2) verified that `ConfigAndUnicodeSuite.scala:126` still contains raw invisible characters. The original file is left
unchanged (append-only); this correction supersedes that note. R2 is routed in `14-repair-08-round2-work-orders.md`.
