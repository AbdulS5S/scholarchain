# Phase 2 repair 01 re-review (code-reviewer)

**Verdict: APPROVE-WITH-FINDINGS. M1: RESOLVED.** 0 BLOCKER, 0 MAJOR, 2 MINOR, 1 NIT.

The reviewer is read-only and used only Read and Grep. It read `.claude/.last-test-run` directly: result=PASSED, projects=9, suites=1, passed=2, failed=0, with git_head and run_id present. It marked the probe outputs and `.claude/state/sbt-check-last` as UNVERIFIED because it cannot run commands. The orchestrator's own read of that file shows `exit=0 status=PASSED seq=51`.

## Q1. Can the marker say PASSED without the required tests passing in the same invocation?

No.

- **`sbt check`:** `clearTestMarker` runs first (build.sbt:317), so any later failure leaves the marker at RUNNING. Each command in the alias is a separate task run, so the earlier contract-test step cannot stand in for markTestRun's own `test`.
- **`sbt markTestRun` alone:** `Def.sequential` resets the marker before the tests run (build.sbt:255-310). A failing test aborts the task before anything is written, leaving RUNNING. A non-passed result, any failure, or 0 suites writes FAILED and throws (294-305).
- **Interrupted run:** leaves RUNNING, apart from m2 below.
- **Subproject `markTestRun`:** not defined; the key exists only on root.

## Q2. New defects

| # | Location | Finding | Owner |
|---|---|---|---|
| m1 MINOR | build.sbt:273-282 | `git_head` records HEAD only. It does not show whether the tree had uncommitted changes, so a PASSED marker can seem to describe `bf3f219` while most of the build is untracked. Add `git_dirty` (from `git status --porcelain`) or a tree hash. | build-engineer |
| m2 MINOR | build.sbt:295,301,306 | `IO.write` is not atomic. An interrupted PASSED write could leave a truncated file that still says `result=PASSED`. Write to a temp file and move it into place, or have readers require the `run_id` line. | build-engineer |
| n1 NIT | build.sbt:36-37 | The header comment for the `check` alias doesn't mention `clearTestMarker`. | build-engineer |

**Observation:** the suites>0 guard is global, so projects with no tests pass silently. That is acceptable for a skeleton.

## Q3. Does the docs wording match the code?

Yes. docs/agents.md:35-45 and :83 match build.sbt:245-310 and :317, and docs/agents.md:82 matches .gitignore:16-17. One gap: "PASSED" does not imply a clean tree (see m1).

## Remaining gate

The human ratifies the docs/agents.md amendment and starts a fresh session.
