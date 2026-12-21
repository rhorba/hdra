output "state_bucket" {
  description = "Put in infra/terraform/aws/backend.hcl (bucket) and terraform.tfvars (state_bucket)."
  value       = aws_s3_bucket.state.bucket
}

output "state_kms_key_arn" {
  description = "Put in infra/terraform/aws/backend.hcl (kms_key_id) and terraform.tfvars (state_kms_key_arn)."
  value       = aws_kms_key.state.arn
}
