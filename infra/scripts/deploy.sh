#!/usr/bin/env bash
# deploy.sh: apply ONE saved, human-approved plan and publish the matching Git-SHA artifacts.
# Executed only by deploy-engineer (bound by .claude/hooks/guard-dangerous.sh), after human
# approval at the permission prompt. No interactive prompts.
#
# Usage: infra/scripts/deploy.sh <dev|prod> --plan <file.tfplan> --release-record <record>
#
# Refuses unless: the source tree is clean; HEAD == record git_sha; the plan file name ==
# record plan_file; sha256(plan) == record plan_sha256; record env == <env>; the plan is not a
# destroy plan; every stateful delete/replace in the plan is listed in
# approved_stateful_changes.
#
# Approval mechanism: the release record (releases/records/**, written by deploy-engineer from
# the human's approval) carries env, git_sha, plan_file, plan_sha256, release_id, and optional
# approved_stateful_changes; the human approves the exact command at the permission prompt.
#
# Steps: verify -> package.sh (jars + image tagged with the Git SHA, sha256 manifest) ->
# stage-spark213.sh (download or re-verify the pinned Spark Scala 2.13 files locally) -> push
# image (if the ECR repository exists) and scan gate (resolve the linux/amd64 image manifest
# when the tag is an OCI image index or manifest list, attestation manifests ignored; wait up
# to SCHOLARCHAIN_SCAN_FIND_WINDOW s (default 120, polled every SCHOLARCHAIN_SCAN_POLL_INTERVAL
# s, default 10) for its scan; if none, request one with `ecr start-image-scan` on that digest,
# the only ECR mutation of the gate (needs ecr:BatchGetImage and ecr:StartImageScan); fails
# unless the scan is COMPLETE with no CRITICAL findings) ->
# upload jars and the Spark Scala 2.13 files (s3://<artifacts>/<s3_prefix>/ from
# infra/terraform/modules/emr/spark213/artifacts.json; a file is skipped when its object
# already carries the pinned sha512 metadata) -> terraform apply <plan> -> push image and
# upload now if the repository was created by this apply -> wait for the api service -> verify
# the deployed revision (including each Spark Scala 2.13 object's sha512 metadata) -> write
# the deployment record infra/plans/<env>/deployments/<release_id>.json (deployment-record.v1:
# image digest, task definition revision, jar checksums, Spark Scala 2.13 pins, plan
# checksum, times).
# Environment: AWS credentials for the deploy role, SCHOLARCHAIN_AWS_TIMEOUT,
#   SCHOLARCHAIN_AWS_WAIT_TIMEOUT, SCHOLARCHAIN_OUT_DIR. The apply step is not killed by a
#   timeout (see lib.sh sc_tf); it uses -lock-timeout=5m.
# Exit: 0 deployed and verified; 1 failure; 2 usage; 5 refused (dirty tree, record or checksum
#   mismatch, destroy plan, unapproved stateful change); 124 a bounded call timed out.
set -euo pipefail
SC_SCRIPT_NAME="deploy.sh"
# shellcheck source=infra/scripts/lib.sh
. "$(dirname "$0")/lib.sh"

ENV_NAME="${1:-}"
sc_require_env "$ENV_NAME"
shift
PLAN="" RECORD=""
while [ $# -gt 0 ]; do
  case "$1" in
    --plan) PLAN="${2:-}"; shift ;;
    --release-record) RECORD="${2:-}"; shift ;;
    -h | --help) sc_help ;;
    *) sc_usage "unknown argument: $1" ;;
  esac
  shift
done
[ -n "$PLAN" ] || sc_usage "--plan <file.tfplan> is required"
[ -n "$RECORD" ] || sc_usage "--release-record <record> is required"
# Absolute plan path: sc_tf runs terraform with -chdir, so a relative path would not resolve.
if PLAN_ABS_DIR="$(cd "$(dirname "$PLAN")" 2> /dev/null && pwd)"; then
  PLAN="$PLAN_ABS_DIR/$(basename "$PLAN")"
