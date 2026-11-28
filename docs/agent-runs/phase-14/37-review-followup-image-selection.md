# Phase 14: orchestrator follow-up on review finding 1 (image selection in package.sh)

Date: 2026-11-27. Local, read-only Docker listing; no AWS call, no file outside `docs/agent-runs/**` changed.

Review 35, finding 1 says `infra/scripts/package.sh:91` picks the first non-SHA `scholarchain-services`
tag and could pick the leftover `0.1.0-dev-amd64-localcheck` image (`f5a0d640c785`) instead of the
`dockerLocal` image `0.1.0-dev` (`0153bdf8f79d`).

Observed on this Mac with the same pipeline as package.sh:91:

- First run, in session (output not filed): picked `scholarchain-services:0.1.0-dev-amd64-localcheck`
  (the wrong image).
- Second run, filed as `02-command-output/36-package-sh-image-selection.txt`: picked
  `scholarchain-services:0.1.0-dev` (the right image).

Both images report the same `CreatedAt` (2026-11-27 17:07:40 -0600), because the amd64 `dockerLocal` build
reused the cached layers of the localcheck build. So the order `docker images` lists them in is not
stable, and package.sh's choice is not deterministic while both tags exist. **Finding 1 is confirmed as a
live risk on this host.**

Status: the work order 30 diff is APPROVED (review 35). Finding 1 sits in `infra-engineer` territory and
was there before this diff; it is not fixed. Findings 2 to 5 (build-engineer, MINOR/NIT) are not fixed.
Routing is the human's call.
