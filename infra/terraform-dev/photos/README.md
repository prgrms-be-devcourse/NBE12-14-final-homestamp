# 개발·통합 QA용 사진 버킷 (`homestamp-photos-dev`)

로컬 백엔드 + 로컬 DB + 로컬 화면(Vite)에서 **실제 S3**로 사진 올리기·다시 보기·썸네일·원본·지우기를 확인한다.
`infra/terraform-test/photos`(#647, 하루짜리 삭제 시험)를 바탕으로 개발 기간에 맞게 바꾼 것이다.

> **과정 담당자 허락 전에는 plan·apply하지 않는다.** 운영 버킷은 `homestamp-photos`·`homestamp-ops` 두 개만 허락받았고, 이 버킷은 추가 자원이다.

## 만드는 것 (plan: 10개 추가, 바꾸거나 지우는 것 없음)

| 주소 | 뜻 |
|---|---|
| `aws_s3_bucket.dev` | 버킷 `homestamp-photos-dev`, `force_destroy`(정리 때 남은 사진까지) |
| `aws_s3_bucket_public_access_block.dev` | 공개 접근 4가지 모두 막음 |
| `aws_s3_bucket_ownership_controls.dev` | ACL 끔(`BucketOwnerEnforced`) |
| `aws_s3_bucket_server_side_encryption_configuration.dev` | SSE-S3 |
| `aws_s3_bucket_versioning.dev` | 꺼짐(지운 파일의 이전 판이 남지 않게) |
| `aws_s3_bucket_lifecycle_configuration.dev` | `pending/` 1일 만료(운영과 같음), 끝나지 않은 멀티파트 1일. **`photos/`는 만료 없음** |
| `aws_s3_bucket_cors_configuration.dev` | `http://localhost:5173`에서 `POST`·`GET`·`HEAD`, 응답 `ETag` |
| `aws_s3_bucket_policy.dev` | TLS 아닌 요청 거부 |
| `aws_iam_role.dev` | `homestamp-photos-dev`. 팀 IAM 사용자가 목록의 세션 이름으로만 맡음, 최대 4시간 |
| `aws_iam_role_policy.dev` | 이 버킷 `pending/*`·`photos/*`의 Put·Get·Delete, `ListBucket`은 `pending/`만 |

EC2·RDS·Lambda·KMS 키·장기 액세스 키는 만들지 않는다. 운영 버킷·운영 DB·SSM·Secret 권한은 없다.

## 운영과의 경계
- **state**: 이 폴더의 로컬 `terraform.tfstate`(backend 블록 없음, `.gitignore`). 운영 state(S3 `homestamp-ops`)와 따로다. 한 사람(D)만 이 폴더에서 apply·destroy한다
- **계정 막기**: `allowed_account_ids`는 tfvars 번호와 지금 자격 증명 계정을 비교할 뿐이다. 번호는 과정 안내에서 옮겨 적는다(지금 셸의 `sts get-caller-identity`로 채우면 다른 계정이어도 통과한다, #647 README "순서")
- **이름 고정**: 버킷·역할 이름이 코드에 박혀 있어 변수로 운영 이름을 가리킬 수 없다
- **한계**: 공용 팀 키라 세션 이름은 기록용이지 신원 증명이 아니다(04 8장)

## 여러 사람이 한 버킷을 쓸 때
- **키가 겹치지 않는다**: 사진 키는 `pending/{호실}/…`·`photos/{room_record_id}/…`이고 호실·기록 ID가 UUID라 각자 로컬 DB가 달라도 부딪히지 않는다(`Photo.requireRoomPhotoKey`)
- **다른 사람 파일을 지우지 않는다**: 삭제 작업자(`S3_DELETE`)와 고아 확인 작업자(`ORPHAN_CHECK`)는 버킷 목록을 훑지 않고 **자기 DB의 줄에 적힌 키만** 지운다. 그래서 접두어를 따로 나눌 필요가 없다(나누려면 키 규칙 코드를 바꿔야 한다)
- **DB는 공유되지 않는다**: 버킷만 같고 회원·호실·사진 카드는 각자 로컬 DB다. 임대인·임차인 사이의 사진 보기는 **한 백엔드에 두 브라우저**(또는 한 브라우저 + 시크릿 창)로 두 계정을 써서 본다. 다른 팀원 백엔드의 사진은 보이지 않는다
- **로컬 DB를 지우면** 그 DB의 `photos/` 파일은 버킷에 남는다(가리키는 카드가 없어짐). 개발 끝의 destroy가 함께 지운다
- **위 두 줄은 정상 동작에서 부딪히지 않는다는 근거일 뿐, 사람 사이 접근을 막지는 않는다**: 역할 하나를 모두가 함께 맡고, 그 역할은 버킷의 `pending/*`·`photos/*` 전체를 읽고 쓰고 지울 수 있다. 그래서 역할 자격 증명이 있는 사람(이나 잘못 설정한 앱)은 다른 사람·다른 환경의 파일을 읽거나 지울 수 있다. 팀원별 접두어 격리는 하지 않는다(키 규칙 코드 변경이 필요하고, 시험 사진만 쓰는 개발 버킷이라 받아들임)
- **우선 방식**: 통합 QA는 한 백엔드·한 DB에서 여러 계정을 쓴다. C 등 다른 사람이 같은 기간에 쓰면 정리 범위(자기 `room_record_id` 접두어만 지움)를 먼저 맞춘다
- **회차 정리**: 이번 DB의 호실만 `aws s3 rm s3://homestamp-photos-dev/photos/<room_record_id>/ --recursive`. 버킷 전체 지우기는 개발 끝 destroy만

## 순서 (D, 과정 허락 + 사용자 승인 뒤)
```sh
cd infra/terraform-dev/photos
export AWS_PROFILE=homestamp   # 과정 팀 키 프로필. 기본 프로필을 믿지 않는다
unset AWS_ACCESS_KEY_ID AWS_SECRET_ACCESS_KEY AWS_SESSION_TOKEN
cat > terraform.tfvars <<'EOF'
aws_account_id = "<과정 계정 번호 12자리>"
expires_on     = "<개발·QA 끝나는 날 YYYY-MM-DD>"
EOF
terraform init -input=false -lockfile=readonly
terraform plan -input=false -out=dev.tfplan        # 승인 1: 10 to add, 0 change, 0 destroy, 주소가 위 표와 같다
terraform apply -input=false dev.tfplan            # 승인 2
terraform output -raw bucket; terraform output -raw dev_role_arn | sed -E 's/[0-9]{12}/<acct>/'
```

## 팀원 연결 (로컬 백엔드 + 실제 S3)
먼저 `docs/setup.md` 7장대로 로컬 실행이 되는지 본다(Docker Desktop 켜기, `cd back && ./gradlew bootRun`, `cd front && npm run dev`).

1. **역할 맡기**(4시간, 값은 셸에만. 파일·채팅에 쓰지 않는다). Mac·Linux·Git Bash:
   ```sh
   export AWS_PROFILE=homestamp
   eval "$(aws sts assume-role --role-arn arn:aws:iam::$(aws sts get-caller-identity --query Account --output text):role/homestamp-photos-dev \
     --role-session-name <내 GitHub 아이디> --duration-seconds 14400 \
     --query 'Credentials.[AccessKeyId,SecretAccessKey,SessionToken]' --output text \
     | awk '{print "export AWS_ACCESS_KEY_ID="$1" AWS_SECRET_ACCESS_KEY="$2" AWS_SESSION_TOKEN="$3}')"
   unset AWS_PROFILE
   aws sts get-caller-identity --query Arn --output text | sed -E 's/[0-9]{12}/<acct>/'
   ```
   정상: `arn:aws:sts::<acct>:assumed-role/homestamp-photos-dev/<내 아이디>`
   (Windows PowerShell은 같은 `assume-role`의 세 값을 `$env:AWS_ACCESS_KEY_ID` 등으로 넣는다)
2. **같은 셸에서 백엔드**(로컬 DB는 compose가 같이 띄움, 문자는 가짜라 인증번호가 로그에 나온다):
   ```sh
   export PHOTO_S3_BUCKET=homestamp-photos-dev PHOTO_S3_REGION=ap-northeast-2
   cd back && ./gradlew bootRun --args='--photo.service=jpa --app.photo-erase.worker.enabled=true --app.photo-erase.worker.paused=false --app.orphan-check.worker.enabled=true'
   ```
   - `photo.service`를 빼면 가짜(메모리) 사진 창구가 떠서 S3를 타지 않는다
   - 시작 로그에 "사진 파일 삭제 작업자가 꺼져 있음"·"멈춰 있음"이 없어야 한다
3. **다른 셸에서 화면**: `cd front && npm run dev` → 브라우저 `http://localhost:5173` (주소를 바꾸면 CORS에 걸린다. `127.0.0.1`도 다른 주소다)
4. **확인**: 가입(로그의 인증번호) → 호실 만들기 → 점검·수리 등 행동에 사진 올리기 → 새로고침·다시 로그인 뒤 썸네일·원본 → 지우기. 상대 계정은 시크릿 창으로
5. **자격 증명 만료(4시간)**: S3 호출이 `ExpiredToken`으로 실패한다. 백엔드를 끄고 1번부터 다시 한 뒤 2번으로 다시 띄운다(환경 변수는 시작할 때만 읽는다)
6. **정리**: 내 로컬 데이터만 지우려면 `cd back && docker compose down -v`(되돌릴 수 없음). 버킷의 파일은 개발 끝 destroy가 지운다

하지 않는 것: 운영 자격 증명·운영 SSM 값 쓰기, 실제 개인정보 사진, 대량 업로드·부하·장애 주입, `homestamp-photos`(운영)로 `PHOTO_S3_BUCKET` 바꾸기(이 역할에는 권한이 없어 실패한다).

## 끝낼 때 (D, 승인 뒤)
```sh
cd infra/terraform-dev/photos
export AWS_PROFILE=homestamp; unset AWS_ACCESS_KEY_ID AWS_SECRET_ACCESS_KEY AWS_SESSION_TOKEN
terraform state list                      # 위 표의 10개이고 주소가 모두 .dev인지(운영 주소가 있으면 멈춤)
terraform plan -destroy -input=false -out=destroy.tfplan   # 0 add, 0 change, 10 destroy
terraform apply -input=false destroy.tfplan
aws s3api head-bucket --bucket homestamp-photos-dev   # 404(Not Found)면 끝
aws iam get-role --role-name homestamp-photos-dev     # NoSuchEntity면 끝
```
열린 4시간 세션은 역할을 지우면 다음 호출부터 거절되지만, 끝나기 전에 팀에 알려 앱을 끄게 한다.

## 비용 (추정, 실제 비용은 Cost Explorer로 따로)

단가 출처: AWS 공개 가격 파일 `pricing.us-east-1.amazonaws.com/offers/v1.0/aws/AmazonS3/current/ap-northeast-2/index.json`(게시 2026-11-29) — 저장 $0.025/GB-월(첫 50TB), PUT·COPY·POST·LIST $0.0045/1,000, GET 등 $0.0035/10,000. 인터넷 전송 단가는 이 파일에 없어 미확인(과정 SCP가 Pricing API를 막음)
`docs`에 적힌 사진 한도(원본 10MB 이하)를 바탕으로 넉넉하게 잡은 값이다. 단가는 서울 리전 S3 Standard 공개 요금 기준이며 허락 요청 전에 AWS 요금 페이지로 다시 본다.

| 항목 | 가정 (30일, 4명) | 단가(서울, 확인 필요) | 추정 |
|---|---|---|---|
| 저장 | 사진 1,000장 × (원본 ~3MB + 썸네일 ~0.1MB) ≈ 3GB | $0.025/GB-월 | ~$0.08 |
| 쓰기(POST·PUT·COPY·LIST) | 장당 ~4회(원본·썸네일 올리기 + 복사 2) ≈ 4,000회 | $0.0045/1,000 | ~$0.02 |
| 읽기(GET·HEAD) | 썸네일·원본 보기 + 검사 ≈ 20,000회 | $0.00035/1,000 | ~$0.01 |
| 지우기(DELETE) | — | 무료 | $0 |
| 인터넷으로 나가는 전송 | 보기 ≈ 8GB | 미확인(알려진 값: 계정 전체 월 100GB 무료, 넘으면 약 $0.126/GB) | $0 (무료 한도를 다른 팀이 다 썼으면 ~$1) |
| IAM 역할·정책 | 2개 | 무료 | $0 |
| **합계** | | | **약 $0.1/월, 넉넉히 잡아도 $1.5 이하** |

이 표는 추정이다. 실제 비용은 Cost Explorer(서비스 S3, 태그 `Purpose=photo-dev`로 거르려면 비용 할당 태그 활성화가 필요하고 그건 하지 않는다)로 따로 보고, 추정과 실제를 나눠 적는다.
