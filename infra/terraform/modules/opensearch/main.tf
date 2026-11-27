# Optional OpenSearch hot/hybrid tier. DISABLED by default (count = 0).
# Why: modules/storage and modules/rag contain no OpenSearch adapter and no evaluated hybrid
# retrieval tier (only the core config key endpoints.openSearch exists). The prompt allows
# OpenSearch only for an implemented and evaluated tier. When enabled: VPC-only in data
# subnets, KMS at rest, node-to-node TLS, HTTPS-only TLS 1.2+, fine-grained access via IAM
# roles in the domain policy, slow and error logs to KMS-encrypted log groups.
# Enabling it is an always-on cost change and must be escalated with a cost note.

variable "enabled" {
  type = bool
}

variable "name" {
  type = string
}

variable "subnet_ids" {
  type = list(string)
}

variable "security_group_id" {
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

variable "instance_type" {
  type = string
}

variable "instance_count" {
  type = number
  validation {
    condition     = var.instance_count >= 1 && var.instance_count <= 3
    error_message = "instance_count must be 1..3."
  }
}

variable "reader_role_arns" {
  type = list(string)
}

locals {
  n      = var.enabled ? 1 : 0
  domain = "${substr(var.name, 0, 20)}-search"
  logs   = var.enabled ? toset(["INDEX_SLOW_LOGS", "SEARCH_SLOW_LOGS", "ES_APPLICATION_LOGS"]) : toset([])
}

data "aws_caller_identity" "current" {}
data "aws_region" "current" {}

data "aws_partition" "current" {}

resource "aws_cloudwatch_log_group" "this" {
  for_each          = local.logs
  name              = "/aws/opensearch/${local.domain}/${lower(each.value)}"
  retention_in_days = var.log_retention_days
  kms_key_id        = var.logs_key_arn
}

resource "aws_cloudwatch_log_resource_policy" "this" {
  count       = local.n
  policy_name = "${local.domain}-logs"
  policy_document = jsonencode({
    Version = "2012-10-17"
    Statement = [{
      Effect    = "Allow"
      Principal = { Service = "es.amazonaws.com" }
      Action    = ["logs:PutLogEvents", "logs:CreateLogStream"]
      Resource  = [for g in aws_cloudwatch_log_group.this : "${g.arn}:*"]
      Condition = { StringEquals = { "aws:SourceAccount" = data.aws_caller_identity.current.account_id } }
    }]
  })
}

resource "aws_opensearch_domain" "this" {
  count          = local.n
  domain_name    = local.domain
  engine_version = "OpenSearch_2.17"

  cluster_config {
    instance_type          = var.instance_type
    instance_count         = var.instance_count
    zone_awareness_enabled = var.instance_count > 1
  }

  ebs_options {
    ebs_enabled = true
    volume_type = "gp3"
    volume_size = 20
  }

  vpc_options {
    subnet_ids         = slice(var.subnet_ids, 0, var.instance_count > 1 ? 2 : 1)
    security_group_ids = [var.security_group_id]
  }

  encrypt_at_rest {
    enabled    = true
    kms_key_id = var.data_key_arn
  }

  node_to_node_encryption {
    enabled = true
  }

  domain_endpoint_options {
    enforce_https       = true
    tls_security_policy = "Policy-Min-TLS-1-2-2019-07"
  }

  access_policies = jsonencode({
    Version = "2012-10-17"
    Statement = [{
      Effect    = "Allow"
      Principal = { AWS = var.reader_role_arns }
      Action    = ["es:ESHttpGet", "es:ESHttpPost", "es:ESHttpHead"]
      Resource  = "arn:${data.aws_partition.current.partition}:es:${data.aws_region.current.region}:${data.aws_caller_identity.current.account_id}:domain/${local.domain}/*"
    }]
  })

  dynamic "log_publishing_options" {
    for_each = aws_cloudwatch_log_group.this
    content {
      log_type                 = log_publishing_options.key
      cloudwatch_log_group_arn = log_publishing_options.value.arn
    }
  }

  depends_on = [aws_cloudwatch_log_resource_policy.this]
}

output "endpoint" {
  value = var.enabled ? aws_opensearch_domain.this[0].endpoint : ""
}

output "domain_arn" {
  value = var.enabled ? aws_opensearch_domain.this[0].arn : ""
}
