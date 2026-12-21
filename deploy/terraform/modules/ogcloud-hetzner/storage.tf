# The Object Storage buckets (D-0251). Their keys and envs/prod's state bucket are made by hand in the console, since
# Hetzner has no API for credentials.

resource "minio_s3_bucket" "data" {
  provider = minio.data

  bucket = var.buckets.data
  acl    = "private"
}

# Nothing piles up (D-0043): an upload the API never finished is dropped after a day.
resource "minio_ilm_policy" "data" {
  provider = minio.data

  bucket = minio_s3_bucket.data.bucket

  rule {
    id = "abort-incomplete-uploads"

    abort_incomplete_multipart_upload {
      days_after_initiation = "1d"
    }
  }
}

resource "minio_s3_bucket" "backup" {
  provider = minio.backup

  bucket = var.buckets.backup
  acl    = "private"
}