fi
[ -f "$PLAN" ] || sc_usage "plan file not found: $PLAN"

sc_require_tools terraform git jq aws docker sbt curl
sc_step "verify-tree"
sc_require_clean_tree
SHA="$(sc_git_sha)"

sc_step "verify-release-record"
REC_ENV="$(sc_require_record_field "$RECORD" env)"
REC_SHA="$(sc_require_record_field "$RECORD" git_sha)"
REC_PLAN="$(sc_require_record_field "$RECORD" plan_file)"
REC_SUM="$(sc_require_record_field "$RECORD" plan_sha256)"
REC_ID="$(sc_require_record_field "$RECORD" release_id)"
APPROVED_STATEFUL="$(sc_record_field "$RECORD" approved_stateful_changes)"
ACTUAL_SUM="$(sc_sha256 "$PLAN")"
[ "$REC_ENV" = "$ENV_NAME" ] || sc_refuse "record env '$REC_ENV' != '$ENV_NAME'"
[ "$REC_SHA" = "$SHA" ] || sc_refuse "record git_sha $REC_SHA != HEAD $SHA"
[ "$REC_PLAN" = "$(basename "$PLAN")" ] || sc_refuse "record plan_file '$REC_PLAN' != '$(basename "$PLAN")'"
[ "$REC_SUM" = "$ACTUAL_SUM" ] || sc_refuse "plan checksum $ACTUAL_SUM != approved $REC_SUM"
case "$(basename "$PLAN")" in
  *-destroy.tfplan) sc_refuse "destroy plans are applied only by cleanup.sh" ;;
esac
DEPLOY_START="$(sc_now)"
echo "SCHOLARCHAIN_DEPLOY_VERIFIED release=$REC_ID env=$ENV_NAME git_sha=$SHA plan_sha256=$ACTUAL_SUM"

sc_tf_init "$ENV_NAME"

sc_step "plan-review"
sc_tf show -no-color "$PLAN"
sc_plan_summary "$PLAN"
for addr in $SC_STATEFUL_DESTROYS; do
  case ",${APPROVED_STATEFUL// /}," in
    *",$addr,"*) echo "SCHOLARCHAIN_DEPLOY_APPROVED_STATEFUL address=$addr" ;;
    *) sc_refuse "plan destroys or replaces stateful $addr, which is not in approved_stateful_changes" ;;
  esac
done
for addr in $SC_SAFETY_REDUCTIONS; do
  case ",${APPROVED_STATEFUL// /}," in
    *",$addr,"*) echo "SCHOLARCHAIN_DEPLOY_APPROVED_SAFETY_REDUCTION address=$addr" ;;
    *) sc_refuse "plan reduces data safety on $addr (see SCHOLARCHAIN_PLAN_SAFETY_REDUCTION), which is not in approved_stateful_changes" ;;
  esac
done
if [ "$SC_DESTROY" -gt 0 ] && [ "$SC_ADD" -eq 0 ] && [ "$SC_CHANGE" -eq 0 ] && [ "$SC_REPLACE" -eq 0 ]; then
  sc_refuse "plan only deletes resources; use cleanup.sh"
fi

echo "SCHOLARCHAIN_DEPLOY_INTENT build jars and image for $SHA, push image and jars, apply $PLAN, verify revision"

sc_step "build-artifacts"
PKG_DIR="$SC_OUT_ROOT/package/$SHA"
if [ -f "$PKG_DIR/manifest.json" ] && [ "$(jq -r '.image_step' "$PKG_DIR/manifest.json")" = BUILT ] &&
  docker image inspect "scholarchain-services:$SHA" > /dev/null 2>&1; then
  echo "SCHOLARCHAIN_DEPLOY_INFO reusing package $PKG_DIR/manifest.json for $SHA"
