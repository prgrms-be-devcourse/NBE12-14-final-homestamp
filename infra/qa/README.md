# A 통합 HTTP 여정 (#834, 상위 #845)

A 담당(회원·인증·호실·점검·탈퇴)을 **실제 HTTP**로 이어서 본다. 기능별 API 테스트는 이미 있으니 기능과 기능 사이(쿠키·Origin·약관 게이트·멱등 키·문자 링크)와 #775 탈퇴 파기만 본다. **로컬 전용**: 127.0.0.1 격리 DB 컨테이너·가짜 솔라피(`infra/load/fake_solapi.py`)·로컬 앱. 운영에서 돌리지 않는다.

| 파일 | 하는 일 |
|---|---|
| `a-journey.mjs` | 여정 본체. 단계 `main`·`gate`·`after`·`photo`. 단계 사이 상태는 작업 폴더 `journey-state.json`, 결과는 `journey-<단계>.json` |
| `run-a-journey.sh` | 새 DB에서 처음부터 끝까지: `main` → 약관 판 v2로 재기동 → `gate` → `--purge-withdrawals` → `--verify-chain-all` → `after` → 업로드 한도만 넓혀 재기동 → `photo`. 끝나면 컨테이너·앱을 지운다 |

```sh
(cd back && ./gradlew bootJar -x test)
infra/qa/run-a-journey.sh back/build/libs/back-0.0.1-SNAPSHOT.jar "$(mktemp -d)"
```

- 필요: Docker, Node 22+, JDK 25. 포트 127.0.0.1:55435(DB)·18999(가짜 솔라피)·18310(앱)이 비어 있을 것
- 번호는 만든 값(`0103…`, `infra/load` README "지키는 것")이고 가짜 솔라피가 받기만 한다
- 밤 보류는 시험에서만 끈다. 사진 비용 회차만 `upload.daily.member`를 넓힌다(기본 100장이면 측정 중 `UPLOAD_LIMIT`)

## 범위 나누기

