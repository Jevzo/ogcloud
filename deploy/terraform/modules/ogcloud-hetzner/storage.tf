# The Object Storage buckets (D-0251). Their keys and envs/prod's state bucket are made by hand in the console, since
# Hetzner has no API for credentials. OgCloud's cleanup loop ends uploads nobody finished (D-0043).

resource "minio_s3_bucket" "data" {
  provider = minio.data

  bucket = var.buckets.data
  acl    = "private"
}

resource "minio_s3_bucket" "backup" {
  provider = minio.backup

  bucket = var.buckets.backup
  acl    = "private"
}
