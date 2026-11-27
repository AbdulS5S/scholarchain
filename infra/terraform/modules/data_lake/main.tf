# Data lake buckets. Zones follow scholarchain.storage.Zone (modules/storage Storage.scala):
#   raw       -> raw/                      (storage.rawBucket)
#   curated   -> curated/, graph/, semantic-context/, reports/
#                (storage.curatedBucket; S3ObjectStore writes every non-raw zone as a prefix of one
#                 bucket, so graph, RAG, and report data are prefixes here, not separate buckets)
#   artifacts -> jars/<git sha>/, emr/bootstrap/ (build artifacts, keyed by Git SHA)
#   logs      -> s3-access/, alb/, emr/     (Zone.Logs; SSE-S3 because S3 server access logging
#                                            and ALB access logs do not support SSE-KMS targets)
# Every bucket: public access blocked, BucketOwnerEnforced, TLS-only policy, encryption,
# lifecycle. Data buckets: versioned, SSE-KMS with bucket keys. force_destroy only in cleanup mode.

variable "name" {
  type = string
}

variable "account_id" {
  type = string
}

variable "data_key_arn" {
  type = string
}

variable "cleanup_mode" {
  type = bool
}

variable "log_retention" {
  type        = number
  description = "Days to keep objects in the logs bucket."
}

locals {
  buckets = {
    raw       = { kms = true, versioned = true, noncurrent_days = 30 }
    curated   = { kms = true, versioned = true, noncurrent_days = 30 }
    artifacts = { kms = true, versioned = true, noncurrent_days = 30 }
    logs      = { kms = false, versioned = false, noncurrent_days = 0 }
  }
  data_buckets = { for k, v in local.buckets : k => v if k != "logs" }
}

data "aws_elb_service_account" "main" {}

resource "aws_s3_bucket" "this" {
  for_each      = local.buckets
  bucket        = "${var.name}-${each.key}-${var.account_id}"
  force_destroy = var.cleanup_mode
}

resource "aws_s3_bucket_public_access_block" "this" {
  for_each                = aws_s3_bucket.this
  bucket                  = each.value.id
  block_public_acls       = true
  block_public_policy     = true
  ignore_public_acls      = true
  restrict_public_buckets = true
}

resource "aws_s3_bucket_ownership_controls" "this" {
  for_each = aws_s3_bucket.this
  bucket   = each.value.id
  rule {
    object_ownership = "BucketOwnerEnforced"
  }
}

resource "aws_s3_bucket_versioning" "this" {
  for_each = aws_s3_bucket.this
  bucket   = each.value.id
  versioning_configuration {
    status = local.buckets[each.key].versioned ? "Enabled" : "Disabled"
  }
}

resource "aws_s3_bucket_server_side_encryption_configuration" "this" {
  for_each = aws_s3_bucket.this
  bucket   = each.value.id
  rule {
    apply_server_side_encryption_by_default {
      sse_algorithm     = local.buckets[each.key].kms ? "aws:kms" : "AES256"
      kms_master_key_id = local.buckets[each.key].kms ? var.data_key_arn : null
    }
    bucket_key_enabled = local.buckets[each.key].kms
  }
}

resource "aws_s3_bucket_lifecycle_configuration" "data" {
  for_each = local.data_buckets
  bucket   = aws_s3_bucket.this[each.key].id
  rule {
    id     = "noncurrent-versions"
    status = "Enabled"
    filter {}
    noncurrent_version_expiration {
      noncurrent_days = each.value.noncurrent_days
    }
    abort_incomplete_multipart_upload {
      days_after_initiation = 7
    }
  }
}

resource "aws_s3_bucket_lifecycle_configuration" "logs" {
  bucket = aws_s3_bucket.this["logs"].id
  rule {
    id     = "expire-logs"
    status = "Enabled"
    filter {}
    expiration {
      days = var.log_retention
    }
    abort_incomplete_multipart_upload {
      days_after_initiation = 7
    }
  }
}

resource "aws_s3_bucket_logging" "data" {
  for_each      = local.data_buckets
  bucket        = aws_s3_bucket.this[each.key].id
  target_bucket = aws_s3_bucket.this["logs"].id
  target_prefix = "s3-access/${each.key}/"
}

locals {
  tls_only = { for k, b in aws_s3_bucket.this : k => {
    Sid       = "DenyInsecureTransport"
    Effect    = "Deny"
    Principal = "*"
    Action    = "s3:*"
    Resource  = [b.arn, "${b.arn}/*"]
    Condition = { Bool = { "aws:SecureTransport" = "false" } }
  } }
}

resource "aws_s3_bucket_policy" "data" {
  for_each = local.data_buckets
  bucket   = aws_s3_bucket.this[each.key].id
  policy = jsonencode({
    Version   = "2012-10-17"
    Statement = [local.tls_only[each.key]]
  })
  depends_on = [aws_s3_bucket_public_access_block.this]
}

resource "aws_s3_bucket_policy" "logs" {
  bucket = aws_s3_bucket.this["logs"].id
  policy = jsonencode({
    Version = "2012-10-17"
    Statement = [
      local.tls_only["logs"],
      {
        Sid       = "S3ServerAccessLogs"
        Effect    = "Allow"
        Principal = { Service = "logging.s3.amazonaws.com" }
        Action    = "s3:PutObject"
        Resource  = "${aws_s3_bucket.this["logs"].arn}/s3-access/*"
        Condition = { StringEquals = { "aws:SourceAccount" = var.account_id } }
      },
      {
        Sid       = "AlbAccessLogs"
        Effect    = "Allow"
        Principal = { AWS = data.aws_elb_service_account.main.arn }
        Action    = "s3:PutObject"
        Resource  = "${aws_s3_bucket.this["logs"].arn}/alb/AWSLogs/${var.account_id}/*"
      }
    ]
  })
  depends_on = [aws_s3_bucket_public_access_block.this]
}

output "bucket_names" {
  value = { for k, b in aws_s3_bucket.this : k => b.bucket }
}

output "bucket_arns" {
  value = { for k, b in aws_s3_bucket.this : k => b.arn }
}
