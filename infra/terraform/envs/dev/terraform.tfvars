# Course environment: ephemeral, cleanup mode, smallest sensible sizing.
# No secrets here: secret values are set by the human in AWS Secrets Manager.
# image_tag is passed by infra/scripts/plan.sh as the current Git SHA.
env          = "dev"
region       = "us-east-1"
owner        = "scholarchain-course"
cleanup_mode = true

# Optional (keep or drop): lower the monthly budget alert threshold from 50 to 20 USD.
# This is an alert threshold, not a spending cap.
budget_limit_usd = 20
# Optional: add your own address to receive budget alerts, for example ["you@example.org"].
# Left empty on purpose; agents never put a real address here.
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

# Demo: one api task. Plan rejects api_desired_count > 0 while workflow_run_id is empty,
# so set workflow_run_id below before planning.
api_desired_count         = 1
api_max_count             = 2
alb_internal              = true
enable_container_insights = false
log_retention_days        = 14

# REQUIRED before planning: uncomment and set to the runId of the loaded Spark run (sample-1g),
# i.e. the "runId" value in <spark-out>/_run-manifest.json, which the loader also prints.
# Left commented on purpose: the validation accepts only run:sc:v1:<32 lowercase hex>, so the
# placeholder below would be rejected as written.
workflow_run_id = "run:sc:v1:58310ce7e4e5fc8451df93c7172d2896"

enable_opensearch = false

# ECS Exec on the api service only (dev): operator SSM port forwarding to container port
# 8080 from the human's machine. Security change (human approval). Set false to turn it off.
enable_api_execute_command = true
