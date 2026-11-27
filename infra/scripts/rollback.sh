#!/usr/bin/env bash
# rollback.sh: point the api service back to the task definition of a named prior release.
# Executed only by incident-responder after explicit human approval of the target release.
#
# Usage: infra/scripts/rollback.sh <dev|prod> --to-release <record> --confirm <release_id>
#
# Bounded by design: it changes exactly one thing, the api ECS service's task definition,
# to an existing ACTIVE revision whose image is <repo>:<target git_sha>. It runs no Terraform,
# deletes no data, registers no new resources, and never touches tables, buckets, the graph,
# vectors, or the pipeline. Task definitions are kept ACTIVE (skip_destroy) so prior
# revisions stay usable. The next `plan.sh` will show the service task_definition differing
# from configuration; a forward release through plan.sh and deploy.sh reconciles it.
# Every AWS call is bounded; reads retry, the single update-service call does not.
# Environment: AWS credentials for the operator role, SCHOLARCHAIN_AWS_TIMEOUT,
#   SCHOLARCHAIN_AWS_WAIT_TIMEOUT.
# Exit: 0 rolled back and verified; 1 failure; 2 usage; 5 refused (confirmation, env, or target
#   revision mismatch).
set -euo pipefail
SC_SCRIPT_NAME="rollback.sh"
# shellcheck source=infra/scripts/lib.sh
. "$(dirname "$0")/lib.sh"

ENV_NAME="${1:-}"
sc_require_env "$ENV_NAME"
shift
RECORD="" CONFIRM=""
while [ $# -gt 0 ]; do
  case "$1" in
    --to-release) RECORD="${2:-}"; shift ;;
    --confirm) CONFIRM="${2:-}"; shift ;;
    -h | --help) sc_help ;;
    *) sc_usage "unknown argument: $1" ;;
  esac
  shift
done
[ -n "$RECORD" ] || sc_usage "--to-release <release record of the target release> is required"
sc_require_tools terraform jq aws git

TARGET_ID="$(sc_require_record_field "$RECORD" release_id)"
TARGET_ENV="$(sc_require_record_field "$RECORD" env)"
TARGET_SHA="$(sc_require_record_field "$RECORD" git_sha)"
[ "$CONFIRM" = "$TARGET_ID" ] || sc_refuse "--confirm must equal the target release_id ($TARGET_ID)"
[ "$TARGET_ENV" = "$ENV_NAME" ] || sc_refuse "target release env '$TARGET_ENV' != '$ENV_NAME'"
printf '%s' "$TARGET_SHA" | grep -Eq '^[0-9a-f]{40}$' || sc_fail "target git_sha is not a 40-hex SHA"

sc_tf_init "$ENV_NAME" > /dev/null
REPO="$(sc_tf_output ecr_repository_url)"
CLUSTER="$(sc_tf_output ecs_cluster_name)"
SERVICE="$(sc_tf_output api_service_name)"
FAMILY="$(sc_tf_output api_task_family)"
AWS_REGION="$(sc_tf_output region)"
export AWS_REGION

CURRENT="$(sc_aws_read ecs describe-services --cluster "$CLUSTER" --services "$SERVICE" --query 'services[0].taskDefinition' --output text)"
echo "SCHOLARCHAIN_ROLLBACK_INTENT env=$ENV_NAME service=$SERVICE from=$CURRENT to_release=$TARGET_ID image=$REPO:$TARGET_SHA (no Terraform, no data change)"

sc_step "verify-target-image"
sc_aws_read ecr describe-images --repository-name "${REPO#*/}" --image-ids "imageTag=$TARGET_SHA" --query 'imageDetails[0].imageDigest' --output text

sc_step "find-target-revision"
TARGET_TD=""
# One API page only (--no-paginate --max-results 50, newest first): the CLI never prints a
# NextToken into the loop input (review m7). The service query selects only the ARN list.
for arn in $(sc_aws_read ecs list-task-definitions --family-prefix "$FAMILY" --status ACTIVE --sort DESC --no-paginate --max-results 50 --query 'taskDefinitionArns[]' --output text); do
  img="$(sc_aws_read ecs describe-task-definition --task-definition "$arn" --query 'taskDefinition.containerDefinitions[0].image' --output text)"
  if [ "$img" = "$REPO:$TARGET_SHA" ]; then
    TARGET_TD="$arn"
    break
  fi
done
[ -n "$TARGET_TD" ] || sc_fail "no ACTIVE revision of $FAMILY uses $REPO:$TARGET_SHA; rollback is not possible without a new release"
[ "$TARGET_TD" != "$CURRENT" ] || sc_fail "service already runs $TARGET_TD"
echo "SCHOLARCHAIN_ROLLBACK_TARGET task_definition=$TARGET_TD"

sc_step "update-service"
sc_aws_mutate ecs update-service --cluster "$CLUSTER" --service "$SERVICE" --task-definition "$TARGET_TD" --query 'service.taskDefinition' --output text

sc_step "wait-service-stable"
sc_aws_wait ecs wait services-stable --cluster "$CLUSTER" --services "$SERVICE"

sc_step "verify-revision"
NOW="$(sc_aws_read ecs describe-services --cluster "$CLUSTER" --services "$SERVICE" --query 'services[0].taskDefinition' --output text)"
[ "$NOW" = "$TARGET_TD" ] || sc_fail "service runs $NOW, expected $TARGET_TD"
echo "SCHOLARCHAIN_ROLLED_BACK env=$ENV_NAME release=$TARGET_ID task_definition=$NOW image=$REPO:$TARGET_SHA"
echo "SCHOLARCHAIN_ROLLBACK_NEXT run infra/scripts/smoke-test.sh $ENV_NAME --expect-sha $TARGET_SHA; Terraform now shows drift on the api service until a forward release"
