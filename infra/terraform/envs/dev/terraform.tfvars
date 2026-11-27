# Course environment: ephemeral, cleanup mode, smallest sensible sizing.
# No secrets here: secret values are set by the human in AWS Secrets Manager.
# image_tag is passed by infra/scripts/plan.sh as the current Git SHA.
env          = "dev"
region       = "us-east-1"
owner        = "scholarchain-course"
cleanup_mode = true

budget_limit_usd           = 50
budget_notification_emails = []
alarm_notification_emails  = []

vpc_cidr                   = "10.40.0.0/16"
nat_mode                   = "single"
enable_interface_endpoints = false
enable_flow_logs           = true

neptune_min_ncu               = 1
neptune_max_ncu               = 2.5
neptune_instance_count        = 1
neptune_backup_retention_days = 1

dynamodb_pitr = false

emr_core_count      = 2
emr_task_spot_count = 0
emr_max_instances   = 5

api_desired_count         = 0
api_max_count             = 2
alb_internal              = true
enable_container_insights = false
log_retention_days        = 14

enable_opensearch = false
