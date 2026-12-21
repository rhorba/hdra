# Offline tests (no AWS account): mock provider, `terraform test` in CI and locally.
# They assert the security properties of story 6.2 rather than trusting the code reads right.

mock_provider "aws" {
  override_during = plan

  mock_resource "aws_cloudfront_distribution" {
    defaults = {
      arn         = "arn:aws:cloudfront::111122223333:distribution/EMEDIA"
      domain_name = "d111111abcdef8.cloudfront.net"
    }
  }
  mock_resource "aws_cloudfront_public_key" {
    defaults = { id = "K2JCJMDEHXQW5F" }
  }
  mock_resource "aws_cloudfront_key_group" {
    defaults = { id = "kg-media" }
  }
  mock_resource "aws_s3_bucket" {
    defaults = { bucket_regional_domain_name = "hdra-media-test.s3.eu-west-3.amazonaws.com" }
  }
}

variables {
  bucket_suffix      = "test"
  web_origins        = ["https://hdra.example"]
  cdn_public_key_pem = <<-PEM
    -----BEGIN PUBLIC KEY-----
    MIIBIjANBgkqhkiG9w0BAQEFAAOCAQ8AMIIBCgKCAQEAtest
    -----END PUBLIC KEY-----
  PEM
}

run "buckets_are_private_and_encrypted" {
  command = plan

  assert {
    condition     = aws_s3_bucket.media.bucket == "hdra-media-test" && aws_s3_bucket.backups.bucket == "hdra-backups-test"
    error_message = "bucket names must follow hdra-media-<suffix> and hdra-backups-<suffix>"
  }

  assert {
    condition = alltrue([for b in [aws_s3_bucket_public_access_block.media, aws_s3_bucket_public_access_block.backups] :
    b.block_public_acls && b.block_public_policy && b.ignore_public_acls && b.restrict_public_buckets])
    error_message = "both buckets must block every kind of public access"
  }

  assert {
    condition = alltrue([for o in [aws_s3_bucket_ownership_controls.media, aws_s3_bucket_ownership_controls.backups] :
    one(o.rule).object_ownership == "BucketOwnerEnforced"])
    error_message = "ACLs must be disabled (BucketOwnerEnforced)"
  }

  assert {
    condition = alltrue([for e in [aws_s3_bucket_server_side_encryption_configuration.media, aws_s3_bucket_server_side_encryption_configuration.backups] :
    one(one(e.rule).apply_server_side_encryption_by_default).sse_algorithm == "AES256"])
    error_message = "both buckets must encrypt at rest"
  }

  assert {
    condition = alltrue([for p in [aws_s3_bucket_policy.media.policy, aws_s3_bucket_policy.backups.policy] :
      anytrue([for s in jsondecode(p).Statement :
    s.Effect == "Deny" && s.Principal == "*" && try(s.Condition.Bool["aws:SecureTransport"], "") == "false"])])
    error_message = "both bucket policies must deny non-TLS requests"
  }
}

run "media_has_no_expiry_rule" {
  command = plan

  # The API decides what is deleted (story 4.4, orphan sweep 5.3); S3 only cleans stray multipart uploads
  assert {
    condition     = alltrue([for r in aws_s3_bucket_lifecycle_configuration.media.rule : length(r.expiration) == 0])
    error_message = "media has no expiry rule"
  }
}

