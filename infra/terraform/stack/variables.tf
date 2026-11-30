# Root variables. Environment values live in infra/terraform/envs/<env>/terraform.tfvars.
# No variable carries a secret value.

# ---------------------------------------------------------------- foundation

variable "env" {
  type        = string
  description = "Environment name."
  validation {
    condition     = contains(["dev", "prod"], var.env)
    error_message = "env must be dev or prod."
  }
}

variable "region" {
  type        = string
  description = "AWS region."
  default     = "us-east-1"
}

variable "owner" {
  type        = string
  description = "Owner tag value (team or alias, not an email address)."
  validation {
    condition     = can(regex("^[a-z0-9][a-z0-9-]{1,62}$", var.owner))
    error_message = "owner must be a lowercase alias."
  }
}

variable "cleanup_mode" {
  type        = bool
  description = "Course cleanup mode: deletion protection off, force-destroy buckets, no final snapshot, immediate secret deletion. Only allowed for dev."
  default     = false
  validation {
    condition     = !(var.cleanup_mode && var.env == "prod")
    error_message = "cleanup_mode must be false for prod."
  }
}

variable "budget_limit_usd" {
  type        = number
  description = "Monthly cost budget for resources tagged with this env (alert threshold, not a cost estimate)."
}

variable "budget_notification_emails" {
  type        = list(string)
  description = "Budget alert recipients. Empty creates the budget without notifications."
  default     = []
}

variable "enable_cost_allocation_tags" {
  type        = bool
  description = "Activate project/env/owner as cost allocation tags (needs payer-account permission; off for course accounts)."
  default     = false
}

# ---------------------------------------------------------------- network

variable "vpc_cidr" {
  type        = string
  description = "VPC CIDR (/16 recommended)."
}

variable "az_count" {
  type        = number
  description = "Availability Zones used (at least two)."
  default     = 2
  validation {
    condition     = var.az_count >= 2 && var.az_count <= 3
    error_message = "az_count must be 2 or 3."
  }
}

variable "nat_mode" {
  type        = string
  description = "Egress for private app subnets: none, single (one NAT gateway), or per_az."
  default     = "single"
  validation {
    condition     = contains(["none", "single", "per_az"], var.nat_mode)
    error_message = "nat_mode must be none, single, or per_az."
  }
}

variable "enable_interface_endpoints" {
  type        = bool
  description = "Create interface VPC endpoints (ecr.api, ecr.dkr, logs, secretsmanager, sts). Required when nat_mode = none."
  default     = false
}

variable "enable_flow_logs" {
  type        = bool
  description = "VPC flow logs (REJECT only) to CloudWatch Logs."
  default     = true
}

variable "alb_internal" {
  type        = bool
  description = "Internal ALB (true) or internet-facing (false; requires certificate_arn and alb_ingress_cidrs)."
  default     = true
}

variable "alb_ingress_cidrs" {
  type        = list(string)
  description = "CIDRs allowed to reach the ALB listener. Empty means the VPC CIDR only."
  default     = []
}

variable "certificate_arn" {
  type        = string
  description = "ACM certificate for an HTTPS listener. Empty: internal HTTP listener only."
  default     = ""
  validation {
    condition     = var.alb_internal || var.certificate_arn != ""
    error_message = "An internet-facing ALB requires certificate_arn (HTTPS only)."
  }
}

# ---------------------------------------------------------------- Neptune

variable "neptune_engine_version" {
  type        = string
  description = "Neptune engine version (serverless-capable). UNVERIFIED default; confirm with describe-db-engine-versions."
  default     = "1.4.5.0"
}

variable "neptune_parameter_family" {
  type        = string
  description = "Neptune cluster parameter group family matching the engine version."
  default     = "neptune1.4"
}

variable "neptune_min_ncu" {
  type        = number
  description = "Neptune serverless minimum NCU."
  default     = 1
}

variable "neptune_max_ncu" {
  type        = number
  description = "Neptune serverless maximum NCU (cost cap)."
  default     = 2.5
  validation {
    condition     = var.neptune_max_ncu <= 16
    error_message = "neptune_max_ncu above 16 is an expensive scale change; raise this guard only with human approval."
  }
}

variable "neptune_instance_count" {
  type        = number
  description = "Serverless instances in the cluster (1 = writer only)."
  default     = 1
  validation {
    condition     = var.neptune_instance_count >= 1 && var.neptune_instance_count <= 2
    error_message = "neptune_instance_count must be 1 or 2."
  }
}

variable "neptune_backup_retention_days" {
  type        = number
  description = "Neptune automated backup retention (days)."
  default     = 1
}

# ---------------------------------------------------------------- DynamoDB

variable "dynamodb_pitr" {
  type        = bool
  description = "Point-in-time recovery on every table."
  default     = true
}

# ---------------------------------------------------------------- S3 Vectors

variable "vector_dimension" {
  type        = number
  description = "Vector dimension of every index. 1024 = production embedding model EmbeddingModelRegistry.TitanTextV2 (modules/rag). Changing it replaces every index."
  default     = 1024
}

