# Runtime compute.
#
# Service consolidation (justified): modules/services is the composition root and the ONLY
# container image (build.sbt: "Composition root and the only container image"). Query
# planning, graph retrieval, vector retrieval, ranking, answer synthesis, and verification run
# in-process in that image (modules/rag stages wired by ServiceRuntime). They are therefore one
# ECS service ("api") that scales horizontally as a unit. Splitting them would need new
# entrypoints and network APIs that do not exist in the code. Workers: batch work runs on the
# transient EMR cluster (modules/workflow); the "loader" task definition (no service, run on
# demand) is the separately scaled worker identity for storage loads.
#
# Prompt role -> deployed unit:
#   query, graph retrieval, vector retrieval, ranking, answer synthesis, verification -> api service
#   workers (normalize, resolve, graph build) -> EMR steps started by the pipeline state machine
#   workers (storage loads)                    -> loader task definition (run on demand)
#
# Images are tagged with the full Git SHA; the repository is IMMUTABLE and scans on push.
# Task definitions use skip_destroy so earlier revisions stay ACTIVE for rollback.sh.

variable "name" {
  type = string
}

variable "env" {
  type = string
}

variable "region" {
  type = string
}

variable "names" {
  type = map(string)
}

variable "vpc_id" {
  type = string
}

variable "public_subnet_ids" {
  type = list(string)
}

variable "app_subnet_ids" {
  type = list(string)
}

variable "security_group_ids" {
  type = map(string)
}

variable "alb_internal" {
  type = bool
}

variable "certificate_arn" {
  type = string
}

variable "logs_bucket" {
  type = string
}

variable "data_key_arn" {
  type = string
}

variable "logs_key_arn" {
  type = string
}

variable "log_retention_days" {
  type = number
}

variable "cleanup_mode" {
  type = bool
}

variable "image_tag" {
  type = string
}

variable "api_cpu" {
  type = number
}

variable "api_memory" {
  type = number
}

variable "api_desired_count" {
  type = number
}

variable "api_max_count" {
  type = number
}

variable "enable_container_insights" {
  type = bool
}

variable "enable_api_execute_command" {
  type        = bool
  description = "ECS Exec on the api service only (dev operator access through SSM port forwarding)."
  default     = false
}

variable "task_execution_role_arn" {
  type = string
}

variable "api_task_role_arn" {
  type = string
}

variable "loader_task_role_arn" {
  type = string
}

variable "runtime_environment" {
  type        = map(string)
  description = "Non-secret SCHOLARCHAIN_* settings shared by the api and loader containers."
}

variable "api_environment" {
  type        = map(string)
  description = "Non-secret settings only the api container gets (merged over runtime_environment)."
  default     = {}
}

variable "loader_environment" {
  type        = map(string)
  description = "Non-secret settings only the loader container gets (merged over runtime_environment)."
  default     = {}
}

locals {
  https   = var.certificate_arn != ""
  image   = "${aws_ecr_repository.services.repository_url}:${var.image_tag}"
  api_env = merge(var.runtime_environment, var.api_environment)
  api_env_list = [for k in sort(keys(local.api_env)) : {
    name  = k
    value = local.api_env[k]
  }]
  loader_env = merge(var.runtime_environment, var.loader_environment)
  loader_env_list = [for k in sort(keys(local.loader_env)) : {
    name  = k
    value = local.loader_env[k]
  }]
}

resource "aws_ecr_repository" "services" {
  name                 = var.names.ecr_repository
  image_tag_mutability = "IMMUTABLE"
  force_delete         = var.cleanup_mode

  image_scanning_configuration {
    scan_on_push = true
  }

  encryption_configuration {
    encryption_type = "KMS"
    kms_key         = var.data_key_arn
  }
}

resource "aws_ecr_lifecycle_policy" "services" {
  repository = aws_ecr_repository.services.name
  policy = jsonencode({
    rules = [{
      rulePriority = 1
      description  = "Keep the 30 most recent images (rollback window)"
      selection = {
        tagStatus   = "any"
        countType   = "imageCountMoreThan"
        countNumber = 30
      }
      action = { type = "expire" }
    }]
  })
}

resource "aws_ecs_cluster" "this" {
  name = var.names.ecs_cluster
  setting {
    name  = "containerInsights"
    value = var.enable_container_insights ? "enabled" : "disabled"
  }

  # ECS Exec session logging is off: the api task role gets no CloudWatch Logs or KMS
  # permission for it, and port-forwarding sessions carry no command output to log.
  # StartSession and ExecuteCommand calls are still recorded by CloudTrail.
  dynamic "configuration" {
    for_each = var.enable_api_execute_command ? [1] : []
    content {
      execute_command_configuration {
        logging = "NONE"
      }
    }
  }
}

resource "aws_ecs_cluster_capacity_providers" "this" {
  cluster_name       = aws_ecs_cluster.this.name
  capacity_providers = ["FARGATE"]
  default_capacity_provider_strategy {
    capacity_provider = "FARGATE"
    weight            = 1
  }
}

