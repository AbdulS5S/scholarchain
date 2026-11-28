# Work order 38: infra-engineer final report (verbatim)

Filed by the orchestrator, 2026-11-27. Full package.sh output: `02-command-output/39-package-sh-run.log.txt`;
manifest: `02-command-output/39-package-manifest.json`.

## Report (infra-engineer, WO 38)

`package.sh` now tags exactly the image `sbt dockerLocal` built in this run. The old code took the first non-SHA `scholarchain-services` tag from the listing. Fail-before and pass-after are shown on this Mac with both copies present. No AWS call, push, ECR login, terraform plan or apply, or deploy, run-pipeline, cleanup, rollback or smoke-test script was run. The run did move the `0.1.0-dev` tag to a new image ID (explained under RISKS).

- **STATUS:** COMPLETE
- **OWNER:** infra-engineer
- **WORK ORDER:** 38, `/Users/abdulswork/dev/scholarchain/docs/agent-runs/phase-14/38-infra-package-image-selection-work-order.md`. Also read: 35-review-findings.md (finding 1) and 37-review-followup-image-selection.md.
- **FILES CREATED:** None in the repo. Scratch only, under `/private/tmp/claude-503/-Users-abdulswork-dev-scholarchain/885be62a-003f-44b3-b296-2474bc3b8aa4/scratchpad/`:
  - `decoy/` (Dockerfile and decoy.txt)
  - `pkg-wo38/` (jars, SHA256SUMS, manifest.json)
  - `pkg-wo38.log` (full package.sh output)
- **FILES MODIFIED:**
  - `/Users/abdulswork/dev/scholarchain/infra/scripts/package.sh`
  - `/Users/abdulswork/dev/scholarchain/infra/scripts/README.md` (this file already had uncommitted changes from earlier work; only the two hunks below are mine)

### Exact diff of package.sh
```
@@ -15,11 +15,13 @@
-# Steps: verify-tree -> build-jars (sbt packageJobs) -> build-image (sbt dockerLocal, then
-# docker tag scholarchain-services:<tag>) -> [push-image] -> manifest.
+# Steps: verify-tree -> build-jars (sbt packageJobs) -> build-image (read the alias dockerLocal
+# tags from sbt `services/Docker/dockerAlias`, run sbt dockerLocal, check that exact alias exists
+# and is linux/amd64, docker tag its image ID as scholarchain-services:<tag>; other local
+# scholarchain-services tags are never considered) -> [push-image] -> manifest.
 # Output: ...
-# images with local image id and, after a push, the registry digest).
+# images with local image id, source alias, platform and, after a push, the registry digest).
@@ -87,11 +89,23 @@
   sc_step "build-image"
+  # The exact alias dockerLocal tags (Docker/packageName:Docker/version, from sbt, never
+  # hard-coded). Only this tag is used: other scholarchain-services tags in the local store,
+  # their CreatedAt and the `docker images` listing order play no part in the choice.
+  BUILT="$(cd "$SC_REPO_ROOT" && sc_with_timeout "$SBT_TIMEOUT" sbt -batch -no-colors --error 'print services/Docker/dockerAlias' | tr -d '\r' | sed -n '/./p' | tail -n 1)"
+  printf '%s' "$BUILT" | grep -Eq '^scholarchain-services:[A-Za-z0-9_][A-Za-z0-9._-]{0,127}$' ||
+    sc_fail "sbt services/Docker/dockerAlias returned '$BUILT', expected scholarchain-services:<version> (no registry prefix)"
+  BEFORE_ID="$(docker image inspect --format '{{.Id}}' "$BUILT" 2> /dev/null || echo none)"
+  echo "SCHOLARCHAIN_PACKAGE_IMAGE_SOURCE alias=$BUILT id_before_build=$BEFORE_ID"
   (cd "$SC_REPO_ROOT" && sc_with_timeout "$SBT_TIMEOUT" sbt -batch -no-colors dockerLocal)
-  BUILT="$(docker images --format '{{.Repository}}:{{.Tag}}' scholarchain-services | grep -v -E ':[0-9a-f]{40}(-dirty)?$' | head -n 1 || true)"
-  [ -n "$BUILT" ] || sc_fail "local image scholarchain-services not found after dockerLocal"
-  docker tag "$BUILT" "scholarchain-services:$TAG"
+  BUILT_ID="$(docker image inspect --format '{{.Id}}' "$BUILT" 2> /dev/null || true)"
+  [ -n "$BUILT_ID" ] || sc_fail "image $BUILT (the alias dockerLocal tags) not found after dockerLocal"
+  BUILT_PLATFORM="$(docker image inspect --format '{{.Os}}/{{.Architecture}}' "$BUILT")"
+  [ "$BUILT_PLATFORM" = linux/amd64 ] || sc_fail "image $BUILT is $BUILT_PLATFORM, expected linux/amd64 (Fargate X86_64)"
+  echo "SCHOLARCHAIN_PACKAGE_IMAGE_SOURCE alias=$BUILT id=$BUILT_ID platform=$BUILT_PLATFORM"
+  docker tag "$BUILT_ID" "scholarchain-services:$TAG"
   IMAGE_ID="$(docker image inspect --format '{{.Id}}' "scholarchain-services:$TAG")"
+  [ "$IMAGE_ID" = "$BUILT_ID" ] || sc_fail "scholarchain-services:$TAG is $IMAGE_ID after tagging, expected $BUILT_ID"
@@ -103,9 +117,10 @@
   IMAGES_JSON="$(jq -n --arg name scholarchain-services --arg tag "$TAG" --arg id "$IMAGE_ID" --arg repo "$PUSH_REPO" --arg digest "$DIGEST" \
-    '[{name: $name, tag: $tag, local_image_id: $id, repository: ..., digest: ...}]')"
+    --arg src "$BUILT" --arg platform "$BUILT_PLATFORM" \
+    '[{name: $name, tag: $tag, local_image_id: $id, source_alias: $src, platform: $platform, repository: (if $repo == "" then null else $repo end), digest: (if $digest == "" then null else $digest end)}]')"
-  echo "SCHOLARCHAIN_PACKAGE_IMAGE name=scholarchain-services tag=$TAG local_image_id=$IMAGE_ID digest=${DIGEST:-not-pushed}"
+  echo "SCHOLARCHAIN_PACKAGE_IMAGE name=scholarchain-services tag=$TAG local_image_id=$IMAGE_ID source_alias=$BUILT platform=$BUILT_PLATFORM digest=${DIGEST:-not-pushed}"
```
(The two `...` in the removed jq line stand for the same `repository` and `digest` expressions that appear in the added line.)