else
  rm -rf "$PKG_DIR"
  "$(dirname "$0")/package.sh" --out-dir "$PKG_DIR"
fi
[ "$(jq -r '.dirty' "$PKG_DIR/manifest.json")" = false ] || sc_refuse "package for $SHA is marked dirty"
(cd "$PKG_DIR" && shasum -a 256 -c SHA256SUMS > /dev/null) || sc_fail "package jar checksums do not match $PKG_DIR/SHA256SUMS"
HADOOP_JAR="$PKG_DIR/scholarchain-hadoop-job.jar"
SPARK_JAR="$PKG_DIR/scholarchain-spark-job.jar"
LOCAL_IMAGE="scholarchain-services:$SHA"

sc_step "stage-spark213"
"$(dirname "$0")/stage-spark213.sh" "$ENV_NAME"
SPARK213_DIR="$(sc_spark213_stage_dir)"
SPARK213_PREFIX="$(sc_spark213_field .s3_prefix)"
SPARK213_PINS="$(sc_spark213_pins)"
echo "SCHOLARCHAIN_DEPLOY_ARTIFACTS manifest=$PKG_DIR/manifest.json hadoop_jar_sha256=$(sc_sha256 "$HADOOP_JAR") spark_jar_sha256=$(sc_sha256 "$SPARK_JAR") local_image=$LOCAL_IMAGE"

REGION="$(sc_tfvars_region "$ENV_NAME")"
export AWS_REGION="$REGION"

# Image scan gate. Docker (buildx / containerd image store) can push the tag as an OCI image
# index or a Docker manifest list whose children are the platform image and an attestation
# manifest. Basic scan-on-push does not attach a scan to the index, so the gate resolves the
# image Fargate runs (linux/amd64, X86_64 in modules/compute) and scans that digest. The gate
# passes only on a COMPLETE scan of that digest with no CRITICAL findings.
SCAN_OS=linux
SCAN_ARCH=amd64
SCAN_FIND_WINDOW="${SCHOLARCHAIN_SCAN_FIND_WINDOW:-120}"
SCAN_POLL_INTERVAL="${SCHOLARCHAIN_SCAN_POLL_INTERVAL:-10}"
SCAN_INDEX_TYPES="application/vnd.oci.image.index.v1+json application/vnd.docker.distribution.manifest.list.v2+json"
SCAN_MANIFEST_TYPES="application/vnd.oci.image.manifest.v1+json application/vnd.docker.distribution.manifest.v2+json"

# Sets SCAN_TAG_DIGEST (digest the tag points to), SCAN_TAG_MEDIA (its media type), and
# SCAN_DIGEST (the image manifest to scan: the linux/amd64 child of an index, attestation
# manifests ignored, or the tag's own digest for a single image manifest). Read-only
# (ecr:BatchGetImage).
resolve_scan_target() {
  local repo_name="$1" image children n
  # shellcheck disable=SC2086 # the media type lists are intentionally split into arguments
  image="$(sc_aws_read ecr batch-get-image --repository-name "$repo_name" --image-ids "imageTag=$SHA" \
    --accepted-media-types $SCAN_INDEX_TYPES $SCAN_MANIFEST_TYPES --query 'images[0]' --output json)"
  case "$image" in "" | null) sc_fail "ECR batch-get-image returned no manifest for $repo_name:$SHA" ;; esac
  SCAN_TAG_DIGEST="$(jq -r '.imageId.imageDigest // empty' <<< "$image")"
  SCAN_TAG_MEDIA="$(jq -r '.imageManifestMediaType // (.imageManifest | fromjson | .mediaType) // empty' <<< "$image")"
  [ -n "$SCAN_TAG_DIGEST" ] || sc_fail "ECR returned no digest for $repo_name:$SHA"
  if [ "$(jq -r '.imageManifest | fromjson | has("manifests")' <<< "$image")" = true ] ||
    case " $SCAN_INDEX_TYPES " in *" $SCAN_TAG_MEDIA "*) true ;; *) false ;; esac; then
    children="$(jq -r --arg os "$SCAN_OS" --arg arch "$SCAN_ARCH" '.imageManifest | fromjson | .manifests[]?
      | select(.platform.os == $os and .platform.architecture == $arch)
      | select((.annotations["vnd.docker.reference.type"] // "") != "attestation-manifest")
      | .digest' <<< "$image" | sort -u)"
    n="$(grep -c . <<< "$children" || true)"
    [ "$n" -eq 1 ] || sc_fail "image index $repo_name:$SHA ($SCAN_TAG_DIGEST) has $n $SCAN_OS/$SCAN_ARCH image manifests, expected exactly 1"
    SCAN_DIGEST="$children"
  else
    case " $SCAN_MANIFEST_TYPES " in
      *" $SCAN_TAG_MEDIA "*) SCAN_DIGEST="$SCAN_TAG_DIGEST" ;;
      *) sc_fail "unsupported manifest media type '$SCAN_TAG_MEDIA' for $repo_name:$SHA" ;;
    esac
  fi
  echo "SCHOLARCHAIN_DEPLOY_SCAN_TARGET tag=$SHA tag_digest=$SCAN_TAG_DIGEST media_type=$SCAN_TAG_MEDIA scan_digest=$SCAN_DIGEST platform=$SCAN_OS/$SCAN_ARCH"
}

