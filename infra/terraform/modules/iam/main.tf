# Least-privilege roles, one per component. Runtime and deployment permissions are separate:
#   task_execution  ECS agent: pull the services image, write task logs.
#   api_task        runtime reader (query path): read tables/graph/vectors/curated, write
#                   query sessions and evidence bundles only.
#   loader_task     loader: write curated/graph/semantic-context/reports, tables, vectors,
#                   start Neptune bulk loads.
#   emr_service     EMR service role (AWS managed AmazonEMRServicePolicy_v2, tag-conditioned).
#   emr_ec2         EMR node instance profile: raw read, curated write, artifacts read, logs write.
#   state_machine   Step Functions: create/terminate the transient EMR cluster and run steps.
#   deployer        Human deployment execution (optional): push images/jars, roll the api
#                   service, start pipeline runs. It cannot read data or apply Terraform.
# Terraform apply: no role in this module can apply Terraform. infra/scripts/deploy.sh and
# infra/scripts/cleanup.sh run `terraform apply` with whatever AWS credentials the process
# running them holds. Per docs/agents.md that process is the deploy-engineer agent, so the
# agent process holds those credentials for the run. A scoped Terraform-apply role is an
# OPEN HUMAN DECISION (Phase 12 review finding M3); none is defined here yet.
# No wildcard actions. Resource "*" appears only where the AWS action has no resource-level
# permission (listed in the report).

variable "name" {
  type = string
}

variable "env" {
  type = string
}

variable "account_id" {
  type = string
}

variable "region" {
  type = string
}

variable "partition" {
  type = string
}

variable "names" {
  type = map(string)
}

variable "data_key_arn" {
  type = string
}

variable "logs_key_arn" {
  type = string
}

variable "secret_arns" {
  type = map(string)
}

variable "table_arns" {
  type = map(string)
}

variable "bucket_arns" {
  type = map(string)
}

variable "vector_bucket_arn" {
  type = string
}

variable "neptune_cluster_resource_id" {
  type = string
}

variable "opensearch_domain_arn" {
  type = string
}

variable "bedrock_embedding_model_id" {
  type = string
}

variable "bedrock_generation_model_ids" {
  type = list(string)
}

variable "deployer_principal_arns" {
  type = list(string)
}

variable "enable_api_execute_command" {
  type        = bool
  description = "Grant the api task role the SSM messages actions ECS Exec needs (no other permission)."
  default     = false
}

locals {
  p   = var.partition
  acc = var.account_id
  reg = var.region

  ecr_repository_arn = "arn:${local.p}:ecr:${local.reg}:${local.acc}:repository/${var.names.ecr_repository}"
  log_group_arns = [
    "arn:${local.p}:logs:${local.reg}:${local.acc}:log-group:${var.names.api_log_group}:*",
    "arn:${local.p}:logs:${local.reg}:${local.acc}:log-group:${var.names.loader_log_group}:*",
  ]
  neptune_data_arn  = "arn:${local.p}:neptune-db:${local.reg}:${local.acc}:${var.neptune_cluster_resource_id}/*"
  vector_index_arns = "${var.vector_bucket_arn}/index/*"
  curated           = var.bucket_arns["curated"]
  raw               = var.bucket_arns["raw"]
  artifacts         = var.bucket_arns["artifacts"]
  logs              = var.bucket_arns["logs"]
  state_machine_arn = "arn:${local.p}:states:${local.reg}:${local.acc}:stateMachine:${var.names.state_machine}"
  executions_arn    = "arn:${local.p}:states:${local.reg}:${local.acc}:execution:${var.names.state_machine}:*"
  api_service_arn   = "arn:${local.p}:ecs:${local.reg}:${local.acc}:service/${var.names.ecs_cluster}/${var.names.api_service}"
  emr_clusters_arn  = "arn:${local.p}:elasticmapreduce:${local.reg}:${local.acc}:cluster/*"
  # Trust condition for the EMR service role only. A cluster/* SourceArn made EMR reject the
  # role at create time (VALIDATION_ERROR "service role is invalid"). Pattern per AWS docs
  # (https://docs.aws.amazon.com/emr/latest/ManagementGuide/emr-iam-role.html), narrowed
  # to this account and region.
  emr_service_source_arn = "arn:${local.p}:elasticmapreduce:${local.reg}:${local.acc}:*"
  bedrock_models = [for m in concat([var.bedrock_embedding_model_id], var.bedrock_generation_model_ids) :
  "arn:${local.p}:bedrock:${local.reg}::foundation-model/${m}"]
  embedding_model_arn = "arn:${local.p}:bedrock:${local.reg}::foundation-model/${var.bedrock_embedding_model_id}"

  tables = var.table_arns

  ecs_trust = jsonencode({
    Version = "2012-10-17"
    Statement = [{
      Effect    = "Allow"
      Principal = { Service = "ecs-tasks.amazonaws.com" }
      Action    = "sts:AssumeRole"
      Condition = {
        StringEquals = { "aws:SourceAccount" = local.acc }
        ArnLike      = { "aws:SourceArn" = "arn:${local.p}:ecs:${local.reg}:${local.acc}:*" }
      }
    }]
  })

  put_metric = {
    Sid       = "PublishOwnMetricsOnly"
    Effect    = "Allow"
    Action    = ["cloudwatch:PutMetricData"]
    Resource  = "*"
    Condition = { StringEquals = { "cloudwatch:namespace" = var.names.metrics_namespace } }
  }
}

