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
# Steps: verify -> build jars and image (tagged with the Git SHA) -> push image (if the ECR
# repository exists) and wait for the scan (fails on CRITICAL findings) -> upload jars ->
# terraform apply <plan> -> push image now if the repository was created by this apply ->
# wait for the api service -> verify the deployed revision.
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
    *) sc_fail "unknown argument: $1" ;;
  esac
  shift
done
[ -n "$PLAN" ] || sc_fail "--plan <file.tfplan> is required"
[ -n "$RECORD" ] || sc_fail "--release-record <record> is required"
[ -f "$PLAN" ] || sc_fail "plan file not found: $PLAN"

sc_require_tools terraform git jq aws docker sbt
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
[ "$REC_ENV" = "$ENV_NAME" ] || sc_fail "record env '$REC_ENV' != '$ENV_NAME'"
[ "$REC_SHA" = "$SHA" ] || sc_fail "record git_sha $REC_SHA != HEAD $SHA"
[ "$REC_PLAN" = "$(basename "$PLAN")" ] || sc_fail "record plan_file '$REC_PLAN' != '$(basename "$PLAN")'"
[ "$REC_SUM" = "$ACTUAL_SUM" ] || sc_fail "plan checksum $ACTUAL_SUM != approved $REC_SUM"
case "$(basename "$PLAN")" in
  *-destroy.tfplan) sc_fail "destroy plans are applied only by cleanup.sh" ;;
esac
echo "SCHOLARCHAIN_DEPLOY_VERIFIED release=$REC_ID env=$ENV_NAME git_sha=$SHA plan_sha256=$ACTUAL_SUM"

sc_tf_init "$ENV_NAME"

sc_step "plan-review"
sc_tf show -no-color "$PLAN"
sc_plan_summary "$PLAN"
for addr in $SC_STATEFUL_DESTROYS; do
  case ",${APPROVED_STATEFUL// /}," in
    *",$addr,"*) echo "SCHOLARCHAIN_DEPLOY_APPROVED_STATEFUL address=$addr" ;;
    *) sc_fail "plan destroys or replaces stateful $addr, which is not in approved_stateful_changes" ;;
  esac
done
for addr in $SC_SAFETY_REDUCTIONS; do
  case ",${APPROVED_STATEFUL// /}," in
    *",$addr,"*) echo "SCHOLARCHAIN_DEPLOY_APPROVED_SAFETY_REDUCTION address=$addr" ;;
    *) sc_fail "plan reduces data safety on $addr (see SCHOLARCHAIN_PLAN_SAFETY_REDUCTION), which is not in approved_stateful_changes" ;;
  esac
done
if [ "$SC_DESTROY" -gt 0 ] && [ "$SC_ADD" -eq 0 ] && [ "$SC_CHANGE" -eq 0 ] && [ "$SC_REPLACE" -eq 0 ]; then
  sc_fail "plan only deletes resources; use cleanup.sh"
fi

echo "SCHOLARCHAIN_DEPLOY_INTENT build jars and image for $SHA, push image and jars, apply $PLAN, verify revision"

sc_step "build-artifacts"
(cd "$SC_REPO_ROOT" && sbt -batch packageJobs dockerLocal)
HADOOP_JAR="$(find "$SC_REPO_ROOT/modules/hadoop/target" -name 'scholarchain-hadoop-job-*.jar' -type f | head -n 1)"
SPARK_JAR="$(find "$SC_REPO_ROOT/modules/spark/target" -name 'scholarchain-spark-job-*.jar' -type f | head -n 1)"
[ -n "$HADOOP_JAR" ] || sc_fail "hadoop assembly jar not found after packageJobs"
[ -n "$SPARK_JAR" ] || sc_fail "spark assembly jar not found after packageJobs"
LOCAL_IMAGE="$(docker images --format '{{.Repository}}:{{.Tag}}' scholarchain-services | head -n 1)"
[ -n "$LOCAL_IMAGE" ] || sc_fail "local image scholarchain-services not found after dockerLocal"
echo "SCHOLARCHAIN_DEPLOY_ARTIFACTS hadoop_jar=$HADOOP_JAR spark_jar=$SPARK_JAR local_image=$LOCAL_IMAGE"

REGION="$(awk -F'"' '/^region/ {print $2}' "$SC_ENVS_DIR/$ENV_NAME/terraform.tfvars")"
[ -n "$REGION" ] || sc_fail "region not found in terraform.tfvars"
export AWS_REGION="$REGION"