# Prints the scan status of one digest; NOT_FOUND when ECR has no scan for it (yet); ERROR
# for any other failure (details on stderr). One bounded read, no retry: the callers poll.
scan_status() {
  local rc=0 st
  st="$(sc_with_timeout "$SC_AWS_TIMEOUT" aws --cli-connect-timeout 10 --cli-read-timeout 60 \
    ecr describe-image-scan-findings --repository-name "$1" --image-id "imageDigest=$2" \
    --query 'imageScanStatus.status' --output text 2> "$SCAN_ERR")" || rc=$?
  if [ "$rc" -eq 0 ] && [ -n "$st" ]; then
    printf '%s\n' "$st"
  elif grep -q ScanNotFoundException "$SCAN_ERR"; then
    printf 'NOT_FOUND\n'
  else
    printf 'SCHOLARCHAIN_DEPLOY_SCAN_READ_ERROR digest=%s exit=%s %s\n' "$2" "$rc" "$(tr '\n' ' ' < "$SCAN_ERR")" >&2
    printf 'ERROR\n'
  fi
}

# Polls until the digest has a scan record (status other than NOT_FOUND/ERROR) or the find
# window ends; prints the last status.
poll_scan_record() {
  local deadline=$((SECONDS + SCAN_FIND_WINDOW)) st
  while :; do
    st="$(scan_status "$1" "$2")"
    case "$st" in NOT_FOUND | ERROR) ;; *) break ;; esac
    [ "$SECONDS" -lt "$deadline" ] || break
    echo "SCHOLARCHAIN_DEPLOY_SCAN_WAIT digest=$2 status=$st (retrying in ${SCAN_POLL_INTERVAL}s)" >&2
    sleep "$SCAN_POLL_INTERVAL"
  done
  printf '%s\n' "$st"
}