# ---------------------------------------------------------------- ECS task execution

resource "aws_iam_role" "task_execution" {
  name               = "${var.name}-task-execution"
  assume_role_policy = local.ecs_trust
}

resource "aws_iam_role_policy" "task_execution" {
  name = "pull-image-write-logs"
  role = aws_iam_role.task_execution.id
  policy = jsonencode({
    Version = "2012-10-17"
    Statement = [
      {
        Sid      = "EcrAuthTokenHasNoResourceScope"
        Effect   = "Allow"
        Action   = ["ecr:GetAuthorizationToken"]
        Resource = "*"
      },
      {
        Sid      = "PullServicesImage"
        Effect   = "Allow"
        Action   = ["ecr:BatchCheckLayerAvailability", "ecr:GetDownloadUrlForLayer", "ecr:BatchGetImage"]
        Resource = [local.ecr_repository_arn]
      },
      {
        Sid      = "WriteTaskLogs"
        Effect   = "Allow"
        Action   = ["logs:CreateLogStream", "logs:PutLogEvents"]
        Resource = local.log_group_arns
      },
      {
        Sid      = "DecryptImageLayers"
        Effect   = "Allow"
        Action   = ["kms:Decrypt"]
        Resource = [var.data_key_arn]
      }
    ]
  })
}

# ---------------------------------------------------------------- runtime reader (api)

resource "aws_iam_role" "api_task" {
  name               = "${var.name}-api-task"
  assume_role_policy = local.ecs_trust
}

resource "aws_iam_role_policy" "api_task" {
  name = "runtime-reader"
  role = aws_iam_role.api_task.id
  policy = jsonencode({
    Version = "2012-10-17"
    Statement = concat([
      {
        Sid      = "ReadTables"
        Effect   = "Allow"
        Action   = ["dynamodb:GetItem", "dynamodb:Query"]
        Resource = values(local.tables)
      },
      {
        Sid      = "WriteSessionsEvidence"
        Effect   = "Allow"
        Action   = ["dynamodb:PutItem"]
        Resource = [local.tables["query-session"], local.tables["evidence-bundle"]]
      },
      {
        Sid      = "ReadGraph"
        Effect   = "Allow"
        Action   = ["neptune-db:ReadDataViaQuery", "neptune-db:GetQueryStatus"]
        Resource = [local.neptune_data_arn]
      },
      {
        Sid      = "QueryVectors"
        Effect   = "Allow"
        Action   = ["s3vectors:QueryVectors", "s3vectors:GetVectors"]
        Resource = [local.vector_index_arns]
      },
      {
        Sid    = "ReadEvidenceObjects"
        Effect = "Allow"
        Action = ["s3:GetObject"]
        Resource = [
          "${local.curated}/curated/*",
          "${local.curated}/graph/*",
          "${local.curated}/semantic-context/*",
          "${local.curated}/reports/*",
        ]
      },
      {
        Sid      = "DecryptData"
        Effect   = "Allow"
        Action   = ["kms:Decrypt", "kms:GenerateDataKey"]
        Resource = [var.data_key_arn]
      },
      {
        Sid      = "ReadRuntimeSecrets"
        Effect   = "Allow"
        Action   = ["secretsmanager:GetSecretValue"]
        Resource = values(var.secret_arns)
      },
      {
        Sid      = "InvokeApprovedModels"
        Effect   = "Allow"
        Action   = ["bedrock:InvokeModel"]
        Resource = local.bedrock_models
      },
      local.put_metric
      ], var.opensearch_domain_arn == "" ? [] : [{
        Sid      = "SearchHotTier"
        Effect   = "Allow"
        Action   = ["es:ESHttpGet", "es:ESHttpPost", "es:ESHttpHead"]
        Resource = ["${var.opensearch_domain_arn}/*"]
    }])
  })
}

