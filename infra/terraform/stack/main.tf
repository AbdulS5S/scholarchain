# ScholarChain stack root: one root, one state per environment
# (backend key scholarchain/<env>/stack.state), env values in envs/<env>/terraform.tfvars.

data "aws_caller_identity" "current" {}
data "aws_partition" "current" {}

locals {
  name       = "scholarchain-${var.env}"
  account_id = data.aws_caller_identity.current.account_id
  partition  = data.aws_partition.current.partition

  # Persistent environments keep deletion protection; cleanup mode removes it.
  deletion_protection = !var.cleanup_mode

  # Names shared by IAM (policy scoping) and the modules that create them.
  names = {
    ecr_repository     = "${local.name}-services"
    ecs_cluster        = local.name
    api_service        = "${local.name}-api"
    api_log_group      = "/scholarchain/${var.env}/api"
    loader_log_group   = "/scholarchain/${var.env}/loader"
    state_machine      = "${local.name}-pipeline"
    state_machine_logs = "/aws/vendedlogs/states/${local.name}-pipeline"
    dashboard          = "${local.name}-overview"
    metrics_namespace  = "ScholarChain/${var.env}"
  }
}

module "foundation" {
  source                      = "../modules/foundation"
  name                        = local.name
  env                         = var.env
  budget_limit_usd            = var.budget_limit_usd
  budget_notification_emails  = var.budget_notification_emails
  enable_cost_allocation_tags = var.enable_cost_allocation_tags
}

module "security" {
  source       = "../modules/security"
  name         = local.name
  env          = var.env
  account_id   = local.account_id
  region       = var.region
  partition    = local.partition
  cleanup_mode = var.cleanup_mode
}

module "network" {
  source                     = "../modules/network"
  name                       = local.name
  region                     = var.region
  vpc_cidr                   = var.vpc_cidr
  az_count                   = var.az_count
  nat_mode                   = var.nat_mode
  enable_interface_endpoints = var.enable_interface_endpoints
  enable_flow_logs           = var.enable_flow_logs
  logs_key_arn               = module.security.logs_key_arn
  log_retention_days         = var.log_retention_days
  alb_internal               = var.alb_internal
  alb_ingress_cidrs          = var.alb_ingress_cidrs
  alb_listener_port          = var.certificate_arn == "" ? 80 : 443
}

module "data_lake" {
  source        = "../modules/data_lake"
  name          = local.name
  account_id    = local.account_id
  data_key_arn  = module.security.data_key_arn
  cleanup_mode  = var.cleanup_mode
  log_retention = var.env == "prod" ? 365 : 90
}

module "dynamodb" {
  source              = "../modules/dynamodb"
  name                = local.name
  data_key_arn        = module.security.data_key_arn
  pitr                = var.dynamodb_pitr
  deletion_protection = local.deletion_protection
}

module "s3vectors" {
  source                = "../modules/s3vectors"
  name                  = local.name
  account_id            = local.account_id
  data_key_arn          = module.security.data_key_arn
  dimension             = var.vector_dimension
  cleanup_mode          = var.cleanup_mode
  writer_principal_arns = [module.iam.loader_task_role_arn]
}

module "neptune" {
  source                = "../modules/neptune"
  name                  = local.name
  subnet_ids            = module.network.data_subnet_ids
  security_group_id     = module.network.security_group_ids["neptune"]
  data_key_arn          = module.security.data_key_arn
  logs_key_arn          = module.security.logs_key_arn
  log_retention_days    = var.log_retention_days
  engine_version        = var.neptune_engine_version
  parameter_family      = var.neptune_parameter_family
  min_ncu               = var.neptune_min_ncu
  max_ncu               = var.neptune_max_ncu
  instance_count        = var.neptune_instance_count
  backup_retention_days = var.neptune_backup_retention_days
  deletion_protection   = local.deletion_protection
  skip_final_snapshot   = var.cleanup_mode
  curated_bucket_arn    = module.data_lake.bucket_arns["curated"]
}

module "opensearch" {
  source             = "../modules/opensearch"
  enabled            = var.enable_opensearch
  name               = local.name
  subnet_ids         = module.network.data_subnet_ids
  security_group_id  = module.network.security_group_ids["opensearch"]
  data_key_arn       = module.security.data_key_arn
  logs_key_arn       = module.security.logs_key_arn
  log_retention_days = var.log_retention_days
  instance_type      = var.opensearch_instance_type
  instance_count     = var.opensearch_instance_count
  reader_role_arns   = [module.iam.api_task_role_arn]
}

