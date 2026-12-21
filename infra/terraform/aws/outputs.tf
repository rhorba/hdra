output "media_bucket" {
  description = "S3_BUCKET of the API (deploy/helm/hdra/values-prod.yaml)."
  value       = aws_s3_bucket.media.bucket
}

output "media_upload_origin" {
  description = "HDRA_WEB_MEDIA_ORIGIN of the web (the browser PUTs here)."
  value       = "https://${aws_s3_bucket.media.bucket_regional_domain_name}"
}

output "cdn_base_url" {
  description = "CDN_BASE_URL of the API and HDRA_WEB_CDN_ORIGIN of the web (the browser loads images from here)."
  value       = "https://${aws_cloudfront_distribution.media.domain_name}"
}

output "cdn_key_pair_id" {
  description = "CDN_KEY_PAIR_ID of the API: the id of the public key in the trusted key group."
  value       = aws_cloudfront_public_key.media.id
}

output "backups_bucket" {
  description = "backup.bucket of the chart's mongodump CronJob."
  value       = aws_s3_bucket.backups.bucket
}

output "iam_users" {
  description = "Create one access key for each, outside Terraform (deploy/README.md)."
  value = {
    app    = aws_iam_user.app.name
    backup = aws_iam_user.backup.name
  }
}
