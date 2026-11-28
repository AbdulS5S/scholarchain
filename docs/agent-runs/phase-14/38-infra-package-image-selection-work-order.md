# Work order 38: package.sh must tag the image dockerLocal just built (infra-engineer)

Date: 2026-11-27. Routed by the orchestrator. Human decision (in conversation): "Make sure the script picks
the app it just built. Test it on my Mac with both copies there and save the result in the Phase 14 folder.
... Wait for me before deploying."
Context: review finding 1 (`35-review-findings.md`) and `37-review-followup-image-selection.md`: on this Mac
`infra/scripts/package.sh:91` picked the leftover `scholarchain-services:0.1.0-dev-amd64-localcheck`
(`f5a0d640c785`) once and `scholarchain-services:0.1.0-dev` (`0153bdf8f79d`) once, because both have the
same CreatedAt.

Ownership relied on (`docs/agents.md`): `infra-engineer` owns `infra/scripts/**`. `build.sbt` is
`build-engineer`'s and is NOT changed here.

## Task

1. Change `infra/scripts/package.sh` so the image it tags and records (and would push with `--push-ecr`) is
   exactly the image `sbt dockerLocal` built in this run. It must not depend on `docker images` order,
   CreatedAt, or other tags in the local store. For example, resolve the exact tag sbt builds
   (`scholarchain-services:<sbt services version>`, read from sbt rather than hard-coded) and fail if it
   is missing. Record its image ID and architecture in the manifest if that is cheap.
2. Test on this Mac, locally only, with BOTH copies present (`0.1.0-dev` and `0.1.0-dev-amd64-localcheck`).
   Show it fails before and passes after: with the old logic, make the wrong choice deterministic (for
   example build a tiny newer decoy image tagged under `scholarchain-services:`), show the old selection
   picks the decoy, then show the fixed script tags the `dockerLocal` image ID. Remove any decoy you create.
   Do not delete `0.1.0-dev` or `0.1.0-dev-amd64-localcheck`.
3. Run package.sh WITHOUT `--push-ecr` (use `--allow-dirty`, since the tree is uncommitted, and an output
   directory under the scratchpad or `/tmp`). No AWS call, no push, no plan, no apply.
4. `bash -n` and shellcheck (if installed) on the changed script. Update `infra/scripts/README.md` if the
   behavior it describes changes.

## Must not

No AWS calls, no docker push, no ECR login, no terraform plan/apply, no edits outside `infra/**`.
No running deploy.sh, run-pipeline.sh, cleanup.sh, rollback.sh, or smoke-test.sh.