module "iam" {
  source                       = "../modules/iam"
  name                         = local.name
  env                          = var.env
  account_id                   = local.account_id
  region                       = var.region
  partition                    = local.partition
  names                        = local.names
  data_key_arn                 = module.security.data_key_arn
  logs_key_arn                 = module.security.logs_key_arn
  secret_arns                  = module.security.secret_arns
  table_arns                   = module.dynamodb.table_arns
  bucket_arns                  = module.data_lake.bucket_arns
  vector_bucket_arn            = module.s3vectors.vector_bucket_arn
  neptune_cluster_resource_id  = module.neptune.cluster_resource_id
  opensearch_domain_arn        = module.opensearch.domain_arn
  bedrock_embedding_model_id   = var.bedrock_embedding_model_id
  bedrock_generation_model_ids = var.bedrock_generation_model_ids
  deployer_principal_arns      = var.deployer_principal_arns
  enable_api_execute_command   = var.enable_api_execute_command
}

module "emr" {
  source           = "../modules/emr"
  name             = local.name
  data_key_arn     = module.security.data_key_arn
  artifacts_bucket = module.data_lake.bucket_names["artifacts"]
  region           = var.region
}

module "compute" {
  source                    = "../modules/compute"
  name                      = local.name
  env                       = var.env
  region                    = var.region
  names                     = local.names
  vpc_id                    = module.network.vpc_id
  public_subnet_ids         = module.network.public_subnet_ids
  app_subnet_ids            = module.network.app_subnet_ids
  security_group_ids        = module.network.security_group_ids
  alb_internal              = var.alb_internal
  certificate_arn           = var.certificate_arn
  logs_bucket               = module.data_lake.bucket_names["logs"]
  data_key_arn              = module.security.data_key_arn
  logs_key_arn              = module.security.logs_key_arn
  log_retention_days        = var.log_retention_days
  cleanup_mode              = var.cleanup_mode
  image_tag                 = var.image_tag
  api_cpu                   = var.api_cpu
  api_memory                = var.api_memory
  api_desired_count         = var.api_desired_count
  api_max_count             = var.api_max_count
  enable_container_insights = var.enable_container_insights
  task_execution_role_arn   = module.iam.task_execution_role_arn
  api_task_role_arn         = module.iam.api_task_role_arn
  loader_task_role_arn      = module.iam.loader_task_role_arn

  # ECS Exec on the api service only (dev operator port forwarding); default false.
  enable_api_execute_command = var.enable_api_execute_command

  # Non-secret runtime configuration (SCHOLARCHAIN_* keys, core ConfigLoader.envKey mapping).
  # Secrets are passed as Secrets Manager names, never values.
  runtime_environment = {
    SCHOLARCHAIN_AWS_ACCOUNT_ID                     = local.account_id
    SCHOLARCHAIN_AWS_REGION                         = var.region
    SCHOLARCHAIN_STORAGE_RAW_BUCKET                 = module.data_lake.bucket_names["raw"]
    SCHOLARCHAIN_STORAGE_CURATED_BUCKET             = module.data_lake.bucket_names["curated"]
    SCHOLARCHAIN_ENDPOINTS_NEPTUNE                  = "https://${module.neptune.endpoint}:${module.neptune.port}"
    SCHOLARCHAIN_ENDPOINTS_OPEN_SEARCH              = module.opensearch.endpoint == "" ? "https://opensearch.disabled.invalid" : "https://${module.opensearch.endpoint}"
    SCHOLARCHAIN_ENDPOINTS_DYNAMO_TABLE             = module.dynamodb.table_prefix
    SCHOLARCHAIN_MODELS_EMBEDDING_MODEL_ID          = var.bedrock_embedding_model_id
    SCHOLARCHAIN_SECRETS_LLM_API_KEY_SECRET_NAME    = module.security.secret_names["llm_api_key"]
    SCHOLARCHAIN_SERVICES_RUNTIME_MODE              = "aws"
    SCHOLARCHAIN_SERVICES_HTTP_HOST                 = "0.0.0.0"
    SCHOLARCHAIN_SERVICES_HTTP_PORT                 = "8080"
    SCHOLARCHAIN_SERVICES_AUTH_API_KEYS_SECRET_NAME = module.security.secret_names["api_keys"]
    SCHOLARCHAIN_DEPLOY_GIT_SHA                     = var.image_tag
    SCHOLARCHAIN_DEPLOY_VECTOR_BUCKET               = module.s3vectors.vector_bucket_name
    SCHOLARCHAIN_DEPLOY_DYNAMO_TABLE_PREFIX         = module.dynamodb.table_prefix
  }