# ECS Exec on the api service (only while enable_api_execute_command is true). These four
# ssmmessages actions are what the in-container exec agent needs to open the control and data
# channels. They support no resource-level permission, so Resource is "*". Who may start a
# session is decided by the operator's own ecs:ExecuteCommand and ssm:StartSession policy.
resource "aws_iam_role_policy" "api_task_ecs_exec" {
  count = var.enable_api_execute_command ? 1 : 0
  name  = "ecs-exec"
  role  = aws_iam_role.api_task.id
  policy = jsonencode({
    Version = "2012-10-17"
    Statement = [{
      Sid    = "EcsExecChannels"
      Effect = "Allow"
      Action = [
        "ssmmessages:CreateControlChannel",
        "ssmmessages:CreateDataChannel",
        "ssmmessages:OpenControlChannel",
        "ssmmessages:OpenDataChannel",
      ]
      Resource = "*"
    }]
  })
}

# ---------------------------------------------------------------- loader

resource "aws_iam_role" "loader_task" {
  name               = "${var.name}-loader-task"
  assume_role_policy = local.ecs_trust
}

resource "aws_iam_role_policy" "loader_task" {
  name = "loader"
  role = aws_iam_role.loader_task.id
  policy = jsonencode({
    Version = "2012-10-17"
    Statement = [
      {
        Sid    = "LoadTables"
        Effect = "Allow"
        Action = ["dynamodb:GetItem", "dynamodb:Query", "dynamodb:PutItem"]
        Resource = [
          local.tables["run-ledger"],
          local.tables["artifact-registry"],
          local.tables["entity-link-cache"],
          local.tables["evidence-bundle"],
        ]
      },
      {
        Sid    = "WriteCuratedZonesNoDelete"
        Effect = "Allow"
        Action = ["s3:GetObject", "s3:PutObject"]
        Resource = [
          "${local.curated}/curated/*",
          "${local.curated}/graph/*",
          "${local.curated}/semantic-context/*",
          "${local.curated}/reports/*",
        ]
      },
      {
        Sid       = "ListCuratedZones"
        Effect    = "Allow"
        Action    = ["s3:ListBucket"]
        Resource  = [local.curated]
        Condition = { StringLike = { "s3:prefix" = ["curated/*", "graph/*", "semantic-context/*", "reports/*"] } }
      },
      {
        Sid      = "NeptuneBulkLoad"
        Effect   = "Allow"
        Action   = ["neptune-db:StartLoaderJob", "neptune-db:GetLoaderJobStatus", "neptune-db:ReadDataViaQuery", "neptune-db:GetQueryStatus"]
        Resource = [local.neptune_data_arn]
      },
      {
        Sid      = "WriteVectors"
        Effect   = "Allow"
        Action   = ["s3vectors:PutVectors", "s3vectors:GetVectors", "s3vectors:QueryVectors"]
        Resource = [local.vector_index_arns]
      },
      {
        Sid      = "EncryptData"
        Effect   = "Allow"
        Action   = ["kms:Decrypt", "kms:GenerateDataKey"]
        Resource = [var.data_key_arn]
      },
      {
        Sid      = "InvokeEmbeddingModel"
        Effect   = "Allow"
        Action   = ["bedrock:InvokeModel"]
        Resource = [local.embedding_model_arn]
      },
      local.put_metric
    ]
  })
}

