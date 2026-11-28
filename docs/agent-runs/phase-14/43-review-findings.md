# Work order 42: code-reviewer report on work order 38 (verbatim)

Filed by the orchestrator, 2026-11-27. Verdict: **APPROVE** (no BLOCKER, no MAJOR; 2 MINOR, 2 NIT).

Orchestrator addendum (closes the reviewer's stated limit "I cannot run `git diff`"):
`02-command-output/43-package-sh-git-diff.txt` shows `infra/scripts/package.sh` changed by
23 insertions and 8 deletions in 7 hunks (old lines 18, 22, 89, 91-93, 94, 106, 108). The hunk count and the
line counts equal the diff in `39-infra-agent-report.md`, so no other package.sh lines changed.

---

STATUS: COMPLETE

OWNER: code-reviewer

WORK ORDER: 42, a review of work order 38: `/Users/abdulswork/dev/scholarchain/docs/agent-runs/phase-14/42-review-work-order.md`

FILES CREATED: None

FILES MODIFIED: None

COMMANDS RUN: None. I have no shell. I used Read, Grep and Glob only.

TEST RESULTS: No new runs. I used the filed evidence:
- `/Users/abdulswork/dev/scholarchain/docs/agent-runs/phase-14/39-infra-agent-report.md`
- `/Users/abdulswork/dev/scholarchain/docs/agent-runs/phase-14/02-command-output/39-package-sh-run.log.txt`
- `/Users/abdulswork/dev/scholarchain/docs/agent-runs/phase-14/02-command-output/39-package-manifest.json`
- `/Users/abdulswork/dev/scholarchain/docs/agent-runs/phase-14/41-image-selection-fix-and-aws-steps.md`

VALIDATION RESULTS:

Verdict: APPROVE. I found no BLOCKER and no MAJOR. There are 2 MINOR findings and 2 NIT findings, none of which blocks a commit.

What I checked by reading the files

1. **Image selection.**
   - The old `docker images | grep -v | head -n 1` code is gone from `/Users/abdulswork/dev/scholarchain/infra/scripts/package.sh`. The current file matches the diff in record 39: lines 18-21, 24, 92-108 and 119-123.
   - The choice now depends only on the sbt alias and its image ID (lines 95, 101, 106). The `docker images` listing order, CreatedAt and other tags play no part.
   - The tag is applied by ID (line 106) and checked again (line 108).
   - `build.sbt` lines 191-199 set `dockerRepository := None`, `dockerUsername := None`, `dockerUpdateLatest := false` and `Docker / packageName := "scholarchain-services"`. So the alias has no registry prefix and dockerLocal tags only `<name>:<version>`. Log line 91 agrees: "Built image scholarchain-services with tags [0.1.0-dev]". Log line 47 shows the build ran with `-t scholarchain-services:0.1.0-dev --platform linux/amd64`.
   - A cached rebuild that gives the same ID as before is accepted, which is correct. `id_before_build` is only logged, never compared, so it causes no false failures.

2. **Fail-closed paths (read, not run).** Every failure stops the script; none is silent.
   - **sbt fails (line 95):** with `pipefail`, the pipeline fails, the assignment fails, and `set -e` plus the ERR trap in `/Users/abdulswork/dev/scholarchain/infra/scripts/lib.sh` (lines 86-92) exit non-zero.
   - **Bad alias (lines 96-97):** anything that does not match `^scholarchain-services:[A-Za-z0-9_][A-Za-z0-9._-]{0,127}$` reaches `sc_fail` (exit 1). That covers a registry prefix, ANSI escape codes, a `[info]`-style line, or empty output.
   - **Alias missing after the build (lines 101-102):** `|| true` plus the empty check gives `sc_fail`.
   - **Platform inspect fails (line 103):** there is no `|| true`, so `set -e` and the ERR trap exit.
   - **Wrong platform (line 104), and tag points to a different ID (line 108):** both reach `sc_fail`.
   - **Not exercised:** the agent ran none of these branches (the report says so; see MINOR-1).

3. **Reading the sbt `print` output.**
   - CR characters are stripped (`tr -d '\r'`), empty lines are dropped, and only the last line is kept.
   - `-no-colors` and `--error` keep log lines off stdout.
   - JVM warnings go to stderr, which the command substitution does not capture.
   - In the actual run, the `print` call left nothing in the log (no `[info]` lines before line 47's dockerLocal output). That is consistent with `--error` suppressing logs on stdout, and log line 26 shows the alias was read correctly.
   - sbt client mode: the repo has no `.sbtopts`, `.jvmopts` or `.sbtrc` (Glob), and the script runs `sbt -batch`, not `sbtn`. If a user's environment forces client mode, the output format changes and the regex fails closed. It cannot select the wrong image.

4. **`--push-ecr` and deploy.sh.**
   - With `--push-ecr`, the push (lines 110-117) uses `scholarchain-services:$TAG`, the tag already confirmed to equal BUILT_ID.
   - `/Users/abdulswork/dev/scholarchain/infra/scripts/deploy.sh` line 103 calls `package.sh --out-dir "$PKG_DIR"` without `--push-ecr`. It then pushes `scholarchain-services:$SHA` itself (lines 109 and 115+), and that local tag was made by the ID-verified `docker tag`.
   - deploy.sh reads only `.image_step` (line 98), `.dirty` (line 105) and `$pkg[0].jars` (line 203) from the manifest, so the new fields cannot break it.
   - The package-reuse risk at deploy.sh:97-104 is out of scope, as the work order says.

5. **The linux/amd64 check.**
   - It complements build.sbt rather than duplicating it. build.sbt's `checkImagePlatform` (lines 308-318) checks the build command and the buildx settings. package.sh line 104 checks the image that was actually built. Neither replaces the other.
   - It sits inside `if [ "$SKIP_IMAGES" = false ]` (lines 90-124), so `--skip-images` runs never reach it.
   - `--push-ecr` together with `--skip-images` is refused earlier (line 50).

6. **Manifest contract.**
   - `source_alias` and `platform` are added only inside `images[]` (line 121). The schema name stays `package-manifest.v1`, and no field was removed or renamed.
   - The only other consumer, `/Users/abdulswork/dev/scholarchain/infra/scripts/archive-evidence.sh` line 148, copies the files without parsing them.
   - The filed manifest `39-package-manifest.json` contains both fields and agrees with log line 94.

7. **Quoting and shell safety.**
   - All expansions are quoted.
   - `sc_fail` prints through `printf '%s'`, so an odd alias string cannot be read as a format string.
   - The sbt task argument is in single quotes.
   - No `eval` or unquoted word splitting is involved.

8. **Ownership.**
   - Both changed paths are under `infra/scripts/`, owned by `infra-engineer`.
   - The two README hunks are at `/Users/abdulswork/dev/scholarchain/infra/scripts/README.md` lines 44-49 and line 160, and they match record 39.
   - No build source changed, so `sbt check` is not required.
   - Limit: I cannot run `git diff` to confirm that no other lines of package.sh changed. I compared the whole current file against the reported diff and found no discrepancy.

What rests on the report or log only (UNVERIFIED by me)
- Fail-before: the old pipeline picked the decoy 5 of 5 times. No raw log of those five runs is filed separately; it is stated in record 39, commands 3-4.
- The `docker image inspect` table after the run, and the decoy's removal.
- `bash -n` passing (records 39 and 41).
- That `.Os/.Architecture` on a containerd image index gives the right platform. It worked on this Mac: log line 88 shows ID `c1dda03d` is a manifest list with an attestation manifest. How this behaves for multi-platform indexes, or after an ECR push, is untested.
- The Fargate-shaped results in `40-packaged-image-fargate-sim.txt`. This review did not need them, and I did not re-read them.

Findings

- **MINOR-1: the failure branches have no evidence** (`infra/scripts/package.sh` lines 96-97, 102, 104 and 108).
  - The four fail-closed branches are correct by reading, but no run shows any of them firing. There is no test harness for infra scripts, so the only behavioral proof is the decoy pass-after.
  - Failure scenario: a later edit breaks one branch, for example the regex is loosened or `|| true` is added at line 103. A wrong image could then pass with nothing to catch the regression.
  - Suggested follow-up, not required for this commit: a scratch-copy run with a stub `sbt` that prints a bad alias, and a stub `docker` that reports `linux/arm64`, recording exit 1 for each.

- **MINOR-2: the platform is checked by alias, not by ID** (`infra/scripts/package.sh` line 103).
  - `BUILT_PLATFORM` comes from inspecting `"$BUILT"` (the alias), while the tag and the manifest use `BUILT_ID` from line 101.
  - Failure scenario: a second `sbt dockerLocal` in another terminal moves `scholarchain-services:0.1.0-dev` to an arm64 build between lines 101 and 103. The check then approves the platform of a different image than the one tagged at line 106.
  - The window is narrow and needs a concurrent local build. Fix: inspect `"$BUILT_ID"` at line 103.

- **NIT-1: Docker errors are reported as "not found"** (`infra/scripts/package.sh` line 101).
  - `2> /dev/null || true` hides why the inspect failed. If the daemon stops right after dockerLocal, the message says "not found after dockerLocal" instead of the real daemon error.
  - The script still fails closed; only the diagnosis is affected.

- **NIT-2: one extra sbt start** (`infra/scripts/package.sh` line 95).
  - The alias read is a separate sbt JVM start, about 4 s per the report, and is bounded by `SBT_TIMEOUT`.
  - It could be folded into the dockerLocal invocation, but keeping it separate makes the stdout parsing simpler and safer. No action needed.

ASSUMPTIONS:
- sbt-native-packager's `publishLocal` tags exactly `dockerAliases`, which here is the single `dockerAlias`, because `dockerUpdateLatest` is false and no extra aliases are set in the build.sbt lines I read (179-204). The log line "with tags [0.1.0-dev]" supports this.
- The package.sh lines outside record 39's diff are unchanged from bccf3f1. I could not run `git diff` to check.

RISKS:
- The deploy.sh package-reuse path (lines 97-104) does not compare `local_image_id`. It is out of scope and already noted by the agent.
- How the containerd image index (with its attestation manifest) behaves after an ECR push and Fargate pull has not been checked.

MANUAL ACTION REQUIRED: None for this review. The human commits if they accept the APPROVE verdict.

BLOCKED-ON OWNER: None

BLOCKED-ON EVIDENCE: None

NEXT GATE: The human decides on the commit. MINOR-1 and MINOR-2 can go to `infra-engineer` as a follow-up work order if the human wants them.
