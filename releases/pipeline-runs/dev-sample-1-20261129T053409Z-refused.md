# Pipeline run record: dev sample-1 (REFUSED before execution)

- Environment: dev
- Run label: sample-1
- Executor: deploy-engineer
- Outcome: REFUSED by infra/scripts/run-pipeline.sh at step verify-deployed-revision, exit code 5.
  No Step Functions execution was started and no EMR cluster was created.
  The script wrote no infra/plans/dev/pipeline-runs/<execution>.json, so there is nothing to copy.

## Human approval (verbatim, as routed by the orchestrator)

"I approve one dev run of sample-1 using the four files in raw/sample-1/. That's 20 records,
with up to 5 AWS machines. Tell me if it's still running after an hour, and ask me before retrying."
Wait limit: 60 minutes (state machine hard timeout 14400 s).

## Gates (checked immediately before the run, 2026-11-29T05:33:14Z)

- `git status --porcelain`: empty (clean tree)
- `git rev-parse HEAD`: 192cf20a81827cc028bb237d36d05d3b86a30320
- `bash -n infra/scripts/run-pipeline.sh`: OK
- sbt check: PASSED on 5d661b8 (seq 577), per orchestrator. Since then only infra/scripts/deploy.sh and releases/** have changed.
- Dataset manifest: datasets/dataset-manifest.yaml, sha256 568a89b1b1893140fe9c6443ad54ce7585db7c0a8ff01bfe8200e989140239c1
  (re-computed with `shasum -a 256`). Note: run-pipeline.sh line 99 looks for datasets/manifest.yaml,
  so a run record from the script would say dataset_manifest_sha256=none.
- Input: s3://scholarchain-dev-raw-188382149954/raw/sample-1/ (4 files, 20 records: 7 crossref, 5 dblp, 6 openalex, 2 orcid), uploaded by the human. The script's input-presence check passed.

## Command

```
infra/scripts/run-pipeline.sh dev --run-label sample-1 --input-prefix raw/sample-1/ --max-instances 5 --wait-seconds 3600 \
  > /tmp/scholarchain-release/pipeline-sample-1.log 2>&1; echo $?
```

- Start (UTC): 2026-11-29T05:34:09Z
- End (UTC): 2026-11-29T05:34:36Z (27 s)
- Exit code: 5 (matches `SCHOLARCHAIN_EXIT code=5`)

## Script output (SCHOLARCHAIN_* lines, verbatim)

```
SCHOLARCHAIN_STEP script=run-pipeline.sh step=terraform-init phase=end status=ok exit=0 time=2026-11-29T05:34:24Z
SCHOLARCHAIN_STEP script=run-pipeline.sh step=verify-bounds phase=begin time=2026-11-29T05:34:24Z
SCHOLARCHAIN_STEP script=run-pipeline.sh step=verify-bounds phase=end status=ok exit=0 time=2026-11-29T05:34:24Z
SCHOLARCHAIN_STEP script=run-pipeline.sh step=verify-deployed-revision phase=begin time=2026-11-29T05:34:24Z
SCHOLARCHAIN_RETRY script=run-pipeline.sh attempt=1 exit=254 command=sc_with_timeout
SCHOLARCHAIN_RETRY script=run-pipeline.sh attempt=2 exit=254 command=sc_with_timeout
SCHOLARCHAIN_REFUSED script=run-pipeline.sh reason=s3://scholarchain-dev-artifacts-188382149954/jars/192cf20a81827cc028bb237d36d05d3b86a30320/scholarchain-hadoop-job.jar missing: deploy revision 192cf20a81827cc028bb237d36d05d3b86a30320 first
SCHOLARCHAIN_STEP script=run-pipeline.sh step=verify-deployed-revision phase=end status=failed exit=5 time=2026-11-29T05:34:36Z
SCHOLARCHAIN_EXIT script=run-pipeline.sh code=5 time=2026-11-29T05:34:36Z
```

Each retry was preceded by `aws: [ERROR]: An error occurred (404) when calling the HeadObject operation: Not Found`.

## Cause

run-pipeline.sh (lines 78-80) looks for the jars under `jars/<HEAD sha>/`. HEAD is 192cf20, but the
deployed release is dev-0ed33d5-001 (releases/records/dev-0ed33d5-001.yaml), whose jars are under
`jars/0ed33d5.../`. The only changes from 0ed33d5 to 192cf20 are in releases/** (git diff --stat: 5 files, all release records and reports),
so the jar contents would be the same, but the script keys on the exact commit.

## Resources

None created. Nothing new is running or billed by this attempt.

## Decision needed (human)

No retry was attempted. Options for the human to choose from (deploy-engineer takes no action on them):
(a) deploy revision 192cf20 to dev through /deploy so its jars are published, then re-approve the run; or
(b) have infra-engineer change run-pipeline.sh so it can target a deployed release revision (for example
    with an explicit, approved revision argument), then re-approve.
