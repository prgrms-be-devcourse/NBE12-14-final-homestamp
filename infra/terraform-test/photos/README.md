# 사진 파일 삭제 시험 환경 (#618 · #622)

**첫 운영 배포(v0.2 `disabled` 판) 전에** 사진 파일 삭제(`S3_DELETE` 작업자, #622)를 **실제 S3에서** 확인하려고 잠깐 만들고 같은 날 지우는 버킷 하나와 역할 하나다. 운영 Terraform(`infra/terraform`)과 **state·자원·권한을 나눈** 따로 만든 루트 모듈이다.

- **만드는 것(apply)은 사용자 승인 뒤**에만 한다. 이 폴더를 머지해도 아무것도 생기지 않는다
- 운영 사진 버킷·운영 앱 역할(`iam_web.tf`)·SSM·운영 DB·운영 비밀값을 쓰지 않는다
- 실제 사람 사진을 넣지 않는다. 만든 이미지(단색 PNG·JPEG 몇 KB)와 가짜 회원·호실만

## 만드는 것 (plan: 9개 추가, 바꾸거나 지우는 것 없음)

| 자원 | 이름 | 설정 |
|---|---|---|
| S3 버킷 | `homestamp-photos-test-<run_id>` | 운영 사진 버킷과 같은 보호: 공개 차단 4개 모두, 객체 소유권 `BucketOwnerEnforced`(ACL 끔), 기본 암호화 SSE-S3, **버전 관리 꺼짐**(지운 파일이 정말 사라지는지 시험), TLS 아닌 요청 거부 정책. 수명 주기 **모든 객체 1일 만료**·덜 끝난 업로드 1일 정리. CORS 없음(브라우저 업로드는 시험하지 않음, 시험 2는 스크립트). `force_destroy`(시험용만, destroy가 남은 객체까지 지움) |
| IAM 역할 | `homestamp-photos-test-runner-<run_id>` | 맡는 쪽은 팀 IAM 사용자, 세션 이름이 **한 사람의 GitHub 아이디**(`runner_session_name`)일 때만(운영 역할 `iam_ops.tf`와 같은 방식. 공용 키라 남의 이름을 적는 것은 막지 못함, 04 8장). 세션 최대 1시간 |
| 역할 정책 | `homestamp-photos-test-runner` | 운영 앱 역할의 사진 권한과 같은 모양을 **이 버킷에만**: `pending/*`·`photos/*`에 `PutObject`·`GetObject`·`DeleteObject`, `ListBucket`은 `pending/`만. 버킷 정책을 바꾸는 권한은 주지 않는다(시험 5는 사람이 한다) |

- **계정·리전**: 과정 계정(`allowed_account_ids`로 다른 계정이면 멈춤), 운영과 같은 `ap-northeast-2`
- **만드는 권한**: 팀 IAM 사용자 키로 만든다. 과정 계정에서 IAM 역할 생성은 허용됨(04 과정 확인 1·2, 운영 역할·앱 역할도 같은 방식). plan·apply·destroy 모두 운영 state·운영 역할을 쓰지 않는다
- **태그**: `Team`·`Project`·`ManagedBy` + `Purpose=photo-erase-test`, `Expires=<정리할 날>`(잊은 자원을 찾는 근거)
- **state**: 이 폴더의 로컬 `terraform.tfstate`(backend 없음, gitignore). 운영 state(`homestamp-ops/tfstate/homestamp.tfstate`)와 섞이지 않는다. 한 사람이 만들고 그 사람이 지운다
- **비용**: 저장 몇 KB × 하루, 요청 수천 번 안쪽 → 1센트 미만. 버전 관리 꺼짐이라 이전 버전 비용 없음, IAM은 무료

## 한계와 경계

- **신원**: 과정이 팀원 모두에게 같은 IAM 키를 줬다(decisions 2026-11-15). 세션 이름 조건은 "그 이름을 적은 세션만"을 뜻할 뿐 **개인을 인증하지 않는다**. 키를 가진 팀원 누구나 그 이름을 적으면 맡을 수 있고, CloudTrail에도 입력한 이름만 남는다. 그래서 시험은 한 사람이 정한 시간에만 하고, 역할은 같은 날 지운다
- **운영 자원에 닿지 않음**: 역할 정책의 자원은 모두 `aws_s3_bucket.test.arn`(이 시험 버킷)과 그 `pending/*`·`photos/*`뿐이다. 운영 사진 버킷·운영 버킷·SSM·RDS·KMS 권한이 없고, 운영 두 버킷의 정책에는 이 역할에 허용을 주는 문장이 없다(TLS 거부와 S3 접근 로그 서비스 허용뿐). 이 모듈은 운영 state·운영 자원을 참조하지 않는다(data는 로컬 정책 문서뿐)
- **AWS 호출**: plan은 provider의 계정 확인(`sts:GetCallerIdentity`) 말고 AWS를 읽지 않는다(로컬 state, data 원본 없음). apply·destroy만 자원을 만들고 지운다

## 승인 나누기

| 단계 | 하는 일 | 승인 |
|---|---|---|
| 1. 실제 plan | 팀 키로 `terraform plan`(읽기만). 9 추가·0 변경·0 삭제와 이름을 #618에 남김(계정 번호·ARN 가림) | 사용자 승인 1 |
| 2. apply | 버킷·역할 9개 만들기 | plan을 본 뒤 사용자 승인 2 |
| 3. 시험 | 역할 세션(1시간)으로 로컬 앱 시험, 가짜 이미지만 | 2에 포함 |
| 4. destroy·확인 | 같은 날 지우고 버킷·역할 없음 확인 | 2에 포함(꼭 함) |

## 순서

- **계정 막기가 실제로 막으려면**: `allowed_account_ids`는 tfvars의 번호와 지금 자격 증명의 계정을 비교할 뿐이다. 번호를 지금 셸의 `sts get-caller-identity`로 채우면 다른 계정이어도 그대로 통과한다(2026-11-30 실제 plan 때 노트북 기본 프로필이 개인 계정이라 한 번 그렇게 됐고, 운영 자원이 없고 403이 나서 알아챔. plan만이라 만든 것은 없음). 번호는 과정 계정 번호를 따로 알고 있는 곳에서 옮기고, 셸에는 과정 팀 키 프로필을 명시한다(`export AWS_PROFILE=homestamp`, 프로필 이름은 각자 설정). plan 전에 `aws iam get-user --user-name devcos-team07`이 답하는지로 과정 계정인지 한 번 더 본다

```sh
cd infra/terraform-test/photos
export AWS_PROFILE=homestamp   # 과정 팀 키 프로필. 기본 프로필을 믿지 않는다
cat > terraform.tfvars <<'EOF'      # gitignore. 계정 번호·ARN은 저장소·이슈에 적지 않는다
aws_account_id       = "<12자리>"
runner_session_name  = "<시험하는 사람의 GitHub 아이디>"
run_id               = "<YYYYMMDD>"
expires_on           = "<YYYY-MM-DD, 다음 날>"
EOF
terraform init
terraform plan -out=test.tfplan       # 읽기만(자원을 만들지 않음, 로컬 state). 9개 추가·0 변경·0 삭제인지 본다 → 자원 목록·요약만 #618에 남기고 승인을 받는다(계정 번호·ARN은 가림)
terraform apply test.tfplan           # 승인 뒤에만
```

시험하는 동안 자격 증명은 시험 역할의 짧은 세션만 쓴다(장기 키·운영 역할을 쓰지 않음).

```sh
aws sts assume-role --role-arn "$(terraform output -raw runner_role_arn)" --role-session-name <자기 GitHub 아이디> --duration-seconds 3600
# 받은 세 값을 AWS_ACCESS_KEY_ID·AWS_SECRET_ACCESS_KEY·AWS_SESSION_TOKEN으로(셸에만, 파일에 쓰지 않음)
export PHOTO_S3_BUCKET="$(terraform output -raw bucket)" PHOTO_S3_REGION=ap-northeast-2
```

끝나면 **같은 날** 팀 키로 돌아와서(다른 셸이어도 된다):
```sh
# 시험 역할 세 값이 셸에 있으면 AWS_PROFILE보다 먼저 쓰인다(시험 역할로 apply·destroy가 돌면 거부되거나 자원이 남음)
unset AWS_ACCESS_KEY_ID AWS_SECRET_ACCESS_KEY AWS_SESSION_TOKEN
export AWS_PROFILE=homestamp
aws sts get-caller-identity --query Arn --output text   # 팀 IAM 사용자(:user/…)여야 한다. assumed-role이면 멈춤(계정 번호는 적지 않음)
```
```sh
terraform destroy                     # 객체·버킷·역할을 모두 지운다
aws s3api head-bucket --bucket homestamp-photos-test-<run_id>   # 404면 끝
```
결과(버킷 없음·역할 없음)를 #618에 남긴다. state를 잃었으면 태그 `Purpose=photo-erase-test`로 찾아 콘솔에서 지운다(객체는 하루 뒤 이미 사라져 있다).

## 확인할 것 (#618)

### 시험 앱 설정 (실제 사진 서비스·작업자)

기본값으로 띄우면 시험이 S3를 타지 않는다: `photo.service`가 없으면 `FakePhotoService`(메모리, `matchIfMissing`)이고, `app.photo-erase.worker.enabled`는 기본 `false`(prod 구역만 `true`). 그러면 3의 "두 키 404"가 작업자가 아니라 애초에 올라가지 않아서 나올 수 있다. 그래서 로컬 앱(격리 PostgreSQL, 가짜 문자)을 **운영 사진 설정과 같게** 명시해 띄운다.

```sh
# 시험 역할 세션(위 순서)과 PHOTO_S3_BUCKET·PHOTO_S3_REGION을 넣은 셸에서. 앱 jar는 시험 SHA로 빌드(2026-12-01: `c9437131` = dev `c7ecf697`(#687 포함) + #681 Draft)
java -jar back.jar --spring.profiles.active=local --spring.docker.compose.enabled=false \
  --spring.datasource.url=<격리 PostgreSQL> \
  --photo.service=jpa --app.photo-erase.worker.enabled=true --app.photo-erase.worker.paused=false
```

- **시작 확인(1 앞)**: 시작 로그에 "사진 파일 삭제 작업자가 꺼져 있음"·"멈춰 있음"(`S3DeleteWorkerOffWarning`)이 **없고**, Flyway가 격리 DB에 V36까지 적용했는지 본다. `photo.service=jpa`가 아니면 아래 2의 DB 확인이 실패한다(가짜는 DB에 쓰지 않음)
- **가짜로 통과하지 않게**: 결과는 앱 응답만 보지 않고 **DB 줄과 S3 객체**로 본다. 사진은 격리 DB `record.photo` 줄, 지우기는 `state.outbox`의 `S3_DELETE` 줄(`DONE`·시도 수), 파일은 `aws s3api head-object`(있으면 200, 지워지면 404). 없는 키의 404는 **팀 키**로 본다: 시험 역할은 `photos/` 목록 권한이 없어 없는 키에 403을 받는다(2026-12-01 실제 확인). 같은 셸의 자격 증명이 시험 역할인지는 `aws sts get-caller-identity`의 역할 이름으로 본다(계정 번호는 적지 않음)
- 운영 버킷·운영 DB·운영 SSM은 쓰지 않는다. 버킷은 `PHOTO_S3_BUCKET`(이 시험 버킷)뿐이다

결과는 #618에 표로 남기고, 끝나기 전까지 실제 S3·작업자 경합은 **미검증**으로 둔다. **2~10은 같은 날 한 번에** 한다: 객체가 하루 뒤 만료되므로 날을 넘기면 3·5의 "키 없음"이 작업자 때문인지 만료 때문인지 가를 수 없다.

| # | 확인 | 기대 |
|---|---|---|
| 0 | 위 "시작 확인": 작업자 꺼짐·멈춤 로그 없음, 자격 증명이 시험 역할 | 둘 다 맞아야 1부터 |
| 1 | 건너뛰던 실제 S3 시험 4개: `cd back && ./gradlew test --tests '*S3UploadPostSignerS3Test' --tests '*PhotoObjectRepositoryS3Test'` | 4개 통과(건너뜀 0) |
| 2 | 스크립트로 올리기: 로컬 앱 API로 업로드 표를 받아 그 presigned POST 필드를 **바꾸지 않고** `curl --form-string`으로 보냄 → 사진 등록 API로 제출 | `photos/`에 원본·썸네일 두 키(`head-object` 200), presigned GET으로 받아짐, 격리 DB `record.photo`에 줄 |
| 2c | **겹친 제출**(#687): 같은 업로드 표를 두 요청이 동시에 제출(같은 멱등 키 둘, 다른 행동 둘) | 사진 카드는 하나(`record.photo.upload_original_key` 하나). 진 시도의 복사본(`photos/…/attempt-<시도>/…`)과 그 시도의 확인 줄(`ORPHAN_CHECK`, 대기)은 **남아 있음**(`head-object` 200). 고아 정리 작업자(#710)는 꺼져 있고 #554 sweep도 없으므로 지워지지 않는 것이 기대값이다 |
| 2b | **앱 재시작 뒤 보존**: 앱을 멈췄다 같은 설정으로 다시 띄우고 같은 사진을 API로 조회 | 사진·메타데이터 그대로, 새 presigned GET으로 받아짐(가짜 서비스면 여기서 사라짐) |
| 3 | 개인정보 사진 지우기 → 작업자 한 번(1일 만료 전, 2와 같은 날 끝냄) | 두 키 `HEAD` 404, 줄 `DONE`, 사진 카드·지문값은 남음(PHO-5b) |
| 4 | 지우기 전에 받아 둔 **기존 주소**로 다시 받기, API로 다시 조회 | 403/404, 응답에 주소 없음·`erased` |
| 5 | 일부 실패·다시 시도: 사람이 **팀 IAM 키로** 버킷 정책에 썸네일 키 `DeleteObject` 거부 문장을 더함(아래 "시험 5의 자격 증명") | 원본만 지워지고 줄은 대기, 시도 수·다음 시각이 늘어남(1m → 2m…). 거부를 풀면 다음 실행에 둘 다 없음·`DONE`(없는 키 지우기는 성공) |
| 6 | 잘못된 키: payload가 `photos/` 밖인 줄 | 지우지 않고 `FAILED`, `homestamp.photo.erase.failed` 1 |
| 7 | 멈춘 줄 다시 가져가기: 지우는 중(`SENDING`)에 앱을 멈추고 `app.outbox.recovery.stale-after`를 짧게(시험만) | 다른 앱이 다시 가져가 `DONE` |
| 8 | **두 앱 동시 실행**(블루/그린 겹침): 같은 DB·버킷에 앱 둘, 지우기 20건 | 줄마다 `DONE` 한 번, `FAILED` 0, 두 앱 로그의 처리 줄 ID가 겹치지 않음(`SKIP LOCKED`). 겹쳐도 지우기는 같은 결과(이미 없는 키는 성공) |
| 9 | 멈춤: 한쪽 앱만 `paused=true` | 그 앱은 줄을 가져가지 않고 `worker.off = 1`, 다른 앱이 처리 |
| 10 | 개인정보: 시험 뒤 버킷 목록 | 만든 이미지 말고 다른 객체가 없음. destroy 뒤 버킷 없음 |

- **#554와 구분**: 2c에서 남은 복사본은 시험 버킷을 통째로 지우는 destroy로 사라진다. 이것은 시험 정리일 뿐 **제품의 고아 사진 정리(#554, 작업자 #710)가 된 것으로 보지 않는다**. 그 기능은 #710이 C sweep과 함께 켜진 뒤 따로 시험한다
- **실제 개인정보 사진을 쓰지 않는다**: 이미지는 시험 스크립트가 만든 1×1 JPEG 변형뿐이다

### 시험 5의 자격 증명

시험 역할에는 `PutBucketPolicy`가 없다(일부러 주지 않음). 그래서 **시험 5만** 팀 IAM 사용자 키로 하고, 나머지는 시험 역할 세션만 쓴다. 정책을 바꾸기 전과 되돌리는 `terraform apply` 전에 팀 키로 돌아온다:
```sh
# 시험 역할 세 값이 셸에 있으면 AWS_PROFILE보다 먼저 쓰인다(시험 역할로 apply·destroy가 돌면 거부되거나 자원이 남음)
unset AWS_ACCESS_KEY_ID AWS_SECRET_ACCESS_KEY AWS_SESSION_TOKEN
export AWS_PROFILE=homestamp
aws sts get-caller-identity --query Arn --output text   # 팀 IAM 사용자(:user/…)여야 한다. assumed-role이면 멈춤(계정 번호는 적지 않음)
```
- 정책을 올린 뒤 바로 지우면 거부가 아직 반영되지 않았을 수 있다(2026-12-01 1회차). 거부 문장에 없는 탐침 키를 하나 더 넣어 시험 역할의 `delete-object`가 여러 번 연속 `AccessDenied`인지 본 뒤 잠시 더 기다리고 지운다
- 버킷 정책은 통째로 바뀐다. 지금 정책을 `aws s3api get-bucket-policy`로 받아 **`DenyInsecureTransport` 문장을 그대로 둔 채** 썸네일 키 하나에 대한 `s3:DeleteObject` 거부 문장(주체는 시험 역할)만 더해 올린다
- 확인이 끝나면 바로 `terraform apply`(같은 설정, 정책을 Terraform 값으로 되돌림)로 거부를 풀고 6부터 잇는다. 시간이 모자라면 되돌리지 않고 바로 `terraform destroy`
- 시험 5를 하는 동안의 거부 문장은 이 시험 버킷에만 걸리고 운영 버킷 정책은 보지도 바꾸지도 않는다

## 실행 기록 (2026-12-01, 한 번 실행하고 정리함, 다시 하지 않음)

- 시험 SHA `c943713163c536a45932cce2320105c50d2814c3`(dev `c7ecf697` + #681), `run_id` 20261201. plan 9 추가 → apply → 시험 → 같은 날 destroy 9
- 정리 확인: state 0, 버킷 `head-bucket` 404, 역할 `NoSuchEntity`, 같은 접두 버킷·역할 0, 로컬 앱·컨테이너 0. 운영 버킷·IAM·SSM·DB는 건드리지 않음
- 시험 1: **원본 3/4**. `PhotoObjectRepositoryS3Test`가 문맥을 띄우지 못함(축소 문맥에 `Duration` 변환기 없음, #555). 커밋하지 않은 임시 시험 설정 수정 뒤 같은 버킷에서 4/4. 수정은 #720
- 시험 5: **1회차 실패, 2회차 통과**. 1회차는 거부 문장을 넣고 1~10초 안에 지워 정책이 아직 반영되지 않았다(두 파일 모두 지워짐). 2회차는 탐침 키 거부를 3번 연속 확인하고 60초 더 기다린 뒤 지움 → 원본만 지워지고 줄 대기, 재시도 간격 20s→40s(시험만 `retry=20s`). **정책 복구 apply를 두 번 했다**(회차마다). 두 번 모두 plan이 `aws_s3_bucket_policy.test` 제자리 변경 1건뿐일 때만 apply
- 시험 7: **DB 상태 모사**(줄을 `SENDING`·11분 전으로 바꿔 다른 앱이 다시 가져가는지). 지우는 중 프로세스를 실제로 강제 종료한 시험이 아니다
- 시험 2c: 사진 카드 하나, 진 시도의 복사본·`ORPHAN_CHECK` 줄은 남음. **#554(고아 사진 정리)는 여전히 미완성**이다: 남은 복사본은 시험 버킷 destroy로만 사라졌다
- 그 밖(0·2·2b·3·4·6·8·9·10) 통과. 결과 표: #647 댓글(2026-12-01)
- 이 시험은 반복하지 않는다. 다음 실제 S3 시험(#554·#710 sweep 등)은 새 승인으로 한다

## 하지 않는 것

운영 버킷에서 시험, 운영 앱 역할·버킷 정책 변경, 실제 사진, 운영 SSM·비밀값, 승인 없는 apply