- **Version source:** the alias is read from sbt, not hard-coded. `services/Docker/dockerAlias` combines `Docker/packageName` and `Docker/version`, which is `version.value` = `0.1.0-dev`.
- **Manifest:** the two new fields (`source_alias`, `platform`) are additive. `deploy.sh` reads only `image_step` and `dirty`, so it is unaffected.

### README diff (my hunks)
```
+`package.sh` image selection: it reads the exact alias `sbt dockerLocal` tags from sbt
+(`print services/Docker/dockerAlias`, today `scholarchain-services:<build version>`), runs
+`dockerLocal`, and tags that alias's image ID as `scholarchain-services:<git sha>[-dirty]`. Other
+local `scholarchain-services:*` tags, their creation times, and the `docker images` order are never
+consulted. It fails (exit 1) if the alias is malformed, missing after the build, not
+`linux/amd64`, or if the new tag does not resolve to the same image ID.
-| `package/<tag>/manifest.json`, `SHA256SUMS`, jars | package.sh | `package-manifest.v1`: git SHA, tag, dirty flag, jar sha256, image id and digest |
+| `package/<tag>/manifest.json`, `SHA256SUMS`, jars | package.sh | `package-manifest.v1`: git SHA, tag, dirty flag, jar sha256, image id, source alias, platform, and digest |
```

### COMMANDS RUN
1. Read-only checks:
   - Read `build.sbt` lines 180-200 (services Docker settings).
   - `docker images` before the test: `0.1.0-dev-amd64-localcheck f5a0d640c785` and `0.1.0-dev 0153bdf8f79d`, both CreatedAt `2026-11-27 17:07:40 -0600`.
   - `shellcheck`: not installed.
2. `sbt -batch -no-colors --error 'print services/Docker/dockerAlias' 'print services/Docker/version'` printed `scholarchain-services:0.1.0-dev` and `0.1.0-dev`.
3. **Fail-before.**
   - Built the decoy (`FROM scratch` plus one file) with `docker build --platform linux/amd64 -q -t scholarchain-services:wo38-decoy`. Result: `sha256:6f174cff6183...`, `build_exit=0`, created `2026-11-27 17:43:53`.
   - Ran the old HEAD package.sh:91 pipeline 5 times. It printed `scholarchain-services:wo38-decoy` all 5 times.
4. **Pass-after.** `infra/scripts/package.sh --allow-dirty --out-dir <scratchpad>/pkg-wo38` (no `--push-ecr`), with the decoy still present and newest. Result: `package_exit=0`. Key lines:
   ```
   SCHOLARCHAIN_PACKAGE_INTENT ... tag=bccf3f177c69161e1bba2499f8e5c1f9f89919b5-dirty dirty=true skip_images=false push_ecr=none
   SCHOLARCHAIN_PACKAGE_IMAGE_SOURCE alias=scholarchain-services:0.1.0-dev id_before_build=sha256:0153bdf8f79dfd79e3fa8001f921d507c48856f09f6e50715f1d64fc965df297
   [info] #16 naming to docker.io/library/scholarchain-services:0.1.0-dev done
   [info] Built image scholarchain-services with tags [0.1.0-dev]
   SCHOLARCHAIN_PACKAGE_IMAGE_SOURCE alias=scholarchain-services:0.1.0-dev id=sha256:c1dda03d835b295699430230018e2712a557d755f924e17de9a94aab4ae13888 platform=linux/amd64
   SCHOLARCHAIN_PACKAGE_IMAGE name=scholarchain-services tag=bccf3f177c69161e1bba2499f8e5c1f9f89919b5-dirty local_image_id=sha256:c1dda03d835b...13888 source_alias=scholarchain-services:0.1.0-dev platform=linux/amd64 digest=not-pushed
   SCHOLARCHAIN_PACKAGED tag=bccf3f177c69161e1bba2499f8e5c1f9f89919b5-dirty dirty=true image_step=BUILT
   SCHOLARCHAIN_EXIT script=package.sh code=0
   ```