push_image() {
  local repo="$1" registry tag_exists
  registry="${repo%%/*}"
  tag_exists="$(aws ecr describe-images --repository-name "${repo#*/}" --image-ids "imageTag=$SHA" --query 'imageDetails[0].imageDigest' --output text 2> /dev/null || true)"
  if [ -n "$tag_exists" ] && [ "$tag_exists" != "None" ]; then
    echo "SCHOLARCHAIN_DEPLOY_IMAGE exists repo=$repo tag=$SHA digest=$tag_exists (immutable; not pushed again)"
  else
    sc_step "push-image"
    aws ecr get-login-password | docker login --username AWS --password-stdin "$registry" > /dev/null
    docker tag "$LOCAL_IMAGE" "$repo:$SHA"
    docker push "$repo:$SHA"
  fi
  sc_step "image-scan"
  aws ecr wait image-scan-complete --repository-name "${repo#*/}" --image-id "imageTag=$SHA"
  local critical
  critical="$(aws ecr describe-image-scan-findings --repository-name "${repo#*/}" --image-id "imageTag=$SHA" --query 'imageScanFindings.findingSeverityCounts.CRITICAL' --output text)"
  echo "SCHOLARCHAIN_DEPLOY_SCAN tag=$SHA critical=$critical"
  if [ "$critical" != "None" ] && [ "$critical" != "0" ]; then
    sc_fail "image $repo:$SHA has $critical CRITICAL scan findings"
  fi
}

REPO_BEFORE="$(sc_tf_output ecr_repository_url 2> /dev/null || true)"
if [ -n "$REPO_BEFORE" ]; then
  push_image "$REPO_BEFORE"
  ARTIFACTS="$(sc_tf output -json bucket_names | jq -r .artifacts)"
  sc_step "upload-jars"
  aws s3 cp "$HADOOP_JAR" "s3://$ARTIFACTS/jars/$SHA/scholarchain-hadoop-job.jar"
  aws s3 cp "$SPARK_JAR" "s3://$ARTIFACTS/jars/$SHA/scholarchain-spark-job.jar"
else
  echo "SCHOLARCHAIN_DEPLOY_INFO no ECR repository in state yet; image and jars are published after apply"
fi

sc_step "terraform-apply"
sc_tf apply -input=false -no-color "$PLAN"

REPO="$(sc_tf_output ecr_repository_url)"
CLUSTER="$(sc_tf_output ecs_cluster_name)"
SERVICE="$(sc_tf_output api_service_name)"
DESIRED="$(sc_tf_output api_desired_count)"
ARTIFACTS="$(sc_tf output -json bucket_names | jq -r .artifacts)"

if [ -z "$REPO_BEFORE" ]; then
  push_image "$REPO"
  sc_step "upload-jars"
  aws s3 cp "$HADOOP_JAR" "s3://$ARTIFACTS/jars/$SHA/scholarchain-hadoop-job.jar"
  aws s3 cp "$SPARK_JAR" "s3://$ARTIFACTS/jars/$SHA/scholarchain-spark-job.jar"
  if [ "$DESIRED" -gt 0 ]; then
    sc_step "force-new-deployment"
    aws ecs update-service --cluster "$CLUSTER" --service "$SERVICE" --force-new-deployment > /dev/null
  fi
fi

if [ "$DESIRED" -gt 0 ]; then
  sc_step "wait-service-stable"
  aws ecs wait services-stable --cluster "$CLUSTER" --services "$SERVICE"
fi

sc_step "verify-revision"
TF_TAG="$(sc_tf_output image_tag)"
[ "$TF_TAG" = "$SHA" ] || sc_fail "terraform image_tag $TF_TAG != $SHA"
TASKDEF="$(aws ecs describe-services --cluster "$CLUSTER" --services "$SERVICE" --query 'services[0].taskDefinition' --output text)"
IMAGE="$(aws ecs describe-task-definition --task-definition "$TASKDEF" --query 'taskDefinition.containerDefinitions[0].image' --output text)"
RUNNING="$(aws ecs describe-services --cluster "$CLUSTER" --services "$SERVICE" --query 'services[0].runningCount' --output text)"
[ "$IMAGE" = "$REPO:$SHA" ] || sc_fail "service task definition image $IMAGE != $REPO:$SHA"
[ "$RUNNING" = "$DESIRED" ] || sc_fail "api running $RUNNING != desired $DESIRED"
aws s3api head-object --bucket "$ARTIFACTS" --key "jars/$SHA/scholarchain-hadoop-job.jar" > /dev/null
aws s3api head-object --bucket "$ARTIFACTS" --key "jars/$SHA/scholarchain-spark-job.jar" > /dev/null
echo "SCHOLARCHAIN_DEPLOYED release=$REC_ID env=$ENV_NAME git_sha=$SHA task_definition=$TASKDEF image=$IMAGE running=$RUNNING desired=$DESIRED"
echo "SCHOLARCHAIN_DEPLOY_NEXT run infra/scripts/smoke-test.sh $ENV_NAME --expect-sha $SHA"
