#!/usr/bin/env bash
# package.sh: build the Hadoop and Spark job jars and the services image for one Git commit,
# and write a manifest with sha256 checksums and the image tag (= the commit SHA).
#
# Usage: infra/scripts/package.sh [--allow-dirty] [--skip-images] [--out-dir <dir>]
#          [--push-ecr <account>.dkr.ecr.<region>.amazonaws.com/<repo>]
#
#   --allow-dirty  build from a dirty tree; the tag becomes <sha>-dirty and the manifest
#                  says dirty=true. deploy.sh never accepts a dirty package.
#   --skip-images  do not build the services image (Docker absent); the manifest records
#                  images: [] and image_step=SKIPPED. Without this flag a missing Docker is a
#                  failure, never a silent skip.
#   --out-dir      output directory (default infra/plans/package/<tag>/, git-ignored)
#   --push-ecr     push the image to this ECR repository. This is an AWS mutation: it is
#                  used by deploy.sh (deploy-engineer, after human approval), never in local
#                  testing. Refused together with --allow-dirty or --skip-images.
#
# Steps: verify-tree -> build-jars (sbt packageJobs) -> build-image (read the alias dockerLocal
# tags from sbt `services/Docker/dockerAlias`, run sbt dockerLocal, check that exact alias exists
# and is linux/amd64, docker tag its image ID as scholarchain-services:<tag>; other local
# scholarchain-services tags are never considered) -> [push-image] -> manifest.
# Output: <out>/scholarchain-hadoop-job.jar, <out>/scholarchain-spark-job.jar, <out>/SHA256SUMS,
# <out>/manifest.json (schema package-manifest.v1: git_sha, tag, dirty, jars with sha256,
# images with local image id, source alias, platform and, after a push, the registry digest).
# Environment (optional): SCHOLARCHAIN_PACKAGE_SBT_TIMEOUT (s, default 3600), SCHOLARCHAIN_OUT_DIR,
#   AWS_REGION / AWS_PROFILE (only with --push-ecr).
# Exit: 0 packaged; 1 build failure; 2 usage; 5 refused (dirty tree without --allow-dirty,
#   Docker missing without --skip-images, output directory already exists).
set -euo pipefail
SC_SCRIPT_NAME="package.sh"
# shellcheck source=infra/scripts/lib.sh
. "$(dirname "$0")/lib.sh"

ALLOW_DIRTY=false SKIP_IMAGES=false OUT_DIR="" PUSH_REPO=""
while [ $# -gt 0 ]; do
  case "$1" in
    --allow-dirty) ALLOW_DIRTY=true ;;
    --skip-images) SKIP_IMAGES=true ;;
    --out-dir) OUT_DIR="${2:-}"; [ -n "$OUT_DIR" ] || sc_usage "--out-dir needs a value"; shift ;;
    --push-ecr) PUSH_REPO="${2:-}"; shift ;;
    -h | --help) sc_help ;;
    *) sc_usage "unknown argument: $1" ;;
  esac
  shift
done
if [ -n "$PUSH_REPO" ]; then
  printf '%s' "$PUSH_REPO" | grep -Eq '^[0-9]{12}\.dkr\.ecr\.[a-z0-9-]+\.amazonaws\.com/[a-z0-9._/-]+$' ||
    sc_usage "--push-ecr must be <account>.dkr.ecr.<region>.amazonaws.com/<repo>"
  [ "$ALLOW_DIRTY" = false ] || sc_usage "--push-ecr cannot be combined with --allow-dirty"
  [ "$SKIP_IMAGES" = false ] || sc_usage "--push-ecr cannot be combined with --skip-images"
fi

sc_require_tools git sbt jq
[ -z "$PUSH_REPO" ] || sc_require_tools aws docker
SBT_TIMEOUT="${SCHOLARCHAIN_PACKAGE_SBT_TIMEOUT:-3600}"

sc_step "verify-tree"
SHA="$(sc_git_sha)"
DIRTY=false
if [ -n "$(git -C "$SC_REPO_ROOT" status --porcelain --untracked-files=all | grep -v -E '^.. (infra/plans/|infra/terraform/envs/[a-z]+/backend\.hcl$)' || true)" ]; then
  DIRTY=true
fi
if [ "$DIRTY" = true ] && [ "$ALLOW_DIRTY" = false ]; then
  sc_require_clean_tree