5. `docker image inspect` after the run:

   | Tag | ID | os/arch |
   |---|---|---|
   | `0.1.0-dev` | `sha256:c1dda03d835b...13888` | linux/amd64 |
   | `bccf3f17...-dirty` | `sha256:c1dda03d835b...13888` (same) | linux/amd64 |
   | `0.1.0-dev-amd64-localcheck` | `sha256:f5a0d640c785...` (unchanged) | linux/amd64 |
   | `wo38-decoy` | `sha256:6f174cff...` (not chosen) | linux/amd64 |

   - Inspecting the old ID `sha256:0153bdf8...` returned "No such image".
   - The manifest's `images[0]` has `local_image_id` c1dda03d..., `source_alias` `scholarchain-services:0.1.0-dev`, `platform` linux/amd64, `digest` null.
6. `docker rmi scholarchain-services:wo38-decoy` printed `Untagged` and `Deleted: sha256:6f174cff...` (exit 0). The final listing has `0.1.0-dev-amd64-localcheck f5a0d640c785`, `0.1.0-dev c1dda03d835b`, and `bccf3f17...-dirty c1dda03d835b`.
7. `bash -n infra/scripts/package.sh` passed. `shellcheck` was not run (not installed).

### Results and validation
- **TEST RESULTS:**
  - Fail-before: the old selection picked the decoy 5 out of 5 times.
  - Pass-after: package.sh exited 0, and the tagged ID equals the current `scholarchain-services:0.1.0-dev` ID (c1dda03d...), even with a newer decoy present.
  - The failure branches were not exercised: malformed alias, alias missing after build, non-amd64, and ID mismatch.
- **VALIDATION RESULTS:**
  - `bash -n` passed. shellcheck is not installed.
  - No Terraform changed, so terraform fmt/validate/plan and security scans do not apply and were not run. No scanner ran.
  - No build source changed (`infra/**` only), so `run-sbt-check.sh` is not required and was not run.

### ASSUMPTIONS
- `services/Docker/dockerAlias` is the alias `dockerLocal` (`services/Docker/publishLocal`) tags. The sbt log line "Built image scholarchain-services with tags [0.1.0-dev]" agrees.
- `sbt --error print` writes only the value to stdout. The script takes the last non-empty line and checks its format, failing closed if the format is wrong.

### RISKS
- **The `0.1.0-dev` tag moved to a new image.** The working tree has uncommitted services changes, so dockerLocal rebuilt and `0.1.0-dev` now points to `c1dda03d...` instead of `0153bdf8...`. Docker reports the old `0153bdf8...` image as gone ("No such image"). I did not delete it; it lost its tag in the rebuild. Any evidence that cites `0153bdf8` as the current `0.1.0-dev` (reviews 32 and 35) is now historical.
- **CreatedAt cannot be trusted.** The new build has the same `Created` (`2026-11-27T23:07:40.8194Z`) as before. This confirms CreatedAt cannot tell images apart.
- **New local tag.** The run left `scholarchain-services:bccf3f17...-dirty` (c1dda03d) in the local store. This is normal package.sh output and was not removed.
- **Not fixed: deploy.sh reuse path** (`infra/scripts/deploy.sh:97-104`). It reuses an existing `infra/plans/package/<sha>/manifest.json` when the image tag exists, without checking that `local_image_id` matches. A package made by the old package.sh could be reused.
  - The only local package directory is `infra/plans/package/9a7a8761...-dirty`. deploy.sh never reuses it, because it looks up the clean SHA and refuses dirty packages.
  - Possible follow-up work order: have deploy.sh compare the manifest's `local_image_id` and `source_alias` with `docker image inspect`.
- **Extra JVM start.** package.sh now starts sbt one more time (about 4 s).
- **Platform check on index images.** With the containerd store, the image ID is an index digest. The `.Os/.Architecture` check worked here; it was not checked against ECR (UNVERIFIED, out of scope).

### Hand-off
- **MANUAL ACTION REQUIRED:** Optional: remove the `0.1.0-dev-amd64-localcheck` leftover. It no longer affects package.sh.
- **BLOCKED-ON OWNER:** None
- **BLOCKED-ON EVIDENCE:** None
- **NEXT GATE:** Code review of the package.sh and README diff, then human approval. No plan was produced (no Terraform change). Deploy waits for the human, as the human asked.
