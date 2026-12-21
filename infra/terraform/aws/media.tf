# Media (stories 4.1 and 6.2): a private bucket the browser PUTs to with URLs the API presigns, read only through
# CloudFront with URLs the API signs (trusted key group). Keys are media/<conversation>/<mediaId>[-thumb], never
# overwritten. The API, not S3, removes what must go: deleted messages (story 4.4) and uploads never sent
# (orphanMediaJob, story 5.3), so there is no expiry rule on media/.
#
# No versioning, on purpose: "delete for everyone" must erase the image (security doc §6). A versioned bucket would
# keep every deleted image as a non-current version.
#
# SSE-S3, not KMS: a customer-managed key would need grants for CloudFront (OAC) and every presigned PUT, and a
# reader of the bucket is already limited to the API user and this distribution. KMS stays an extension (devops doc).

locals {
  media_name = "hdra-media-${var.bucket_suffix}"
  media_arn  = "arn:aws:s3:::${local.media_name}"

  # AWS managed cache policy Managed-CachingOptimized: no cookies, headers or query strings in the cache key, so
  # the signature parameters do not split the cache. CloudFront checks the signature before it serves from cache.
  caching_optimized_policy_id = "658327ea-f89d-4fab-a63d-7e88639e58f6"

  media_bucket_policy = jsonencode({
    Version = "2012-10-17"
    Statement = [
      {
        Sid       = "DenyInsecureTransport"
        Effect    = "Deny"
        Principal = "*"
        Action    = "s3:*"
        Resource  = [local.media_arn, "${local.media_arn}/*"]
        Condition = { Bool = { "aws:SecureTransport" = "false" } }
      },
      {
        Sid       = "CloudFrontReadsMedia"
        Effect    = "Allow"
        Principal = { Service = "cloudfront.amazonaws.com" }
        Action    = "s3:GetObject"
        Resource  = "${local.media_arn}/media/*"
        Condition = { StringEquals = { "AWS:SourceArn" = aws_cloudfront_distribution.media.arn } }
      },
    ]
  })

  # What S3MediaStore does: presign PUT, HEAD (GetObject), GET for the thumbnail job, PUT the thumbnail, DELETE one
  # or a batch (DeleteObjects needs s3:DeleteObject), and list media/ for the orphan sweep. ListBucket also lets a
  # missing key answer 404 rather than 403 on HEAD; it lists names, which are random ids.
  media_app_policy = jsonencode({
    Version = "2012-10-17"
    Statement = [
      {
        Sid      = "ListMedia"
        Effect   = "Allow"
        Action   = "s3:ListBucket"
        Resource = local.media_arn
      },
      {
        Sid      = "MediaObjects"
        Effect   = "Allow"
        Action   = ["s3:PutObject", "s3:GetObject", "s3:DeleteObject"]
        Resource = "${local.media_arn}/media/*"
      },
    ]
  })
}

# ---------- bucket ----------

resource "aws_s3_bucket" "media" {
  # checkov:skip=CKV_AWS_18: reads go through CloudFront (its metrics); writes come from one IAM user, audited by CloudTrail
  # checkov:skip=CKV_AWS_21: no versioning on purpose: a deleted image must be gone (see the header)
  # checkov:skip=CKV_AWS_144: chat images are not records; a second region is not worth its cost
  # checkov:skip=CKV_AWS_145: SSE-S3 on purpose, see the header
  # checkov:skip=CKV2_AWS_62: no consumer for object events; the API learns of uploads from the client's send
  bucket = local.media_name
}

resource "aws_s3_bucket_ownership_controls" "media" {
  bucket = aws_s3_bucket.media.id
  rule {
    object_ownership = "BucketOwnerEnforced"
  }
}

resource "aws_s3_bucket_public_access_block" "media" {
  bucket                  = aws_s3_bucket.media.id
  block_public_acls       = true
  block_public_policy     = true
  ignore_public_acls      = true
  restrict_public_buckets = true
}

resource "aws_s3_bucket_server_side_encryption_configuration" "media" {
  bucket = aws_s3_bucket.media.id
  rule {
    apply_server_side_encryption_by_default {
      sse_algorithm = "AES256"
    }
  }
}

resource "aws_s3_bucket_lifecycle_configuration" "media" {
  bucket = aws_s3_bucket.media.id

  # Presigned PUTs are single-part (5 MB cap), so this only catches a stray multipart upload
  rule {
    id     = "abort-multipart"
    status = "Enabled"
    filter {}
    abort_incomplete_multipart_upload {
      days_after_initiation = 1
    }
  }
}

