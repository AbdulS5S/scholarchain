---
description: Open a ScholarChain incident and route read-only diagnosis to incident-responder
argument-hint: <environment> <short-symptom-slug>
---

# /incident

Responsible agent: **incident-responder**.

Arguments: `$ARGUMENTS`

## Work order for incident-responder

1. Create `docs/incidents/YYYY-MM-DD-<slug>/report.md` with symptoms, impact,
   start time (UTC), environment, and the latest release record.
2. Diagnose using read-only commands and the read-only `aws-api` MCP server
   only. Never read secret values.
3. Record a timeline, evidence for each finding, the most likely cause, and a
   confidence level.
4. Propose the smallest bounded recovery (usually `/rollback` to a named
   release) with its risk. Do not execute it.
5. Return the report and stop.

## Escalate to the human immediately for

Data loss or corruption, security exposure or suspected credential leak,
anything requiring schema change, destructive repair, IAM or network change,
or cost runaway.

Next gate: human decision on recovery. For an approved rollback the human
invokes `/rollback` (a human-only command) and the orchestrator then routes it
to incident-responder; code fixes route to the owning agent through the
orchestrator.
