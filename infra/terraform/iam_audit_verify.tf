# 삭제 기록 확인 전용 역할 (#775 8번, #784 `--audit-write-confirm`)
#
# AUDIT_WRITE가 412(같은 키에 이미 객체 있음)를 받은 줄은 성공이 아니라 확인 대기(FAILED)로 남는다.
# 확인 명령은 운영 버킷 객체의 SHA-256 체크섬을 직접 읽어(HeadObject, ChecksumMode ENABLED) 기대 해시와 비교한다.
# HeadObject도 s3:GetObject가 있어야 해서(#781 격리 시험: 없으면 403) 읽기 주체가 따로 필요하다.
#
# 왜 따로 두나:
# - 웹 앱 역할(iam_web.tf)은 audit/deletions/*에 쓰기만 한다. 앱이 뚫려도 감사 기록을 읽지 못하게 읽기를 주지 않는다(04 12-1).
# - ops-admin은 셸·RDS 마스터 Secret까지 가진 역할이라, 그 세션 자격 증명을 앱 이미지 컨테이너에 넘기지 않는다.
#   이 역할은 audit/deletions/* 읽기 하나만 가지므로 컨테이너에 넘겨도 새는 범위가 그 경로 읽기뿐이다.
#
# 쓰는 법(런북 DB-보관-삭제): 운영 담당이 노트북에서 --duration-seconds 900(15분)으로 맡고, 받은 env 세 개를
# 일회성 확인 컨테이너에만 넘긴다(명령줄에 값 없이 이름만, 또는 0600 env 파일을 쓰고 바로 지움).
# SSM 셸에 붙여 넣을 때는 echo 없는 입력(read -rs)으로 받아 세션 기록(logs/ssm/)에 값이 남지 않게 한다.
# 역할의 최대 세션은 AWS 최소값인 1시간이다(역할 설정으로 15분을 강제할 수 없음). 15분은 맡을 때 정한다.

resource "aws_iam_role" "audit_verify" {
  name                 = "${var.prefix}-audit-verify"
  description          = "Read-only check of deletion audit files (audit/deletions/*) for the one-off confirm command. Session name must be a GitHub id"
  assume_role_policy   = data.aws_iam_policy_document.ops_assume["admin"].json # 운영 담당 이름 목록만
  max_session_duration = 3600
}

data "aws_iam_policy_document" "audit_verify" {
  # 객체 머리·체크섬 읽기만. 목록(ListBucket)·버전 지정 읽기·쓰기·지우기는 주지 않는다
  # (목록이 없어서 키가 없으면 404가 아니라 403이 온다. 명령은 둘 다 확인 못 함으로 FAILED를 유지한다)
  statement {
    sid       = "ReadAuditDeletionsOnly"
    actions   = ["s3:GetObject"]
    resources = ["arn:aws:s3:::${local.ops_bucket}/audit/deletions/*"]
  }
}

resource "aws_iam_role_policy" "audit_verify" {
  name   = "${var.prefix}-audit-verify-policy"
  role   = aws_iam_role.audit_verify.id
  policy = data.aws_iam_policy_document.audit_verify.json
}
