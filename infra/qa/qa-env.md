# 통합 QA 격리 환경 (A 세션용)

D가 준비·총괄, A 세션이 시험한다. 이 PC(D 노트북) 안에서만 돈다. 운영 DB·Secret·SOLAPI·운영 버킷은 쓰지 않는다.
스크립트 폴더: `Q=<저장소>/infra/qa` (원본 체크아웃에서 돌린다. 실행 대상은 `.claude/worktrees/qa-dev`에 따로 받는다)

## 0. 실행 대상 기록 (회차마다 `~/hs-qa/version.txt`)
```
commit = <dev 커밋 전체 해시> <제목>
started = <시각>
options = PHOTO=… QA_WIDE=… QA_NIGHT=… QA_V03=…
fake_solapi = <브랜치 기준 커밋> + 작업 중 변경(n개 파일)
```
- 지금 준비 확인한 커밋: `3251dbe4` (#841). **통합 QA 본 회차는 핵심 PR 병합 뒤 최신 dev로 다시 띄우고, 그 커밋으로 고정**한다: `QA_REF=<커밋> bash $Q/qa-up.sh`
- 같은 회차 안에서 다시 띄울 때도 같은 `QA_REF`를 준다(안 주면 그때의 최신 dev를 받아 섞인다)

## 1. 켜기·끄기
| 명령 | 뜻 |
|---|---|
| `QA_REF=<커밋> bash $Q/qa-up.sh` | 커밋 고정, 빈 QA DB, 가짜 솔라피, 백엔드, 프론트 (30초~2분) |
| `bash $Q/qa-down.sh` | 모두 끄고 QA DB는 **멈추기만**(데이터 남음) |
| `RESUME=1 bash $Q/qa-up.sh` | 남은 QA DB로 이어서 켜기(남은 DB가 있으면 이것 없이는 시작하지 않음) |
| `RESET=1 bash $Q/qa-down.sh` | 덤프(`~/hs-qa/db-<시각>.sql.gz`)를 남기고 QA DB 삭제. 지우기 전에 결과를 남길지 먼저 정한다 |

옵션(같이 줄 수 있음. **값이 정확히 1일 때만 켜짐**, `0`·빈 값은 꺼짐)
| 옵션 | 언제 |
|---|---|
| `QA_WIDE=1` | 가입을 많이 하거나 seed를 쓸 때. 업무 문자 하루 한도 3가지(전체 40 중 인증 몫 10을 뺀 30, 받는 번호당 5, 보낸 계정당 20)를 사실상 없앤다. 인증 문자의 번호당 하루 5통(`verification.daily.phone`)은 그대로 |
| `QA_NIGHT=1` | 21:00~08:00에 업무 문자까지 볼 때(밤 보류를 04:00~04:01로) |
| `QA_V03=1` | 재통지·미확인 적용·정산 자동 마감 작업자 켬(운영은 v0.2까지 꺼짐, v0.3 최종 릴리스부터 켬 #965) |
| `PHOTO=s3` | 개발 버킷 사용(5장. 과정 허락 + apply 뒤에만) |

시나리오별로 옵션을 따로 정한다(정책 시험이라고 모두 끄지 않고, 그 시나리오가 보는 정책만 운영과 같게 둔다)
| 시나리오 | QA_WIDE | QA_NIGHT | QA_V03 | 시간 |
|---|---|---|---|---|
| #848 C3 하루 한도 (가)(나)(다) | **끔**(운영 값으로 셈) | 낮이면 끔, 21시 뒤면 켬 | 무관 | 그대로 |
| #848 C2 다시 보내기 상한(B2·B3) | 무관(한도에 안 닿게 새 계정) | 낮이면 끔, 21시 뒤면 켬 | 무관 | 그대로 |
| #848 A4 밤 문구 "아침에 보낼게요"(#873 전 판은 "내일 아침에 보낼게요") | 무관 | **끔**(21~08시에) | 무관 | 실제 밤 시각에 |
| #848 B12, #847 S5, #848 A8 (기다림·자동 마감) | 무관 | 무관 | **켬** | QA DB 시각 당김(D) |
| 그 밖 기능 흐름 | 켬 가능 | 켬 가능 | 필요할 때 | 그대로 |
- 시각을 당긴 결과(작업자가 다음 판에 처리)와 실제 스케줄러가 제 시각에 처리한 결과는 따로 적는다. 시각 당김은 "기한이 지난 줄을 작업자가 처리하는지"만 보여 준다
- 한도 시험 결과는 `version.txt`의 options 줄과 함께 적는다(QA_WIDE=1로 잰 숫자는 한도 근거가 아니다)

정상 출력 끝줄: `준비됨: 화면 http://localhost:5173 ...`
멈춤: `포트 … 이미 쓰는`(다른 bootRun·npm run dev 끄기) · `AWS_PROFILE`·`AWS 자격 증명이 셸에 있어요`(unset) · `백엔드가 안 떴어요`(`tail -50 ~/hs-qa/app.log`)

## 2. 주소·포트·접속
| | 값 |
|---|---|
| 화면 | `http://localhost:5173` (반드시 `localhost`. `127.0.0.1`이면 쿠키·Origin·CORS가 달라짐) |
| API·Swagger | `http://localhost:8080`, `/swagger-ui/index.html` |
| QA DB | `127.0.0.1:55440`, DB·계정·비밀번호 `homestamp` (컨테이너 `hs-qa-pg`, QA 전용) |
| 가짜 솔라피 | `http://127.0.0.1:18998` (`/__fake/stats`·`/__fake/config`·`/__fake/reset`) |
| 기록 | `~/hs-qa/` (`app.log`, `front.log`, `fake.jsonl` 받은 문자, `version.txt`) |
- 로컬 개발 DB(`back/compose.yml` 볼륨)와 따로다. 다른 세션이 8080·5173을 쓰고 있으면 시작하지 않는다(겹치지 않게 확인함)

## 3. 작업자 (켜진 것)
| 작업자 | QA 기본 | 운영 v0.2 | 주기(QA) |
|---|---|---|---|
| 아웃박스 발송 | 켬 | 켬 | 5초 |
| 문자 결과 조회(poller) | 켬 | 켬 | 5초마다 확인, 접수 20초·1분·5분 뒤 조회(운영 1·5·15분) |
| 다른 호실 자리 번호 비우기(opt-out-seat) | 켬 | 켬 | 10초 |
| 사진 파일 삭제(S3_DELETE) | `PHOTO=s3`일 때 | 켬 | 10초 |
| 고아 사진 확인 | `PHOTO=s3`일 때 | 꺼짐 | 10초 |
| 재통지·미확인 적용·정산 자동 마감 | `QA_V03=1`일 때 | 꺼짐 | 1분 |
- 시간이 지나야 하는 동작(며칠 기다림 등)은 앱 시계를 바꾸는 설정이 없다. 필요하면 D에게 요청 → **QA DB에서만** 해당 행의 시각을 앞당긴다(운영에서는 하지 않음)

## 4. 시험 사용자
- 화면에서 가입: 인증번호는 `. $Q/qa-env.sh; qsms 3` → `01090000101 | [홈스탬프] 인증번호는 123456이에요...`
- 권장 짝: 임대인 Chrome `qa-landlord@example.com`/`01090000101`, 임차인 Firefox(또는 Chrome 다른 프로필) `qa-tenant@example.com`/`01090000102`, 예비 `01090000103`
- 같은 브라우저의 탭 두 개는 같은 계정이다. 시크릿 창은 닫으면 로그인이 사라진다
- 같은 번호로 인증번호를 60초 안에 다시 요청하면 429 `RATE_LIMITED`(정상 정책)
- 많이 필요하면 seed(회원 30·호실 90, `QA_WIDE=1`로 띄운 뒤): `python3 -I <저장소>/infra/load/seed.py 8080 ~/hs-qa` → `~/hs-qa/seed.json`(토큰, 화면 로그인용 아님)
- 번호는 만든 값만(`0109000…`, seed는 `0101…`·`0102…`)

## 5. 문자 결과 바꾸기
```
. $Q/qa-env.sh
curl -s -X POST $F/__fake/config -H 'Content-Type: application/json' -d '{"numbers":{"01090000103":"fail-recipient"},"delaySeconds":30}'
```
| 모드 | 앱 결과(확인함) |
|---|---|
| `normal` | 통지 `DELIVERED` |
| `delay` | 첫 조회 `SENT` 유지 → 다음 조회에서 `DELIVERED` |
| `fail-recipient` | `FAILED`, `failure_cause` 비어 있음(받는 사람 탓) |
| `fail-operational` | `FAILED`, `failure_cause=OPERATIONAL`, 앱 ERROR 로그 `code=3059` |
- 접수할 때 모드가 그 문자에 고정된다. `numbers`는 표 전체를 바꾼다. `curl -s $F/__fake/stats` / `curl -s -X POST $F/__fake/reset`

## 6. 상태 확인 (`. $Q/qa-env.sh` 뒤)
| 보고 싶은 것 | 명령 |
|---|---|
| 앱 오류 | `grep -E " (ERROR|WARN) " ~/hs-qa/app.log \| grep -vE "already exists\|UserDetailsService"` |
| 회원 | `qdb "SELECT email, status, phone_verified_at IS NOT NULL verified, withdrawn_at FROM state.member ORDER BY created_at;"` |
| 인증 | `qdb "SELECT phone, purpose, verified_at, consumed_at, attempt_count FROM state.phone_verification ORDER BY created_at DESC LIMIT 5;"` |
| 자리·초대 | `qdb "SELECT room_record_id, side, status, invite_phone, member_id IS NOT NULL joined FROM state.party ORDER BY created_at DESC LIMIT 10;"` |
| 문자 통지 | `qdb "SELECT kind, status, failure_cause, sent_at, delivered_at, next_poll_at FROM state.notice ORDER BY created_at DESC LIMIT 10;"` |
| 아웃박스 | `qdb "SELECT kind, status, attempts, next_attempt_at FROM state.outbox ORDER BY created_at DESC LIMIT 10;"` |
| 앱 안 알림 | `qdb "SELECT kind, target_kind, read_at FROM state.in_app_notification ORDER BY created_at DESC LIMIT 10;"` |
| 사진 | `qdb "SELECT id, room_record_id, stage, uploaded_by_side, original_key, thumb_key FROM record.photo ORDER BY id DESC LIMIT 10;"` |
| 발송 보류 | `qdb "SELECT reason, started_at, released_at FROM state.sms_send_hold;"` |
| 받은 문자 | `qsms 10` |
| 전체 문자 보류(#848 B4) | 앱과 같은 jar를 QA DB로: `env AWS_SHARED_CREDENTIALS_FILE=/dev/null AWS_CONFIG_FILE=/dev/null SPRING_PROFILES_ACTIVE=local SPRING_DOCKER_COMPOSE_ENABLED=false SPRING_DATASOURCE_URL=jdbc:postgresql://127.0.0.1:55440/homestamp SPRING_DATASOURCE_USERNAME=homestamp SPRING_DATASOURCE_PASSWORD=homestamp java -jar $QA_SRC/back/build/libs/back-0.0.1-SNAPSHOT.jar --sms-hold-status` (끝 인자만 `--sms-hold-start` / `--sms-hold-release=<ID>`로 바꿈. 인자는 하나만 받는다. 이 셸에 운영 DB 설정이 없는지 먼저 본다) |
- QA 중에는 "임대인이 ○○ 했어요"처럼 행동을 D에게 알려 주면 D가 API·DB·아웃박스·문자·S3·로그를 읽어 확인한다. QA DB를 고칠 때는 먼저 말한다

## 7. 사진 (개발 버킷) — 과정 허락 + 사용자 승인 + apply 뒤에만
1. 이 셸에 개발 버킷 역할의 **임시** 자격 증명(4시간): `infra/terraform-dev/photos/README.md` "팀원 연결" 1번 그대로(`sts assume-role` → `unset AWS_PROFILE`). 장기 키 발급·운영 역할 금지
2. `QA_REF=<커밋> PHOTO=s3 bash $Q/qa-up.sh` → `photo.service=jpa`, `homestamp-photos-dev`, 삭제 작업자(paused=false)·고아 확인 켬. 다른 자격 증명이면 시작하지 않는다
3. 확인 항목과 방법
   - 업로드 URL 발급·실제 브라우저 업로드·CORS: 브라우저 개발자 도구 Network에서 S3로 가는 POST가 204/201, 콘솔에 CORS 오류 없음
   - 원본·썸네일: 위 사진 조회로 키 확인 → `aws s3api head-object --bucket homestamp-photos-dev --key <original_key>` (같은 셸)
   - 가림 사본: `redacted_from_photo_id`가 원본 id인 새 행 + 새 키
   - 계정별 권한: 상대가 볼 수 없어야 하는 사진은 상대 브라우저에서 403/404
   - 삭제·S3_DELETE: 지운 뒤 `qdb "SELECT kind, status, attempts FROM state.outbox WHERE kind LIKE 'S3%' ORDER BY created_at DESC LIMIT 5;"` → 완료 뒤 `head-object`가 404
   - 탈퇴 뒤 파기·기록 보존: 별도 시나리오(D와 순서 정함)
4. 다른 환경과 섞이지 않는 이유: 키는 `pending/{호실}/…`·`photos/{room_record_id}/…`(UUID)라 환경끼리 겹치지 않고, 삭제·고아 확인 작업자는 **자기 DB 행의 키만** 지운다(버킷 목록을 훑지 않음). `pending/`은 1일 뒤 Lifecycle이 지운다
5. 시험 사진은 개인정보가 없는 사진만(얼굴·문서·번호판 없는 사물·벽 사진)
6. 정리: 회차 끝에 `aws s3 rm s3://homestamp-photos-dev/photos/<이번 room_record_id>/ --recursive`(이번 DB의 호실만). 개발 종료 시 README "정리"로 destroy

## 8. 초기화·정리
- 처음부터 다시: `bash $Q/qa-down.sh` → `QA_REF=<같은 커밋> bash $Q/qa-up.sh`
- 회차 끝: `qa-down.sh` → 기록이 필요 없으면 `mv ~/hs-qa ~/.Trash/`
- S3를 썼으면 7-6 정리, 자격 증명 셸 닫기

## 하지 않는 것
전체 부하 시험(k6), 운영 API·DB·버킷, 실제 번호·키, 운영 프로필이 잡힌 셸에서 실행
