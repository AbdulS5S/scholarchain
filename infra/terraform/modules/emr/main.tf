# EMR shared configuration. No long-running cluster is created here: the pipeline state
# machine (modules/workflow) creates a transient Hadoop + Spark cluster per bounded run and
# terminates it on every exit path. This module owns what the transient cluster references:
#   - security configuration: at-rest encryption of EMRFS (SSE-KMS) and local disks (KMS).
#     In-transit encryption needs a TLS certificate bundle and is not enabled (RISK, reported).
#   - bootstrap action script in the artifacts bucket.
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

# Bootstrap: records the node role and the JVM version in the step logs; installs nothing
# from the internet, so the cluster needs no package egress.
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

output "security_configuration_name" {
  value = aws_emr_security_configuration.this.name
}

output "bootstrap_path" {
  value = "s3://${var.artifacts_bucket}/${aws_s3_object.bootstrap.key}"
}
