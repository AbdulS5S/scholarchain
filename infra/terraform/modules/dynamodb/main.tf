# DynamoDB tables from scholarchain.storage.Table (modules/storage Storage.scala).
# Physical name = "<prefix><tableName>" where prefix is "<name>-" (DynamoKeyValueStore.physicalName).
# Key schema: String PK (hash) + String SK (range) on every table. No secondary indexes: the
# storage access patterns are GetItem and Query on PK with begins_with(SK) only, and no scans.
# TTL attribute expiresAt (Number) on the two tables whose Table.ttlAttr is Some("expiresAt").
# Billing PAY_PER_REQUEST: traffic is bursty (batch loads, sparse queries) and there is no
# baseline to size provisioned capacity against; on-demand has no idle charge for throughput.

variable "name" {
  type = string
}

variable "data_key_arn" {
  type = string
}

variable "pitr" {
  type = bool
}

variable "deletion_protection" {
  type = bool
}

locals {
  prefix = "${var.name}-"
  tables = {
    "run-ledger"        = { ttl = null }
    "entity-link-cache" = { ttl = "expiresAt" }
    "query-session"     = { ttl = "expiresAt" }
    "evidence-bundle"   = { ttl = null }
    "artifact-registry" = { ttl = null }
  }
}

resource "aws_dynamodb_table" "this" {
  for_each                    = local.tables
  name                        = "${local.prefix}${each.key}"
  billing_mode                = "PAY_PER_REQUEST"
  hash_key                    = "PK"
  range_key                   = "SK"
  deletion_protection_enabled = var.deletion_protection

  attribute {
    name = "PK"
    type = "S"
  }

  attribute {
    name = "SK"
    type = "S"
  }

  dynamic "ttl" {
    for_each = each.value.ttl == null ? [] : [each.value.ttl]
    content {
      attribute_name = ttl.value
      enabled        = true
    }
  }

  point_in_time_recovery {
    enabled = var.pitr
  }

  server_side_encryption {
    enabled     = true
    kms_key_arn = var.data_key_arn
  }
}

output "table_prefix" {
  value = local.prefix
}

output "table_arns" {
  value = { for k, t in aws_dynamodb_table.this : k => t.arn }
}

output "table_names" {
  value = { for k, t in aws_dynamodb_table.this : k => t.name }
}
