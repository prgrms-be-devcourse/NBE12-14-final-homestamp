# 통합 QA용 임시 삭제 기록 버킷 (v0.3 AUDIT_WRITE·--audit-write-confirm을 실제 S3에서 확인, #847 S8)
#
# 운영의 권한 나눔을 그대로 옮긴다. 사진 역할에 읽기를 더하지 않는다.
#   운영 웹 역할(iam_web.tf) audit/deletions/* 쓰기만  → 개발 사진 역할(homestamp-photos-dev)에 같은 쓰기만 붙인다
#   운영 확인 역할(iam_audit_verify.tf) 읽기만         → 개발 확인 역할(homestamp-audit-verify-dev) 읽기만
#   운영 버킷 정책(s3.tf, #781) 삭제 거부·조건 없는 쓰기 거부 → 같은 두 문장
#   운영 버킷 버전 관리 켬                              → 켬(확인 명령이 version_id를 남기는 모양을 같게)
#
# 운영과 다른 것: 사진과 다른 버킷이지만 같은 계정·같은 개발 사진 역할을 쓴다. 웹 EC2 인스턴스 역할 대신 맡은 역할 세션이다.
#
# 앞선 조건: infra/terraform-dev/photos가 apply되어 역할 homestamp-photos-dev가 있어야 한다(이 폴더는 그 역할에 정책 하나만 붙인다).
# 과정 담당자 허락(추가 S3 버킷) 전에는 plan·apply하지 않는다. state는 이 폴더의 로컬 파일이다(운영·사진 개발 state와 따로).
#
# 정리: terraform destroy 한 번. 버킷 정책이 버킷에 기대므로 정책이 먼저 지워지고, 그 뒤 force_destroy가 남은 객체·이전 판을 지운다.
# 삭제 거부는 버킷 정책에만 있어서, 정책을 지우는 일(s3:DeleteBucketPolicy)은 막지 않는다.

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
  region              = var.region
  allowed_account_ids = [var.aws_account_id]

  default_tags {
    tags = {
      Team      = "devcos-team07"
      Project   = "homestamp"
      ManagedBy = "terraform"
      Purpose   = "audit-qa"
      Expires   = var.expires_on
    }
  }
}

locals {
  bucket = "homestamp-audit-dev"
  audit  = "arn:aws:s3:::homestamp-audit-dev/audit/deletions/*"
}

resource "aws_s3_bucket" "audit" {
  bucket        = local.bucket
  force_destroy = true
}

resource "aws_s3_bucket_public_access_block" "audit" {
  bucket                  = aws_s3_bucket.audit.id
  block_public_acls       = true
  block_public_policy     = true
  ignore_public_acls      = true
  restrict_public_buckets = true
}

resource "aws_s3_bucket_ownership_controls" "audit" {
  bucket = aws_s3_bucket.audit.id
  rule {
    object_ownership = "BucketOwnerEnforced"
  }
}

resource "aws_s3_bucket_server_side_encryption_configuration" "audit" {
  bucket = aws_s3_bucket.audit.id
  rule {
    apply_server_side_encryption_by_default {
      sse_algorithm = "AES256"
    }
  }
}

resource "aws_s3_bucket_versioning" "audit" {
  bucket = aws_s3_bucket.audit.id
  versioning_configuration {
    status = "Enabled"
  }
}

# 운영 s3.tf의 ops 버킷 정책과 같은 문장(버킷 이름만 다름)
data "aws_iam_policy_document" "bucket" {
  statement {
    sid     = "DenyInsecureTransport"
    effect  = "Deny"
    actions = ["s3:*"]
    resources = [
      aws_s3_bucket.audit.arn,
      "${aws_s3_bucket.audit.arn}/*",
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
  statement {
    sid    = "DenyAuditDeletionsDelete"
    effect = "Deny"
    actions = [
      "s3:DeleteObject",
      "s3:DeleteObjectVersion",
    ]
    resources = [local.audit]
    principals {
      type        = "*"
      identifiers = ["*"]
    }
  }
  statement {
    sid       = "DenyAuditDeletionsOverwrite"
    effect    = "Deny"
    actions   = ["s3:PutObject"]
    resources = [local.audit]
    principals {
      type        = "*"
      identifiers = ["*"]
    }
    condition {
      test     = "Null"
      variable = "s3:if-none-match"
      values   = ["true"]
    }
  }
}

resource "aws_s3_bucket_policy" "audit" {
  bucket     = aws_s3_bucket.audit.id
  policy     = data.aws_iam_policy_document.bucket.json
  depends_on = [aws_s3_bucket_public_access_block.audit]
}

# 앱(사진 개발 역할)은 쓰기만. 운영 iam_web.tf의 감사 경로 문장과 같다
data "aws_iam_role" "app" {
  name = var.app_role_name
}

data "aws_iam_policy_document" "app_write" {
  statement {
    sid       = "WriteAuditDeletionsOnly"
    actions   = ["s3:PutObject"]
    resources = [local.audit]
  }
}

resource "aws_iam_role_policy" "app_write" {
  name   = "homestamp-audit-dev-write"
  role   = data.aws_iam_role.app.id
  policy = data.aws_iam_policy_document.app_write.json
}

# 확인 명령(--audit-write-confirm)은 이 역할의 짧은 세션으로만. 운영 iam_audit_verify.tf와 같은 읽기 하나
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

resource "aws_iam_role" "verify" {
  name                 = "homestamp-audit-verify-dev"
  description          = "QA: read-only check of homestamp-audit-dev audit/deletions/* for --audit-write-confirm"
  assume_role_policy   = data.aws_iam_policy_document.assume.json
  max_session_duration = 3600
}

data "aws_iam_policy_document" "verify" {
  statement {
    sid       = "ReadAuditDeletionsOnly"
    actions   = ["s3:GetObject"]
    resources = [local.audit]
  }
}

resource "aws_iam_role_policy" "verify" {
  name   = "homestamp-audit-verify-dev"
  role   = aws_iam_role.verify.id
  policy = data.aws_iam_policy_document.verify.json
}

output "bucket" {
  description = "app.audit-write.bucket에 넣을 임시 감사 버킷 이름"
  value       = aws_s3_bucket.audit.bucket
}

output "verify_role_arn" {
  description = "--audit-write-confirm 때 맡을 확인 역할"
  value       = aws_iam_role.verify.arn
}
