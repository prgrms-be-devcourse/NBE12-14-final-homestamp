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

# 과정은 팀 IAM 사용자 하나의 키를 팀원 모두에게 줬다(decisions 2026-11-15). 그래서 맡는 쪽은 그 사용자이고,
# 사람은 운영 역할(infra/terraform/iam_ops.tf)처럼 세션 이름(GitHub 아이디) 하나로 가른다. 키가 같아 남의 이름을 적는 것까지는 막지 못한다(04 8장의 같은 한계)
variable "team_iam_user" {
  description = "과정이 준 팀 IAM 사용자 이름(운영 iam_ops.tf의 team_iam_user와 같게)"
  type        = string
  default     = "devcos-team07"
  validation {
    condition     = can(regex("^[A-Za-z0-9+=,.@_-]{1,64}$", var.team_iam_user))
    error_message = "team_iam_user는 IAM 사용자 이름입니다."
  }
}

variable "runner_session_name" {
  description = "시험 역할을 맡을 사람 한 명의 세션 이름(GitHub 아이디). 이 이름으로만 맡을 수 있다"
  type        = string
  validation {
    condition     = can(regex("^[A-Za-z0-9-]{1,39}$", var.runner_session_name))
    error_message = "runner_session_name은 GitHub 아이디(영문·숫자·-, 39자 이하)입니다."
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
