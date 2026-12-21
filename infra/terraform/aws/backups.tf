# MongoDB backups (story 6.2): the chart's CronJob streams `mongodump --archive --gzip` to
# s3://hdra-backups-<suffix>/<backup_prefix>/<timestamp>.archive.gz every night. Message bodies inside the dump are
# already encrypted with the master key (security doc §5), which is NOT in the dump: back it up separately.
#
# The backup user can only write: it can neither read nor delete a dump, so a leaked key cannot wipe the history.
# S3 owns retention (expiry after backup_retention_days). Restores use an operator's own credentials
# (deploy/README.md, "Backups").

locals {
  backups_name = "hdra-backups-${var.bucket_suffix}"
  backups_arn  = "arn:aws:s3:::${local.backups_name}"

  backups_bucket_policy = jsonencode({
    Version = "2012-10-17"
    Statement = [{
      Sid       = "DenyInsecureTransport"
      Effect    = "Deny"
      Principal = "*"
      Action    = "s3:*"
      Resource  = [local.backups_arn, "${local.backups_arn}/*"]
      Condition = { Bool = { "aws:SecureTransport" = "false" } }
    }]
  })

  # `aws s3 cp -` uploads a stream in parts: PutObject covers create/upload/complete, AbortMultipartUpload lets a
  # failed run clean up after itself.
  backup_writer_policy = jsonencode({
    Version = "2012-10-17"
    Statement = [{
      Sid      = "WriteDumps"
      Effect   = "Allow"
      Action   = ["s3:PutObject", "s3:AbortMultipartUpload"]
      Resource = "${local.backups_arn}/${var.backup_prefix}/*"
    }]
  })
}

resource "aws_s3_bucket" "backups" {
  # checkov:skip=CKV_AWS_18: one writer (IAM user, CloudTrail) and operators; access logs would need a second bucket
  # checkov:skip=CKV_AWS_144: one region for v1.0; Nuzul's backups show the cross-region pattern if it is ever needed
  # checkov:skip=CKV_AWS_145: SSE-S3: message bodies are already encrypted by the app; KMS stays an extension
  # checkov:skip=CKV2_AWS_62: no consumer for object events; the CronJob's exit status is the signal
  bucket = local.backups_name

  lifecycle {
    prevent_destroy = true
  }
}

resource "aws_s3_bucket_ownership_controls" "backups" {
  bucket = aws_s3_bucket.backups.id
  rule {
    object_ownership = "BucketOwnerEnforced"
  }
}

resource "aws_s3_bucket_public_access_block" "backups" {
  bucket                  = aws_s3_bucket.backups.id
  block_public_acls       = true
  block_public_policy     = true
  ignore_public_acls      = true
  restrict_public_buckets = true
}

# An overwritten or deleted dump survives as a non-current version for a week
resource "aws_s3_bucket_versioning" "backups" {
  bucket = aws_s3_bucket.backups.id
  versioning_configuration {
    status = "Enabled"
  }
}

resource "aws_s3_bucket_server_side_encryption_configuration" "backups" {
  bucket = aws_s3_bucket.backups.id
  rule {
    apply_server_side_encryption_by_default {
      sse_algorithm = "AES256"
    }
  }
}

resource "aws_s3_bucket_lifecycle_configuration" "backups" {
  bucket = aws_s3_bucket.backups.id

  rule {
    id     = "expire-old-dumps"
    status = "Enabled"
    filter {
      prefix = "${var.backup_prefix}/"
    }
    expiration {
      days = var.backup_retention_days
    }
    noncurrent_version_expiration {
      noncurrent_days = 7
    }
  }

  rule {
    id     = "abort-multipart"
    status = "Enabled"
    filter {}
    abort_incomplete_multipart_upload {
      days_after_initiation = 1
    }
  }

  depends_on = [aws_s3_bucket_versioning.backups]
}

resource "aws_s3_bucket_policy" "backups" {
  bucket = aws_s3_bucket.backups.id
  policy = local.backups_bucket_policy

  depends_on = [aws_s3_bucket_public_access_block.backups]
}

resource "aws_iam_user" "backup" {
  # checkov:skip=CKV_AWS_273: machine identity for an off-AWS k3s cluster; see media.tf
  name = "hdra-backup"
}

resource "aws_iam_group" "backup" {
  name = "hdra-backup"
}

resource "aws_iam_group_policy" "backup" {
  name   = "write-dumps"
  group  = aws_iam_group.backup.name
  policy = local.backup_writer_policy
}

resource "aws_iam_user_group_membership" "backup" {
  user   = aws_iam_user.backup.name
  groups = [aws_iam_group.backup.name]
}
