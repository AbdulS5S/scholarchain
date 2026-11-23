---
description: Route a reproducible ScholarChain experiment or load test to experiment-engineer with a manifest and immutable raw results
argument-hint: <experiment-slug> <hypothesis> [environment]
---

# /experiment

Responsible agent: **experiment-engineer**.

Arguments: `$ARGUMENTS`

## Gates

1. The work order states the hypothesis, commit hash, dataset or sample id,
   configuration, seeds, and bounds (records, duration, instances, cost
   ceiling).
2. Runs against a deployed environment need a human approval naming the
   environment and limits.
3. The working tree is clean and `sbt check` passed on `HEAD`.

## Work order for experiment-engineer

1. Write the manifest under `experiments/manifests/<slug>.yaml` before running.
2. Run the experiment or load test from `experiments/**` or `load-tests/**`.
3. Store raw results in a new timestamped directory under
   `experiments/results/raw/` or `load-tests/results/raw/`; never edit existing
   raw results.
4. Derive tables and charts with committed scripts only.
5. Do not change production code, configuration defaults, or gold sets.

Next gate: reproducibility check (a second run, or a replay from raw results)
and review; documentation-engineer may cite only these raw results.