| 무엇 | 여기(#834) | 다른 곳 |
|---|---|---|
| 화면(390·1280px) 정상 흐름, 하자·수리·점검·정산 화면 | - | #846 (B) |
| 공유 중단·다시 공유·거주 종료 3길·자동 마감·탈퇴 연결(S1~S9) | 거주 종료는 세입자 [이사했어요] 한 길만 | #847 |
| 알림·응답 요청·홈·문자 | 초대·요청 문자 수만 | #848 (D) |
| 사진 파일·S3·삭제 | 가짜 사진 창구 비용만 | #849 (C) |
| 운영 문자 | 아래 운영 스모크 목록만 | #850 (D) |

## 결과 2026-12-03

**다시 돌린 회차(대체 PR, D)**: 대상은 dev `9e81b3a4` 위의 이 브랜치(호실 ID 읽기·공유 동의 판 `2026-12-03`·가짜 솔라피 컨테이너 주소 바꾸기 수정 포함)다. macOS 26.6.2 한 대, JDK 25, PostgreSQL 18.6 컨테이너(새 DB), 가짜 솔라피(`python:3.13-slim` 컨테이너), 앱 `local` 프로필 jar로 `run-a-journey.sh`를 처음부터 끝까지 돌려 종료 0이었다(`main` 통과 58·`gate` 15·`after` 11·`photo` 1, 실패 0, `purge` 종료 0 `deleted=1 failed=0 remaining=0`, `verify-chain-all` 종료 0 `ok 2`). 아래 표의 상태는 이 회차에서도 같다. 통합 QA 환경(`hs-qa-pg`·8080·18998)과 겹치지 않는 이름·포트를 쓴다.

**처음 회차(cheeerry0)**: 대상 커밋 `3299ff65`(dev, #864 로그인 동시 처리 제한·#794 포함), Windows 11 PC 한 대, JDK 25.0.1, PostgreSQL 18.6 컨테이너(새 DB), 가짜 솔라피(`python:3.13-slim` 컨테이너), 앱 `local` 프로필 jar(`FakePhotoService`, 아웃박스·결과 조회 작업자 켬). `run-a-journey.sh`로 처음부터 끝까지 종료 0. 12-02에 `e25c37ab`로 돌린 회차도 같은 결과(ID만 다름)

| ID | 시나리오 | 조건 | 확인 범위 | 상태 | 근거 |
|---|---|---|---|---|---|
| J1 | 가입(인증 문자→표→가입)·로그인 | 정상, ROOM-1b | API·DB(`member`에 쪽 칸 없음)·첫 목록 0개 | PASS | `main` J1 |
| J2 | 로그인 쿠키·실패 문구 | 쿠키 속성, ACC-2d | `HttpOnly; Secure; SameSite=Strict; Path=/api/auth/refresh`, 틀린 비밀번호와 없는 이메일이 같은 `401 LOGIN_FAILED`·문구 | PASS | J2 |
| J3 | 재발급 | Origin 없음·다름·쿠키 없음, 회전, 유예 뒤 재사용 | 401 `LOGIN_REQUIRED` 3가지, 200 새 쿠키, 11초 뒤 옛 쿠키 `REFRESH_REUSED`, 같은 묶음 새 쿠키도 401 | PASS | J3 |
| J4 | 비밀번호 변경 | 기기 셋 | 바꾼 기기 재발급 200, 다른 기기 401, 옛 비밀번호 `LOGIN_FAILED` | PASS | J4 |
| J5 | 호실 만들기·멱등 키·부위 | 같은 키 재실행, 키 없음, ROOM-4b | 201 같은 ID + `Idempotent-Replayed`, 400, 부위 29, 번호 없이 만든 호실 링크·통지·아웃박스 0 | PASS | J5 |
| J6 | 혼자 기록 | ROOM-7a·8a | 하자(사진 표 1) 문자·요청 0, 혼자 종료 `DONE`·`closedBy=LANDLORD`·돈 `UNDECIDED`, 입주 점검 확인 요청→혼자 잠금 `LOCKED` | PASS | J6 |
| J7 | 초대 → 가입 전 링크 | ROOM-7b | 두 기록에 `CLOSE_CONFIRM`·`INSPECTION_CONFIRM` 요청, 문자 3통(초대 1 + 기록 링크 2, 가입 전 상대·링크 문자는 모으지 않음 03 1-4), 로그인 없이 초대 링크 `ROOM_INVITE`·기록 링크 `RECORD`, 틀린 토큰 거절 | PASS | J7 |
| J8 | 세입자 가입 → 초대 목록 → 연결 | 동의 없음, 같은 키 | 초대 1건, `400 CONSENT_REQUIRED`, 200 + 재실행 머리, `TENANT·CONNECTED`, 초대 링크 `404 LINK_INVALID`, 초대 때 연 요청 그대로 | PASS | J8 |
| J9 | 거주 종료(세입자 [이사했어요]) | 한 길만 | `ENDED`, 새 하자 `ROOM_ENDED`, 문자 0, 수리 종료 확인 요청 닫힘·점검 확인 요청 유지(ROOM-9a 목록대로) | PASS | J9 |
| G1 | 약관 게이트 | 약관 판 v1→v2 재기동 | 로그인·조회·재발급 통과, 상태 바꾸기 `403 TERMS_UPDATE_REQUIRED`, 다시 확인 뒤 201 | PASS | `gate` G1 |
| W1 | 탈퇴 미리보기 → 탈퇴 | 게이트 중(권리 행사), 틀린 비밀번호 | 미리보기 공유 1·상대 1·혼자 1 = 파기 목록 `ROOM_RECORD` 1, 204, 로그인 `LOGIN_FAILED`·재발급 401, 탈퇴 회원 토큰 행 0, 상대 쪽 `WITHDRAWN` | PASS | W1 |
| P1 | `--purge-withdrawals` | 로컬 DB 직접(래퍼는 `infra/deploy/test/purge-test.sh`) | 종료 0, `deleted=1 failed=0 remaining=0`, 목록 `DONE·DELETED`, 혼자 쓴 호실·수리 건·행동 0, `deletion_log` `ROOM_RECORD` 1·`ACTION` 2·(탈퇴 때) `MEMBER_ACKNOWLEDGEMENT` 3, 공유 호실 유지 | PASS | `after` P1, `purge.out` |
| P2 | `--verify-chain-all` | 파기 뒤 | 종료 0, 호실 2개 `result=ok` | PASS | `verify.out` |
| K1 | 같은 번호로 다시 가입 | KEEP-4d | 201, 새 계정 호실·초대 0, 옛 호실 404, 집주인 쪽은 `WITHDRAWN` | PASS | `after` K1 |
| F1 | 점검 사진(가짜 창구) | 비용만 | 아래 표 | PASS(비용 기록) | `photo` F1 |
| - | 사진 파일·`S3_DELETE` | 실제 버킷 | 가짜 창구는 `record.photo`를 만들지 않아 파기에서 `S3_DELETE` 0 | N/A(#849) | |

**점검 사진 비용**(처음 회차, Windows. 다시 돌린 회차 수치는 표 아래. 20번 순서대로, 부하 없음. 조회·커밋 수는 `pg_stat_user_tables`·`pg_stat_database` 차이 ÷ 20이라 작업자 잡음이 섞인다. 같은 조건 비교용)

| 요청 | p50 | p95 | 조회/요청 | 커밋/요청 |
|---|---|---|---|---|
| 업로드 표 1장 | 16ms | 28ms | 5.3 | 3.8 |
| 업로드 표 10장 | 19ms | 32ms | 5.3 | 3.5 |
| 점검 항목(사진 0) | 31ms | 34ms | 27.8 | 5.0 |
| 점검 항목(표 10장 받기 + 항목) | 47ms | 80ms | 35.2 | 7.5 |
| 부위 사진(표 10장 받기 + 붙이기) | 46ms | 54ms | 32.2 | 7.5 |

- 다시 돌린 회차(macOS, 같은 조건): 업로드 표 1장 19/59ms·10장 20/46ms(조회 5.3, 커밋 3.6), 점검 항목(사진 0) 40/424ms(27.9, 5.0), 점검 항목(표 10장 받기 + 항목) 59/178ms(35.3, 7.9), 부위 사진 54/86ms(32.2, 8.1). p95 424ms·178ms는 20번 중 처음 몇 번이 튄 값이고(p50은 처음 회차와 비슷), 부하 없는 순서 측정이라 판정에 쓰지 않는다. 성능 판단은 기존 AWS 부하 시험에서 한다
- 점검 항목(사진 10장) p95 80ms는 20번 중 한 번 튄 값이다(같은 조건 `e25c37ab` 회차 53ms). 부하 없는 순서 측정이라 판정에 쓰지 않는다
- 업로드 표는 장 수와 상관없이 비슷하다(하루 한도 줄 하나). 사진 10장이 붙은 항목은 사진 없는 항목 + 표 한 번과 거의 같다(가짜 창구는 메모리라 사진 행·S3 비용이 없음)
- 가짜 창구는 대상 한도(`photo.max.inspection` 40장, `JpaPhotoService`)를 세지 않아 한 점검에 40장 넘게 붙는다. 한도는 실제 창구 몫(#849)
- 재지 않은 것: 실제 업로드(S3 POST)·`HeadObject`·`record.photo` 쓰기·내려받기·`S3_DELETE` 작업자(#849, 개발용 S3 허락 뒤)

## 06 3장 기준 맞춰 보기 (A 도메인, 테스트에서 ID를 찾지 못한 것)

| 기준 | 판정 | 근거 |
|---|---|---|
| ROOM-1b | 여정 J1 + 화면은 #846 N1 | `member`에 쪽 칸 없음, 첫 목록 0 |
| ROOM-2b | 기존 테스트(ID 없이) | `ActionVisibilityTest`, `InspectionAnswerApiTest`, `PaymentStateStoreTest` |
| ROOM-4b | 여정 J5 | 번호 없이 만든 호실은 링크·통지·아웃박스 0 |
| ROOM-4d | 기존 테스트 | `RepairRegisterApiTest` "연결 전 상대에게도 하자 확인 요청이 열린다" |
| ROOM-7a | 서버는 여정 J6·`RepairRegisterApiTest`, 화면 안내는 **새 테스트** | `front/tests/counterpart-notice.test.tsx`(부품 테스트가 없었음) |
| ROOM-7b | 여정 J6~J8 + 기존 테스트 | `RepairInviteRequestApiTest`, `InspectionSoloReinviteApiTest`(따로 보던 두 기록을 한 초대로 함께 봄) |
| ROOM-8a | 여정 J6 + 기존 테스트 | `RepairCloseAloneApiTest` REP_5e(돈 `UNDECIDED`는 여정에서 봄) |
| ROOM-9e | 기존 테스트 | `SoloRuleTest` "거주 종료와 수리 종료에는 없다", `RoomEndUnconfirmedWorkerTest` "기한 전이면 거주 중 그대로"(전달 전에는 기한이 없음) |
| CONS-3a·3b·3e·5a, KEEP-4i | 기존 테스트 + #847 | `SharingStopFlowTest`, `InspectionAnswerApiTest`, `WithdrawApiTest` 등. 통합은 #847 S1·S7·S9 |
| ACC-4b, ACC-5a, ROOM-6a·6b, KEEP-1a·1b, KEEP-3a~c | N/A | Should이고 구현이 없음(`POST /api/me/phone`·아이디 찾기·합류·무활동·보관 뒤 삭제 코드 없음, 06 1장) |

## 운영 스모크 목록 (최종 릴리스 때, #845 완료 조건)

부하·시간 조작·장애 주입은 하지 않는다. 팀 계정과 허용 목록 번호(`docs/runbooks/문자-허용-목록.md`)만 쓴다. 결과는 셸 기록 문서로 연 세션에 남긴다.

| ID | 확인 | 기대 | 주의 |
|---|---|---|---|
| O1 | 팀 계정 로그인(브라우저, HTTPS) | 200, 개발자 도구에서 `refresh_token` 쿠키 `HttpOnly; Secure; SameSite=Strict; Path=/api/auth/refresh` | 쿠키 값을 화면·기록에 남기지 않는다 |
| O2 | 새로 고침(재발급) | 200, 화면 유지 | 다른 Origin에서 부르지 않는다 |
| O3 | 로그아웃 → 재발급 | 401, 로그인 화면 | |
| O4 | nginx 로그인 제한 | 같은 IP에서 틀린 비밀번호 7번을 바로 보내면 6번째까지 401, 7번째 `429` + `Retry-After: 6`(분당 10, burst 5) | 팀 시험 계정에만, 딱 7번. 1분 뒤 정상 로그인 확인 |
| O5 | 약관·확인 항목 판 | 팀 계정 상태 바꾸기가 403이 아님(새 판이면 다시 확인 화면) | |
| O6 | 허용 번호로 인증 문자 1통(가입 또는 비밀번호 재설정) | 문자 도착, 앱 `SENT`→`DELIVERED` | 허용 목록 밖 번호는 `SUPPRESSED`인지 대장으로만 확인, 업체 비용 |
| O7 | 팀 시험 호실 만들기 → 허용 번호 팀원 초대 → 링크 열람 → 연결 | 초대 문자 1통, 링크 열람 200, 연결 200 | 가상의 호실만, `팀-내부-문자-시험.md` 3장 |
| O8 | 시험 호실 거주 종료(세입자 [이사했어요]) | `ENDED`, 문자 없음 | |
| O9 | 탈퇴 미리보기(시험 계정) | 숫자가 그 계정의 호실과 맞음 | 실제 탈퇴·파기는 `탈퇴-파기-실행.md` 승인 절차로만 |
| O10 | 액세스 로그 | O4의 429가 nginx에 남고 앱 로그에는 그 요청이 없음 | |
