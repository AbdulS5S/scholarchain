# Pure rendering module (no resources, no providers): the EMR node-setup bootstrap script and
# the SparkGraph spark-submit properties for the Apache Spark Scala 2.13 distribution.
# modules/emr uploads `bootstrap_content`; infra/scripts/verify-spark213-local.sh renders the
# same module with `terraform console` (local values) and runs the result in a container, so
# the script verified locally is byte-for-byte the template EMR runs.
# Versions, URLs and SHA-512 pins: artifacts.json (also read by infra/scripts/*.sh).

variable "artifacts_bucket" {
  type = string
}

variable "region" {
  type = string
}

variable "data_key_arn" {
  type        = string
  description = "KMS key for S3A SSE-KMS writes (the data key; a key name in local verification)."
}

variable "bootstrap_version" {
  type    = string
  default = "node-setup-v2"
}

locals {
  lock       = jsondecode(file("${path.module}/artifacts.json"))
  dist       = one([for a in local.lock.artifacts : a if a.role == "distribution"])
  jars       = [for a in local.lock.artifacts : a if a.role == "jar"]
  properties = "${local.lock.install_dir}/conf/scholarchain-spark-defaults.conf"

  spark_defaults = templatefile("${path.module}/spark-defaults.conf.tftpl", {
    spark_version  = local.lock.spark_version
    hadoop_version = local.lock.hadoop_version_in_distribution
    install_dir    = local.lock.install_dir
    region         = var.region
    data_key_arn   = var.data_key_arn
  })

  bootstrap = templatefile("${path.module}/bootstrap.sh.tftpl", {
    bootstrap_version = var.bootstrap_version
    artifacts_bucket  = var.artifacts_bucket
    region            = var.region
    s3_prefix         = local.lock.s3_prefix
    install_dir       = local.lock.install_dir
    spark_version     = local.lock.spark_version
    scala_library     = local.lock.scala_library_in_distribution
    hadoop_version    = local.lock.hadoop_version_in_distribution
    artifacts         = local.lock.artifacts
    distribution      = local.dist.file
    jars              = local.jars
    spark_defaults    = trimspace(local.spark_defaults)
  })

  valid = alltrue(concat(
    [
      can(regex("^/[A-Za-z0-9._/-]+$", local.lock.install_dir)),
      # emr/ is the only artifacts prefix besides jars/ that the EMR node role reads (modules/iam).
      can(regex("^emr/[A-Za-z0-9._/-]+$", local.lock.s3_prefix)),
      can(regex("^[a-z0-9-]+$", var.region)),
    ],
    [for a in local.lock.artifacts : can(regex("^[0-9a-f]{128}$", a.sha512)) && can(regex("^[A-Za-z0-9._-]+$", a.file))]
  ))
}

output "valid" {
  description = "artifacts.json passes the path, prefix and checksum shape checks."
  value       = local.valid
}

output "bootstrap_content" {
  value = local.bootstrap
}

output "spark_defaults" {
  value = local.spark_defaults
}

output "install_dir" {
  value = local.lock.install_dir
}

output "properties_file" {
  value = local.properties
}

output "s3_prefix" {
  value = local.lock.s3_prefix
}

output "spark_version" {
  value = local.lock.spark_version
}
