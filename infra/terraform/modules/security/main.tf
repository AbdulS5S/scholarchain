# Encryption and secret containers.
#
# Two customer-managed KMS keys per environment:
#   data: S3 data buckets, DynamoDB, Neptune, S3 Vectors, ECR, Secrets Manager, EMR at-rest.
#   logs: CloudWatch Logs, SNS, SQS (service principals need key-policy grants).
# Key administration is delegated to the account (IAM policies decide who may use the key).
#
# Secrets Manager secrets are created EMPTY (no aws_secretsmanager_secret_version):
# the human sets the values in the console or CLI. Terraform source and plans never
# contain a secret value. Names follow the core contract ^scholarchain/...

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

variable "cleanup_mode" {
  type = bool
}

locals {
  root = "arn:${var.partition}:iam::${var.account_id}:root"
}

resource "aws_kms_key" "data" {
  description             = "${var.name} data at rest"
  enable_key_rotation     = true
  deletion_window_in_days = var.cleanup_mode ? 7 : 30
  policy = jsonencode({
    Version = "2012-10-17"
    Statement = [
      {
        Sid       = "AccountAdministration"
        Effect    = "Allow"
        Principal = { AWS = local.root }
        Action    = "kms:*"
        Resource  = "*"
      },
      {
        # S3 Vectors background indexing decrypts vectors written with SSE-KMS
        # (principal name from S3 Vectors encryption docs; UNVERIFIED this session).
        Sid       = "S3VectorsIndexing"
        Effect    = "Allow"
        Principal = { Service = "indexing.s3vectors.amazonaws.com" }
        Action    = ["kms:Decrypt"]
        Resource  = "*"
        Condition = {
          StringEquals = { "aws:SourceAccount" = var.account_id }
          ArnLike      = { "aws:SourceArn" = "arn:${var.partition}:s3vectors:${var.region}:${var.account_id}:bucket/${var.name}-*" }
        }
      }
    ]
  })
}

resource "aws_kms_alias" "data" {
  name          = "alias/${var.name}-data"
  target_key_id = aws_kms_key.data.key_id
}

resource "aws_kms_key" "logs" {
  description             = "${var.name} logs, alarms, and queues"
  enable_key_rotation     = true
  deletion_window_in_days = var.cleanup_mode ? 7 : 30
  policy = jsonencode({
    Version = "2012-10-17"
    Statement = [
      {
        Sid       = "AccountAdministration"
        Effect    = "Allow"
        Principal = { AWS = local.root }
        Action    = "kms:*"
        Resource  = "*"
      },
      {
        Sid       = "CloudWatchLogs"
        Effect    = "Allow"
        Principal = { Service = "logs.${var.region}.amazonaws.com" }
        Action    = ["kms:Encrypt", "kms:Decrypt", "kms:ReEncrypt*", "kms:GenerateDataKey*", "kms:DescribeKey"]
        Resource  = "*"
        Condition = {
          ArnLike = { "kms:EncryptionContext:aws:logs:arn" = "arn:${var.partition}:logs:${var.region}:${var.account_id}:log-group:*" }
        }
      },
      {
        Sid       = "EventBridgeToSqs"
        Effect    = "Allow"
        Principal = { Service = "events.amazonaws.com" }
        Action    = ["kms:Decrypt", "kms:GenerateDataKey"]
        Resource  = "*"
        Condition = { StringEquals = { "aws:SourceAccount" = var.account_id } }
      },
      {
        Sid       = "CloudWatchAlarmsToSns"
        Effect    = "Allow"
        Principal = { Service = "cloudwatch.amazonaws.com" }
        Action    = ["kms:Decrypt", "kms:GenerateDataKey*"]
        Resource  = "*"
        Condition = { StringEquals = { "aws:SourceAccount" = var.account_id } }
      }
    ]
  })
}

resource "aws_kms_alias" "logs" {
  name          = "alias/${var.name}-logs"
  target_key_id = aws_kms_key.logs.key_id
}

locals {
  secrets = {
    llm_api_key = {
      name        = "scholarchain/${var.env}/llm-api-key"
      description = "LLM provider API key (core secrets.llmApiKeySecretName). Value set by the human."
    }
    api_keys = {
      name        = "scholarchain/${var.env}/api-keys.v1"
      description = "Service API keys, api-keys.v1 format (services.auth.apiKeysSecretName). Value set by the human."
    }
  }
}

resource "aws_secretsmanager_secret" "this" {
  for_each                = local.secrets
  name                    = each.value.name
  description             = each.value.description
  kms_key_id              = aws_kms_key.data.arn
  recovery_window_in_days = var.cleanup_mode ? 0 : 30
}

output "data_key_arn" {
  value = aws_kms_key.data.arn
}

output "logs_key_arn" {
  value = aws_kms_key.logs.arn
}

output "secret_arns" {
  value = { for k, s in aws_secretsmanager_secret.this : k => s.arn }
}

output "secret_names" {
  value = { for k, s in aws_secretsmanager_secret.this : k => s.name }
}