resource "aws_cloudwatch_log_group" "api" {
  name              = var.names.api_log_group
  retention_in_days = var.log_retention_days
  kms_key_id        = var.logs_key_arn
}

resource "aws_cloudwatch_log_group" "loader" {
  name              = var.names.loader_log_group
  retention_in_days = var.log_retention_days
  kms_key_id        = var.logs_key_arn
}

# ---------------------------------------------------------------- service discovery

resource "aws_service_discovery_private_dns_namespace" "this" {
  name        = "${var.env}.scholarchain.internal"
  description = "Internal service discovery for ${var.name}"
  vpc         = var.vpc_id
}

resource "aws_service_discovery_service" "api" {
  name = "api"
  dns_config {
    namespace_id   = aws_service_discovery_private_dns_namespace.this.id
    routing_policy = "MULTIVALUE"
    dns_records {
      ttl  = 10
      type = "A"
    }
  }
}

# ---------------------------------------------------------------- ingress (ALB)

resource "aws_lb" "api" {
  name                       = substr("${var.name}-api", 0, 32)
  internal                   = var.alb_internal
  load_balancer_type         = "application"
  security_groups            = [var.security_group_ids["alb"]]
  subnets                    = var.alb_internal ? var.app_subnet_ids : var.public_subnet_ids
  drop_invalid_header_fields = true
  enable_deletion_protection = !var.cleanup_mode
  idle_timeout               = 60

  access_logs {
    bucket  = var.logs_bucket
    prefix  = "alb"
    enabled = true
  }
}

resource "aws_lb_target_group" "api" {
  name                 = substr("${var.name}-api", 0, 32)
  port                 = 8080
  protocol             = "HTTP"
  target_type          = "ip"
  vpc_id               = var.vpc_id
  deregistration_delay = 30

  health_check {
    path                = "/readyz"
    matcher             = "200"
    interval            = 15
    timeout             = 5
    healthy_threshold   = 2
    unhealthy_threshold = 3
  }
}

resource "aws_lb_listener" "https" {
  count             = local.https ? 1 : 0
  load_balancer_arn = aws_lb.api.arn
  port              = 443
  protocol          = "HTTPS"
  ssl_policy        = "ELBSecurityPolicy-TLS13-1-2-2021-06"
  certificate_arn   = var.certificate_arn
  default_action {
    type             = "forward"
    target_group_arn = aws_lb_target_group.api.arn
  }
}

# Internal-only HTTP listener when no certificate is configured (root validation forbids
# an internet-facing ALB without HTTPS). Traffic stays inside the VPC.
resource "aws_lb_listener" "http_internal" {
  count             = local.https ? 0 : 1
  load_balancer_arn = aws_lb.api.arn
  port              = 80
  protocol          = "HTTP"
  default_action {
    type             = "forward"
    target_group_arn = aws_lb_target_group.api.arn
  }
}

# ---------------------------------------------------------------- task definitions

resource "aws_ecs_task_definition" "api" {
  family                   = var.names.api_service
  requires_compatibilities = ["FARGATE"]
  network_mode             = "awsvpc"
  cpu                      = var.api_cpu
  memory                   = var.api_memory
  execution_role_arn       = var.task_execution_role_arn
  task_role_arn            = var.api_task_role_arn
  skip_destroy             = true

  runtime_platform {
    operating_system_family = "LINUX"
    cpu_architecture        = "X86_64"
  }

  volume {
    name = "tmp"
  }

  # ECS Exec does not support a read-only root filesystem (the exec agent writes inside the
  # container), so the root filesystem is writable only while enable_api_execute_command is
  # true. Default false keeps it read-only (prod and every env that does not opt in).
  container_definitions = jsonencode([{
    name                   = "api"
    image                  = local.image
    essential              = true
    readonlyRootFilesystem = !var.enable_api_execute_command
    user                   = "10001:10001"
    portMappings           = [{ containerPort = 8080, protocol = "tcp" }]
    environment            = local.api_env_list
    mountPoints            = [{ sourceVolume = "tmp", containerPath = "/tmp", readOnly = false }]
    logConfiguration = {
      logDriver = "awslogs"
      options = {
        awslogs-group         = aws_cloudwatch_log_group.api.name
        awslogs-region        = var.region
        awslogs-stream-prefix = "api"
      }
    }
  }])
}