  # api only: the loaded Spark run, the policy version graph queries filter on, and the
  # default graph window (must be a window that run wrote; core default 2000-2024 is not).
  # SCHOLARCHAIN_SERVICES_WORKFLOW_RUN_ID is omitted while workflow_run_id is empty
  # (api_desired_count must then be 0; see the variable validation).
  api_environment = merge(
    {
      SCHOLARCHAIN_ENTITY_RESOLUTION_POLICY_VERSION = var.entity_resolution_policy_version
      SCHOLARCHAIN_GRAPH_WINDOW_START_YEAR          = tostring(var.graph_window_start_year)
      SCHOLARCHAIN_GRAPH_WINDOW_END_YEAR            = tostring(var.graph_window_end_year)
    },
    var.workflow_run_id == "" ? {} : { SCHOLARCHAIN_SERVICES_WORKFLOW_RUN_ID = var.workflow_run_id }
  )

  # loader only: the role Neptune assumes to read graph/neptune-csv/ during bulk loads, and the
  # per-file byte cap that keeps one JSON Lines file inside the loader heap.
  loader_environment = {
    SCHOLARCHAIN_SERVICES_LOADER_NEPTUNE_LOAD_ROLE_ARN = module.neptune.s3_load_role_arn
    SCHOLARCHAIN_SERVICES_LOADER_MAX_BYTES_PER_FILE    = tostring(var.loader_max_bytes_per_file)
  }
}

module "workflow" {
  source                     = "../modules/workflow"
  name                       = local.name
  region                     = var.region
  account_id                 = local.account_id
  names                      = local.names
  logs_key_arn               = module.security.logs_key_arn
  log_retention_days         = var.log_retention_days
  state_machine_role_arn     = module.iam.state_machine_role_arn
  emr_service_role_name      = module.iam.emr_service_role_name
  emr_instance_profile_name  = module.iam.emr_instance_profile_name
  emr_security_configuration = module.emr.security_configuration_name
  emr_bootstrap_path         = module.emr.bootstrap_path
  spark213_install_dir       = module.emr.spark213_install_dir
  spark213_properties_file   = module.emr.spark213_properties_file
  emr_log_uri                = "s3://${module.data_lake.bucket_names["logs"]}/emr/"
  emr_subnet_ids             = module.network.app_subnet_ids
  emr_primary_sg_id          = module.network.security_group_ids["emr_primary"]
  emr_core_sg_id             = module.network.security_group_ids["emr_core"]
  emr_service_sg_id          = module.network.security_group_ids["emr_service"]
  emr_release_label          = var.emr_release_label
  emr_primary_instance_type  = var.emr_primary_instance_type
  emr_core_instance_type     = var.emr_core_instance_type
  emr_core_count             = var.emr_core_count
  emr_task_spot_count        = var.emr_task_spot_count
  emr_max_instances          = var.emr_max_instances
  emr_idle_timeout_seconds   = var.emr_idle_timeout_seconds
  pipeline_timeout_seconds   = var.pipeline_timeout_seconds
  artifacts_bucket           = module.data_lake.bucket_names["artifacts"]
  hadoop_main_class          = var.hadoop_main_class
  spark_main_class           = var.spark_main_class
  env                        = var.env
  owner                      = var.owner
}

module "observability" {
  source             = "../modules/observability"
  name               = local.name
  region             = var.region
  names              = local.names
  logs_key_arn       = module.security.logs_key_arn
  alarm_emails       = var.alarm_notification_emails
  alb_arn_suffix     = module.compute.alb_arn_suffix
  tg_arn_suffix      = module.compute.target_group_arn_suffix
  api_desired_count  = var.api_desired_count
  queue_names        = module.workflow.queue_names
  state_machine_arn  = module.workflow.state_machine_arn
  neptune_cluster_id = module.neptune.cluster_id
  table_names        = module.dynamodb.table_names
  api_log_group_name = module.compute.api_log_group_name
}
