variable "region" {
  description = "운영과 같은 리전(서울)"
  type        = string
  default     = "ap-northeast-2"
}

variable "aws_account_id" {
  description = "과정 AWS 계정 번호(12자리). 다른 계정이면 아무것도 만들지 않는다"
  type        = string
  validation {
    condition     = can(regex("^[0-9]{12}$", var.aws_account_id))
    error_message = "aws_account_id는 숫자 12자리여야 합니다."
  }
}

variable "team_iam_user" {
  description = "과정이 준 팀 IAM 사용자 이름(운영 iam_ops.tf의 team_iam_user와 같게)"
  type        = string
  default     = "devcos-team07"
  validation {
    condition     = can(regex("^[A-Za-z0-9+=,.@_-]{1,64}$", var.team_iam_user))
    error_message = "team_iam_user는 IAM 사용자 이름입니다."
  }
}

variable "session_names" {
  description = "개발 역할을 맡을 팀원 세션 이름(GitHub 아이디) 목록"
  type        = list(string)
  default     = ["dewyflowers", "cheeerry0", "yoo-sihun", "jinni1"]
  validation {
    condition     = length(var.session_names) > 0 && alltrue([for n in var.session_names : can(regex("^[A-Za-z0-9-]{1,39}$", n))])
    error_message = "session_names는 GitHub 아이디(영문·숫자·-, 39자 이하) 목록입니다."
  }
}

variable "allowed_origins" {
  description = "브라우저 업로드·조회를 받을 로컬 화면 주소(Vite 기본 포트). 와일드카드는 받지 않는다"
  type        = list(string)
  default     = ["http://localhost:5173"]
  validation {
    condition     = length(var.allowed_origins) > 0 && alltrue([for o in var.allowed_origins : can(regex("^http://(localhost|127\\.0\\.0\\.1):[0-9]{2,5}$", o))])
    error_message = "allowed_origins는 http://localhost:<포트> 또는 http://127.0.0.1:<포트>만 받습니다."
  }
}

variable "expires_on" {
  description = "정리할 날(YYYY-MM-DD, 개발·통합 QA 끝나는 날). 태그 Expires로 남겨 잊은 자원을 찾는다"
  type        = string
  validation {
    condition     = can(regex("^20[0-9]{2}-[0-9]{2}-[0-9]{2}$", var.expires_on))
    error_message = "expires_on은 YYYY-MM-DD입니다."
  }
}
