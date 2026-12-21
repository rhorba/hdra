variable "region" {
  description = "Region of the state bucket (same as the main root's primary region)."
  type        = string
  default     = "eu-west-3"
}

variable "bucket_suffix" {
  description = "Globally unique suffix of the bucket name hdra-tfstate-<suffix> (lowercase letters, digits, hyphens)."
  type        = string

  validation {
    condition     = can(regex("^[a-z0-9][a-z0-9-]{2,40}[a-z0-9]$", var.bucket_suffix))
    error_message = "bucket_suffix must be 4-42 lowercase letters, digits or hyphens, not starting or ending with a hyphen."
  }
}

variable "noncurrent_state_days" {
  description = "Days an overwritten state version is kept before it expires."
  type        = number
  default     = 90
}
