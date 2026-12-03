# 개발·통합 QA용 사진 버킷 (로컬 백엔드 + 로컬 브라우저에서 실제 S3 사진 기능 확인)
#
# infra/terraform-test/photos(#647, 하루짜리 시험)를 바탕으로, 개발 기간 동안 쓰게 바꾼 것만 다르다.
#   - 이름이 날짜가 아니라 고정: homestamp-photos-dev (한 개만)
#   - 수명 규칙: pending/만 1일(운영과 같음). photos/는 만료 없음 → 로컬 DB에 카드가 있는 동안 파일이 사라지지 않는다
#   - CORS: 로컬 화면 주소에서 presigned POST 업로드·GET 조회만
#   - 역할: 팀원 여러 명(세션 이름 목록), 세션 최대 4시간
#
# 운영과의 경계
#   - state는 이 폴더의 로컬 파일(backend 블록 없음). 운영 state(S3 homestamp-ops)와 섞이지 않는다
#   - 운영 버킷(homestamp-photos·homestamp-ops)·운영 DB·SSM·Secret 권한은 없다
#   - 과정 담당자 허락(추가 S3 버킷) 전에는 plan·apply하지 않는다

terraform {
  required_version = "~> 1.17.1"

  required_providers {
    aws = {
      source  = "hashicorp/aws"
      version = "~> 6.71.0"
    }
  }
}

provider "aws" {
  region = var.region
  # tfvars의 번호와 지금 자격 증명의 계정이 다르면 아무것도 하지 않는다(번호는 과정 안내에서 옮겨 적는다. README "순서")
  allowed_account_ids = [var.aws_account_id]

  default_tags {
    tags = {
      Team      = "devcos-team07"
      Project   = "homestamp"
      ManagedBy = "terraform"
      Purpose   = "photo-dev"
      Expires   = var.expires_on
    }
  }
}

locals {
  bucket = "homestamp-photos-dev"
}

# 개발 종료 때 destroy가 남은 사진까지 지우게 한다. 이름이 고정이고 state가 이 폴더뿐이라 운영 버킷을 가리키지 않는다
resource "aws_s3_bucket" "dev" {
  bucket        = local.bucket
  force_destroy = true
}

resource "aws_s3_bucket_public_access_block" "dev" {
  bucket                  = aws_s3_bucket.dev.id
  block_public_acls       = true
  block_public_policy     = true
  ignore_public_acls      = true
  restrict_public_buckets = true
}

resource "aws_s3_bucket_ownership_controls" "dev" {
  bucket = aws_s3_bucket.dev.id
  rule {
    object_ownership = "BucketOwnerEnforced"
  }
}

resource "aws_s3_bucket_server_side_encryption_configuration" "dev" {
  bucket = aws_s3_bucket.dev.id
  rule {
    apply_server_side_encryption_by_default {
      sse_algorithm = "AES256"
    }
  }
}

# 버전 관리를 켜면 지운 사진의 이전 판이 남아 "지우기 = 파일 없음" 확인이 흐려진다(운영과 같은 판단)
resource "aws_s3_bucket_versioning" "dev" {
  bucket = aws_s3_bucket.dev.id
  versioning_configuration {
    status = "Disabled"
  }
}

# 운영과 같은 규칙만: 등록하지 않은 임시 업로드(pending/)는 1일 뒤 지운다(06 pending.cleanup-after 24h).
# photos/는 만료하지 않는다(로컬 DB의 카드가 가리키는 파일이 저절로 사라지면 조회·지우기 시험이 틀어진다)
resource "aws_s3_bucket_lifecycle_configuration" "dev" {
  bucket = aws_s3_bucket.dev.id

  rule {
    id     = "pending-expire-1d"
    status = "Enabled"
    filter {
      prefix = "pending/"
    }
    expiration {
      days = 1
    }
  }

  rule {
    id     = "abort-multipart-1d"
    status = "Enabled"
    filter {}
    abort_incomplete_multipart_upload {
      days_after_initiation = 1
    }
  }
}

# 브라우저가 presigned POST로 직접 올리고(POST), 서명한 주소로 보고(GET·HEAD) 응답의 ETag를 읽는다.
# 운영 규칙(infra/terraform/s3.tf)과 같은 모양에서 주소만 로컬 화면으로
resource "aws_s3_bucket_cors_configuration" "dev" {
  bucket = aws_s3_bucket.dev.id

  cors_rule {
    allowed_origins = var.allowed_origins
    allowed_methods = ["POST", "GET", "HEAD"]
    allowed_headers = ["*"]
    expose_headers  = ["ETag"]
    max_age_seconds = 3600
  }
}

data "aws_iam_policy_document" "bucket" {
  statement {
    sid     = "DenyInsecureTransport"
    effect  = "Deny"
    actions = ["s3:*"]
    resources = [
      aws_s3_bucket.dev.arn,
      "${aws_s3_bucket.dev.arn}/*",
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

resource "aws_s3_bucket_policy" "dev" {
  bucket = aws_s3_bucket.dev.id
  policy = data.aws_iam_policy_document.bucket.json

  depends_on = [aws_s3_bucket_public_access_block.dev]
}

# 팀 IAM 사용자가, 목록에 있는 세션 이름(GitHub 아이디)으로만 맡는다.
# 한계(04 8장과 같음): 공용 키라 남의 이름을 적는 것까지는 막지 못한다. 세션 이름은 기록용이지 신원 증명이 아니다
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
      values   = var.session_names
    }
  }
}

resource "aws_iam_role" "dev" {
  name        = "homestamp-photos-dev"
  description = "local dev photo app: homestamp-photos-dev bucket paths only (no prod bucket, DB, SSM or Secret)"

  assume_role_policy = data.aws_iam_policy_document.assume.json
  # 회원 썸네일 주소(photo.url.member 2h)가 자격 증명 만료 − 10분에 잘리지 않게 4시간. 끝나면 다시 맡고 앱을 다시 띄운다
  max_session_duration = 14400
}

# 앱이 하는 일만: pending/ 올리기 검사, photos/로 복사, 서명 GET, 작업자의 지우기. 시작 때 pending/ 목록 10개(연결 확인)
data "aws_iam_policy_document" "dev" {
  statement {
    sid = "DevPhotosObjects"
    actions = [
      "s3:PutObject",
      "s3:GetObject",
      "s3:DeleteObject",
    ]
    resources = [
      "${aws_s3_bucket.dev.arn}/pending/*",
      "${aws_s3_bucket.dev.arn}/photos/*",
    ]
  }

  statement {
    sid       = "DevPhotosListPendingOnly"
    actions   = ["s3:ListBucket"]
    resources = [aws_s3_bucket.dev.arn]
    condition {
      test     = "StringLike"
      variable = "s3:prefix"
      values   = ["pending/*"]
    }
  }
}

resource "aws_iam_role_policy" "dev" {
  name   = "homestamp-photos-dev"
  role   = aws_iam_role.dev.id
  policy = data.aws_iam_policy_document.dev.json
}

output "bucket" {
  description = "PHOTO_S3_BUCKET에 넣을 개발 버킷 이름"
  value       = aws_s3_bucket.dev.bucket
}

output "dev_role_arn" {
  description = "팀원이 맡을 개발 역할(aws sts assume-role, 최대 4시간)"
  value       = aws_iam_role.dev.arn
}