# The SPA PUTs from its own origin with the signed Content-Type; nothing else crosses origins. Reads are <img>
# loads from CloudFront, which need no CORS.
resource "aws_s3_bucket_cors_configuration" "media" {
  bucket = aws_s3_bucket.media.id
  cors_rule {
    allowed_methods = ["PUT"]
    allowed_origins = var.web_origins
    allowed_headers = ["content-type"]
    max_age_seconds = 3000
  }
}

resource "aws_s3_bucket_policy" "media" {
  bucket = aws_s3_bucket.media.id
  policy = local.media_bucket_policy

  depends_on = [aws_s3_bucket_public_access_block.media]
}

# ---------- CDN ----------

resource "aws_cloudfront_origin_access_control" "media" {
  name                              = "hdra-media"
  description                       = "CloudFront signs its reads of the media bucket"
  origin_access_control_origin_type = "s3"
  signing_behavior                  = "always"
  signing_protocol                  = "sigv4"
}

# The API signs view URLs with the private half (CDN_PRIVATE_KEY); CloudFront refuses any request without a valid
# signature for this key group. Rotation: add the new key to the group, switch the API, then remove the old one.
resource "aws_cloudfront_public_key" "media" {
  name        = "hdra-media"
  comment     = "Verifies the API's signed media URLs"
  encoded_key = "${trimspace(var.cdn_public_key_pem)}\n"
}

resource "aws_cloudfront_key_group" "media" {
  name    = "hdra-media"
  comment = "Keys trusted to sign hdra media URLs"
  items   = [aws_cloudfront_public_key.media.id]
}

resource "aws_cloudfront_response_headers_policy" "media" {
  name    = "hdra-media"
  comment = "Images only: no sniffing into script or HTML, no framing"

  security_headers_config {
    content_type_options {
      override = true
    }
    frame_options {
      frame_option = "DENY"
      override     = true
    }
    strict_transport_security {
      access_control_max_age_sec = 31536000
      include_subdomains         = true
      preload                    = true
      override                   = true
    }
    referrer_policy {
      referrer_policy = "no-referrer"
      override        = true
    }
  }
}

resource "aws_cloudfront_distribution" "media" {
  # checkov:skip=CKV_AWS_86: standard logs need a log bucket; CloudFront's default metrics are enough at this size
  # checkov:skip=CKV_AWS_68: every request must carry a signature from the API; a WAF would cost more than it protects
  # checkov:skip=CKV2_AWS_47: no WAF, see CKV_AWS_68 (and no Java behind this origin)
  # checkov:skip=CKV_AWS_310: one origin; an outage shows the SPA's image placeholder, chat is unaffected
  # checkov:skip=CKV2_AWS_42: the cloudfront.net domain until the project has a custom media domain
  # checkov:skip=CKV_AWS_174: the default certificate fixes the minimum TLS version; see CKV2_AWS_42
  # checkov:skip=CKV_AWS_305: no root object: only media/<conversation>/<id> keys are served
  # checkov:skip=CKV_AWS_374: chat users travel; no geo restriction
  enabled         = true
  comment         = "hdra media (media/* of ${local.media_name}), signed URLs only"
  price_class     = "PriceClass_100"
  http_version    = "http2and3"
  is_ipv6_enabled = true

  origin {
    origin_id                = "media"
    domain_name              = aws_s3_bucket.media.bucket_regional_domain_name
    origin_access_control_id = aws_cloudfront_origin_access_control.media.id
  }

  default_cache_behavior {
    target_origin_id           = "media"
    viewer_protocol_policy     = "https-only"
    allowed_methods            = ["GET", "HEAD"]
    cached_methods             = ["GET", "HEAD"]
    compress                   = true
    cache_policy_id            = local.caching_optimized_policy_id
    response_headers_policy_id = aws_cloudfront_response_headers_policy.media.id
    trusted_key_groups         = [aws_cloudfront_key_group.media.id]
  }

  restrictions {
    geo_restriction {
      restriction_type = "none"
    }
  }

  viewer_certificate {
    cloudfront_default_certificate = true
  }
}

# ---------- API identity ----------

# k3s runs on OCI, not AWS, so IRSA / Pod Identity is not available: an access key in the hdra-app Secret is the
# documented exception to "no IAM users for applications". The key is created outside Terraform
# (aws iam create-access-key) so the secret never lands in the state file.
resource "aws_iam_user" "app" {
  # checkov:skip=CKV_AWS_273: machine identity for an off-AWS k3s cluster (no IRSA / SSO for workloads); see above
  name = "hdra-app"
}

resource "aws_iam_group" "app" {
  name = "hdra-app"
}

resource "aws_iam_group_policy" "app" {
  name   = "hdra-media"
  group  = aws_iam_group.app.name
  policy = local.media_app_policy
}

resource "aws_iam_user_group_membership" "app" {
  user   = aws_iam_user.app.name
  groups = [aws_iam_group.app.name]
}