# ---------------------------------------------------------------- EMR

resource "aws_iam_role" "emr_service" {
  name = "${var.name}-emr-service"
  assume_role_policy = jsonencode({
    Version = "2012-10-17"
    Statement = [{
      Effect    = "Allow"
      Principal = { Service = "elasticmapreduce.amazonaws.com" }
      Action    = "sts:AssumeRole"
      Condition = {
        StringEquals = { "aws:SourceAccount" = local.acc }
        ArnLike      = { "aws:SourceArn" = local.emr_service_source_arn }
      }
    }]
  })
}

# AWS managed; EC2 permissions are conditioned on the for-use-with-amazon-emr-managed-policies tag.
resource "aws_iam_role_policy_attachment" "emr_service" {
  role       = aws_iam_role.emr_service.name
  policy_arn = "arn:${local.p}:iam::aws:policy/service-role/AmazonEMRServicePolicy_v2"
}

resource "aws_iam_role_policy" "emr_service" {
  name = "pass-node-role-and-ebs-key"
  role = aws_iam_role.emr_service.id
  policy = jsonencode({
    Version = "2012-10-17"
    Statement = [
      {
        Sid       = "PassNodeRole"
        Effect    = "Allow"
        Action    = ["iam:PassRole"]
        Resource  = [aws_iam_role.emr_ec2.arn]
        Condition = { StringEquals = { "iam:PassedToService" = "ec2.amazonaws.com" } }
      },
      {
        # kms:GrantIsForAWSResource is only present on grant requests, so it may
        # condition CreateGrant alone; on the other actions it denies every call.
        Sid       = "EbsKeyGrants"
        Effect    = "Allow"
        Action    = ["kms:CreateGrant"]
        Resource  = [var.data_key_arn]
        Condition = { Bool = { "kms:GrantIsForAWSResource" = "true" } }
      },
      {
        # EBS encryption of EMR node volumes; EMR calls DescribeKey directly.
        Sid      = "EbsKeyUse"
        Effect   = "Allow"
        Action   = ["kms:DescribeKey", "kms:GenerateDataKeyWithoutPlaintext", "kms:Decrypt", "kms:ReEncryptFrom", "kms:ReEncryptTo"]
        Resource = [var.data_key_arn]
      }
    ]
  })
}

resource "aws_iam_role" "emr_ec2" {
  name = "${var.name}-emr-ec2"
  assume_role_policy = jsonencode({
    Version = "2012-10-17"
    Statement = [{
      Effect    = "Allow"
      Principal = { Service = "ec2.amazonaws.com" }
      Action    = "sts:AssumeRole"
    }]
  })
}

resource "aws_iam_instance_profile" "emr_ec2" {
  name = "${var.name}-emr-ec2"
  role = aws_iam_role.emr_ec2.name
}