# ---------------------------------------------------------------- EMR (transient, created by the pipeline state machine)

variable "emr_release_label" {
  type        = string
  description = "EMR release (Hadoop 3.4 / Spark 3.5 / Java 17 line). UNVERIFIED default; confirm with list-release-labels."
  default     = "emr-7.9.0"
}

variable "emr_primary_instance_type" {
  type        = string
  description = "Primary node instance type."
  default     = "m5.xlarge"
}

variable "emr_core_instance_type" {
  type        = string
  description = "Core node instance type."
  default     = "m5.xlarge"
}

variable "emr_core_count" {
  type        = number
  description = "On-demand core nodes at cluster start."
  default     = 2
}

variable "emr_task_spot_count" {
  type        = number
  description = "Spot task nodes at start. Jobs are deterministic and resumable per run id, and the core fleet is on-demand, so a lost task node only re-runs tasks. Default 0."
  default     = 0
}

variable "emr_max_instances" {
  type        = number
  description = "Managed-scaling ceiling on total instances (primary + core + task)."
  default     = 5
  validation {
    condition     = var.emr_max_instances >= 3 && var.emr_max_instances <= 10
    error_message = "emr_max_instances must be 3..10 (SCHOLARCHAIN_MAX_EMR_INSTANCES default 10). Larger is an expensive scale change."
  }
}

variable "emr_idle_timeout_seconds" {
  type        = number
  description = "EMR auto-termination idle timeout."
  default     = 1800
}

variable "pipeline_timeout_seconds" {
  type        = number
  description = "Hard timeout of one pipeline execution (the cluster is terminated on every exit path)."
  default     = 14400
}

variable "hadoop_main_class" {
  type        = string
  description = "Expected entrypoint of the Hadoop EMR step: scholarchain.hadoop.EmrPipeline (S3-capable Hadoop Tool; args --input --out --run-label). It documents and pins the hadoop job jar's manifest Main-Class (set in build.sbt, verified by checkEntrypoints in sbt check); the step does not pass it as MainClass, because hadoop jar would then hand the class name to the job as an argument. Required: run-pipeline.sh refuses to start while it is empty."
  default     = "scholarchain.hadoop.EmrPipeline"
  validation {
    condition     = var.hadoop_main_class != ""
    error_message = "hadoop_main_class is required (scholarchain.hadoop.EmrPipeline): it pins the hadoop jar's manifest Main-Class."
  }
}

variable "spark_main_class" {
  type        = string
  description = "Main class of the Spark EMR step: scholarchain.spark.CollaborationJob (args --hadoop <hadoop --out> --out <spark out> --run-label <label>)."
  default     = "scholarchain.spark.CollaborationJob"
}

# ---------------------------------------------------------------- runtime compute

variable "image_tag" {
  type        = string
  description = "Full 40-character Git SHA of the services image (immutable tag). Passed by infra/scripts/plan.sh."
  validation {
    condition     = can(regex("^[0-9a-f]{40}$", var.image_tag))
    error_message = "image_tag must be a full lowercase 40-character Git SHA."
  }
}

variable "api_cpu" {
  type        = number
  description = "Fargate CPU units for the api task."
  default     = 512
}

variable "api_memory" {
  type        = number
  description = "Fargate memory (MiB) for the api task."
  default     = 1024
}

variable "api_desired_count" {
  type        = number
  description = "Desired api tasks. Default 0: no api task runs (and no Fargate charge) until a Spark run is loaded and workflow_run_id names it; the api exits 2 at startup without a valid run id."
  default     = 0
  validation {
    condition     = var.api_desired_count >= 0 && var.api_desired_count <= 4
    error_message = "api_desired_count must be 0..4."
  }
}

variable "api_max_count" {
  type        = number
  description = "Autoscaling ceiling for api tasks."
  default     = 2
  validation {
    condition     = var.api_max_count >= 1 && var.api_max_count <= 8
    error_message = "api_max_count must be 1..8."
  }
}

variable "workflow_run_id" {
  type        = string
  description = "Core RunId of the loaded Spark run the api answers from (SCHOLARCHAIN_SERVICES_WORKFLOW_RUN_ID, api only; not a secret). Empty: the setting is omitted and the api refuses to start, which is allowed only while api_desired_count = 0. Set it to the runId the loader reported, e.g. run:sc:v1:<32 hex>."
  default     = ""
  validation {
    condition     = var.workflow_run_id == "" || can(regex("^run:sc:v1:[0-9a-f]{32}$", var.workflow_run_id))
    error_message = "workflow_run_id must be empty or run:sc:v1:<32 lowercase hex>."
  }
  validation {
    condition     = var.workflow_run_id != "run:sc:v1:00000000000000000000000000000000"
    error_message = "workflow_run_id must not be the all-zero placeholder."
  }
  validation {
    condition     = var.workflow_run_id != "" || var.api_desired_count == 0
    error_message = "api_desired_count > 0 requires workflow_run_id (the api exits 2 without it)."
  }
}

