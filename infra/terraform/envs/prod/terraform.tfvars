# Persistent environment: deletion protection on, PITR, backups retained.
# No secrets here: secret values are set by the human in AWS Secrets Manager.
# image_tag is passed by infra/scripts/plan.sh as the current Git SHA.
env          = "prod"
region       = "us-east-1"
owner        = "scholarchain-course"
cleanup_mode = false

budget_limit_usd           = 300
budget_notification_emails = []
alarm_notification_emails  = []

vpc_cidr                   = "10.41.0.0/16"
nat_mode                   = "single"
enable_interface_endpoints = false
enable_flow_logs           = true

neptune_min_ncu               = 1
neptune_max_ncu               = 8
neptune_instance_count        = 1
neptune_backup_retention_days = 7

dynamodb_pitr = true

emr_core_count      = 2
emr_task_spot_count = 0
emr_max_instances   = 10

api_desired_count         = 0
api_max_count             = 4
alb_internal              = true
enable_container_insights = true
log_retention_days        = 90

enable_opensearch = false