scan_image() {
  local repo="$1" repo_name="${1#*/}" st rc counts critical
  sc_step "image-scan"
  SCAN_ERR="$(mktemp)"
  sc_register_temp "$SCAN_ERR"
  resolve_scan_target "$repo_name"
  st="$(poll_scan_record "$repo_name" "$SCAN_DIGEST")"
  case "$st" in
    NOT_FOUND | ERROR)
      # Basic scanning allows a manual scan (ecr:StartImageScan, once per image per 24 h). This
      # is the only ECR mutation in the gate; it never skips or weakens the gate.
      echo "SCHOLARCHAIN_DEPLOY_SCAN_START repo=$repo_name digest=$SCAN_DIGEST (no scan after ${SCAN_FIND_WINDOW}s; status=$st)"
      rc=0
      sc_aws_mutate ecr start-image-scan --repository-name "$repo_name" --image-id "imageDigest=$SCAN_DIGEST" > /dev/null || rc=$?
      [ "$rc" -eq 0 ] || echo "SCHOLARCHAIN_DEPLOY_SCAN_START_FAILED digest=$SCAN_DIGEST exit=$rc (the gate still requires a COMPLETE scan)" >&2
      st="$(poll_scan_record "$repo_name" "$SCAN_DIGEST")"
      ;;
  esac
  case "$st" in
    IN_PROGRESS | PENDING)
      rc=0
      sc_aws_wait ecr wait image-scan-complete --repository-name "$repo_name" --image-id "imageDigest=$SCAN_DIGEST" || rc=$?
      [ "$rc" -eq 0 ] || echo "SCHOLARCHAIN_DEPLOY_SCAN_WAIT_FAILED digest=$SCAN_DIGEST exit=$rc" >&2
      st="$(scan_status "$repo_name" "$SCAN_DIGEST")"
      ;;
  esac
  if [ "$st" != COMPLETE ]; then
    echo "SCHOLARCHAIN_DEPLOY_SCAN tag=$SHA index_digest=$SCAN_TAG_DIGEST scanned_digest=$SCAN_DIGEST status=$st critical=unknown counts=unknown"
    sc_fail "image $repo:$SHA (scanned digest $SCAN_DIGEST) has no completed scan (status $st); the scan gate does not pass without one"
  fi
  counts="$(sc_aws_read ecr describe-image-scan-findings --repository-name "$repo_name" --image-id "imageDigest=$SCAN_DIGEST" \
    --query 'imageScanFindings.findingSeverityCounts' --output json)"
  [ -n "$counts" ] || sc_fail "no scan findings summary for $repo:$SHA ($SCAN_DIGEST)"
  critical="$(jq -r 'if . == null then 0 else (.CRITICAL // 0) end' <<< "$counts")"
  echo "SCHOLARCHAIN_DEPLOY_SCAN tag=$SHA index_digest=$SCAN_TAG_DIGEST scanned_digest=$SCAN_DIGEST status=$st critical=$critical counts=$(jq -c 'if . == null then {} else . end' <<< "$counts")"
  if [ "$critical" != "0" ]; then
    sc_fail "image $repo:$SHA (scanned digest $SCAN_DIGEST) has $critical CRITICAL scan findings"
  fi
}