resource "aws_ecs_task_definition" "loader" {
  family                   = "${var.name}-loader"
  requires_compatibilities = ["FARGATE"]
  network_mode             = "awsvpc"
  cpu                      = 1024
  memory                   = 2048
  execution_role_arn       = var.task_execution_role_arn
  task_role_arn            = var.loader_task_role_arn
  skip_destroy             = true

  runtime_platform {
    operating_system_family = "LINUX"
    cpu_architecture        = "X86_64"
  }

  volume {
    name = "tmp"
  }

  # Same image (entrypoint bin/scholarchain-services, main class scholarchain.services.Main).
  # The loader runs on demand with the "load" subcommand as a container command override:
  #   ["load", "--spark-out", "s3://<curated>/graph/spark/v1/run=<execution name>/",
  #    "--run-id", "run:sc:v1:<32 hex>"]
  # --spark-out is the Spark output of one pipeline run (run-pipeline.sh SPARK_OUT) and --run-id
  # is the Spark runId in its _run-manifest.json; a mismatch is refused before anything loads.
  # Optional: --report-file /tmp/load-report.jsonl. Exit 0 loaded, 1 failed or refused, 2 usage
  # or configuration. The JSON Lines report goes to the loader log group.
  # Each JSON Lines file is read fully into the heap (the image sets MaxRAMPercentage=75, about
  # 1.5 GiB of 2048 MiB), so SCHOLARCHAIN_SERVICES_LOADER_MAX_BYTES_PER_FILE is capped by the
  # root variable loader_max_bytes_per_file; a larger file is refused (OBJECT_TOO_LARGE).
  container_definitions = jsonencode([{
    name                   = "loader"
    image                  = local.image
    essential              = true
    readonlyRootFilesystem = true
    user                   = "10001:10001"
    environment            = local.loader_env_list
    mountPoints            = [{ sourceVolume = "tmp", containerPath = "/tmp", readOnly = false }]
    logConfiguration = {
      logDriver = "awslogs"
      options = {
        awslogs-group         = aws_cloudwatch_log_group.loader.name
        awslogs-region        = var.region
        awslogs-stream-prefix = "loader"
      }
    }
  }])
}

# ---------------------------------------------------------------- api service

resource "aws_ecs_service" "api" {
  name                               = var.names.api_service
  cluster                            = aws_ecs_cluster.this.id
  task_definition                    = aws_ecs_task_definition.api.arn
  desired_count                      = var.api_desired_count
  launch_type                        = "FARGATE"
  enable_execute_command             = var.enable_api_execute_command
  propagate_tags                     = "SERVICE"
  health_check_grace_period_seconds  = 60
  deployment_minimum_healthy_percent = 100
  deployment_maximum_percent         = 200
  wait_for_steady_state              = false

  deployment_circuit_breaker {
    enable   = true
    rollback = true
  }

  network_configuration {
    subnets          = var.app_subnet_ids
    security_groups  = [var.security_group_ids["api"]]
    assign_public_ip = false
  }

  load_balancer {
    target_group_arn = aws_lb_target_group.api.arn
    container_name   = "api"
    container_port   = 8080
  }

  service_registries {
    registry_arn = aws_service_discovery_service.api.arn
  }

  # Application Auto Scaling owns the running count once the service exists (review m3);
  # var.api_desired_count sets the initial count and the autoscaling minimum. Changing the
  # count later goes through the autoscaling target's min/max, not this attribute.
  # task_definition is NOT ignored: after rollback.sh the next apply rolls the service
  # forward to the Terraform-managed revision (documented in rollback.sh).
  lifecycle {
    ignore_changes = [desired_count]
  }

  depends_on = [aws_lb_listener.https, aws_lb_listener.http_internal]
}

resource "aws_appautoscaling_target" "api" {
  count              = var.api_desired_count > 0 ? 1 : 0
  service_namespace  = "ecs"
  resource_id        = "service/${aws_ecs_cluster.this.name}/${aws_ecs_service.api.name}"
  scalable_dimension = "ecs:service:DesiredCount"
  min_capacity       = var.api_desired_count
  max_capacity       = var.api_max_count
}

resource "aws_appautoscaling_policy" "api_cpu" {
  count              = length(aws_appautoscaling_target.api)
  name               = "${var.name}-api-cpu"
  policy_type        = "TargetTrackingScaling"
  service_namespace  = aws_appautoscaling_target.api[0].service_namespace
  resource_id        = aws_appautoscaling_target.api[0].resource_id
  scalable_dimension = aws_appautoscaling_target.api[0].scalable_dimension
  target_tracking_scaling_policy_configuration {
    target_value       = 60
    scale_in_cooldown  = 300
    scale_out_cooldown = 60
    predefined_metric_specification {
      predefined_metric_type = "ECSServiceAverageCPUUtilization"
    }
  }
}

output "ecr_repository_url" {
  value = aws_ecr_repository.services.repository_url
}

output "cluster_name" {
  value = aws_ecs_cluster.this.name
}

output "api_service_name" {
  value = aws_ecs_service.api.name
}

output "api_task_family" {
  value = aws_ecs_task_definition.api.family
}

output "api_log_group_name" {
  value = aws_cloudwatch_log_group.api.name
}

output "alb_dns_name" {
  value = aws_lb.api.dns_name
}

output "alb_arn_suffix" {
  value = aws_lb.api.arn_suffix
}

output "target_group_arn_suffix" {
  value = aws_lb_target_group.api.arn_suffix
}
