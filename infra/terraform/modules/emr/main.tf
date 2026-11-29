# EMR shared configuration. No long-running cluster is created here: the pipeline state
# machine (modules/workflow) creates a transient Hadoop + Spark cluster per bounded run and
# terminates it on every exit path. This module owns what the transient cluster references:
#   - security configuration: at-rest encryption of EMRFS (SSE-KMS) and local disks (KMS).
#     In-transit encryption needs a TLS certificate bundle and is not enabled (RISK, reported).
#   - bootstrap action scripts in the artifacts bucket. node-setup-v2 (current) also installs the
#     Apache Spark Scala 2.13 distribution the SparkGraph step runs with (spark213/, below);
#     node-info-v1 is kept unchanged so an earlier state machine definition still finds it.
# IAM roles (service role, EC2 instance profile) are in modules/iam.

variable "name" {
  type = string
}

variable "data_key_arn" {
  type = string
}

variable "artifacts_bucket" {
  type = string
}

variable "region" {
  type        = string
  description = "Region of the artifacts bucket and the S3A regional endpoint."
}

resource "aws_emr_security_configuration" "this" {
  name = "${var.name}-emr"
  configuration = jsonencode({
    EncryptionConfiguration = {
      EnableInTransitEncryption = false
      EnableAtRestEncryption    = true
      AtRestEncryptionConfiguration = {
        S3EncryptionConfiguration = {
          EncryptionMode = "SSE-KMS"
          AwsKmsKey      = var.data_key_arn
        }
        LocalDiskEncryptionConfiguration = {
          EncryptionKeyProviderType = "AwsKms"
          AwsKmsKey                 = var.data_key_arn
          EnableEbsEncryption       = true
        }
      }
    }
    InstanceMetadataServiceConfiguration = {
      MinimumInstanceMetadataServiceVersion = 2
      HttpPutResponseHopLimit               = 1
    }
  })
}

# Bootstrap v1: records the node role and the JVM version in the step logs; installs nothing.
# No longer referenced by the current state machine (node-setup-v2 below); kept so the object a
# previous definition points at is never overwritten or removed by this change.
resource "aws_s3_object" "bootstrap" {
  bucket       = var.artifacts_bucket
  key          = "emr/bootstrap/node-info-v1.sh"
  content_type = "text/x-shellscript"
  content      = <<-EOT
    #!/bin/bash
    set -euo pipefail
    echo "SCHOLARCHAIN_BOOTSTRAP start"
    java -version 2>&1 || true
    cat /mnt/var/lib/info/instance.json 2>/dev/null || true
    echo "SCHOLARCHAIN_BOOTSTRAP done"
  EOT
}

# ---------------------------------------------------------------- Spark Scala 2.13 (SparkGraph)
# The job jar is Scala 3 compiled against Spark _2.13; EMR's Spark is Scala 2.12, so the step
# runs Apache's Scala 2.13 distribution on EMR's YARN instead. Versions and SHA-512 pins live
# in spark213/artifacts.json (also read by infra/scripts/stage-spark213.sh, deploy.sh,
# run-pipeline.sh and verify-spark213-local.sh); spark213/ renders the bootstrap and the
# spark-submit properties. deploy.sh uploads the staged files to s3://<artifacts>/<s3_prefix>/;
# the bootstrap copies them from there (no internet egress) and fails on any checksum
# mismatch. The node role already reads <artifacts>/emr/* (modules/iam); no IAM change.
module "spark213" {
  source           = "./spark213"
  artifacts_bucket = var.artifacts_bucket
  region           = var.region
  data_key_arn     = var.data_key_arn
}

resource "aws_s3_object" "bootstrap_v2" {
  bucket       = var.artifacts_bucket
  key          = "emr/bootstrap/node-setup-v2.sh"
  content_type = "text/x-shellscript"
  content      = module.spark213.bootstrap_content

  lifecycle {
    precondition {
      condition     = module.spark213.valid
      error_message = "spark213/artifacts.json: install_dir must be an absolute safe path, s3_prefix must be under emr/ (the only artifacts prefix the EMR node role reads besides jars/), and every artifact needs a 128-hex sha512 and a plain file name."
    }
  }
}

output "security_configuration_name" {
  value = aws_emr_security_configuration.this.name
}

output "bootstrap_path" {
  value = "s3://${var.artifacts_bucket}/${aws_s3_object.bootstrap_v2.key}"
}

output "spark213_install_dir" {
  value = module.spark213.install_dir
}

output "spark213_properties_file" {
  value = module.spark213.properties_file
}

output "spark213_s3_prefix" {
  value = "s3://${var.artifacts_bucket}/${module.spark213.s3_prefix}/"
}
