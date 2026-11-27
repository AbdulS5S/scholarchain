# S3 Vectors: one vector bucket and one index per scholarchain.storage.VectorIndex
# (modules/storage Storage.scala). The adapter (S3VectorsStore) never creates or deletes
# buckets or indexes; Terraform owns them.
#   data_type float32 (VectorData.fromFloat32), distance cosine (both registered embedders
#   produce L2-normalized vectors; EmbeddingModels.scala), dimension from var (1024 for
#   TitanTextV2). nonFilterableMetadataKeys = VectorMetadata.NonFilterable, which the storage
#   code states must be declared at index creation.
# Dimension, metric, and metadata configuration are immutable: changing any replaces the index
# (and drops its vectors). Index names carry a version suffix (-v1) so a new layout is a new index.
# Argument names follow the hashicorp/aws 6.x S3 Vectors resources (UNVERIFIED against the
# registry in this session; terraform validate will confirm).

variable "name" {
  type = string
}

variable "account_id" {
  type = string
}

variable "data_key_arn" {
  type = string
}

variable "dimension" {
  type = number
  validation {
    condition     = var.dimension >= 1 && var.dimension <= 4096
    error_message = "dimension must be 1..4096 (VectorMetadata.MaxDimension)."
  }
}

variable "cleanup_mode" {
  type = bool
}

variable "writer_principal_arns" {
  type        = list(string)
  description = "Only these principals may PutVectors or DeleteVectors."
}

locals {
  indexes = toset([
    "researcher-profile-v1",
    "collaboration-community-v1",
    "paper-abstract-v1",
    "collaboration-path-v1",
    "topic-institution-summary-v1",
  ])
  non_filterable = ["s3Ref", "textSha256", "sourceRefs", "vectorKey"]
}

resource "aws_s3vectors_vector_bucket" "this" {
  vector_bucket_name = "${var.name}-vectors-${var.account_id}"
  force_destroy      = var.cleanup_mode

  encryption_configuration {
    sse_type    = "aws:kms"
    kms_key_arn = var.data_key_arn
  }
}

resource "aws_s3vectors_index" "this" {
  for_each           = local.indexes
  index_name         = each.value
  vector_bucket_name = aws_s3vectors_vector_bucket.this.vector_bucket_name
  data_type          = "float32"
  dimension          = var.dimension
  distance_metric    = "cosine"

  metadata_configuration {
    non_filterable_metadata_keys = local.non_filterable
  }

  encryption_configuration {
    sse_type    = "aws:kms"
    kms_key_arn = var.data_key_arn
  }
}

resource "aws_s3vectors_vector_bucket_policy" "this" {
  vector_bucket_arn = aws_s3vectors_vector_bucket.this.vector_bucket_arn
  policy = jsonencode({
    Version = "2012-10-17"
    Statement = [{
      Sid       = "OnlyLoaderWritesVectors"
      Effect    = "Deny"
      Principal = "*"
      Action    = ["s3vectors:PutVectors", "s3vectors:DeleteVectors"]
      Resource  = "${aws_s3vectors_vector_bucket.this.vector_bucket_arn}/index/*"
      Condition = {
        ArnNotEquals = { "aws:PrincipalArn" = var.writer_principal_arns }
      }
    }]
  })
}

output "vector_bucket_name" {
  value = aws_s3vectors_vector_bucket.this.vector_bucket_name
}

output "vector_bucket_arn" {
  value = aws_s3vectors_vector_bucket.this.vector_bucket_arn
}

output "index_names" {
  value = sort(tolist(local.indexes))
}