resource "aws_iam_role_policy" "emr_ec2" {
  name = "pipeline-data"
  role = aws_iam_role.emr_ec2.id
  policy = jsonencode({
    Version = "2012-10-17"
    Statement = [
      {
        Sid      = "ReadRaw"
        Effect   = "Allow"
        Action   = ["s3:GetObject"]
        Resource = ["${local.raw}/raw/*"]
      },
      {
        Sid       = "ListRaw"
        Effect    = "Allow"
        Action    = ["s3:ListBucket"]
        Resource  = [local.raw]
        Condition = { StringLike = { "s3:prefix" = ["raw/*", "raw"] } }
      },
      {
        # DeleteObject is needed by Hadoop/Spark output committers for their _temporary
        # paths; it is limited to the pipeline output prefixes (RISK, reported).
        Sid    = "WritePipelineOutputs"
        Effect = "Allow"
        Action = ["s3:GetObject", "s3:PutObject", "s3:DeleteObject", "s3:AbortMultipartUpload"]
        Resource = [
          "${local.curated}/curated/*",
          "${local.curated}/graph/*",
          "${local.curated}/semantic-context/*",
          "${local.curated}/reports/*",
        ]
      },
      {
        Sid       = "ListPipelineOutputs"
        Effect    = "Allow"
        Action    = ["s3:ListBucket"]
        Resource  = [local.curated]
        Condition = { StringLike = { "s3:prefix" = ["curated/*", "graph/*", "semantic-context/*", "reports/*", "curated", "graph", "semantic-context", "reports"] } }
      },
      {
        Sid      = "ReadJarsAndBootstrap"
        Effect   = "Allow"
        Action   = ["s3:GetObject"]
        Resource = ["${local.artifacts}/jars/*", "${local.artifacts}/emr/*"]
      },
      {
        Sid      = "WriteEmrLogs"
        Effect   = "Allow"
        Action   = ["s3:PutObject"]
        Resource = ["${local.logs}/emr/*"]
      },
      {
        Sid      = "UseDataKey"
        Effect   = "Allow"
        Action   = ["kms:Decrypt", "kms:Encrypt", "kms:GenerateDataKey", "kms:DescribeKey"]
        Resource = [var.data_key_arn]
      }
    ]
  })
}

# ---------------------------------------------------------------- Step Functions (pipeline)

resource "aws_iam_role" "state_machine" {
  name = "${var.name}-pipeline-sfn"
  assume_role_policy = jsonencode({
    Version = "2012-10-17"
    Statement = [{
      Effect    = "Allow"
      Principal = { Service = "states.amazonaws.com" }
      Action    = "sts:AssumeRole"
      Condition = {
        StringEquals = { "aws:SourceAccount" = local.acc }
        ArnLike      = { "aws:SourceArn" = local.state_machine_arn }
      }
    }]
  })
}

resource "aws_iam_role_policy" "state_machine" {
  name = "run-transient-emr"
  role = aws_iam_role.state_machine.id
  policy = jsonencode({
    Version = "2012-10-17"
    Statement = [
      {
        # RunJobFlow has no resource-level scope; the request must carry this env's tags.
        Sid       = "CreateTaggedCluster"
        Effect    = "Allow"
        Action    = ["elasticmapreduce:RunJobFlow"]
        Resource  = "*"
        Condition = { StringEquals = { "aws:RequestTag/project" = "scholarchain", "aws:RequestTag/env" = var.env } }
      },
      {
        # Put*Policy: CreateCluster passes AutoTerminationPolicy and ManagedScalingPolicy, which
        # EMR authorizes as separate actions on the new cluster (review M4; UNVERIFIED until the
        # first bounded run). Same tag-conditioned cluster/* scope as the other cluster actions.
        Sid       = "OperateOwnClusters"
        Effect    = "Allow"
        Action    = ["elasticmapreduce:DescribeCluster", "elasticmapreduce:TerminateJobFlows", "elasticmapreduce:AddJobFlowSteps", "elasticmapreduce:DescribeStep", "elasticmapreduce:CancelSteps", "elasticmapreduce:AddTags", "elasticmapreduce:PutAutoTerminationPolicy", "elasticmapreduce:PutManagedScalingPolicy"]
        Resource  = [local.emr_clusters_arn]
        Condition = { StringEquals = { "aws:ResourceTag/env" = var.env } }
      },
      {
        Sid      = "PassEmrRoles"
        Effect   = "Allow"
        Action   = ["iam:PassRole"]
        Resource = [aws_iam_role.emr_service.arn, aws_iam_role.emr_ec2.arn]
      },
      {
        Sid    = "SyncIntegrationRules"
        Effect = "Allow"
        Action = ["events:PutTargets", "events:PutRule", "events:DescribeRule"]
        Resource = [
          "arn:${local.p}:events:${local.reg}:${local.acc}:rule/StepFunctionsGetEventForEMRRunJobFlowRule",
          "arn:${local.p}:events:${local.reg}:${local.acc}:rule/StepFunctionsGetEventForEMRTerminateJobFlowsRule",
          "arn:${local.p}:events:${local.reg}:${local.acc}:rule/StepFunctionsGetEventForEMRAddJobFlowStepsRule",
        ]
      },
      {
        # Step Functions log delivery APIs have no resource-level scope.
        Sid      = "LogDelivery"
        Effect   = "Allow"
        Action   = ["logs:CreateLogDelivery", "logs:GetLogDelivery", "logs:UpdateLogDelivery", "logs:DeleteLogDelivery", "logs:ListLogDeliveries", "logs:PutResourcePolicy", "logs:DescribeResourcePolicies", "logs:DescribeLogGroups"]
        Resource = "*"
      }
    ]
  })
}

