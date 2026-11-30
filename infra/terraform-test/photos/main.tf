# 사진 파일 삭제 시험용 버킷과 역할(#618). 운영 Terraform(infra/terraform)과 state·자원을 나눈 따로 만든 루트 모듈이다.
# - 운영 사진 버킷·운영 앱 역할·SSM·운영 DB를 쓰지 않는다. 로컬 앱(격리 PostgreSQL, 가짜 문자)과 S3 시험만 이 버킷을 쓴다
# - 실제 사진을 넣지 않는다. 만든 이미지(단색 PNG·JPEG 몇 KB)만
# - 만드는 것은 사용자 승인 뒤(apply), 시험이 끝나면 같은 날 destroy. 잊어도 객체는 1일 뒤 저절로 지워진다
# 순서: README.md
terraform {
  required_version = "~> 1.17.1"

  required_providers {
    aws = {
      source  = "hashicorp/aws"
      version = "~> 6.71.0"
    }
  }
  # backend를 두지 않는다(로컬 state). 운영 state(homestamp-ops 버킷)와 섞이지 않게. state 파일은 gitignore(*.tfstate)
}

provider "aws" {
  region              = var.region
  allowed_account_ids = [var.aws_account_id]

  default_tags {
    tags = {
      Team      = "devcos-team07"
      Project   = "homestamp"
      ManagedBy = "terraform"
      Purpose   = "photo-erase-test"
      Expires   = var.expires_on
    }
  }
}

locals {
  bucket = "homestamp-photos-test-${var.run_id}"
}

# ---------- 버킷: 운영 사진 버킷(infra/terraform/s3.tf)과 같은 보호 ----------
resource "aws_s3_bucket" "test" {
  bucket = local.bucket
  # 시험용이라 destroy가 남은 객체까지 지운다(운영 버킷에는 두지 않는 설정)
  force_destroy = true
}

resource "aws_s3_bucket_public_access_block" "test" {
  bucket                  = aws_s3_bucket.test.id
  block_public_acls       = true
  block_public_policy     = true
  ignore_public_acls      = true
  restrict_public_buckets = true
}

resource "aws_s3_bucket_ownership_controls" "test" {
  bucket = aws_s3_bucket.test.id
  rule {
    object_ownership = "BucketOwnerEnforced"
  }
}

resource "aws_s3_bucket_server_side_encryption_configuration" "test" {
  bucket = aws_s3_bucket.test.id
  rule {
    apply_server_side_encryption_by_default {
      sse_algorithm = "AES256"
    }
  }
}

# 운영과 같게 끈다: 지운 파일이 이전 버전 없이 정말로 사라지는지를 시험한다
resource "aws_s3_bucket_versioning" "test" {
  bucket = aws_s3_bucket.test.id
  versioning_configuration {
    status = "Disabled"
  }
}

# 로컬 화면(Vite 개발 서버)에서 브라우저가 presigned POST로 바로 올리는 시험(README 2번)을 위해 이 시험 버킷에만 둔다.
# 운영 버킷 CORS(infra/terraform/s3.tf)는 우리 도메인만이고 localhost를 넣지 않는다
resource "aws_s3_bucket_cors_configuration" "test" {
  bucket = aws_s3_bucket.test.id
  cors_rule {
    allowed_origins = ["http://localhost:5173"]
    allowed_methods = ["POST", "GET", "HEAD"]
    allowed_headers = ["*"]
    expose_headers  = ["ETag"]
    max_age_seconds = 3600
  }
}

# 시험 데이터는 하루를 넘기지 않는다(접두사와 상관없이 모두)
resource "aws_s3_bucket_lifecycle_configuration" "test" {
  bucket = aws_s3_bucket.test.id

  rule {
    id     = "expire-all-1d"
    status = "Enabled"
    filter {}
    expiration {
      days = 1
    }
    abort_incomplete_multipart_upload {
      days_after_initiation = 1
    }
  }
}

data "aws_iam_policy_document" "bucket" {
  statement {
    sid     = "DenyInsecureTransport"
    effect  = "Deny"
    actions = ["s3:*"]
    resources = [
      aws_s3_bucket.test.arn,
      "${aws_s3_bucket.test.arn}/*",
    ]
    principals {
      type        = "*"
      identifiers = ["*"]
    }
    condition {
      test     = "Bool"
      variable = "aws:SecureTransport"
      values   = ["false"]
    }
  }
}

resource "aws_s3_bucket_policy" "test" {
  bucket = aws_s3_bucket.test.id
  policy = data.aws_iam_policy_document.bucket.json

  depends_on = [aws_s3_bucket_public_access_block.test]
}

# ---------- 역할: 운영 앱 역할(infra/terraform/iam_web.tf)의 사진 권한과 같은 모양, 이 버킷에만 ----------
data "aws_iam_policy_document" "assume" {
  statement {
    actions = ["sts:AssumeRole"]
    principals {
      type        = "AWS"
      identifiers = ["arn:aws:iam::${var.aws_account_id}:user/${var.team_iam_user}"]
    }
    condition {
      test     = "StringEquals"
      variable = "sts:RoleSessionName"
      values   = [var.runner_session_name]
    }
  }
}

resource "aws_iam_role" "runner" {
  name                 = "homestamp-photos-test-runner-${var.run_id}"
  description          = "photo erase test: test bucket paths only (no prod bucket, no SSM)"
  assume_role_policy   = data.aws_iam_policy_document.assume.json
  max_session_duration = 3600
}

data "aws_iam_policy_document" "runner" {
  statement {
    sid = "TestPhotosObjects"
    actions = [
      "s3:PutObject",    # pending/ 올리기(presigned POST), photos/로 복사
      "s3:GetObject",    # 검사(HeadObject), 복사 원본, presigned GET
      "s3:DeleteObject", # 작업자의 원본·썸네일 지우기
    ]
    resources = [
      "${aws_s3_bucket.test.arn}/pending/*",
      "${aws_s3_bucket.test.arn}/photos/*",
    ]
  }
  statement {
    sid       = "TestPhotosListPendingOnly"
    actions   = ["s3:ListBucket"]
    resources = [aws_s3_bucket.test.arn]
    condition {
      test     = "StringLike"
      variable = "s3:prefix"
      values   = ["pending/*"]
    }
  }
}

resource "aws_iam_role_policy" "runner" {
  name   = "homestamp-photos-test-runner"
  role   = aws_iam_role.runner.id
  policy = data.aws_iam_policy_document.runner.json
}

output "bucket" {
  description = "PHOTO_S3_BUCKET에 넣을 시험 버킷 이름"
  value       = aws_s3_bucket.test.bucket
}

output "runner_role_arn" {
  description = "시험하는 사람이 짧게 맡을 역할(aws sts assume-role, 1시간)"
  value       = aws_iam_role.runner.arn
}