variable "entity_resolution_policy_version" {
  type        = string
  description = "Entity-resolution policy version graph queries filter on (SCHOLARCHAIN_ENTITY_RESOLUTION_POLICY_VERSION, api only; not a secret). Must equal the Spark --policy of the loaded run; er-policy-v1 is the CollaborationJob default."
  default     = "er-policy-v1"
  validation {
    condition     = can(regex("^[A-Za-z0-9][A-Za-z0-9._-]{0,63}$", var.entity_resolution_policy_version))
    error_message = "entity_resolution_policy_version must be a short identifier such as er-policy-v1."
  }
}

variable "graph_window_start_year" {
  type        = number
  description = "First year (inclusive) of the default graph window the api answers from (SCHOLARCHAIN_GRAPH_WINDOW_START_YEAR, core graph.windowStartYear, api only; not a secret). Must be a window the loaded Spark run wrote. 1900 is the CollaborationJob --start default, which the pipeline does not override; the core default 2000 matches no window Spark writes."
  default     = 1900
  validation {
    condition     = floor(var.graph_window_start_year) == var.graph_window_start_year && var.graph_window_start_year >= 1000 && var.graph_window_start_year <= 9999
    error_message = "graph_window_start_year must be an integer year from 1000 to 9999."
  }
  validation {
    condition     = var.graph_window_start_year <= var.graph_window_end_year
    error_message = "graph_window_start_year must be <= graph_window_end_year (core refuses windowStartYear > windowEndYear)."
  }
}

variable "graph_window_end_year" {
  type        = number
  description = "Last year (inclusive) of the default graph window the api answers from (SCHOLARCHAIN_GRAPH_WINDOW_END_YEAR, core graph.windowEndYear, api only; not a secret). 2100 is the CollaborationJob --end default, which the pipeline does not override."
  default     = 2100
  validation {
    condition     = floor(var.graph_window_end_year) == var.graph_window_end_year && var.graph_window_end_year >= 1000 && var.graph_window_end_year <= 9999
    error_message = "graph_window_end_year must be an integer year from 1000 to 9999."
  }
}

variable "loader_max_bytes_per_file" {
  type        = number
  description = "SCHOLARCHAIN_SERVICES_LOADER_MAX_BYTES_PER_FILE for the loader task. Each JSON Lines file is held fully in the heap (MaxRAMPercentage=75, about 1.5 GiB of the 2048 MiB task), so the default is 256 MiB instead of the 1 GiB application default; a larger file is refused (OBJECT_TOO_LARGE), not loaded."
  default     = 268435456
  validation {
    condition     = var.loader_max_bytes_per_file >= 1048576 && var.loader_max_bytes_per_file <= 536870912 && floor(var.loader_max_bytes_per_file) == var.loader_max_bytes_per_file
    error_message = "loader_max_bytes_per_file must be an integer from 1 MiB to 512 MiB for the 2048 MiB loader task; more needs a larger task (cost change, escalate)."
  }
}

variable "enable_container_insights" {
  type        = bool
  description = "ECS Container Insights (billed custom metrics)."
  default     = false
}

variable "enable_api_execute_command" {
  type        = bool
  description = "ECS Exec on the api service only, for operator SSM port forwarding to the private API (dev). Also makes the api root filesystem writable and adds the ssmmessages task-role policy. Never in prod."
  default     = false
  validation {
    condition     = !var.enable_api_execute_command || var.env != "prod"
    error_message = "enable_api_execute_command must stay false in prod."
  }
}

variable "bedrock_embedding_model_id" {
  type        = string
  description = "Bedrock embedding model (EmbeddingModelRegistry.TitanTextV2, UNVERIFIED id)."
  default     = "amazon.titan-embed-text-v2:0"
}

variable "bedrock_generation_model_ids" {
  type        = list(string)
  description = "Bedrock generation model ids the runtime may invoke. Empty grants none."
  default     = []
}

variable "deployer_principal_arns" {
  type        = list(string)
  description = "IAM principals (human SSO roles) allowed to assume the deployer role. Empty: no deployer role."
  default     = []
}

# ---------------------------------------------------------------- observability

variable "log_retention_days" {
  type        = number
  description = "CloudWatch Logs retention."
  default     = 14
}

variable "alarm_notification_emails" {
  type        = list(string)
  description = "Alarm SNS email subscriptions (each must be confirmed by its owner)."
  default     = []
}

# ---------------------------------------------------------------- OpenSearch (optional)

variable "enable_opensearch" {
  type        = bool
  description = "OpenSearch hot/hybrid tier. Default false: no OpenSearch adapter or evaluated hybrid tier exists in modules/storage or modules/rag."
  default     = false
}

variable "opensearch_instance_type" {
  type        = string
  description = "OpenSearch data node type (only when enabled)."
  default     = "t3.small.search"
}

variable "opensearch_instance_count" {
  type        = number
  description = "OpenSearch data nodes (only when enabled)."
  default     = 2
}