fi
TAG_SUFFIX=""
if [ "$DIRTY" = true ]; then TAG_SUFFIX="-dirty"; fi
TAG="$SHA$TAG_SUFFIX"
if [ "$SKIP_IMAGES" = false ] && ! command -v docker > /dev/null 2>&1; then
  sc_refuse "docker not found; install Docker or pass --skip-images (the manifest then records image_step=SKIPPED)"
fi
[ -n "$OUT_DIR" ] || OUT_DIR="$SC_OUT_ROOT/package/$TAG"
if [ -e "$OUT_DIR/manifest.json" ] && [ "$DIRTY" = false ]; then
  sc_refuse "$OUT_DIR/manifest.json already exists for clean revision $SHA (packages are immutable; remove the local directory by hand to rebuild)"
fi
echo "SCHOLARCHAIN_PACKAGE_INTENT git_sha=$SHA tag=$TAG dirty=$DIRTY skip_images=$SKIP_IMAGES push_ecr=${PUSH_REPO:-none} out_dir=$OUT_DIR"
echo "SCHOLARCHAIN_PACKAGE_INTENT will run: sbt packageJobs$([ "$SKIP_IMAGES" = false ] && printf ', sbt dockerLocal, docker tag')$([ -n "$PUSH_REPO" ] && printf ', docker push (AWS mutation)')"
mkdir -p "$OUT_DIR"

sc_step "build-jars"
(cd "$SC_REPO_ROOT" && sc_with_timeout "$SBT_TIMEOUT" sbt -batch -no-colors packageJobs)
HADOOP_JAR="$(find "$SC_REPO_ROOT/modules/hadoop/target" -name 'scholarchain-hadoop-job-*.jar' -type f -print 2> /dev/null | head -n 1)"
SPARK_JAR="$(find "$SC_REPO_ROOT/modules/spark/target" -name 'scholarchain-spark-job-*.jar' -type f -print 2> /dev/null | head -n 1)"
[ -n "$HADOOP_JAR" ] || sc_fail "hadoop assembly jar not found after packageJobs"
[ -n "$SPARK_JAR" ] || sc_fail "spark assembly jar not found after packageJobs"
cp "$HADOOP_JAR" "$OUT_DIR/scholarchain-hadoop-job.jar"
cp "$SPARK_JAR" "$OUT_DIR/scholarchain-spark-job.jar"
(cd "$OUT_DIR" && for j in scholarchain-hadoop-job.jar scholarchain-spark-job.jar; do printf '%s  %s\n' "$(sc_sha256 "$j")" "$j"; done) > "$OUT_DIR/SHA256SUMS"
sed 's/^/SCHOLARCHAIN_PACKAGE_SHA256 /' "$OUT_DIR/SHA256SUMS"

