variable "region" {
  description = "운영과 같은 리전(서울)"
  type        = string
  default     = "ap-northeast-2"
}

# 계정 번호·사람 ARN은 저장소에 적지 않는다(과정 규칙). gitignore된 terraform.tfvars로 넣는다
variable "aws_account_id" {
  description = "과정 AWS 계정 번호(12자리). 다른 계정이면 아무것도 만들지 않는다"
  type        = string
  validation {
    condition     = can(regex("^[0-9]{12}$", var.aws_account_id))
    error_message = "aws_account_id는 숫자 12자리여야 합니다."
  }
}

variable "runner_principal_arn" {
  description = "시험 역할을 맡을 사람 한 명의 IAM ARN(사용자 또는 SSO 역할). 계정 전체(root)는 받지 않는다"
  type        = string
  validation {
    condition     = can(regex("^arn:aws:(iam|sts)::[0-9]{12}:(user|role|assumed-role)/[A-Za-z0-9+=,.@_/-]+$", var.runner_principal_arn))
    error_message = "runner_principal_arn은 사용자·역할 ARN이어야 합니다(…:root 같은 계정 전체는 안 됨)."
  }
}

variable "run_id" {
  description = "시험 날짜 YYYYMMDD. 버킷·역할 이름에 붙는다(지난 시험 자원과 겹치지 않게)"
  type        = string
  validation {
    condition     = can(regex("^20[0-9]{6}$", var.run_id))
    error_message = "run_id는 YYYYMMDD입니다."
  }
}

variable "expires_on" {
  description = "정리할 날(YYYY-MM-DD, 보통 run_id 다음 날). 태그 Expires로 남겨 잊은 자원을 찾는다"
  type        = string
  validation {
    condition     = can(regex("^20[0-9]{2}-[0-9]{2}-[0-9]{2}$", var.expires_on))
    error_message = "expires_on은 YYYY-MM-DD입니다."
  }
}
