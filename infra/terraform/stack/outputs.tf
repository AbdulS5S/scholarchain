# Outputs read by infra/scripts/*.sh (terraform output -json). No secret values.

output "env" {
  value = var.env
}

output "region" {
  value = var.region
}

output "image_tag" {
  value = var.image_tag
}

output "bucket_names" {
  value = module.data_lake.bucket_names
}

output "dynamodb_table_names" {
  value = module.dynamodb.table_names
}

output "dynamodb_table_prefix" {
  value = module.dynamodb.table_prefix
}

output "vector_bucket_name" {
  value = module.s3vectors.vector_bucket_name
}

output "vector_index_names" {
  value = module.s3vectors.index_names
}

output "neptune_cluster_id" {
  value = module.neptune.cluster_id
}

output "neptune_endpoint" {
  value = module.neptune.endpoint
}

output "neptune_s3_load_role_arn" {
  description = "Role the Neptune bulk loader assumes to read graph/neptune-csv/ (also set on the loader task as SCHOLARCHAIN_SERVICES_LOADER_NEPTUNE_LOAD_ROLE_ARN)."
  value       = module.neptune.s3_load_role_arn
}

output "workflow_run_id" {
  value = var.workflow_run_id
}

output "ecr_repository_url" {
  value = module.compute.ecr_repository_url
}

output "ecs_cluster_name" {
  value = module.compute.cluster_name
}

output "api_service_name" {
  value = module.compute.api_service_name
}

output "api_task_family" {
  value = module.compute.api_task_family
}

output "api_desired_count" {
  value = var.api_desired_count
}

output "alb_dns_name" {
  value = module.compute.alb_dns_name
}

output "alb_internal" {
  value = var.alb_internal
}

output "state_machine_arn" {
  value = module.workflow.state_machine_arn
}

output "pipeline_events_queue_url" {
  value = module.workflow.queue_url
}

output "emr_max_instances" {
  value = var.emr_max_instances
}

output "hadoop_main_class" {
  value = var.hadoop_main_class
}

output "spark_main_class" {
  value = var.spark_main_class
}

output "secret_names" {
  description = "Secrets Manager names (values are set by the human, never by Terraform)."
  value       = module.security.secret_names
}

output "dashboard_name" {
  value = module.observability.dashboard_name
}

output "cleanup_mode" {
  value = var.cleanup_mode
}
