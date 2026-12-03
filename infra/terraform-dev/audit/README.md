# 통합 QA용 임시 삭제 기록 버킷 (`homestamp-audit-dev`)

v0.3 삭제 기록 옮겨 쓰기(`AUDIT_WRITE`, #782)와 412 확인 명령(`--audit-write-confirm`, #784)을 실제 S3에서 확인한다.
운영 버킷 경로(`homestamp-ops/audit/deletions/`)는 한 번 쓰면 지울 수 없어 시험하지 않는다(#781).

| 운영 | 여기 |
|---|---|
| 웹 역할: `audit/deletions/*` PutObject만 | 사진 개발 역할 `homestamp-photos-dev`에 같은 PutObject만 붙임(읽기·지우기 없음) |
| 확인 역할 `homestamp-audit-verify`: GetObject만, 목록 없음 | `homestamp-audit-verify-dev`: 같은 GetObject만, 최대 세션 1시간 |
| 버킷 정책: 삭제 거부·`If-None-Match` 없는 쓰기 거부(#781) | 같은 두 문장 + TLS 강제 |
| 버전 관리 켬 | 켬 |

운영과 다른 점: 앱 자격 증명이 EC2 인스턴스 역할이 아니라 맡은 역할 세션이다. 사진·감사 버킷이 다른 것은 운영과 같다.

## 순서 (각 단계 사람 승인)
1. 과정 담당자 허락(추가 S3 버킷 `homestamp-audit-dev`). 허락 전에는 plan도 하지 않는다
2. `infra/terraform-dev/photos` apply가 끝나 역할 `homestamp-photos-dev`가 있을 것
3. 계정·리전 확인 → `terraform init` → `terraform plan -var aws_account_id=<12자리> -var expires_on=<YYYY-MM-DD> -out audit.tfplan`
   - 기대: `9 to add, 0 to change, 0 to destroy` (버킷·공개 차단·소유·암호화·버전·버킷 정책·사진 역할 쓰기 정책·확인 역할·확인 정책). 운영 이름(`homestamp-ops`, `homestamp-photos`, `homestamp-web` 역할)이 plan에 나오면 멈춘다
4. 별도 apply 승인 → `terraform apply audit.tfplan`

## 버킷 정책 확인 (apply 직후, 사진 개발 역할 세션)
시험 키는 `audit/deletions/qa-policy-<시각>.json`(내용 `{}`). 지울 수 없으니 destroy 때 함께 사라진다.
1. `If-None-Match` 없는 PUT → 403
2. `--if-none-match '*'` 첫 PUT → 200
3. 같은 키 두 번째 → 412
4. DELETE → 403
5. 사진 역할로 HeadObject → 403(읽기 없음), 확인 역할로 HeadObject → 200

## QA에서 앱 켜기 (#847 S8)
격리 QA 앱에 다음을 더한다(`PHOTO=s3`와 함께. 사진 S3 클라이언트가 있어야 감사 쓰기도 생긴다):
`--app.audit-write.bucket=homestamp-audit-dev --app.audit-write.worker.enabled=true --app.audit-write.worker.interval-ms=10000`
- 정상: 탈퇴·수신 거부 해제 뒤 `state.outbox` `AUDIT_WRITE` → `DONE`, 객체 1개(체크섬 SHA-256)
- 412 확인: 같은 줄을 다시 쓰게 만든 경우만. 확인 역할 15분 세션의 env 세 개를 일회성 컨테이너에만 넘겨 `--audit-write-confirm=<줄 ID>` → `MATCH` 종료 0(런북 `DB-보관-삭제.md` "삭제 기록 파일 412 확인")

## 정리
**사진 개발 버킷(`infra/terraform-dev/photos`)보다 먼저** destroy한다. 이 폴더의 쓰기 정책이 사진 개발 역할에 붙어 있어서, 역할이 먼저 지워지면 이 폴더 destroy가 정책을 찾지 못한다. state는 이 폴더의 로컬 파일이라 사진 폴더·운영 state(`homestamp-ops`)와 섞이지 않는다.
`terraform destroy -var aws_account_id=<12자리> -var expires_on=<날짜>` 한 번.
버킷 정책이 먼저 지워지고(정책을 지우는 권한은 거부 대상이 아님) 그 뒤 `force_destroy`가 객체와 이전 판을 지운다.
사진 역할에 붙인 쓰기 정책도 함께 지워진다. 끝나면 `aws s3api head-bucket --bucket homestamp-audit-dev`가 404인지 본다.
