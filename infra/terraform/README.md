# infra/terraform: AWS for Hdra (story 6.2)

Media storage with signed CloudFront reads, and MongoDB backup storage, for the k3s deployment (`deploy/`). Nothing
here has been applied to a real account yet: CI checks it offline (job `terraform` in `.github/workflows/ci.yml`:
fmt, validate, `terraform test` on mock providers, tflint, Checkov).

| Root | State | Creates |
|---|---|---|
| `bootstrap/` | local (`terraform.tfstate`, git-ignored) | state bucket `hdra-tfstate-<suffix>` + its KMS key |
| `aws/` | S3 (bootstrap bucket), native lockfile | media bucket + CloudFront (OAC, trusted key group), backups bucket, IAM users `hdra-app` and `hdra-backup` |

Design notes (devops doc, "AWS"; security doc):

- **Media** is private. Browsers PUT with URLs the API presigns (CORS: PUT from `web_origins` only) and read through
  CloudFront with URLs the API signs (canned policy, 10 minutes). Only this distribution can read the bucket, and only
  `media/*`. No versioning and no expiry rule: the API deletes what must go (deleted messages, unsent uploads), and a
  deleted image must not survive as an old version.
- **Backups**: the backup user can write dumps and nothing else: it can neither read, list nor delete them, so one
  leaked key cannot wipe the history. S3 expires dumps after `backup_retention_days` (30).
- **Keys never enter the state**: access keys are created with the AWS CLI, and Terraform only gets the **public**
  half of the CloudFront signing key (`cdn_public_key_pem`; a private key is refused).

## First apply

Needs AWS credentials with admin rights for the first run (an SSO profile is best), Terraform ≥ 1.10, OpenSSL, and
one `<suffix>` that is globally unique for S3 (for example your initials plus 4 random characters).

```sh
# 1. The CloudFront signing key pair. The private half goes to the hdra-app Secret (deploy/README.md), never to git.
openssl genrsa -out cdn-private.pem 2048
openssl rsa -in cdn-private.pem -pubout -out cdn-public.pem

# 2. State bucket
cd infra/terraform/bootstrap
terraform init
terraform apply -var bucket_suffix=<suffix>          # keep the local terraform.tfstate safe

# 3. Everything else
cd ../aws
cp backend.hcl.example backend.hcl                   # bucket + kms_key_id from the bootstrap outputs
cp terraform.tfvars.example terraform.tfvars         # bucket_suffix, web_origins, cdn_public_key_pem (cdn-public.pem)
terraform init -backend-config=backend.hcl
terraform apply

# 4. One access key per user, outside Terraform
aws iam create-access-key --user-name hdra-app
aws iam create-access-key --user-name hdra-backup
```

Then follow `deploy/README.md`: "Media" (Secret keys and chart values from the outputs) and "Backups".

## Rotating the CloudFront key

Generate a new pair, add a second `aws_cloudfront_public_key` to the key group and apply, switch `CDN_KEY_PAIR_ID` and
`CDN_PRIVATE_KEY` in the API, wait 10 minutes (the longest a signed URL lives), then remove the old key and apply.
