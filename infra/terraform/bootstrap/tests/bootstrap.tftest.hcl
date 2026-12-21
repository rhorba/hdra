# Offline tests of the state bucket (mock provider, no AWS account).

mock_provider "aws" {
  override_during = plan

  mock_data "aws_caller_identity" {
    defaults = { account_id = "111122223333" }
  }
  mock_resource "aws_kms_key" {
    defaults = { arn = "arn:aws:kms:eu-west-3:111122223333:key/state" }
  }
}

variables {
  bucket_suffix = "test"
}

run "state_bucket_is_private_versioned_and_kms_encrypted" {
  command = plan

  assert {
    condition     = aws_s3_bucket.state.bucket == "hdra-tfstate-test"
    error_message = "bucket name must be hdra-tfstate-<suffix>"
  }

  assert {
    condition = (aws_s3_bucket_public_access_block.state.block_public_acls && aws_s3_bucket_public_access_block.state.block_public_policy
    && aws_s3_bucket_public_access_block.state.ignore_public_acls && aws_s3_bucket_public_access_block.state.restrict_public_buckets)
    error_message = "the state bucket must block every kind of public access"
  }

  assert {
    condition     = one(aws_s3_bucket_versioning.state.versioning_configuration).status == "Enabled"
    error_message = "versioning lets a corrupted state be rolled back"
  }

  assert {
    condition     = one(one(aws_s3_bucket_server_side_encryption_configuration.state.rule).apply_server_side_encryption_by_default).kms_master_key_id == aws_kms_key.state.arn
    error_message = "state (which holds resource attributes) must be encrypted with the state key"
  }

  assert {
    condition     = aws_kms_key.state.enable_key_rotation
    error_message = "KMS key rotation must be on"
  }

  assert {
    condition = anytrue([for s in jsondecode(aws_s3_bucket_policy.state.policy).Statement :
    s.Effect == "Deny" && s.Condition.Bool["aws:SecureTransport"] == "false"])
    error_message = "the bucket policy must deny non-TLS requests"
  }

  assert {
    condition     = one(one(aws_s3_bucket_lifecycle_configuration.state.rule).noncurrent_version_expiration).noncurrent_days == 90
    error_message = "old state versions expire after 90 days by default"
  }

  assert {
    condition     = output.state_bucket == "hdra-tfstate-test" && output.state_kms_key_arn == aws_kms_key.state.arn
    error_message = "outputs feed backend.hcl of the aws root"
  }
}

run "invalid_bucket_suffix_is_rejected" {
  command = plan

  variables {
    bucket_suffix = "-bad"
  }

  expect_failures = [var.bucket_suffix]
}