IMAGES_JSON="[]" IMAGE_STEP=SKIPPED
if [ "$SKIP_IMAGES" = false ]; then
  sc_step "build-image"
  # The exact alias dockerLocal tags (Docker/packageName:Docker/version, from sbt, never
  # hard-coded). Only this tag is used: other scholarchain-services tags in the local store,
  # their CreatedAt and the `docker images` listing order play no part in the choice.
  BUILT="$(cd "$SC_REPO_ROOT" && sc_with_timeout "$SBT_TIMEOUT" sbt -batch -no-colors --error 'print services/Docker/dockerAlias' | tr -d '\r' | sed -n '/./p' | tail -n 1)"
  printf '%s' "$BUILT" | grep -Eq '^scholarchain-services:[A-Za-z0-9_][A-Za-z0-9._-]{0,127}$' ||
    sc_fail "sbt services/Docker/dockerAlias returned '$BUILT', expected scholarchain-services:<version> (no registry prefix)"
  BEFORE_ID="$(docker image inspect --format '{{.Id}}' "$BUILT" 2> /dev/null || echo none)"
  echo "SCHOLARCHAIN_PACKAGE_IMAGE_SOURCE alias=$BUILT id_before_build=$BEFORE_ID"
  (cd "$SC_REPO_ROOT" && sc_with_timeout "$SBT_TIMEOUT" sbt -batch -no-colors dockerLocal)
  BUILT_ID="$(docker image inspect --format '{{.Id}}' "$BUILT" 2> /dev/null || true)"
  [ -n "$BUILT_ID" ] || sc_fail "image $BUILT (the alias dockerLocal tags) not found after dockerLocal"
  BUILT_PLATFORM="$(docker image inspect --format '{{.Os}}/{{.Architecture}}' "$BUILT")"
  [ "$BUILT_PLATFORM" = linux/amd64 ] || sc_fail "image $BUILT is $BUILT_PLATFORM, expected linux/amd64 (Fargate X86_64)"
  echo "SCHOLARCHAIN_PACKAGE_IMAGE_SOURCE alias=$BUILT id=$BUILT_ID platform=$BUILT_PLATFORM"
  docker tag "$BUILT_ID" "scholarchain-services:$TAG"
  IMAGE_ID="$(docker image inspect --format '{{.Id}}' "scholarchain-services:$TAG")"
  [ "$IMAGE_ID" = "$BUILT_ID" ] || sc_fail "scholarchain-services:$TAG is $IMAGE_ID after tagging, expected $BUILT_ID"
  DIGEST=""
  if [ -n "$PUSH_REPO" ]; then
    sc_step "push-image"
    REGISTRY="${PUSH_REPO%%/*}"
    # The login password goes straight into docker's stdin; it is never printed or stored.
    sc_with_timeout "$SC_AWS_TIMEOUT" aws ecr get-login-password | docker login --username AWS --password-stdin "$REGISTRY" > /dev/null
    docker tag "scholarchain-services:$TAG" "$PUSH_REPO:$TAG"
    sc_with_timeout "${SCHOLARCHAIN_AWS_WAIT_TIMEOUT:-1800}" docker push "$PUSH_REPO:$TAG"
    DIGEST="$(sc_aws_read ecr describe-images --repository-name "${PUSH_REPO#*/}" --image-ids "imageTag=$TAG" --query 'imageDetails[0].imageDigest' --output text)"
  fi
  IMAGES_JSON="$(jq -n --arg name scholarchain-services --arg tag "$TAG" --arg id "$IMAGE_ID" --arg repo "$PUSH_REPO" --arg digest "$DIGEST" \
    --arg src "$BUILT" --arg platform "$BUILT_PLATFORM" \
    '[{name: $name, tag: $tag, local_image_id: $id, source_alias: $src, platform: $platform, repository: (if $repo == "" then null else $repo end), digest: (if $digest == "" then null else $digest end)}]')"
  IMAGE_STEP=BUILT
  echo "SCHOLARCHAIN_PACKAGE_IMAGE name=scholarchain-services tag=$TAG local_image_id=$IMAGE_ID source_alias=$BUILT platform=$BUILT_PLATFORM digest=${DIGEST:-not-pushed}"
else
  sc_step "build-image"
  echo "SCHOLARCHAIN_PACKAGE_IMAGE result=SKIPPED reason=--skip-images (no image was built; nothing is claimed)"
fi

sc_step "manifest"
jq -n \
  --arg sha "$SHA" --arg tag "$TAG" --argjson dirty "$DIRTY" --arg created "$(sc_now)" \
  --arg hsum "$(sc_sha256 "$OUT_DIR/scholarchain-hadoop-job.jar")" \
  --arg ssum "$(sc_sha256 "$OUT_DIR/scholarchain-spark-job.jar")" \
  --arg hsrc "${HADOOP_JAR#"$SC_REPO_ROOT"/}" --arg ssrc "${SPARK_JAR#"$SC_REPO_ROOT"/}" \
  --arg image_step "$IMAGE_STEP" --argjson images "$IMAGES_JSON" \
  '{schema: "package-manifest.v1", git_sha: $sha, tag: $tag, dirty: $dirty, created_at: $created,
    jars: [{name: "scholarchain-hadoop-job.jar", source: $hsrc, sha256: $hsum},
           {name: "scholarchain-spark-job.jar", source: $ssrc, sha256: $ssum}],
    image_step: $image_step, images: $images}' > "$OUT_DIR/manifest.json"
echo "SCHOLARCHAIN_PACKAGE_MANIFEST $OUT_DIR/manifest.json sha256=$(sc_sha256 "$OUT_DIR/manifest.json")"
echo "SCHOLARCHAIN_PACKAGED tag=$TAG dirty=$DIRTY image_step=$IMAGE_STEP"
