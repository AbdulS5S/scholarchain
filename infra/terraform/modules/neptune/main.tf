# Neptune Serverless cluster for the citation and authorship graph.
# Used by modules/storage Neptune.scala: openCypher reads through the Neptune data API
# (NeptuneGraphReader, IAM-authenticated) and the bulk loader from S3 (NeptuneBulkLoader,
# Gremlin CSV under graph/neptune-csv/ in the curated bucket, read by the loader role here).
# Data subnets only (no internet route), IAM database authentication, KMS at rest, audit logs.

data "aws_caller_identity" "current" {}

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

variable "engine_version" {
  type = string
}

variable "parameter_family" {
  type = string
}

variable "min_ncu" {
  type = number
}

variable "max_ncu" {
  type = number
}

variable "instance_count" {
  type = number
}

variable "backup_retention_days" {
  type = number
}

variable "deletion_protection" {
  type = bool
}

variable "skip_final_snapshot" {
  type = bool
}

variable "curated_bucket_arn" {
  type = string
}

locals {
  cluster_id = "${var.name}-graph"
}

resource "aws_neptune_subnet_group" "this" {
  name       = "${var.name}-neptune"
  subnet_ids = var.subnet_ids
}

resource "aws_neptune_cluster_parameter_group" "this" {
  name   = "${var.name}-neptune"
  family = var.parameter_family

  parameter {
    name  = "neptune_enable_audit_log"
    value = "1"
  }

  # Upper bound; NeptuneGraphReader also sends a per-query timeout hint (GraphQueryLimits).
  parameter {
    name  = "neptune_query_timeout"
    value = "30000"
  }
}

# Bulk-loader role, attached to the cluster. Trust principal per Neptune loader docs.
resource "aws_iam_role" "s3_load" {
  name = "${var.name}-neptune-s3-load"
  assume_role_policy = jsonencode({
    Version = "2012-10-17"
    Statement = [{
      Effect    = "Allow"
      Principal = { Service = "rds.amazonaws.com" }
      Action    = "sts:AssumeRole"
      # Confused-deputy guard. UNVERIFIED that the Neptune loader sends aws:SourceAccount when
      # assuming this role; if the first bulk load fails with an assume-role error, check this.
      Condition = { StringEquals = { "aws:SourceAccount" = data.aws_caller_identity.current.account_id } }
    }]
  })
}

resource "aws_iam_role_policy" "s3_load" {
  name = "read-neptune-csv"
  role = aws_iam_role.s3_load.id
  policy = jsonencode({
    Version = "2012-10-17"
    Statement = [
      {
        Sid      = "ReadGraphCsv"
        Effect   = "Allow"
        Action   = ["s3:GetObject"]
        Resource = ["${var.curated_bucket_arn}/graph/neptune-csv/*"]
      },
      {
        Sid       = "ListGraphCsv"
        Effect    = "Allow"
        Action    = ["s3:ListBucket"]
        Resource  = [var.curated_bucket_arn]
        Condition = { StringLike = { "s3:prefix" = ["graph/neptune-csv/*"] } }
      },
      {
        Sid      = "DecryptCuratedObjects"
        Effect   = "Allow"
        Action   = ["kms:Decrypt"]
        Resource = [var.data_key_arn]
      }
    ]
  })
}

resource "aws_cloudwatch_log_group" "audit" {
  name              = "/aws/neptune/${local.cluster_id}/audit"
  retention_in_days = var.log_retention_days
  kms_key_id        = var.logs_key_arn
}

resource "aws_neptune_cluster" "this" {
  cluster_identifier                   = local.cluster_id
  engine                               = "neptune"
  engine_version                       = var.engine_version
  neptune_subnet_group_name            = aws_neptune_subnet_group.this.name
  neptune_cluster_parameter_group_name = aws_neptune_cluster_parameter_group.this.name
  vpc_security_group_ids               = [var.security_group_id]
  port                                 = 8182
  iam_database_authentication_enabled  = true
  storage_encrypted                    = true
  kms_key_arn                          = var.data_key_arn
  iam_roles                            = [aws_iam_role.s3_load.arn]
  backup_retention_period              = var.backup_retention_days
  preferred_backup_window              = "07:00-08:00"
  deletion_protection                  = var.deletion_protection
  skip_final_snapshot                  = var.skip_final_snapshot
  final_snapshot_identifier            = var.skip_final_snapshot ? null : "${local.cluster_id}-final"
  copy_tags_to_snapshot                = true
  enable_cloudwatch_logs_exports       = ["audit"]
  apply_immediately                    = false

  serverless_v2_scaling_configuration {
    min_capacity = var.min_ncu
    max_capacity = var.max_ncu
  }

  depends_on = [aws_cloudwatch_log_group.audit]
}

resource "aws_neptune_cluster_instance" "this" {
  count                        = var.instance_count
  identifier                   = "${local.cluster_id}-${count.index}"
  cluster_identifier           = aws_neptune_cluster.this.id
  engine                       = "neptune"
  instance_class               = "db.serverless"
  neptune_subnet_group_name    = aws_neptune_subnet_group.this.name
  publicly_accessible          = false
  auto_minor_version_upgrade   = true
  apply_immediately            = false
  preferred_maintenance_window = "sun:08:00-sun:09:00"
}

output "cluster_id" {
  value = aws_neptune_cluster.this.cluster_identifier
}

output "cluster_resource_id" {
  value = aws_neptune_cluster.this.cluster_resource_id
}

output "endpoint" {
  value = aws_neptune_cluster.this.endpoint
}

output "reader_endpoint" {
  value = aws_neptune_cluster.this.reader_endpoint
}

output "port" {
  value = aws_neptune_cluster.this.port
}

output "s3_load_role_arn" {
  value = aws_iam_role.s3_load.arn
}