push_image() {
  local repo="$1" registry tag_exists
  registry="${repo%%/*}"
  tag_exists="$(sc_aws_read ecr describe-images --repository-name "${repo#*/}" --image-ids "imageTag=$SHA" --query 'imageDetails[0].imageDigest' --output text 2> /dev/null || true)"
  if [ -n "$tag_exists" ] && [ "$tag_exists" != "None" ]; then
    echo "SCHOLARCHAIN_DEPLOY_IMAGE exists repo=$repo tag=$SHA digest=$tag_exists (immutable; not pushed again)"
  else
    sc_step "push-image"
    # The login password goes straight into docker's stdin; it is never printed or stored.
    sc_with_timeout "$SC_AWS_TIMEOUT" aws ecr get-login-password | docker login --username AWS --password-stdin "$registry" > /dev/null
    docker tag "$LOCAL_IMAGE" "$repo:$SHA"
    sc_with_timeout "$SC_AWS_WAIT_TIMEOUT" docker push "$repo:$SHA"
  fi
  scan_image "$repo"
}

upload_jars() {
  sc_step "upload-jars"
  # Same key, same bytes: s3 cp is idempotent, so a bounded retry is safe here.
  sc_retry_read 2 sc_with_timeout "$SC_AWS_WAIT_TIMEOUT" aws s3 cp --only-show-errors "$HADOOP_JAR" "s3://$1/jars/$SHA/scholarchain-hadoop-job.jar"
  sc_retry_read 2 sc_with_timeout "$SC_AWS_WAIT_TIMEOUT" aws s3 cp --only-show-errors "$SPARK_JAR" "s3://$1/jars/$SHA/scholarchain-spark-job.jar"
}

# sha512 user metadata of one object, or empty when it is missing or unreadable.
spark213_remote_sha512() {
  sc_with_timeout "$SC_AWS_TIMEOUT" aws --cli-connect-timeout 10 --cli-read-timeout 60 s3api head-object \
    --bucket "$1" --key "$2" --query 'Metadata.sha512' --output text 2> /dev/null || true
}

# The Spark Scala 2.13 files the EMR bootstrap (modules/emr, node-setup-v2) copies and verifies.
# Each object carries its pinned SHA-512 as metadata; an object that already has it is not sent
# again (keys are versioned by the Spark release, and the bucket is versioned).
upload_spark213() {
  sc_step "upload-spark213"
  local f s key remote
  while read -r f s; do
    key="$SPARK213_PREFIX/$f"
    [ "$(sc_sha512 "$SPARK213_DIR/$f")" = "$s" ] || sc_fail "staged $SPARK213_DIR/$f does not match its pin"
    remote="$(spark213_remote_sha512 "$1" "$key")"
    if [ "$remote" = "$s" ]; then
      echo "SCHOLARCHAIN_DEPLOY_SPARK213 exists s3://$1/$key sha512=pinned (not sent again)"
      continue
    fi
    echo "SCHOLARCHAIN_DEPLOY_SPARK213 upload $SPARK213_DIR/$f -> s3://$1/$key"
    sc_retry_read 2 sc_with_timeout "$SC_AWS_WAIT_TIMEOUT" aws s3 cp --only-show-errors \
      --metadata "sha512=$s" "$SPARK213_DIR/$f" "s3://$1/$key"
  done <<< "$SPARK213_PINS"
}

REPO_BEFORE="$(sc_tf_output ecr_repository_url 2> /dev/null || true)"
if [ -n "$REPO_BEFORE" ]; then
  push_image "$REPO_BEFORE"
  ARTIFACTS="$(sc_tf output -json bucket_names | jq -r .artifacts)"
  upload_jars "$ARTIFACTS"
  upload_spark213 "$ARTIFACTS"
else
  echo "SCHOLARCHAIN_DEPLOY_INFO no ECR repository in state yet; image and jars are published after apply"
fi

sc_step "terraform-apply"
sc_tf apply -input=false -lock-timeout=5m -no-color "$PLAN"

REPO="$(sc_tf_output ecr_repository_url)"
CLUSTER="$(sc_tf_output ecs_cluster_name)"
SERVICE="$(sc_tf_output api_service_name)"
ARTIFACTS="$(sc_tf output -json bucket_names | jq -r .artifacts)"
# Review m-c: Application Auto Scaling owns the running count once api_desired_count > 0, so
# the live desiredCount (not the Terraform input) is what the service must reach.
DESIRED="$(sc_aws_read ecs describe-services --cluster "$CLUSTER" --services "$SERVICE" --query 'services[0].desiredCount' --output text)"

if [ -z "$REPO_BEFORE" ]; then
  push_image "$REPO"
  upload_jars "$ARTIFACTS"
  upload_spark213 "$ARTIFACTS"
  if [ "$DESIRED" -gt 0 ]; then
    sc_step "force-new-deployment"
    sc_aws_mutate ecs update-service --cluster "$CLUSTER" --service "$SERVICE" --force-new-deployment > /dev/null
  fi
fi

if [ "$DESIRED" -gt 0 ]; then
  sc_step "wait-service-stable"
  sc_aws_wait ecs wait services-stable --cluster "$CLUSTER" --services "$SERVICE"
fi

sc_step "verify-revision"
TF_TAG="$(sc_tf_output image_tag)"
[ "$TF_TAG" = "$SHA" ] || sc_fail "terraform image_tag $TF_TAG != $SHA"
TASKDEF="$(sc_aws_read ecs describe-services --cluster "$CLUSTER" --services "$SERVICE" --query 'services[0].taskDefinition' --output text)"
IMAGE="$(sc_aws_read ecs describe-task-definition --task-definition "$TASKDEF" --query 'taskDefinition.containerDefinitions[0].image' --output text)"
RUNNING="$(sc_aws_read ecs describe-services --cluster "$CLUSTER" --services "$SERVICE" --query 'services[0].runningCount' --output text)"
DESIRED="$(sc_aws_read ecs describe-services --cluster "$CLUSTER" --services "$SERVICE" --query 'services[0].desiredCount' --output text)"
DIGEST="$(sc_aws_read ecr describe-images --repository-name "${REPO#*/}" --image-ids "imageTag=$SHA" --query 'imageDetails[0].imageDigest' --output text)"
[ "$IMAGE" = "$REPO:$SHA" ] || sc_fail "service task definition image $IMAGE != $REPO:$SHA"
[ "$RUNNING" = "$DESIRED" ] || sc_fail "api running $RUNNING != desired $DESIRED"
sc_aws_read s3api head-object --bucket "$ARTIFACTS" --key "jars/$SHA/scholarchain-hadoop-job.jar" > /dev/null
sc_aws_read s3api head-object --bucket "$ARTIFACTS" --key "jars/$SHA/scholarchain-spark-job.jar" > /dev/null
while read -r f s; do
  [ "$(spark213_remote_sha512 "$ARTIFACTS" "$SPARK213_PREFIX/$f")" = "$s" ] ||
    sc_fail "s3://$ARTIFACTS/$SPARK213_PREFIX/$f is missing or lacks the pinned sha512 metadata"
done <<< "$SPARK213_PINS"

sc_step "deployment-record"
DEP_DIR="$SC_OUT_ROOT/$ENV_NAME/deployments"
mkdir -p "$DEP_DIR"
jq -n --arg release "$REC_ID" --arg env "$ENV_NAME" --arg sha "$SHA" --arg region "$REGION" \
  --arg plan "$(basename "$PLAN")" --arg plan_sum "$ACTUAL_SUM" --arg start "$DEPLOY_START" --arg end "$(sc_now)" \
  --arg repo "$REPO" --arg image "$IMAGE" --arg digest "$DIGEST" --arg taskdef "$TASKDEF" \
  --arg running "$RUNNING" --arg desired "$DESIRED" --slurpfile pkg "$PKG_DIR/manifest.json" \
  --arg spark213_prefix "s3://$ARTIFACTS/$SPARK213_PREFIX/" --slurpfile spark213 "$SC_SPARK213_LOCK" \
  '{schema: "deployment-record.v1", release_id: $release, env: $env, git_sha: $sha, region: $region,
    plan_file: $plan, plan_sha256: $plan_sum, started_at: $start, finished_at: $end,
    image: {repository: $repo, reference: $image, digest: $digest},
    task_definition: $taskdef, task_definition_revision: ($taskdef | split(":") | last),
    api: {running: $running, desired: $desired}, jars: $pkg[0].jars,
    spark213: {s3_prefix: $spark213_prefix, spark_version: $spark213[0].spark_version,
               artifacts: [$spark213[0].artifacts[] | {file, sha512}]}}' > "$DEP_DIR/$REC_ID.json"
echo "SCHOLARCHAIN_DEPLOY_RECORD $DEP_DIR/$REC_ID.json"
echo "SCHOLARCHAIN_DEPLOYED release=$REC_ID env=$ENV_NAME git_sha=$SHA task_definition=$TASKDEF image=$IMAGE digest=$DIGEST running=$RUNNING desired=$DESIRED"
echo "SCHOLARCHAIN_DEPLOY_NEXT run infra/scripts/smoke-test.sh $ENV_NAME --expect-sha $SHA"
