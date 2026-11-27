# Terraform core and provider pins.
#
# The AWS provider is constrained to "~> 6.74" (>= 6.74.0, < 7.0.0). 6.74.0 is the
# version resolved by `terraform init` on 2026-11-26 (Terraform v1.17.2) and recorded in
# .terraform.lock.hcl; `terraform validate` passed against it. The lock file fixes the
# exact version; the constraint only stops an older provider from being selected.
#
# S3 Vectors resources (aws_s3vectors_vector_bucket, aws_s3vectors_index,
# aws_s3vectors_vector_bucket_policy) are present in the 6.74.0 provider schema
# (`terraform providers schema -json`) and validate against it. The first release that
# shipped them is still not checked; it does not matter while the floor is 6.74.
#
# The S3 backend is configured partially; values come from
# infra/terraform/envs/<env>/backend.hcl (copied from backend.hcl.example).
# Native S3 lockfile locking (use_lockfile) needs Terraform >= 1.10.

terraform {
  required_version = ">= 1.10.0, < 2.0.0"

  required_providers {
    aws = {
      source  = "hashicorp/aws"
      version = "~> 6.74"
    }
  }

  backend "s3" {}
}

provider "aws" {
  region = var.region

  default_tags {
    tags = {
      project = "scholarchain"
      env     = var.env
      owner   = var.owner
    }
  }
}