run "media_is_read_only_through_signed_cloudfront" {
  command = plan

  assert {
    condition = anytrue([for s in jsondecode(aws_s3_bucket_policy.media.policy).Statement :
      s.Effect == "Allow" && s.Principal == { Service = "cloudfront.amazonaws.com" } && s.Action == "s3:GetObject"
      && s.Resource == "arn:aws:s3:::hdra-media-test/media/*"
    && try(s.Condition.StringEquals["AWS:SourceArn"], "") == "arn:aws:cloudfront::111122223333:distribution/EMEDIA"])
    error_message = "only this distribution may read the bucket, and only media/*"
  }

  assert {
    condition = length([for s in jsondecode(aws_s3_bucket_policy.media.policy).Statement : s
    if s.Effect == "Allow" && s.Principal != { Service = "cloudfront.amazonaws.com" }]) == 0
    error_message = "the bucket policy must grant nothing to anyone but CloudFront"
  }

  assert {
    condition     = tolist(one(aws_cloudfront_distribution.media.default_cache_behavior).trusted_key_groups) == tolist([aws_cloudfront_key_group.media.id])
    error_message = "every request must be signed by a key in the media key group"
  }

  assert {
    condition     = one(aws_cloudfront_distribution.media.default_cache_behavior).viewer_protocol_policy == "https-only"
    error_message = "signed URLs are bearer credentials: never over plain HTTP"
  }

  assert {
    condition     = toset(one(aws_cloudfront_distribution.media.default_cache_behavior).allowed_methods) == toset(["GET", "HEAD"])
    error_message = "the CDN is read-only"
  }

  assert {
    condition     = one(one(aws_cloudfront_response_headers_policy.media.security_headers_config).content_type_options).override
    error_message = "nosniff keeps an uploaded file from being run as script or HTML"
  }

  assert {
    condition     = aws_cloudfront_origin_access_control.media.signing_behavior == "always"
    error_message = "CloudFront must sign every origin request (OAC)"
  }
}

run "uploads_come_only_from_the_spa" {
  command = plan

  assert {
    condition = (one(aws_s3_bucket_cors_configuration.media.cors_rule).allowed_methods == toset(["PUT"])
    && one(aws_s3_bucket_cors_configuration.media.cors_rule).allowed_origins == toset(["https://hdra.example"]))
    error_message = "CORS allows only PUT, only from the SPA's origins"
  }
}

run "app_user_reaches_media_only" {
  command = plan

  assert {
    condition = alltrue([for s in jsondecode(aws_iam_group_policy.app.policy).Statement :
      s.Effect == "Allow" && !contains(flatten([s.Action]), "s3:*")
    && alltrue([for r in flatten([s.Resource]) : r == "arn:aws:s3:::hdra-media-test" || r == "arn:aws:s3:::hdra-media-test/media/*"])])
    error_message = "the app user may touch media/* of its bucket only, with named actions"
  }

  assert {
    condition     = aws_iam_user_group_membership.app.groups == toset(["hdra-app"])
    error_message = "the app user gets its rights from the hdra-app group"
  }
}

run "backup_user_can_only_write_dumps" {
  command = plan

  assert {
    condition = alltrue([for s in jsondecode(aws_iam_group_policy.backup.policy).Statement :
      s.Effect == "Allow" && toset(s.Action) == toset(["s3:PutObject", "s3:AbortMultipartUpload"])
    && s.Resource == "arn:aws:s3:::hdra-backups-test/mongodump/*"])
    error_message = "a leaked backup key must not read, list or delete dumps"
  }

  assert {
    condition     = one(aws_s3_bucket_versioning.backups.versioning_configuration).status == "Enabled"
    error_message = "an overwritten dump must survive as a non-current version"
  }

  assert {
    condition = anytrue([for r in aws_s3_bucket_lifecycle_configuration.backups.rule :
    r.status == "Enabled" && try(one(r.filter).prefix, "") == "mongodump/" && try(one(r.expiration).days, 0) == 30])
    error_message = "dumps expire after 30 days by default"
  }
}

run "outputs_feed_the_chart" {
  command = plan

  assert {
    condition     = output.cdn_base_url == "https://d111111abcdef8.cloudfront.net" && output.cdn_key_pair_id == "K2JCJMDEHXQW5F"
    error_message = "CDN_BASE_URL and CDN_KEY_PAIR_ID come straight from the outputs"
  }

  assert {
    condition     = output.media_bucket == "hdra-media-test" && output.backups_bucket == "hdra-backups-test"
    error_message = "bucket outputs feed S3_BUCKET and backup.bucket"
  }
}

run "private_key_is_refused" {
  command = plan

  variables {
    cdn_public_key_pem = "-----BEGIN PRIVATE KEY-----\nMIIE\n-----END PRIVATE KEY-----"
  }

  expect_failures = [var.cdn_public_key_pem]
}

run "short_retention_is_refused" {
  command = plan

  variables {
    backup_retention_days = 3
  }

  expect_failures = [var.backup_retention_days]
}

run "http_web_origin_is_refused" {
  command = plan

  variables {
    web_origins = ["http://hdra.example"]
  }

  expect_failures = [var.web_origins]
}
