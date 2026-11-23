# Agent-run evidence

This directory holds the evidence for every ScholarChain phase. It is
human-owned: the orchestrator may assemble agent output here, but no
implementation agent writes here, and no agent ever rewrites a human decision.
(This README was authored by `factory-engineer` in the Phase 1 work order as a
one-time exception requested by the human.)

## Directory layout

One directory per phase, numbered and named:

```
docs/agent-runs/
  phase-01-constitutional-factory/
    00-work-order.md
    01-agent-report.md
    02-command-output/
      validate-agent-files.txt
      sbt-check.txt
    03-review-findings.md
    04-human-decision.md
    05-repair-01-work-order.md
    05-repair-01-agent-report.md
    06-commits.md
```

Directory names follow `phase-NN-<slug>`, where `NN` is a two-digit phase
number and `<slug>` is lowercase words joined by hyphens. Repairs are numbered
`05-repair-NN-*` in the order they happened.

## Required records

| File | Content | Written by |
|---|---|---|
| `00-work-order.md` | The exact work order sent to the agent, including the authority matrix or ownership rows it relied on | Orchestrator |
| `01-agent-report.md` | The agent's final report, verbatim, with every report-contract field | Orchestrator (copied) |
| `02-command-output/` | Deterministic command output: the exact command, working directory, commit hash, exit code, and full stdout and stderr. No summaries in place of output | Orchestrator |
| `03-review-findings.md` | The `code-reviewer` report, verbatim, and the verdict | Orchestrator (copied) |
| `04-human-decision.md` | RATIFIED, REJECTED, or CHANGES-REQUESTED, with date, name, and conditions | Human only |
| `05-repair-NN-*` | Work order and report for each repair after review or rejection | Orchestrator |
| `06-commits.md` | Commit hashes and messages for the phase, and the branch | Orchestrator, after the human commits or approves the commit |

## Rules

1. Records are append-only. Corrections are new files that reference the
   original; nothing is rewritten after the human decision.
2. Command output is pasted, not paraphrased. Checks that could not be run
   are listed with the reason.
3. Secrets never appear in evidence. Redact before filing.
4. **Hidden model reasoning is not stored.** Evidence consists of work orders,
   final reports, command output, review findings, human decisions, repair
   records, and commit hashes. Internal chain-of-thought or scratch reasoning
   is neither requested nor recorded.
5. A phase is complete only when `04-human-decision.md` says RATIFIED and
   `06-commits.md` lists the commits.
