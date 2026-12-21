# OgCloud's own environment (D-0023) keeps its state on Object Storage in HEL1, beside the backups and apart from the
# cluster (D-0252). The bucket and its keys are made by hand in the Hetzner console; the keys come from
# AWS_ACCESS_KEY_ID and AWS_SECRET_ACCESS_KEY. The state holds the seed and the kubeconfig, so the bucket stays private.
terraform {
  backend "s3" {
    bucket = "ogcloud-prod-state"
    key    = "prod/terraform.tfstate"
    region = "hel1"
    endpoints = {
      s3 = "https://hel1.your-objectstorage.com"
    }
    use_lockfile                = true
    skip_credentials_validation = true
    skip_region_validation      = true
    skip_requesting_account_id  = true
    skip_metadata_api_check     = true
    skip_s3_checksum            = true
  }
}
