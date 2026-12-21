terraform {
  required_version = ">= 1.10"

  required_providers {
    aws = {
      source  = "hashicorp/aws"
      version = "~> 6.0"
    }
  }

  # Partial configuration: bucket, region and kms_key_id come from backend.hcl (see backend.hcl.example),
  # filled with the outputs of infra/terraform/bootstrap. Locking is S3's native lockfile (no DynamoDB).
  backend "s3" {
    key          = "aws/terraform.tfstate"
    encrypt      = true
    use_lockfile = true
  }
}

provider "aws" {
  region = var.region

  default_tags {
    tags = {
      project    = "hdra"
      managed-by = "terraform"
      root       = "aws"
    }
  }
}
