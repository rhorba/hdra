variable "region" {
  description = "Region of the media and backup buckets (CloudFront is global)."
  type        = string
  default     = "eu-west-3"
}

variable "bucket_suffix" {
  description = "Globally unique suffix of the bucket names hdra-media-<suffix> and hdra-backups-<suffix>."
  type        = string

  validation {
    condition     = can(regex("^[a-z0-9][a-z0-9-]{2,40}[a-z0-9]$", var.bucket_suffix))
    error_message = "bucket_suffix must be 4-42 lowercase letters, digits or hyphens, not starting or ending with a hyphen."
  }
}

variable "web_origins" {
  description = "Origins of the SPA (scheme://host[:port], no path) allowed to PUT images straight to the media bucket (S3 CORS)."
  type        = list(string)

  validation {
    condition     = length(var.web_origins) > 0 && alltrue([for o in var.web_origins : can(regex("^https://[a-z0-9.-]+(:[0-9]{1,5})?$", o))])
    error_message = "web_origins must list at least one https origin, without a path or a wildcard."
  }
}

variable "cdn_public_key_pem" {
  description = "PEM public half of the RSA 2048 key the API signs CloudFront URLs with (deploy/README.md, \"Media\"). The private half never reaches Terraform: it lives in the hdra-app Secret."
  type        = string

  validation {
    condition     = startswith(trimspace(var.cdn_public_key_pem), "-----BEGIN PUBLIC KEY-----") && endswith(trimspace(var.cdn_public_key_pem), "-----END PUBLIC KEY-----")
    error_message = "cdn_public_key_pem must be a PEM public key (openssl rsa -pubout), never the private key."
  }
}

variable "backup_prefix" {
  description = "Key prefix the nightly mongodump CronJob writes under."
  type        = string
  default     = "mongodump"
}

variable "backup_retention_days" {
  description = "Days a nightly dump is kept."
  type        = number
  default     = 30

  validation {
    condition     = var.backup_retention_days >= 7
    error_message = "keep at least a week of dumps, or a problem found on Monday may have no clean dump left."
  }
}
