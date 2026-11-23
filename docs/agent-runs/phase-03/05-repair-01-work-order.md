# Repair 01 — work order DS-P3-02 (orchestrator → dataset-engineer, verbatim)

Source: review 1 findings M3, m8, and the download.sh nits (03-review-findings.md).
sbt was still not installed when this repair ran.

```
Work order DS-P3-02 (orchestrator → dataset-engineer), from code review of DS-P3-01. Keep it quick, under 3 minutes. Write only under datasets/**.

M3 (major): in datasets/scripts/download.sh:48, `curl ... | head -c "$MAX_BYTES" > "$TMP" || true` hides curl failures. A truncated or partial file gets stored under the canonical full-snapshot name (e.g. datasets/raw/dblp/dblp.xml.gz) and is reported OK. Fix it:
- Check curl's exit status separately with pipefail/PIPESTATUS. Accept only the exit (23 or SIGPIPE) that the byte cap causes, and fail on any other error.
- Give a capped or truncated file a distinct name (e.g. `<name>.partial-<maxbytes>`) or a sidecar marker, never the canonical name.

Also fix:
- m8: fall back to `sha256sum` when `shasum` is missing (download.sh:39 and make-samples.sh:10).
- Nits: reject `--max-bytes 0` and a flag given with no value, with a clear error message instead of an unbound-variable crash.

Update DatasetManifestContractSuite.scala only if its assertions about download.sh (exactly one curl after the --full guard, capped with head -c) need to change.

Verify with `bash -n` on both scripts, `datasets/scripts/download.sh --dataset dblp` (dry run, no network), and the bad-flag cases. Then run `.claude/hooks/run-sbt-check.sh`. It is expected to return BLOCKED because sbt is not installed. Report exactly what you ran and the results.
```