# ---------------------------------------------------------------- deployer (optional)

resource "aws_iam_role" "deployer" {
  count = length(var.deployer_principal_arns) > 0 ? 1 : 0
  name  = "${var.name}-deployer"
  assume_role_policy = jsonencode({
    Version = "2012-10-17"
    Statement = [{
      Effect    = "Allow"
      Principal = { AWS = var.deployer_principal_arns }
      Action    = "sts:AssumeRole"
    }]
  })
  max_session_duration = 3600
}

resource "aws_iam_role_policy" "deployer" {
  count = length(aws_iam_role.deployer)
  name  = "release"
  role  = aws_iam_role.deployer[0].id
  policy = jsonencode({
    Version = "2012-10-17"
    Statement = [
      {
        Sid      = "EcrAuthTokenHasNoResourceScope"
        Effect   = "Allow"
        Action   = ["ecr:GetAuthorizationToken"]
        Resource = "*"
      },
      {
        Sid      = "PushServicesImage"
        Effect   = "Allow"
        Action   = ["ecr:BatchCheckLayerAvailability", "ecr:InitiateLayerUpload", "ecr:UploadLayerPart", "ecr:CompleteLayerUpload", "ecr:PutImage", "ecr:BatchGetImage", "ecr:DescribeImages", "ecr:DescribeImageScanFindings"]
        Resource = [local.ecr_repository_arn]
      },
      {
        Sid      = "PublishJars"
        Effect   = "Allow"
        Action   = ["s3:PutObject", "s3:GetObject"]
        Resource = ["${local.artifacts}/jars/*"]
      },
      {
        Sid      = "EncryptJars"
        Effect   = "Allow"
        Action   = ["kms:GenerateDataKey", "kms:Decrypt"]
        Resource = [var.data_key_arn]
      },
      {
        Sid      = "RollApiService"
        Effect   = "Allow"
        Action   = ["ecs:UpdateService", "ecs:DescribeServices"]
        Resource = [local.api_service_arn]
      },
      {
        Sid      = "DescribeTaskDefinitionsHasNoResourceScope"
        Effect   = "Allow"
        Action   = ["ecs:DescribeTaskDefinition", "ecs:ListTaskDefinitions"]
        Resource = "*"
      },
      {
        Sid      = "StartPipeline"
        Effect   = "Allow"
        Action   = ["states:StartExecution"]
        Resource = [local.state_machine_arn]
      },
      {
        Sid      = "WatchPipeline"
        Effect   = "Allow"
        Action   = ["states:DescribeExecution", "states:GetExecutionHistory", "states:StopExecution"]
        Resource = [local.executions_arn]
      }
    ]
  })
}

output "task_execution_role_arn" {
  value = aws_iam_role.task_execution.arn
}

output "api_task_role_arn" {
  value = aws_iam_role.api_task.arn
}

output "loader_task_role_arn" {
  value = aws_iam_role.loader_task.arn
}

output "emr_service_role_name" {
  value = aws_iam_role.emr_service.name
}

output "emr_instance_profile_name" {
  value = aws_iam_instance_profile.emr_ec2.name
}

output "state_machine_role_arn" {
  value = aws_iam_role.state_machine.arn
}

output "deployer_role_arn" {
  value = length(aws_iam_role.deployer) > 0 ? aws_iam_role.deployer[0].arn : ""
}
