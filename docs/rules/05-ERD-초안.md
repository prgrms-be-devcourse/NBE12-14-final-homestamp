# ERD 초안

> `06-요구사항-명세.md`의 기능·API가 저장하는 값과 `03-상태와-규칙.md`의 상태 기계 12개(A~L)·불변식 21개를 테이블과 제약으로 옮긴 **첫 초안**이에요. 테이블의 종류·뜻·제약과 **행동 종류 전체 목록(2-3)**은 이 문서에만 있고, 06 2장 추적표가 기능마다 여기를 가리켜요. **정확한 칸 이름·타입은 `back/src/main/resources/db/migration/`의 Flyway V 파일이 기준**이에요(실제 DB가 그 파일로 만들어져서). 칸을 더하거나 바꾸면 새 V 파일과 이 문서를 같은 PR에서 고쳐요.
> 데이터 모델의 원칙(왜 이렇게 나눴나)은 `04-인프라-아키텍처.md`의 「4-0. 데이터 모델 원칙」에 있어요. 결정의 이유는 `../decisions.md`.

---

## 0. 읽는 법

### 테이블 세 종류

| 표시 | 종류 | 수정 | 설명 |
|---|---|---|---|
| **A** | 행동 기록 | 안 됨 | 누가, 언제, 무엇을 눌렀나. 원본 |
| **B** | 사실 행 | 안 됨 | 사람이 입력한 내용. 고치면 이전 행을 가리키는 새 행(판) |
| **C** | 상태 행 | 상태·기한·version·"지금 판" 칸만 | 지금 어디까지 왔나. 행동 기록에서 다시 계산할 수 있는 사본. 그 밖의 칸은 만들 때 한 번만 쓴다(예외: 비어 있던 `room_record.move_in_date`(2-2), 지금 답과 함께 바뀌는 `progress_note_response.reason`(2-5), 메시지 ID 없이 보낸 통지에 전달 결과 조회가 업체에서 찾아 한 번 채우는 `notice.provider_message_id`(04 4-2 OPS-1, 비어 있을 때만)) |

### DB 스키마와 권한

| 스키마 | 들어가는 테이블 | 앱 권한 |
|---|---|---|
| `record` | A 행동 기록과 B 사실 행(약관 확인 포함). 상태의 원본인 `action`도 여기 둔다 | SELECT·INSERT만 |
| `state` | C 상태 행과 고정 조회 데이터(`part_template`, `region`) | C는 필요한 DML, 고정 데이터는 SELECT만 |
| `log` | B 삭제 감사 `deletion_log` | INSERT만. 기존 기록 조회는 삭제 작업 역할이고, 앱은 운영 버킷에 옮겨 쓸 기록 한 줄만 함수 `log.deletion_audit_entry`로 읽는다(자기 `AUDIT_WRITE` 줄이 `SENDING`일 때만, 표 직접 SELECT 없음, #775 8번) |
| `public` | Flyway 이력 `flyway_schema_history` | 앱 접근 없음 |

V1은 테이블·FK·트리거·함수에 스키마를 명시한다. JPA 엔티티를 만들 때 `@Table(schema = "record"/"state"/"log")`를 명시한다. 스키마 분리는 A·B·C 분류를 바꾸지 않는다. `deletion_log`는 감사 목적의 B라 `log`에 두며, `member_acknowledgement`의 탈퇴 삭제만 제한된 함수로 허용한다. 운영 역할·기본 권한·예외 권한은 `../runbooks/DB-보관-삭제.md` 「역할 분리」를 따른다.

### 모든 테이블의 공통 칸

| 칸 | 내용 |
|---|---|
| `id` | UUID v7(일반 엔티티는 Hibernate가 저장할 때 생성, 앱·화면은 넣지 않음. 탈퇴 함수의 감사·아웃박스는 DB `uuidv7()`로 생성). **예외: 서로를 가리키는 머리·판 네 쌍**(`repair_case`↔`repair_content`, `inspection_item`↔`inspection_item_version`, `settlement_transfer`↔`settlement_transfer_version`, `payment`↔`payment_version`)은 앱이 UUID v7을 먼저 만들어 생성자로 넣는다. 머리의 `current_*_id`가 NOT NULL이고 판은 머리 ID가 필요해, 머리와 첫 판을 한 트랜잭션에 만들려면 두 ID를 저장 전에 알아야 한다(지연 FK는 참조 검사만 커밋까지 미룬다). **초대 링크**(`link`의 `INVITE`)도 앱이 UUID v7을 먼저 만들어 생성자로 넣는다. 머리·판 쌍이 아니라, 토큰이 링크 ID로 만드는 HMAC이라(03 6-1 "링크 토큰") 저장할 `token_hash`를 계산하려면 ID를 저장 전에 알아야 해서다. 만든 ID와 그 해시를 한 행으로 함께 저장한다. 이번에 더하는 ID 사전 생성 예외는 초대 링크에 한정하며 다른 엔티티로 자동으로 넓히지 않는다 |
| `room_record_id` | 호실 기록. 계정·템플릿·법정동(`region`)·삭제 기록·아웃박스·횟수 세기(`rate_counter`)를 뺀 모든 테이블. 보관 삭제와 탈퇴를 호실 기록 하나 기준으로 처리하려고. `in_app_notification`은 호실과 무관한 서비스 안내(번호 인증 해제 등)면 NULL |
| `created_at` | 서버 시각(`timestamptz`). 고정 데이터(`part_template`, `region`)와 `rate_counter`에는 없음 |
| `version` | C 테이블만. 낙관적 잠금. `rate_counter`와 `sms_opt_out`은 예외: 각각 원자적 증감과 행의 존재 여부로 상태를 관리한다 |

### 호실 경계와 삭제 제약

호실 소속 테이블 사이의 참조는 부모의 `UNIQUE(id, room_record_id)`와 자식의 `(parent_id, room_record_id)` 복합 FK로 묶는다. 현재·확인 판을 가리키는 지연 FK도 포함하며, 이 FK는 머리 ID까지 묶어(판의 `UNIQUE(id, 머리_id, room_record_id)`) 같은 호실의 다른 머리 판을 가리키지 못하게 한다. 같은 건 안에서만 이어지는 참조도 그 건까지 묶는다: 판·원인 설명의 `previous_id`, 머리의 현재·합의 제안(수리 건·정산 항목·보증금), 제안의 `counter_of_id`·`replaces_id`(대상 칸마다 FK), 진행 상황의 `answers_request_id`(같은 수리 건의 요청), 고친 내용의 `retry_of_id`(같은 `target_key`·`field`). `in_app_notification`은 응답 요청이 있으면 호실도 필수다(서비스 안내만 NULL 허용). 계정·고정 데이터 참조와 호실 합치기의 `joined_into_id`는 이 규칙의 대상이 아니다.

직접 소유 관계인 `room_record_id → room_record.id`는 `ON DELETE CASCADE`다. 호실끼리의 `joined_into_id`는 NO ACTION으로 남겨 다른 호실까지 지우지 않으며, 다른 호실이 합치기 대상으로 참조 중이면 삭제를 거절한다. 단, 보관 만료로 지울 때는 그 호실을 가리키는 합류 전 기록을 먼저 지운다(합류 전 기록은 쓴 사람의 탈퇴와 합류한 기록의 보관 종료 중 먼저 오는 때 지움, 03 B). `deletion_log`와 아웃박스는 호실 FK를 두지 않아 함께 지워지지 않는다.

A·B 테이블은 UPDATE와 TRUNCATE를 항상 거절한다(행 트리거 + BEFORE TRUNCATE 문장 트리거). DELETE는 **실행 역할이 테이블 소유자이고 `app.purge = on`일 때만** 통과한다. 플래그만 켠 앱 역할은 거절한다. 호실 통째 삭제는 PUBLIC 실행 권한을 제거한 `purge_room_record(uuid)` SECURITY DEFINER 함수로 모으고, 별도 삭제 작업 역할에만 EXECUTE를 준다. 함수 소유자는 보호 테이블 소유자와 같아야 하며 앱은 그 역할을 상속할 수 없다. 호출 전 모든 행동의 삭제 감사 기록이 원본과 일치해야 한다. 운영 권한과 호출 순서는 `../runbooks/DB-보관-삭제.md`를 따른다. 탈퇴 때 보인 적 없는 초안만 지우는 부분 삭제는 `state.purge_withdrawal_draft(uuid, text, uuid, timestamptz)`(V37) SECURITY DEFINER 함수로 모으고 EXECUTE는 삭제 작업 역할에만 준다(2-10). 탈퇴로 통째 지울 호실(06 KEEP-4a, 양쪽 다 탈퇴)은 호실 행부터 잠근 뒤 자격을 다시 보고 감사·아웃박스를 남겨 `purge_room_record`를 부르는 `state.purge_withdrawn_room(uuid, timestamptz)`(V37)로 하고, EXECUTE는 역시 삭제 작업 역할에만 준다. 두 함수는 탈퇴 트랜잭션이 확정한 대상 목록(`withdrawal_purge_target`, V38, 2-9)을 보고 삭제 작업 명령 `--purge-withdrawals`(Purge 역할 접속)가 부른다. 운영 타이머 연결(#775 7번) 전이라 운영에서는 아직 아무도 부르지 않는다. 탈퇴자가 자기 공유 중단 뒤에 남긴 행동(②)은 행동 하나씩 `state.purge_withdrawal_stopped(uuid, uuid, timestamptz)`(V43) SECURITY DEFINER 함수로 지우고 EXECUTE는 삭제 작업 역할에만 준다(2-10).

이 보호는 부모에서 시작한 연쇄 삭제에도 적용해야 한다. 앱에 `room_record` DELETE 권한이 잘못 부여돼도 purge 플래그만 켜서 A·B를 지울 수 없어야 한다. `room_record` 자체의 삭제도 소유자 권한과 purge 플래그가 함께 있을 때만 허용한다. V1의 부모 DELETE 트리거와 일반 역할 회귀 테스트로 검사한다.

호실 밖의 B인 `member_acknowledgement`는 탈퇴 처리 전용 삭제 경로를 둔다. 앱에는 직접 DELETE나 호실 삭제 함수 실행 권한을 주지 않고, 탈퇴한 회원의 확인 기록만 지우는 제한된 함수의 EXECUTE만 예외로 허용한다. 함수는 회원 행을 잠그고 `WITHDRAWN` 상태를 검사한 뒤, 확인 기록별 삭제 감사와 `AUDIT_WRITE` 아웃박스를 보존하고 삭제한다. 회원 가림·확인 기록 삭제·감사 보존은 같은 탈퇴 트랜잭션이며 실패하면 함께 롤백한다. `record.purge_member_acknowledgements(uuid, timestamptz)`로 처리하며 시각은 호출 서비스의 Clock에서 받는다.

### 원칙의 예외: 신원·연락처 칸

A·B·C 원칙은 **기록**을 지키려는 것이다. 사람의 신원·연락처는 기록이 아니라 개인정보라서 오히려 **고치고 지울 수 있어야** 한다(정정·삭제 권리, 탈퇴, 번호 변경, 수신 거부).

| 예외 칸 | 규칙 |
|---|---|
| `member`의 이메일·비밀번호 해시·이름·번호·번호 HMAC·설정, `party.invite_phone`, `refresh_token`, `phone_verification` | 고치고 지울 수 있다. 바꾼 사실은 남기되 **값은 남기지 않는다**: 호실 안의 변경은 행동 기록("초대 번호 변경"), 호실 밖 계정 변경은 내부 기록("이름 변경"·"비밀번호 변경·재설정"은 앱 로그 한 줄, 2-3 "계정(호실 밖)"). 기록 테이블은 이 칸들을 복사하지 않고 ID로만 가리킨다(불변식 1) |

전화번호는 국내 휴대폰 번호를 숫자만 있는 같은 형식으로 정규화한 뒤 저장·비교한다(예: `010-1234-5678` → `01012345678`). `member.phone`, `party.invite_phone`, 인증 대상, 수신 거부·발송 한도 HMAC 입력에 같은 정규화 규칙을 적용한다. 화면 표시의 하이픈과 저장 형식은 구분하며 정규화 함수·검증 위치는 구현하면서 정한다.

### 두 가지 반복 모양

이 두 모양만 익히면 나머지 테이블은 같은 방식으로 읽을 수 있어요.

**① 고칠 수 있는 것 = C 머리 + B 판**

```
repair_case (C)  current_content_id ──▶ repair_content (B) 판 #3 ──previous──▶ #2 ──▶ #1
```

수리 건, 지불, 점검 항목, 정산 송금이 이 모양이에요. 머리(C)는 두 곳을 가리켜요: **지금 모습**(가장 최근 판, `current_*_id`)과 **같이 확인한 모습**(상대가 확인한 판, `confirmed_*_id`). 같이 확인하기 전에 고치면 새 판을 만들고 두 가리킴을 함께 옮겨요(아직 확인 전이라 같이 확인한 모습은 비어 있음). 같이 확인한 뒤 고치면(무엇이든) 판을 바로 만들지 않고 **고친 내용(칸 + 새 값 + 기준 판)**과 확인 요청(기록당 하나)을 남겨요. 상대가 확인하면 **지금 도장 찍힌 판에 그 칸만 합쳐** 새 판을 만들고 두 가리킴을 함께 옮겨요(하나를 확인해도 다른 고친 내용이 딸려 가지 않게). 계산은 같이 확인한 모습(없으면 지금 모습)만 읽어요(03-상태 G).

**② 무엇에 대한 것인가 = 종류별 외래 키 + "하나" CHECK**

```sql
repair_case_id  uuid NULL REFERENCES repair_case,
payment_id      uuid NULL REFERENCES payment,
inspection_id   uuid NULL REFERENCES inspection,
...
CHECK (num_nonnulls(repair_case_id, payment_id, inspection_id, ...) = 1)
```

행동 기록, 사진, 제안, 응답 요청, 고친 내용이 이 모양이에요. DB가 대상이 실제로 있는지 검사해요. 사진·제안은 **정확히 하나**(`= 1`)이고, 행동 기록·응답 요청·고친 내용은 **하나 이하**(`<= 1`)예요. 0개면 행동 기록·응답 요청은 호실 기록 자체(이사함, 정산 끝내기 등), 고친 내용은 호실 기록의 입주일이 대상이에요(V1 각 테이블의 CHECK).

---

## 1. 전체 그림

```mermaid
erDiagram
    member ||--o{ party : "연결"
    region ||--o{ room_record : "법정동"
    room_record ||--|{ party : "측 자리 2개"
    room_record ||--o{ room_part : "부위"
    part_template ||--o{ room_part : "복사"
    room_record ||--o{ link : ""
    room_record ||--o{ action : "행동 기록"
    room_record ||--o| action_chain_head : "마지막 번호·해시"

    room_record ||--o{ repair_case : ""
    repair_case ||--|{ repair_content : "판"
    repair_case ||--o{ cause_note : "원인 설명"
    repair_case ||--o{ progress_note : "진행 상황"
    repair_case ||--o{ payment : ""
    payment ||--|{ payment_version : "판"

    room_record ||--o{ inspection : "입주·퇴거 각 1"
    inspection ||--o{ inspection_item : ""
    inspection_item ||--|{ inspection_item_version : "판"

    room_record ||--o| settlement : "0 또는 1"
    settlement ||--o{ settlement_item : ""
    settlement ||--o{ settlement_transfer : "반환·추가"
    settlement_transfer ||--|{ settlement_transfer_version : "판"

    proposal ||--|{ proposal_line : ""
    repair_case ||--o{ proposal : "부담"
    settlement_item ||--o{ proposal : "금액·제외"
    settlement ||--o{ proposal : "보증금"

    response_request ||--o{ notice : "통지·재통지"
    notice ||--o{ outbox : ""

    room_record ||--o{ photo : "붙는 곳 여덟 중 하나"
    photo ||--o| photo_visibility : "숨김·지움"
    correction_request }o--|| room_record : ""
    member ||--o{ member_acknowledgement : "약관·안내·14세"
    member ||--o{ in_app_notification : ""
```


---

## 2. 테이블

### 2-1. 계정

| 테이블 | 종류 | 칸 | 제약·메모 |
|---|---|---|---|
| `member` 회원 | C | `email`, `password_hash`, `display_name`, `phone`(인증 번호), `phone_hmac`(그 번호의 번호 HMAC, `PhoneHmacs` 값, #462), `phone_verified_at`, `sms_enabled`, `status`(ACTIVE/WITHDRAWN), `withdrawn_at`, `privacy_policy_notified_version`(이 회원에게 알린 처리방침 판, 06 0-1 `terms.version.privacy-policy`·CONS-4c. NOT NULL, 기본값 `v1`은 이 칸 전 회원과 이전 앱이 만든 회원용이고 새 앱은 가입 때 지금 판을 적음. 엔티티에 두지 않고 조건부 UPDATE로만 고쳐 다른 업무가 되돌리지 않음. 개인정보가 아니라 탈퇴해도 남김, #332) | `UNIQUE INDEX(lower(email)) WHERE email IS NOT NULL`, `UNIQUE(phone) WHERE phone IS NOT NULL`(불변식 8), `UNIQUE(phone_hmac) WHERE phone_hmac IS NOT NULL`. 다른 계정이 같은 번호를 인증하면 이전 계정의 `phone`을 NULL로. 탈퇴하면 email·이름·번호·해시를 지우고(NULL) 행은 남김(행동 기록이 가리키므로). `phone_hmac`은 `phone`과 늘 함께 쓰고 함께 비운다. 원문 번호 없이 링크 그만 받기가 "인증된 활동 회원의 번호인가"를 번호 잠금 안에서 본다(#83 Q2). V15는 이전 앱과 함께 돌 수 있게 `phone_hmac IS NULL OR phone IS NOT NULL`만 걸고, 번호만 바뀐 UPDATE(이 칸을 모르는 이전 앱)는 트리거가 HMAC을 비운다. 마이그레이션에는 HMAC 키가 없어 빈 값은 앱 예약 작업이 채운다(켜질 때 + 10분). 이전 앱이 모두 내려가고 다 채운 뒤 다음 V 파일에서 `(phone IS NULL) = (phone_hmac IS NULL)`로 좁히고 트리거를 뺀다. Human 읽기에서는 뺀다(회원 ID와 수신 거부 HMAC이 이어지지 않게) |
| `refresh_token` | C | `member_id`, `family_id`, `token_hash`, `device_label`, `expires_at`, `revoked_at`, `replaced_by_id` | `UNIQUE(token_hash)`. 폐기 뒤 10초 유예는 `revoked_at`과 `replaced_by_id`로(불변식 12). **보관**: `expires_at`이 지난 행만 정리 작업이 지운다. 폐기된 행은 재사용 감지가 읽으므로 만료 전에는 지우지 않는다. 예외: 탈퇴하면 그 회원의 행을 폐기된 것까지 탈퇴 트랜잭션에서 모두 지운다(묶음 잠금을 ID 순으로 잡은 뒤, #775. 탈퇴한 회원의 남은 토큰은 행이 없어 `LOGIN_REQUIRED`). 그 전 판에 탈퇴했거나 배포 전환 중 이전 판 앱이 처리한 탈퇴의 행(폐기만 됨)은 만료 정리 작업이 만료 전이어도 지운다(탈퇴한 회원의 행도 고름). 남는 행이 `replaced_by_id`로 가리키는 행은 그 행이 지워진 뒤 지운다(FK, 03 6-5) |
| `phone_verification` | C | `phone`, `purpose`(SIGNUP/RESET/FIND_ID/CHANGE), `code_hash`, `expires_at`, `attempt_count`, `verified_at`, `consumed_at`(인증 표를 쓴 시각) | 짧게 쓰고 지움(하루 뒤 정리). **보관**: `expires_at`(인증한 행은 인증 표 만료)에서 `verify.code.retention`(1d)이 지났고 `created_at`이 오늘(`app.zone`) 이전인 행만 정리 작업이 지운다. 하루 횟수(오늘 행)·다시 받기 간격(마지막 행)·인증 표 쓰기(만료 전 행)가 읽는 행은 남는다(03 6-5). 횟수 제한은 여기서 셈. 인증 표(06 4-1)는 `purpose`가 같은 API에만 쓰고, 바꾸는 일(가입·재설정·번호 변경)에는 **한 번만**: 그 작업이 성공하는 트랜잭션에서 `UPDATE … SET consumed_at = now() WHERE id = ? AND consumed_at IS NULL`(0줄이면 `CODE_EXPIRED`). 아이디 찾기는 `consumed_at`을 채우지 않음(06 ACC-1f·5a). **같은 인증 진행 = (`phone`, `purpose`)**: 새 요청은 **번호 잠금**(`pg_advisory_xact_lock`, 번호 HMAC으로 만든 키, 목적과 상관없음) 안에서 다시 받기 간격(같은 번호·목적)과 하루 횟수(같은 번호, 목적 구분 없음, `app.zone` 날짜의 `created_at`으로 셈)를 확인하고 `sms-total`을 센 뒤(`rate_counter`), 같은 번호·목적의 인증 전(`verified_at IS NULL`) 이전 행의 `expires_at`을 지금으로 바꾸고 새 행을 만든다(동시 요청에도 유효한 행 하나, 목적이 다른 요청이 동시에 와도 하루 횟수를 넘지 않음, 06 ACC-1g·1h). **`CODE_REPLACED`**: 확인하려는 행보다 나중에 만든 같은 번호·목적의 행이 있으면(바뀐 행), 또는 넣은 번호가 맞지 않는데 같은 진행의 바뀐 이전 행 번호와 같으면 `attempt_count`를 올리지 않고 `CODE_REPLACED`로 답한다. 만료와 바뀜은 칸이 아니라 나중 행이 있는지로 가른다. 인증에 성공하면 같은 행의 `expires_at`을 인증 시각 + `verify.ticket.ttl`로 바꾼다(06 ACC-1l). 다시 받기 간격은 같은 번호·목적의 마지막 행 `created_at`과 지운 시도의 기록(`rate_counter` `verify-resend:`) 중 늦은 시각으로 센다. 솔라피가 실패로 답했거나 요청이 나가지 않은 발송의 행은 지워 하루 횟수에 세지 않고, 지우는 트랜잭션에서 그 행의 `created_at`을 `verify-resend:`에 남겨 간격은 센다(06 ACC-1i·1j, #638). 칸은 늘리지 않는다 |
| `member_acknowledgement` 약관·안내 확인 기록(공유 동의는 여기가 아니라 행동 기록 `SHARE_CONSENT`) | B | `member_id`, `kind`(AGE_14_CONFIRMED/TERMS_AGREED/PRIVACY_NOTICE_ACK), `text_version`(예: `2026-11-12`), `agreed_at` | 문구는 판 번호가 붙은 정적 페이지. 내용이 바뀌면 새 판에 다시 확인. B 분류와 탈퇴 시 삭제를 유지한다. 회원 행은 가려 남기고 이 확인 기록은 0장의 탈퇴 전용 삭제 경로에서 지운다(호실 삭제 함수의 대상이 아님). **기록 공유 동의는 여기 두지 않고 `action`의 `SHARE_CONSENT`(payload에 문구 판)로**: 호실 기록과 함께 보관·삭제되어 공유된 기록이 남는 동안 동의 증빙도 남는다 |
| `sms_opt_out` 수신 거부 | C | `phone_hmac`(PK), `created_at` | 현재 발송 금지 목록. 거부 사실은 `OPT_OUT` 행동에 남긴다. 번호 주인이 가입·번호 인증을 완료하는 트랜잭션에서 앱이 해당 행을 지우고 `deletion_log.phone_hmac`과 `AUDIT_WRITE` 아웃박스를 함께 보존한다. 인증 코드 발급·검증만으로는 해제하지 않는다. UPDATE 없이 추가·삭제하며 `version`은 두지 않는다 |
| `sms_send_hold` 전체 문자 보류 | C | `id`(uuid), `reason`(`PROVIDER_CONFIG` 업체 설정 오류로 앱이 시작, `MANUAL` 운영자 일회성 실행), `started_at`, `released_at`(NULL이면 보류 중) | 받는 사람과 상관없이 새 문자를 모두 멈춘 기록(#623, V33). 보류 중에는 아웃박스 문자를 꺼내지 않고 인증 문자는 인증번호를 만들기 전에 거절한다. 풀리지 않은 줄은 한 줄까지(부분 유일 색인). 풀면 `released_at`만 채우고 지우지 않는다(앱은 INSERT·UPDATE만). 번호·업체 응답은 담지 않는다. 번호별 밤 보류·하루 한도(#500)와 다르다 |

### 2-2. 호실과 참여

| 테이블 | 종류 | 칸 | 제약·메모 |
|---|---|---|---|
| `part_template` 부위 템플릿 | 고정 | `zone`, `name`, `sort_order`, `optional` | Flyway 기본 데이터(V7), 6구역 29개(현관 3·방 8·주방 5·욕실 7·설비·가전 5·기타 1). 설비·가전만 `optional = true` |
| `region` 법정동 | 고정 | `code`(법정동 코드 `char(10)`, PK), `sido`, `sigungu`(NULL 허용: 세종특별자치시는 시·군·구가 없음), `dong`, `active` | Flyway 기본 데이터(별도 V 파일): 행정표준코드관리시스템 법정동코드 전체자료에서 지금 있는 읍·면·동만(리·행정동 제외). 없어진 동은 지우지 않고 `active = false`(가리키는 호실 기록이 있을 수 있어서). 검색용 인덱스 `(dong)`, 단계 선택은 코드 앞자리(시·도 2자리, 시·군·구 5자리)로 |
| `room_record` 호실 기록 | C | `region_code`(`REFERENCES region(code)`, NOT NULL, 주소는 이 칸 하나. 이름은 `region`에서 읽음), `alias`, `move_in_date`, `status`(LIVING/ENDED/SETTLED), `created_by_side`, `counterpart_first_connected_at`, `ended_at`, `settled_at`, `autoclose_due_at`, `delete_due_at`, `inactivity_notice_due_at`(마지막 당사자 행동 시각은 이 행에 두지 않고 `action`의 `(room_record_id, created_at)` 인덱스로 계산. 모든 행동이 이 행의 version을 올리면 같은 호실의 다른 건끼리 충돌함) | `counterpart_first_connected_at`이 NULL이면 탈퇴 때 통째 삭제. **`joined_into_id`, `joined_at`**: 합류 전 기록이면 합류한 호실 기록을 가리킴(새 행동 없음, 예외는 `ERASE_PHOTO`·`OPT_OUT`, 쓴 사람만 읽기, 삭제는 그 기록을 따라감), `CHECK(joined_into_id <> id)`, 합류한 기록은 다시 합류할 수 없음(서비스 검사). `status`가 ENDED·SETTLED이면 `ended_at` 필수, SETTLED이면 `settled_at`도 필수(DB CHECK). 기한 칸은 사건이 생길 때 저장. `move_in_date`는 두 경우에만 바뀜: ① 비어 있으면 입주 점검 시작이 한 번 채움(06 4-7·INSP-2b, 채운 사실의 원본은 `START_INSPECTION` 행동 payload `moveInDate`. 공유를 그만둔 시각 뒤 상대가 채운 값은 그만둔 사람에게 보이지 않음, 불변식 18) ② 고치기가 반영될 때(같이 확인한 뒤 고친 값은 내가 고친 내용 `correction_request`에) |
| `party` 당사자(측 자리) | C | `side`(TENANT/LANDLORD), `member_id`, `invite_phone`, `status`(EMPTY/NUMBER_ONLY/INVITED/CONNECTED/SHARING_STOPPED/REJECTED/WITHDRAWN), `invite_id`(초대 회차, 초대·번호 고쳐 다시 초대 때마다 새로. 받은 초대의 연결·거절이 함께 보내 예전 초대의 늦은 요청을 가림, #437), `connected_at`, `sharing_stopped_at`(공유 그만두기 시각, 그 사람이 다시 공유하면 NULL) | `UNIQUE(room_record_id, side)`, `UNIQUE(room_record_id, member_id)`(불변식 13). 자기 번호 초대 금지는 서비스 검사. `invite_phone`은 문자를 보내야 해서 평문(RDS 저장소 암호화), 연결·수신 거부·탈퇴 때 NULL. CONNECTED·SHARING_STOPPED이면 `member_id` 필수, SHARING_STOPPED이면 `sharing_stopped_at` 필수(DB CHECK). 수신 중단 때 번호를 지울 수 있도록 NUMBER_ONLY·INVITED의 번호 필수 CHECK는 두지 않는다. 번호 삭제 뒤 자리 상태 전이는 A·D의 수신 중단 기능 구현에서 정하고 테스트한다(03 K, 06 NOTI-8a) |
| `room_part` 호실 부위 | C | `template_id`, `zone`, `name`, `sort_order`, `enabled`, `hidden_at` | 지우지 않고 숨기기만 |
| `link` 링크 | C | `kind`(INVITE/SETTLEMENT_INVITE), `party_id`(받는 자리), `repair_case_id` / `inspection_id`(공유한 기록, 없으면 호실 초대 화면), `token_hash`, `phone_hmac`(발급 때 받는 자리의 초대 번호 HMAC, 원문 없음, 비어 있을 수 있음, 발급 때 한 번만 씀, V23, #83. 문자 그만 받기가 이 값으로 목록에 넣는다), `issued_by_member_id`, `invalidated_at`, `invalidated_reason`, `failed_view_count` | `UNIQUE(token_hash)`. `invalidated_at`과 `invalidated_reason`은 함께 NULL이거나 함께 존재한다. 무효 사유는 REINVITED/CONNECTED/RESIDENCE_ENDED/ISSUER_WITHDRAWN/SHARING_STOPPED/SETTLED(03 C)/INVITE_REJECTED(받는 자리가 초대를 거절, V19, #392). 처음 무효가 된 뒤 시각과 사유를 모두 바꾸지 못한다(불변식 7). SETTLEMENT_INVITE이면 `repair_case_id`·`inspection_id`는 모두 NULL(DB CHECK) |

### 2-3. 행동 기록

| 테이블 | 종류 | 칸 | 제약·메모 |
|---|---|---|---|
| `action` 행동 기록 | **A** | `actor_member_id`(서버 행동은 NULL), `actor_side`, `actor_key`(회원 ID 또는 `server`), `type`, `idempotency_key`, `request_id`(한 요청으로 남긴 행동을 묶는 값. 요청마다 서버가 UUID v7 하나를 만들어 그 요청의 모든 행동(딸린 서버 행동 포함)에 넣는다. FK 없음, 인덱스, V3), `hash_version`(행동 해시를 계산한 입력 형식 버전, 지금 1. NOT NULL·기본값 없음·1 이상, V4), `room_seq`·`prev_hash`·`hash`(해시 체인, 호실마다, **NOT NULL, 첫 마이그레이션부터**), `content_digest`(당시 본 판의 글 내용을 묶은 SHA-256, bytea 32바이트, 내용 대상이 없으면 NULL. 사진 지문은 넣지 않고 행동 `payload`의 `photos`에, 아래 설명), `seen_version_no`(확인할 때 본 모습의 번호 = 판 테이블의 `no`, 정산 끝내기 확인 `CONFIRM_FINISH`면 본 정산 모습 번호 `settlement.snapshot_no`, 06 `seenVersionNo`), payload에 `while_open_objection`(그 순간 보류·이견이 열려 있었으면 NEED_MORE/DISPUTE: 강행 표시), payload에 `solo_reason`(혼자 종료 `CLOSE_ALONE`과 집주인 측이 요청 없이 바로 거주 종료한 `MOVE_OUT`(06 4-3 `move-out`)의 혼자 진행 이유. 값은 `response_request.solo_reason`과 같고, 수리 종료는 물을 상대가 없을 때만이라 `NO_COUNTERPART`·`COUNTERPART_WITHDRAWN`. 세입자 측 `MOVE_OUT`에는 키가 없다. 집주인 측 거주 종료 요청이 미확인이 되어 서버가 적용한 딸린 `MOVE_OUT`(측 없음, `actor_key = server`)은 `UNCONFIRMED`이고 payload에 그 요청 `responseRequestId`도 둔다, #370 A-10), payload에 `asksCheck`(진행 상황 남기기 `NOTE_PROGRESS`에서 [상황이 바뀌었어요]를 켰으면 true, 켜지 않으면 키 없음. 한 건에 7일에 한 번을 행동 기록으로 센다, 06 REP-6d), 대상 칸(`party_id`, `link_id`, `room_part_id`(부위 추가·숨김·다시 보이기·켜고 끔), `notice_id`(다시 보내기·전달 안 됨 표시), `repair_case_id`, `payment_id`, `inspection_id`, `inspection_item_id`, `settlement_id`, `settlement_item_id`, `settlement_transfer_id`, `proposal_id`, `response_request_id`, `correction_request_id`, `cause_note_id`, `progress_note_id`, `photo_id`), `reason`, `payload`(jsonb, 작은 부가 값만) | `actor_key`는 회원 ID, `server`, 링크 열람이면 `link:<링크 ID>`(가입 전 사람, `actor_member_id`는 NULL), 운영 명령이면 `ops:<담당>`(작업 대장과 짝). `UNIQUE(actor_key, idempotency_key)`(한 요청의 여러 행동은 `<키>#2`…, 주체가 다른 딸린 행동은 `<request_id>#n`이라 두 회원이 같은 키를 써도 서버 행동끼리 부딪히지 않음), `UNIQUE(room_record_id, room_seq)`(호실 기록 행을 잠그고 다음 번호·이전 해시는 아래 `action_chain_head`에서 정함. 남은 마지막 행동에서 정하지 않는다(2-10). 작업자도 호실마다 트랜잭션을 나눔. 해시 입력 형식은 아래 「해시 입력 형식」). `CHECK(num_nonnulls(대상 칸들) <= 1)`(0이면 호실 기록 자체: 이사함, 정산 끝내기). 트리거: UPDATE 거절, DELETE는 소유자 권한과 `app.purge`가 함께 있을 때만(호실 기록 통째 삭제, 탈퇴 때 초안 지우기 2-10). 대상 칸마다 부분 인덱스. 이름·번호를 복사하지 않음(불변식 1). **응답 행동의 사유는 `reason`에**, payload에는 답(`answer`)만 둔다(06 REP-9, #155) |
| `action_chain_head` 체인 머리 | C | `room_record_id`(UNIQUE, `ON DELETE CASCADE`), `last_seq`(bigint, 1 이상), `last_hash`(bytea 32바이트), `created_at`, `version` | 호실마다 한 행. **지금까지 쓴 가장 큰 번호와 그 행동의 해시**이고, 그 행동이 탈퇴로 지워져도 그대로 둔다(#128). 행동 기록 저장(`JpaActionWriter`)만 읽고 쓴다: 호실 잠금 뒤 이 행을 `FOR UPDATE`로 읽어 `room_seq = last_seq + 1`, `prev_hash = last_hash`로 쓰고 같은 트랜잭션에서 두 칸을 올린다. 첫 행동(`CREATE_ROOM`)이 행을 만든다(`last_seq` 1). 행동이 있는데 머리가 없거나 머리가 남은 마지막 행동보다 작으면 쓰지 않고 실패한다(버그를 드러냄). 바뀌는 칸은 `last_seq`·`last_hash`·`version`뿐이고, 부분 삭제(2-10)는 이 행을 건드리지 않는다. 호실 통째 삭제 때만 CASCADE로 함께 지워진다. 원본은 `action` + `deletion_log`(두 곳의 가장 큰 번호와 해시)라 다시 계산할 수 있다. `room_record`(A 도메인 엔티티, `@Version`)에 칸을 두지 않은 것은 행동마다 호실 행을 고치면 그 엔티티의 낙관적 잠금·전체 칸 UPDATE와 부딪혀서다 |
| `supplement` 보충 | B | 대상 칸(`repair_case_id` 하자 / `payment_id` 지불 / `inspection_item_id` 점검 항목), `side`(보충한 측 = 기록한 측), `description`(덧붙인 설명, 사진만 보충하면 NULL), `created_at`(행동 시각과 같음) | [보충하고 다시 확인 요청](03 G) 한 번에 한 행(V8, #155). `CHECK(num_nonnulls(대상 칸) = 1)`, 대상마다 `(대상, room_record_id)` 복합 FK·부분 인덱스. 트리거: UPDATE·DELETE 거절(호실 통째 삭제만 CASCADE). 보충 행동(`SUPPLEMENT`·`SUPPLEMENT_PAYMENT`·`SUPPLEMENT_ITEM`)의 `content_digest`는 이 행(판 종류 `supplement`, 판 번호 1, 칸 `description`). 사진은 칸이 없고 그 행동의 payload `photos`로 이어진다. 세 도메인이 `action`의 `SupplementWriter`로 쓴다. 마지막 보충 시각(7일 간격)은 행동 기록이 원본 |

내용 지문과 행동 해시는 나눠 계산한다. `content_digest`는 당시 본 판의 글 내용을 정해진 입력 형식으로 묶은 SHA-256이고, `action.hash`는 이전 해시·행동 정보·요청 ID(`request_id`)·대상 ID·판 번호·`content_digest`를 포함해 계산한다. 같은 판의 내용 지문은 재사용할 수 있지만, 실제 내용을 확인할 때는 본문으로 다시 계산하고, 사진은 파일 지문을 행동 payload의 지문과 비교한다. **사진 지문은 판이 아니라 그 사진을 붙인 행동의 payload `photos`에 남는다**: 한 장마다 `photoId`·`originalSha256`(64자 소문자 hex, 원본만, 썸네일 제외)·`sortOrder`, 순서는 `(sortOrder, photoId)` 오름차순. 사진만 더할 때는 새 판을 만들지 않는다(수리·지불·점검 공통, #107·#141). **행동 체인 검증만으로 본문까지 검증했다고 보지 않는다.** 내용 대상이 없는 행동만 NULL이며, 어떤 행동에 어떤 판을 연결하는지는 각 도메인 구현에서 테스트로 고정한다(기준: 새 판을 만드는 행동은 그 새 판, 응답·확인처럼 본 판에 대고 하는 행동은 **본 판**(`seen_version_no`의 판, 지금 판이 아님), 판을 보지 않는 행동은 NULL. `docs/guides/action-pipeline.md` 3-3). DB는 지문의 길이만 검사하며 계산·내용 대상 행동의 필수 여부는 앱이 보장한다. 지문은 암호화나 익명화가 아니므로 개인정보 위험이 없어지는 것은 아니다.

**해시 입력 형식**(#72, `action/rule`의 `ActionHash`·`ContentDigest`, 테스트 벡터로 고정). 저장된 해시를 다시 계산하는 기준이라 한 번 정하면 바꾸지 않고, 바꿀 일이 생기면 `hash_version`을 올린다.

| 항목 | 규칙 |
|---|---|
| 이어 붙이기 | 모든 칸을 `[길이 4바이트][값]`으로. NULL은 길이 `-1`(빈 글자와 다르다). 정수는 모두 8바이트 빅엔디언, UUID는 16바이트, 글자는 UTF-8 |
| 행동 해시 칸 순서 | `hash_version` → `record.action`의 칸 순서(`id`·`hash` 제외, 대상 17칸은 각각, V3 `request_id`는 맨 끝). 순서는 코드에 목록으로 고정하고 DB에서 읽지 않는다 |
| 첫 행동 | `room_seq` 1의 `prev_hash`는 32바이트 0 |
| 시각 | 앱이 마이크로초로 자른 값으로 계산하고 같은 값을 저장한다(timestamptz가 더 작은 자리를 반올림하므로). 입력은 1970-01-01 UTC부터의 마이크로초. 한 요청의 행동(딸린 행동 포함)은 pipeline이 한 번 정한 같은 시각을 쓴다(09 3-1 순서 8). 한 호실에서 이 시각은 앞 행동(`room_seq`가 하나 앞인 남은 줄)보다 늘 늦다(벽시계가 같거나 이르면 앞 행동 + 1µs, #799). 해시는 이렇게 정한 시각으로 계산한다 |
| payload | **최상위는 SQL NULL이거나 JSON 객체만**(V4 `ck_action_payload_object`. 최상위 JSON `null`을 받으면 SQL NULL과 같은 입력이 됨). 안쪽은 종류 1바이트를 붙여 재귀로 쓴다: 글자 `S`(enum은 이름), 정수 `I`(long 범위), 참거짓 `B`, 없음 `N`, 객체 `O`(키의 UTF-8 바이트 순, jsonb 키 순서와 상관없음), 목록 `L`(순서대로). **소수는 거절**한다. 해시 입력은 도메인이 넘긴 값을 그대로 쓰지 않고 **JSON으로 바꿨다가 다시 읽은 값**이다(`UUID`·날짜·enum이 jsonb와 같은 글자가 되고, 검증 때 DB에서 읽은 값과 같은 입력이 됨). 빈 payload는 `{}`가 아니라 NULL로 저장하고 해시 입력도 NULL이다 |
| 내용 지문 | 형식 버전 → 판 종류(테이블 이름) → 판 ID → 판 번호 → 칸 수 → 칸마다 이름·값. 사진은 넣지 않는다(위 payload `photos`) |
| 칸을 더할 때 | `action`에 칸을 더하는 PR은 그 칸을 해시 입력에 넣을지 정하고, 넣으면 `hash_version`을 올린다 |

`type` **전체 목록**(이 목록은 여기에만 있다). `apply`의 분기와 API 끝 단어가 이 목록을 따른다. 새 행동은 이 표와 새 V 파일의 `ck_action_type`을 같은 PR에서 고치고, 그 행동을 쓰는 기능의 06 2장 추적표 ERD 칸에도 이름을 적는다.

| 영역 | 행동 종류 |
|---|---|
| 호실·참여 | `CREATE_ROOM`, `EDIT_ROOM_INFO`(쓰지 않음: 호실 정보 고치기는 이번 프로젝트에서 만들지 않는다(06 ROOM-1 Won't, #752). enum과 V1 `ck_action_type`에는 그대로 두고 지우지 않는다), `ADD_PART`, `HIDE_PART`, `SHOW_PART`(숨긴 부위 다시 보이기, V5), `TOGGLE_PART`, `INVITE`, `CHANGE_INVITE_PHONE`, `REJECT_INVITE`, `CONNECT`, `JOIN`, `SHARE_CONSENT`, `STOP_SHARING`, `RESUME_SHARING`, `MOVE_OUT`, `REQUEST_END`, `CONFIRM_END`, `REJECT_END`("아직 살고 있어요", 사유, 06 4-3 `/move-out/reject`), `CONFIRM_LIVING` |
| 링크·통지 | `LINK_VIEW`(`link:<ID>`), `OPT_OUT`, `RESEND_NOTICE`, `RENOTIFY`(서버), `MARK_UNCONFIRMED`(서버), `MARK_UNDELIVERED`(서버) |
| 수리 | `REGISTER`, `SUPPLEMENT`, `RESPOND_DEFECT`, `START_REPAIR`, `REQUEST_CLOSE`, `CONFIRM_CLOSE`, `NOT_YET`, `CLOSE_ALONE`, `REOPEN`(CHECK에는 남기고 받지 않음, decisions 2026-11-25), `ADD_PHOTO`, `ASK_PROGRESS`, `NOTE_PROGRESS`, `RESPOND_SITUATION`, `NOTE_CAUSE`, `RESPOND_CAUSE` |
| 고치기 | `CORRECT`, `RESPOND_CORRECTION`, `ACCEPT_ALL_CORRECTIONS`(쓰지 않음: [모두 확인]은 고친 내용마다 `RESPOND_CORRECTION`을 한 요청에 남기고 payload `acceptAll`로 표시, #278), `RESUBMIT_CORRECTION`, `WITHDRAW_CORRECTION` |
| 돈·제안 | `RECORD_PAYMENT`, `RESPOND_AMOUNT`, `SUPPLEMENT_PAYMENT`, `PROPOSE`, `AGREE`, `DISPUTE_PROPOSAL`, `COUNTER`, `WITHDRAW` |
| 점검 | `START_INSPECTION`, `ADD_ITEM`, `ADD_PART_PHOTO`, `REQUEST_INSPECTION_CONFIRM`, `RESPOND_ITEM`, `SUPPLEMENT_ITEM`, `CONFIRM_ALL`, `LOCK`(서버. [혼자 잠그기]는 누른 회원의 행동, payload `lockReason` `SOLO` + `solo_reason`(`CLOSE_ALONE`과 같은 키), #392), `FINISH_INSPECTION` |
| 정산 | `OPEN_SETTLEMENT`, `INCLUDE_CANDIDATE`, `ADD_SETTLEMENT_ITEM`, `PROPOSE_EXCLUDE`, `RECORD_TRANSFER`, `RESPOND_TRANSFER`, `PROPOSE_FINISH`, `CONFIRM_FINISH`, `NOT_YET_FINISH`, `FINISH_ALONE`, `CLOSE_FINISH_REQUEST`(서버, 정산이 바뀌어 닫힘), `AUTOCLOSE`(서버) |
| 사진 | `HIDE_PHOTO`, `SHOW_PHOTO`, `MARK_PHOTO_WRONG`, `UNMARK_PHOTO_WRONG`(올린 사람), `ERASE_PHOTO`(올린 사람 또는 `ops:<담당>`) |
| 계정(호실 밖) | 회원 변경은 행동 기록이 아니라 신원 칸 예외라 값 없이 내부 기록만: 이름 변경, 비밀번호 변경·재설정, 번호 변경, 탈퇴. 이름 변경의 내부 기록은 테이블이 아니라 앱 로그 한 줄이고, 변경이 커밋된 뒤에만 회원 ID(앞 8자리, 04 "로그")와 변경 사실만 남긴다(같은 이름이면 남기지 않음, decisions 2026-11-26). 비밀번호 변경(06 ACC-4a)·재설정(ACC-5b)도 같은 방식으로 앱 로그 한 줄(`비밀번호 변경: 회원 <앞 8자리>`·`비밀번호 재설정: 회원 <앞 8자리>`)을 토큰 폐기와 함께 커밋된 뒤에만 남기고, 비밀번호·해시·번호는 남기지 않는다(실패하거나 회원이 없는 번호의 재설정이면 남기지 않음, #262). 번호 변경·탈퇴는 그 기능을 만들 때 정한다 |

`RESPOND_*` 행동은 값 `ACK` / `NEED_MORE` / `DISPUTE`(보류·이견은 사유 필수)를 가진다. 보류·이견 뒤에는 같은 행동으로 `ACK`를 다시 남길 수 있고(정산 완료 전), `ACK` 뒤의 응답은 거절한다(`ACK_FINAL`).

### 2-4. 공통 장치: 돈 안건 장치와 기다림 타이머

| 테이블 | 종류 | 칸 | 제약·메모 |
|---|---|---|---|
| `proposal` 제안 | B | 대상 칸(`repair_case_id` 부담 / `settlement_item_id` 정산 항목 / `settlement_id` 보증금), `proposed_by_side`, `counter_of_id`(역제안이면 상대의 이전 제안), `replaces_id`(답 전에 [바꾸기]로 바꾼 내 이전 안), `round`, `no_cost`, `exclude`, `reason`(정산 항목 [바꾸기]의 사유, 06 SET-2d `REASON_REQUIRED`) | `CHECK(num_nonnulls(대상) = 1)`. 공통 칸과 대상 칸만 둔다(기능별 내용은 그 기능의 테이블에. 정산 항목의 금액·방향은 제안 줄, 사유는 `reason`). B라 상태 칸이 없다. **어느 안이 기다리는 중인지는 안건 머리(C)가 정한다**: `repair_case.current_proposal_id`, `settlement_item.current_proposal_id`, `settlement.current_deposit_proposal_id`. 가리키는 칸이 하나라 **한 안건에 기다리는 안은 구조상 하나**다(제안 행에 부분 유니크를 걸지 않음, 동시 요청은 호실 기록 행 잠금으로 한 줄로 섬). **기다리는 안** = 머리가 가리키는 안. 상대에게 물을 수 있으면(상대가 연결된 회원이고 양쪽 공유 중단 제한이 없고 호실 단계가 열 수 있음, 지불 금액 확인과 같은 조건) 그 안건의 `PROPOSAL` 응답 요청이 WAITING 또는 UNCONFIRMED로 함께 열려 있다. 물을 수 없을 때 낸 안은 요청 없이 기다리고(03-상태 1-4 "연결 전 상대" ②, 03-상태 B), 상대가 연결하거나 다시 공유한 뒤 연다(#471). 규칙(03-상태 1-2·E): ① **미확인도 정산 완료 전까지는 기다리는 안**이다. 합의는 그대로 쓰이고 "바꾸자는 안 있음"이 함께 보이며, 상대는 늦게라도 동의할 수 있다(06 MONEY-3d) ② 답 전에 바꾸면(미확인 안 포함) 새 제안 행(`replaces_id` = 이전 안, `round`는 이전 안 그대로)을 만들고 머리를 옮긴다. 응답 요청은 안건을 가리키므로 같은 요청에 그대로 묶이고(미확인이었으면 WAITING으로 돌아감) 문자는 다시 가지 않으며 기한만 다시 정한다(06 SET-2e) ③ 상대의 안이 기다리는 중에 낸 안은(합의 뒤 바꾸자는 안 포함) 그 안에 대한 **다른 안**(역제안, `counter_of_id`)이다. 머리를 옮기고 이전 안의 요청은 ANSWERED, 다른 안에 새 요청 ④ 바탕 금액이 같이 확인돼 바뀌면(03-상태 E "지불 합계 변경") 같은 트랜잭션에서 **합이 새 전체 금액과 맞지 않는 안을 모두 내린다**: 합의한 안의 합이 다르면 `agreed_*`를 비우고(합의가 풀림, 비용 없음 안은 확인된 합이 0일 때만 맞음), 기다리는 안의 합이 다르면 합의 전후와 상관없이 `current_*`를 비우고 그 요청을 `CLOSED`(`closed_reason = AMOUNT_CHANGED`, "금액이 바뀌어 닫힘")로 닫는다. 상태 칸은 합의가 남으면 그대로, 합의도 기다리는 안도 없으면 미정(**합의 대기이면 기다리는 안이 있다**, 03-상태 1-2 "합의 대기"). 이전 합의는 제안 행과 `AGREE` 행동으로 참고 표시 ⑤ 답 전에 낸 쪽이 거두면(`WITHDRAW`) `current_*`를 비우고 그 요청은 `WITHDRAWN`이다. 상태는 합의가 있으면 그대로, 없으면 미정(03-상태 1-2 "철회"). 정산 항목은 미정이 없어 합의가 있을 때만 거둔다(`settlement_item.status`에 미정 없음). `exclude = true`이면 `settlement_item_id` 필수(DB CHECK). |
| `proposal_line` 제안 줄 | B | `proposal_id`, `line_kind`(TENANT/LANDLORD/THIRD_PARTY 부담 · DEDUCT/ADD 정산 · DEPOSIT 보증금), `third_party_label`, `amount` | `amount bigint CHECK (amount >= 0)`. `third_party_label`은 THIRD_PARTY 줄에서만 허용한다(DB CHECK). 부담 줄의 합 = 전체 금액은 서비스 검사. 비율 칸 없음 |
| `response_request` 응답 요청 | C | `kind`(DEFECT_CONFIRM/SITUATION_CHECK/CORRECTION_CONFIRM(기록당 하나, 대상은 기록: 수리 건·지불·점검 항목(`inspection_item_id`)·송금, 입주일이면 대상 칸을 비워 호실 기록. 한 기록은 원래 기록한 측만 고쳐 한 방향이라 일반 유니크 그대로, #118. 대기 중인 고친 내용이 0개가 되면 ANSWERED)/AMOUNT_CONFIRM/PROPOSAL/CLOSE_CONFIRM/INSPECTION_CONFIRM/RECEIPT_CONFIRM/SETTLE_FINISH/END_REQUEST/PROGRESS_CHECK), 대상 칸(`repair_case_id`, `payment_id`, `inspection_id`, `inspection_item_id`, `settlement_item_id`, `settlement_id`, `settlement_transfer_id`, `progress_note_id`, 없으면 호실 기록. `PROPOSAL`은 제안이 아니라 **안건**(수리 건 부담·정산 항목·정산 보증금)을 가리킨다: 기다리는 안이 바뀌어도 같은 요청), `requested_by_side`, `first_notified_at`(첫 통지가 전달된 시각 = min(문자 전달됨, 링크 열람, 회원의 알림 열람). 문자를 끈 회원은 서비스 안 알림 생성 시각. 연결·다시 공유를 마친 화면의 요청 목록 표시도 알림 열람이다. 처리 순서가 뒤바뀌어 더 이른 증거가 나중에 오면 이 칸만 이른 쪽으로 고치고 이미 저장한 `renotify_due_at`은 당기지 않는다(받는 쪽에 불리하게 앞당기지 않음, decisions 2026-11-26 기다림 시작 줄. A 동의·B·C 답 대기, #302). 06 NOTI-3b~3d, 03 1-4), `renotify_due_at`, `unconfirmed_due_at`, `status`(WAITING/ANSWERED/UNCONFIRMED/WITHDRAWN(요청한 쪽이 거둠)/CLOSED), `closed_reason`·`closed_at`(CLOSED일 때만, 아래), `solo_reason`(UNCONFIRMED/OPTED_OUT/COUNTERPART_WITHDRAWN(상대 탈퇴)/SHARING_STOPPED/SMS_UNDELIVERED(다시 보낸 문자까지 전달을 확인하지 못함: 업체가 확인한 실패와 3일까지 결과 모름 포함, 받지 않았다는 확정이 아님)/NOT_CONNECTED(초대했지만 연결 전, 화면 "아직 연결하지 않았어요")/NO_COUNTERPART(번호 없음·초대 전)/INVITE_REJECTED(초대한 번호의 상대가 거절, 거주 종료·점검 확인만, V19. room의 거절 저장 연결 뒤 엶)) | `CHECK(num_nonnulls(대상) <= 1)`. 작업자는 이 테이블만 본다: 부분 인덱스 `(renotify_due_at) WHERE status = 'WAITING'`와 `(unconfirmed_due_at) WHERE status = 'WAITING'`, `FOR UPDATE SKIP LOCKED`. "혼자 진행할 수 있나" 함수도 이 행을 본다. 요청 종류마다 "기한이 지나면 혼자 진행이 열리나"를 코드의 성질로 둔다(칸 없음, 확인 카드의 두 칸 나누기에 씀). 같은 기록의 고친 칸이 더해지거나 기다리는 안이 바뀌면 같은 트랜잭션에서 기한을 다시 정한다. `PROPOSAL`은 안건마다 기다리는 요청 하나: 부분 유니크 `(COALESCE(repair_case_id, settlement_item_id, settlement_id)) WHERE kind = 'PROPOSAL' AND status IN ('WAITING', 'UNCONFIRMED')`(미확인도 기다리는 안이라서, 2-4 `proposal`. NULL이 섞인 복합 유니크는 걸리지 않아 한 값으로 합침, ID가 UUID라 세 칸이 겹치지 않음). **닫힌 이유**: `CHECK((status = 'CLOSED') = (closed_reason IS NOT NULL))`, `closed_at`도 같이 채움(나중에 더하면 이미 닫힌 행은 이유를 알 수 없어 첫 마이그레이션부터). 값과 화면 말: `SHARING_STOPPED`("공유 중단으로 닫힘", 03-상태 B), `COUNTERPART_WITHDRAWN`("상대 탈퇴로 닫힘", 03-상태 L), `SETTLED`("정산 완료로 닫힘", 03-상태 G), `CLOSED_BY_BOTH`("처리 완료로 닫힘", 06 REP-7l), `INVITE_REJECTED`(초대 거절로 닫힘. 초대한 측이 요청한 열린 요청만, 화면 말은 정하기 전, #392·V19), `SETTLEMENT_CHANGED`("정산 내용이 바뀌어 닫혔어요", 06 SET-5b), `AMOUNT_CHANGED`("금액이 바뀌어 닫힘", 03-상태 E), `ROOM_ENDED`("거주 종료로 닫힘": 거주 종료가 되는 트랜잭션에서 `DEFECT_CONFIRM`·`PROGRESS_CHECK`·`SITUATION_CHECK`는 열린 것(WAITING·UNCONFIRMED) 모두, `CLOSE_CONFIRM`은 WAITING만(미확인 종료 확인과 수리 상태는 그대로, 03-상태 3장 권한 표 "열린 수리 건의 수리 행동"). 닫힌 뒤에도 정산 완료 전까지 기록 화면에서 늦게 답할 수 있지만 요청은 닫힌 그대로다. 03-상태 K "거주 종료 뒤", 06 ROOM-9a, decisions 2026-11-13, #370 B-1). `SETTLE_FINISH`는 요청 행에 정산 모습을 따로 두지 않는다: 정산을 바꾸는 행동이 같은 트랜잭션에서 `settlement.snapshot_no`를 올리고 기다리는 끝내기 요청을 `CLOSED`(`SETTLEMENT_CHANGED`)로 닫는다. 상대의 확인(`CONFIRM_FINISH`)은 본 번호(`seen_version_no`)가 지금 `snapshot_no`와 다르면 `VERSION_CONFLICT`(03-상태 1-4, 06 SET-5e) **일반 요청은 같은 호실·같은 종류·같은 대상의 WAITING이 하나**: 대상 칸 전체를 `NULLS NOT DISTINCT`로 비교하는 부분 유니크(대상 칸이 전부 NULL이면 호실 자체). PROPOSAL은 WAITING·UNCONFIRMED에서 안건당 하나, INSPECTION_CONFIRM은 WAITING에서 점검 × 요청 방향마다 하나라는 기존 예외를 유지한다. SITUATION_CHECK는 `progress_note_id`가 필수이고 다른 대상 칸은 비운다. |

### 2-5. 수리와 돈

| 테이블 | 종류 | 칸 | 제약·메모 |
|---|---|---|---|
| `repair_case` 수리 건 | C | `current_content_id`, `confirmed_content_id`(같이 확인한 모습), `status`(NOT_STARTED/IN_PROGRESS/CLOSE_WAIT/DONE)(수리 진행, 하자 인정과 따로), `closed_by`(BOTH/TENANT/LANDLORD), `defect_ack`(PENDING/ACK/NEED_MORE(보류)/DISPUTE/UNCONFIRMED), `money_status`(UNDECIDED/PENDING/AGREED/DISPUTE/NO_COST), `current_proposal_id`(답 기다리는 제안, 2-4), `agreed_proposal_id`, `previous_case_id`(재발), `created_by_side`, `solo`, `first_shown_at` | 상태 칸은 `apply` 결과로만 바뀜. `first_shown_at`이 NULL이면 탈퇴 때 지우는 초안(2-10) |
| `repair_content` 수리 건 내용 판 | B | `repair_case_id`, `no`(판 번호, 1부터), `room_part_id`, `title`(필수), `description`(NULL 허용), `previous_id`, `created_by_side` | 고치면 새 판. `UNIQUE(repair_case_id, no)`. 처리 완료(양측 확인)된 수리 건은 새 판을 만들지 않음(`CLOSED_BY_BOTH`, 06 REP-7k) |
| `cause_note` 원인 설명 | B | `repair_case_id`, `side`, `text`, `basis`(GUESS/SEEN/EXPERT/HEARD), `expert_name`, `previous_id` | 고치면(문장이든 근거 종류든) **언제나 새 행**(`previous_id`로 이전 설명), 고친 내용(`correction_request`)을 쓰지 않음(06 REP-8c). 상대 응답(ACK/NEED_MORE/DISPUTE)은 행동 기록(`cause_note_id`)이고 그 행에만 붙음. 같은 이전 설명의 다음 수정본은 하나만 허용한다(`previous_id`가 있을 때 유일). 이미 수정된 설명에서 다시 고치려 하면 `VERSION_CONFLICT`로 거절하고 최신 설명을 다시 보게 한다 |
| `progress_note` 진행 상황 | B | `repair_case_id`, `side`, `text`(사진만 남기면 빈 글자), `created_at`(행동 시각과 같음), `answers_request_id`(진행 상황 묻기에 대한 답이면), `asks_check`("상황이 바뀌었어요" 확인 요청이면 true. 상대 응답은 작은 C 행 `progress_note_response`(맞아요 / 보류 / 이견)와 응답 요청 `SITUATION_CHECK`) | 수리 상태·돈 상태와 무관. 고치려면 새 행. 사진은 `photo.progress_note_id`. 행동 `ASK_PROGRESS`(응답 요청 `PROGRESS_CHECK`), `NOTE_PROGRESS`. "오래 멈춘 건"은 저장하지 않고 조회로 계산(마지막 당사자 행동 시각) |
| `progress_note_response` 상황 변화 응답 | C | `progress_note_id`, `side`(응답한 측), `answer`(ACK/NEED_MORE/DISPUTE), `reason`(지금 답의 사유) | `asks_check = true`인 진행 상황에만. `UNIQUE(progress_note_id)`(지금 답 하나, 바뀐 이력은 행동 `RESPOND_SITUATION`). 답이 바뀌면 `answer`와 `reason`을 함께 고친다(0장 예외: 사유는 지금 답의 일부라, 그대로 두면 맞아요로 바뀐 행에 예전 보류 사유가 남음. 사유의 이력은 행동의 `reason`). `side`·`created_at`(처음 답한 시각)은 그대로. 보류·이견 → ACK는 정산 완료 전까지, ACK 뒤는 거절(`ACK_FINAL`). 06 4-6 `progress-notes/{id}/respond` |
| `payment` 지불 | C | `repair_case_id`, `current_version_id`, `confirmed_version_id`(상대가 맞아요·보류·이견으로 본 판. 보충 뒤에도 유지), `confirm_strength`(ONE_SIDE/EVIDENCE/BOTH), `response`(PENDING/ACK/NEED_MORE/DISPUTE, 응답 전은 PENDING, V6), `first_shown_at` | 한 수리 건에 지불 여러 개, 지불 하나는 한 수리 건에만. 나누기 기준 금액은 `response = ACK`인 지불의 확인된 판(`confirmed_version_id`) `amount`의 합(그 판의 `payee_kind = COUNTERPART`인 지불은 뺌) |
| `payment_version` 지불 판 | B | `payment_id`, `no`(판 번호), `payer_kind`(TENANT/LANDLORD/THIRD_PARTY), `payer_label`(제3자면 이름 대신 관계: 가족·윗집·보험사), `payee_kind`(VENDOR/COUNTERPART/THIRD_PARTY), `payee_label`, `amount`, `paid_on`(사용자 입력 날짜), `recorded_by_side`(보낸 쪽/받은 쪽), `evidence_kind`, `previous_id` | `amount >= 0`. `UNIQUE(payment_id, no)`. 중복 검사(같은 수리 건·방향·금액 30일)는 서비스. 증빙이 있었는지는 붙은 사진 카드로 판단(탈퇴로 파일이 지워져도 카드는 남음) |
| `correction_request` 고친 내용 | C(만든 뒤에는 상태만 바뀜) | (같이 확인한 뒤 고칠 때 생김. **칸 하나 + 새 값 + 기준 판**: `field`, `new_value`(jsonb), `base_version_id`(그때 도장 찍힌 판), 칸마다 확인 전은 하나(아래 부분 UNIQUE), 다시 고치면 이전 것은 `SUPERSEDED`), 대상 칸(`repair_case_id`, `payment_id`, `inspection_item_id`, `settlement_transfer_id`, 없으면 호실 기록의 입주일), `target_key`(대상 종류 + ID를 합친 NOT NULL 문자열, 칸마다 하나 제약에 씀), `retry_of_id`(거절된 고친 내용을 근거를 더해 다시 보낼 때 이전 행), `requested_by_side`, `reason`, `status`(WAITING/ACCEPTED/REJECTED/UNCONFIRMED/WITHDRAWN/SUPERSEDED/CLOSED), `closed_reason`·`closed_at`(CLOSED일 때만: `SHARING_STOPPED`/`COUNTERPART_WITHDRAWN`/`SETTLED`/`CLOSED_BY_BOTH`/`INVITE_REJECTED`(초대 거절 때 초대한 측의 확인 전 고친 내용을 그 확인 요청과 함께 닫음, room 거절 저장, V19, #478), 값과 화면 말은 2-4 `response_request`와 같음) | 미리 만든 판을 두지 않는다(통째 반영 방지). 상대가 확인하면 **그때의 도장 찍힌 판 + 이 칸만** 합쳐 새 판을 만들고 두 가리킴을 함께 옮김. 기준 판 이후 같은 칸이 바뀌었으면 합치지 않고 다시 확인. 부분 UNIQUE는 `(target_key, field) WHERE status = 'WAITING'`. 대상이 아닌 것: 처리 완료(양측 확인)된 수리 건의 내용(`CLOSED_BY_BOTH`), 원인 설명(고치면 새 `cause_note`). 처리 완료(양측)가 되는 트랜잭션에서 그 수리 건 내용의 WAITING 고친 내용과 그 응답 요청을 `CLOSED`(`CLOSED_BY_BOTH`)로(지불 고친 내용은 그대로, 06 REP-7l). `CHECK((status = 'CLOSED') = (closed_reason IS NOT NULL))`. `REJECTED`는 보류·이견의 공통 처리 상태이며 응답 종류가 아니다. 구분과 사유는 이 요청을 가리키는 `RESPOND_CORRECTION` 행동의 `payload.answer`(NEED_MORE/DISPUTE)와 `reason`에 보존하고 조회한다. 응답이 바뀌면 새 행동을 남기며 조회는 마지막 응답을 쓴다. 별도 `answer` 칼럼은 두지 않는다. **행동의 대상과 내용 지문**(#258): 도장 전 고치기(`CORRECT`, 행 없음)는 대상 = 그 기록(수리 건 등), 지문 = 새 판. 도장 뒤 고치기는 칸마다 `CORRECT` 하나이고 대상 = 새 고친 내용, 지문 = 그 행(판 종류 `correction_request`, 판 번호 1, 칸 `target_key`·`field`·`new_value`·`base_version_id`·`reason`). 지불의 즉시 적용과 고친 내용 맞아요는 행동 payload에 결과 판 번호 `appliedVersionNo`를 남긴다. 응답(`RESPOND_CORRECTION`)은 대상 = 고친 내용, `seen_version_no` = 본 앞모습(도장 판) 번호, 지문 = 그 본 판. 거두기(`WITHDRAW_CORRECTION`)는 대상 = 고친 내용, 지문 없음 |

### 리뷰에서 확인한 칸의 용도

| 칸 | 결정과 근거 |
|---|---|
| `payment.confirm_strength` | 유지. 03 F의 한쪽 기록/증빙 있음/양측 확인 표시와 06 추적표 MONEY-2에 사용한다. 상대 확인이면 BOTH, 확인 전 증빙 카드가 있으면 EVIDENCE, 그 밖은 ONE_SIDE이며 보류·이견은 `response`로 별도 표시한다. 파일이 지워져도 증빙 카드는 남는다 |
| `repair_case.solo` | 유지. 06 ROOM-7의 혼자 남긴 기록 표시를 위한 상태 사본이다. 상대 연결 시 확인 요청이 생기는 규칙은 03 1-1을 따른다 |
| `repair_case.confirmed_content_id` | 유지. 03 G의 도장 찍힌 모습을 가리키며, 확인 전 고친 내용이 있어도 공동 화면의 기준 판을 잃지 않게 한다 |
| `link.failed_view_count` | 유지. 06 LINK-2 추적표의 링크 화면 보호용 횟수다. 링크를 식별할 수 있는 요청의 실패만 이 칸에 기록하고, 없는 토큰의 반복 조회는 04의 IP별 제한으로 처리한다. 실패 횟수만으로 링크를 무효화하는 규칙은 추가하지 않는다 |
| `photo.sort_order` | 유지. 같은 대상에 추가할 때 기존 순서 다음부터 제출 순서대로 번호를 정하고, 등록 뒤에는 순서 변경 기능을 두지 않는다 |
| `settlement.opened_at` | 제거. 정산은 열 때 생성하므로 공통 `created_at`으로 같은 사실을 표현한다 |
| `repair_case.related_case_id` | 제거. 현재 요구사항에 별개 하자 사이의 연결 기능이 없다. 재발 연결인 `previous_case_id`는 유지한다 |

### 2-6. 점검

| 테이블 | 종류 | 칸 | 제약·메모 |
|---|---|---|---|
| `inspection` 점검 | C | `kind`(MOVE_IN/MOVE_OUT), `author_side`, `status`(DRAFT/REQUESTED/LOCKED), `late`, `locked_at`, `lock_reason`(ALL_RESOLVED/NO_ITEMS/SOLO), `first_shown_at` | `UNIQUE(room_record_id, kind)`(먼저 저장된 측이 기준). 퇴거 점검의 잠김은 거주 종료와 별개. `SOLO`는 [혼자 잠그기](03 H, 항목이 없어도 `SOLO`)이고 구체 이유는 `LOCK` payload `solo_reason`(#392, V1 CHECK는 고치지 않고 새 V 파일로 허용) |
| `inspection_item` 점검 항목 | C | `inspection_id`, `current_version_id`, `confirmed_version_id`, `status`(PENDING/ACK/NEED_MORE/DISPUTE/UNCONFIRMED, 수리 건 `defect_ack`와 같은 값이라 06 API의 응답 값 ACK·NEED_MORE·DISPUTE를 바꾸지 않고 씀), `added_by_side`, `added_after_lock`(잠긴 뒤 추가), `added_after_end` | 항목 = 적은 하자만. 빠뜨린 하자 더하기는 새 기록(누구든, 더하지 않은 쪽이 확인). 확인 요청 `INSPECTION_CONFIRM`은 점검 × 요청 방향마다 하나(부분 유니크 `(inspection_id, requested_by_side) WHERE WAITING`), 두 방향이 모두 끝나야 잠김. 적지 않은 부위는 행이 없음("기록 없음") |
| `inspection_item_version` 점검 항목 판 | B | `inspection_item_id`, `no`(판 번호), `room_part_id`, `description`, `previous_id` | `UNIQUE(inspection_item_id, no)` |

부위 사진(하자 아님)은 따로 테이블을 두지 않고 `photo`의 단계(MOVE_IN/MOVE_OUT) + `inspection_id`로 남겨요.

### 2-7. 정산

| 테이블 | 종류 | 칸 | 제약·메모 |
|---|---|---|---|
| `settlement` 정산 | C | `deposit_status`(NOT_ENTERED/PENDING/AGREED/DISPUTE, 화면 말은 "보증금 확인 전"/"둘 다 확인". "미확인"과 헷갈리지 않게 UNCONFIRMED라 부르지 않음), `current_deposit_proposal_id`(답 기다리는 제안), `agreed_deposit_proposal_id`(지금 합의, 바꾸자는 안이 와도 그대로), `snapshot_no`(**정산 모습 번호**, 1부터. 06 SET-5e "정산 모습 3번 → 4번". `version`처럼 바뀌는 칸) | `UNIQUE(room_record_id)`. **정산 모습 번호**: 항목·송금·보증금 제안은 다른 행이라 바뀌어도 `settlement.version`이 오르지 않으므로 따로 센다. 정산에 무엇이든 더해지거나 바뀌면(항목 추가·제외 제안, 금액 제안·응답·이견, 수리 건에서 온 금액이 바뀌어 항목이 확인 대기가 됨, 보증금 제안·응답, 송금 기록·응답·고치기, 누가 했든, 03-상태 1-4) 그 행동의 트랜잭션에서 `UPDATE settlement SET snapshot_no = snapshot_no + 1`(이 행을 잠금). 화면은 이 번호를 받아 끝내기 확인 때 `seenVersionNo`로 돌려보낸다 |
| `settlement_item` 정산 항목 | C | `settlement_id`, `source`(REPAIR/MANUAL), `repair_case_id`, `room_part_id`, `category`, `status`(PENDING/AGREED/DISPUTE/EXCLUDED), `current_proposal_id`(답 기다리는 제안, 2-4), `agreed_proposal_id` | 출처·부위·종류는 만들 때 한 번만 씀(바꾸려면 이 항목을 제외 제안하고 새 항목을 넣음). **금액·방향은 제안 줄, 사유는 제안(`proposal.reason`)에**(정산 항목의 [바꾸기] = 새 제안, 고치기 대상 아님). 합의된 항목만 계산(불변식 6). `UNIQUE(settlement_id, repair_case_id) WHERE source = 'REPAIR' AND status <> 'EXCLUDED'`로 유효 수리 건 후보 중복을 막는다. 제외한 항목은 이력으로 두고 새 후보를 넣을 수 있으며 수동 항목은 제한하지 않는다. `room_part_id`는 MANUAL일 때만 쓰고 REPAIR이면 수리 건의 부위를 따른다. |
| `settlement_transfer` 정산 송금 | C | `settlement_id`, `direction`(REFUND/EXTRA), `current_version_id`, `confirmed_version_id`, `recorded_by_side`, `response`(PENDING/ACK/NEED_MORE/DISPUTE, 기본값 PENDING. 그 기록을 남기지 않은 쪽의 응답: 보낸 쪽 기록이면 받은 쪽, [받았어요(혼자)]면 보낸 쪽), `same_as_transfer_id`(받은 쪽이 실제 받은 금액으로 남긴 [받았어요(혼자)]가 보낸 쪽 기록과 같은 송금이면 그 기록, 만들 때만 설정하고 합계에서 두 번 세지 않음), `receipt_confirmed_at` | 지불 기록과 같은 "C 머리 + B 판". 받은 쪽 응답은 응답 요청(RECEIPT_CONFIRM). 여러 번. 송금 합계는 **상대가 확인한(`response = ACK`) 판만** 더하고, 같은 송금으로 묶인 두 기록은 한 번만 센다 |
| `settlement_transfer_version` 정산 송금 판 | B | `settlement_transfer_id`, `no`(판 번호), `amount`, `paid_on`, `previous_id` | 금액·날짜를 고치면 새 판(고치기). 여러 번. `UNIQUE(settlement_transfer_id, no)` |

정산 후보(수리 건에서 온 금액)와 "합의된 항목으로 계산한 금액"은 **저장하지 않고 계산**해요.

### 2-8. 사진

| 테이블 | 종류 | 칸 | 제약·메모 |
|---|---|---|---|
| `photo` 사진 | B | 대상 칸(`repair_case_id`, `inspection_item_id`, `inspection_id`(부위 사진), `payment_id`, `cause_note_id`, `settlement_item_id`, `progress_note_id`, `correction_request_id`(다시 요청에 더한 근거)), `redacted_from_photo_id`(개인정보 때문에 지운 원본 자리에 올린 가린 사본이면 그 원본 행, 같은 사진이라는 증명은 아님), `room_part_id`(**부위 사진만**, 다른 사진은 NULL), `stage`(MOVE_IN/BEFORE/AFTER/MOVE_OUT/EVIDENCE/BASIS/PROGRESS), `uploaded_by_side`, `device_taken_at`(참고), `original_key`, `thumb_key`, `upload_original_key`(정식 원본 키에서 시도 경로를 뺀 업로드 원본 키, 생성 칸), `original_sha256`, `thumb_sha256`(S3 체크섬, 지문값), `size_bytes`, `sort_order`(같은 대상 안의 사진 표시 순서, 만들 때 고정) | `CHECK(num_nonnulls(대상) = 1)`, `CHECK((inspection_id IS NOT NULL) = (room_part_id IS NOT NULL))`. **부위는 사진에 복사하지 않는다**: 사진은 B라 복사해 두면 대상의 부위를 고쳐도 옛 부위로 남는다(06 REP-7a·7i). 사진의 부위는 조회 때 대상에서 읽는다: 수리 건·점검 항목 사진은 그 대상의 앞에 보이는 판(같이 확인한 모습, 없으면 지금 모습)의 `room_part_id`, 지불·원인 설명·진행 상황 사진은 그 수리 건의 것, 정산 항목 사진은 수동 항목의 `settlement_item.room_part_id` 또는 REPAIR 항목이 가리키는 수리 건의 부위, 고친 내용 사진은 그 고친 내용의 대상의 것. 부위 사진(`inspection_id`)은 대상에 부위가 없어 요청의 부위를 `room_part_id`에 둔다. 나란히 보기(06 INSP-3b)는 판 테이블의 `room_part_id`(인덱스 `repair_content(room_part_id)`, `inspection_item_version(room_part_id)`)와 부위 사진의 `(room_record_id, room_part_id, stage)`로 모은다. 검사를 통과한 뒤에만 행이 생김(불변식 14). `UNIQUE(original_key)`(같은 정식 파일을 가리키는 카드 중복 금지), `UNIQUE(upload_original_key)`(같은 업로드 표로 두 번 확정 금지). `stage`는 서버가 제출 행동과 대상에서 정함(화면이 보내지 않음). **등록·추가 행동과 같은 트랜잭션에서만 생김**(제출 전에는 행이 없어 화면에서 자유롭게 뺌). 키는 `photos/{room_record_id}/…`(보관 삭제가 접두어로 지움). 개인정보·탈퇴·다른 사람 요청으로 지울 때는 행을 남기고 파일만(`photo_visibility`), 행까지 지우는 것은 호실 기록 통째 삭제(보관 기한 끝, `app.purge`)뿐 |
| `photo_visibility` 사진 공개 상태 | C | `photo_id`(PK), `hidden_on_link`, `marked_wrong_at`(잘못 올린 사진 표시, 뗄 수 있음), `erased_at`(파일을 지운 시각), `erase_reason`(PRIVACY/WITHDRAWAL/THIRD_PARTY), `released_at`(상대에게 보이기 시작한 시각, #295: 보통 사진은 붙인 때, 기준 측이 작성 중 점검에 붙인 사진은 비워 두고 확인 요청 때 그 행동 시각. 비어 있으면 올린 측만 보고, 공유를 그만둔 시각보다 뒤면 상대에게 안 보임. 한 번 채우면 바꾸지 않음) | 행동 "링크에서 숨김 / 다시 보이기"(`hidden_on_link`), "잘못 올린 사진 표시 / 떼기"(`marked_wrong_at`), "개인정보 사진 지우기", 점검 확인 요청(`released_at`)으로만 바뀜. `erased_at`은 한 번 채워지면 되돌릴 수 없음(`apply`), 채워지면 어떤 주소도 발급하지 않고 그 자리에 "지운 사진 · 측 · 시각" 표시(화면의 고정 표시 컴포넌트, `THIRD_PARTY`면 측 없음, 03 불변식 16). 파일은 아웃박스로 S3에서 지우고 `photo` 행(지문값 포함)은 흔적으로 남음 |

### 2-9. 통지와 작업

| 테이블 | 종류 | 칸 | 제약·메모 |
|---|---|---|---|
| `notice` 통지 | C | `response_request_id`(있으면), `link_id`, `recipient_party_id`, `kind`(INVITE/REQUEST/RENOTIFY/SETTLEMENT_INVITE/INFO), `channel`(SMS/IN_APP), `status`(REQUESTED/SENT/DELIVERED/VIEWED/FAILED/CANCELLED), `sent_at`, `delivered_at`(서버가 업체 조회로 전달됨을 확인한 시각. 업체가 준 배송 시각이나 DB 저장 시각이 아님), `viewed_at`, `failed_at`, `provider_message_id`(솔라피 messageId. 결과를 모른 채 보냈거나 멈춘 줄을 복구했으면 비어 있고, OPS-1 찾기를 켜면 전달 결과 조회가 업체에서 정확히 한 통을 찾았을 때 한 번 채운다. 채운 값은 바꾸지 않는다), `batch_lead_id`(같은 문자 한 통으로 나간 통지 묶음의 **대표 통지**: 작업자가 처음 집은 통지. 혼자 나가면 자기 자신. 모은 문자는 업체를 부르기 **전에** 채우고(업체 호출 중 멈춰도 복구가 묶음을 앎), 업체가 받지 않아 대기로 돌아가면 비운다(다음 시도는 다른 묶음일 수 있음). 혼자 나가면 보낼 때 채움, NOTI-1), `next_poll_at`(전달 결과 조회 시각), `delivery_check_due_at`(전달 확인 기한: 보낸(SENT)으로 바꿀 때 보낸 시각 + 그때의 `delivery.unknown-after`로 한 번 정해 저장. DB는 `ck_notice_delivery_check_due`로 "있으면 `sent_at`이 있고 그보다 뒤"만 막고, SENT로 바꿀 때만 정하고 바꾸지 않는 것은 앱이 지킨다. 지금 조회 작업자는 이 칸이 빈 SENT 줄을 가져가지 않는다), `delivery_poll_token`·`delivery_poll_started_at`·`delivery_poll_protected_until`(진행 중인 전달 결과 조회 한 번의 세대·논리 시작·보호 종료, 04 4-2 "유한 보호". 시작이 있으면 토큰이 있고 보호 종료가 시작보다 뒤), `scheduled_for`(보낼 예정 시각: 21~08시 보류, 한도 미룸. 모으기 2분은 이 칸이 아니라 `outbox.next_attempt_at`만 옮긴다(이 칸에 넣으면 2분 동안 "아침에 보낼게요"가 뜸). 화면 "아침에 보낼게요". 업체 포기 기한의 기준도 된다. 업체에 한 번 시도한 줄의 미루기는 기준을 옮기지 않지만(#370 Q1), 설정 오류(`HELD`)는 업체가 접수하지 않은 것이라 예외로 다시 시도할 때마다 그 시각으로 옮긴다(#623)) | 통지 상태 화면은 여기서(한 줄 표시, 03-상태 K). **문자 모으기**: 같은 받는 사람·같은 호실의 회원 문자를 한 통으로 보내면 여러 `notice`가 같은 `batch_lead_id`·`provider_message_id`를 갖고 전달 결과·열람이 함께 바뀐다(통지는 요청마다 하나라 불변식 4가 그대로). **솔라피 `customFields`에는 통지 ID 하나만**(06 4-11 ①): `batch_lead_id`를 넣는다. 한 통에 통지가 하나면 그 통지 ID, 모은 문자면 대표 통지 ID다(04 4-2의 "묶음 ID"가 이것, 번호·이름은 넣지 않음). 하루 한도는 `rate_counter`(보낸 문자 한 통마다)로 센다. 전달 결과는 조회 API로 채움(부분 인덱스 `(next_poll_at) WHERE status = 'SENT'`), 보낼 때 정한 전달 확인 기한(`delivery_check_due_at`)까지 결과가 없으면 FAILED. 미확인은 DELIVERED 두 건일 때만. `channel = IN_APP`(응답 필요 서비스 안 알림의 통지 줄, 연결된 회원의 새 요청마다. 문자를 켠 회원이면 문자 통지와 둘)은 만들 때 `REQUESTED`이고 `delivered_at`을 쓰지 않는다. 회원이 그 알림을 처음 열면 `VIEWED`·`viewed_at`(= "알림 확인", 전달로 봄). 문자를 끈 회원·인증이 풀린 계정의 기다림은 알림을 만든 시각부터지만 응답 요청의 `first_notified_at`에만 남는다. 문자를 켰는데 번호가 수신 거부 목록에 있으면 알림을 연 시각부터다(decisions 2026-11-29). 서비스 안 알림 행은 자기 통지를 `notice_id`로 가리킨다. 회원이 문자 링크(`/r/…`)를 열면 그 문자 통지의 `viewed_at`. FAILED면 보낸 측이 한 번 다시 보내기(같은 응답 요청의 새 `notice`), 그것도 FAILED면 응답 요청의 `solo_reason = SMS_UNDELIVERED`. 다시 보낸 통지는 `resend_of_notice_id`(V25, 원래 통지, 같은 호실 복합 외래 키, 응답 요청의 문자 통지만·자기 자신 아님 CHECK, **부분 유니크**라 통지마다 한 번)로 원래 통지를 가리킨다. 다시 보내기는 처음 통지 → 다시 보내기 1 → 다시 보내기 2 사슬로 묶음 전체 두 번까지이고, 다시 보내기 1이 `failure_cause = OPERATIONAL`로 실패했을 때만 2를 만든다(#588, 판단은 서버 `NoticeResendEligibility`). `failure_cause`(V35, 없으면 null): 전달 결과 조회가 실패로 끝낼 때 업체 코드가 받는 사람 탓이 아닌 원인이면 `OPERATIONAL`(확인됨: 3012·3013·3024·3059·3112·2024·2025·2062·2230) 또는 `OPERATIONAL_SUSPECTED`(확인되지 않음: 2064·2254·2065)를 남긴다. 아웃박스가 업체에 한 번도 넘기지 못한 채 다시 시도를 포기한 실패도 `OPERATIONAL_SUSPECTED`다(decisions 2026-12-07). 전달 결과를 확인 기한까지 모른 실패는 null이다. `FAILED`에만 있다(CHECK). 둘 다 "문자가 가지 않음"(03 1-1 ⑤)의 근거가 아니다. 이 칸이 없는 이전 앱이 끝낸 실패는 null이다(지금까지와 같음). **CANCELLED**(보내기 전 취소, 03-상태 K, V10): `REQUESTED`에서만, 그 통지의 문자 줄(`outbox.dedupe_key = 'sms:<통지 ID>'`, `kind = SMS`)이 `PENDING → CANCELLED`로 바뀌는 번호 고치기 트랜잭션이나, 발송 전 초대 무효를 발견한 작업자가 `SENDING → CANCELLED`로 바꾸는 트랜잭션에서만 바뀐다. 다시 보내기·전달 결과 조회·`SMS_UNDELIVERED`의 대상이 아니고, `sent_at`·`delivered_at`·`viewed_at`·`failed_at`과 응답 요청의 `first_notified_at`을 바꾸지 않는다. 취소 시각은 `cancelled_at`(V22, Q9·#370 T-5): 실제로 취소한 트랜잭션에서 한 번만 적고(번호 고치기는 그 요청의 행동 시각, 작업자는 그때 시각) 다시 불러도 바뀌지 않는다. CHECK로 취소한 통지에만 있다. 이 칸 전에 취소된 행은 NULL로 둔다(시각을 만들지 않음). 취소 이유 칸은 두지 않는다(원인은 번호 고치기 행동 기록과 `link.invalidated_at`). 타이머 시작점은 min(`delivered_at`, `viewed_at`)(문자를 끈 회원은 서비스 안 알림 생성 시각). 링크 열람이 있으면 결과가 없어도 전달로 봄 |
| `outbox` 아웃박스 | C | `kind`(SMS/S3_DELETE/AUDIT_WRITE/ORPHAN_CHECK/OPT_OUT_SEAT. `OPT_OUT_SEAT`(V40, #754)은 수신 거부한 번호로 초대된 다른 호실 자리 하나의 번호 비우기: 키 `opt-out-seat:<링크>:<자리>`, payload `linkId`·`roomRecordId`·`partyId`(번호·HMAC 없음, 작업자가 링크의 `phone_hmac`을 다시 읽음). 외부 호출이 없어 `SENDING` 없이 줄을 잠근 한 트랜잭션에서 호실 잠금 → 수신 거부가 남았는지 확인 → 비우기 → 알림 → `DONE`, 실패하면 되돌리고 다음 시도로 미룸(포기하지 않음), 모양이 틀린 줄만 `FAILED`), `dedupe_key`(UNIQUE, NULL 허용. 고아 파일 확인은 `orphan-check:<원본 키>`, 지운 사진 파일 삭제는 `s3-delete:<원본 키>`(payload `originalKey`·`thumbKey`, 지우기 행동과 같은 트랜잭션. 작업자 `S3DeleteWorker`가 지우는 중을 커밋한 뒤 두 키를 지우고, 다 지웠을 때만 끝남. 실패는 대기로 되돌려 다시 시도하고 포기하지 않음. 지울 키를 모르는 줄만 실패)), `payload`(jsonb: 통지 ID, S3 키 등. **번호를 복사하지 않음**, 보낼 때 읽음), `status`(PENDING/SENDING/DONE/FAILED/CANCELLED), `attempts`, `next_attempt_at` | 부분 인덱스 `(next_attempt_at) WHERE status = 'PENDING'`, `SKIP LOCKED`. 21~08시 보류는 `next_attempt_at`으로. **SENDING**(문자, 04 4-2. 고아 확인(`ORPHAN_CHECK`)·사진 파일 삭제(`S3_DELETE`)의 지우는 중은 두 번 보내는 문제가 없어 가져간 지 `app.outbox.recovery.stale-after`가 지나면 다시 꺼내 다시 지운다. 아래는 문자): 업체에 보내기 직전에 그 줄(모은 문자면 함께 잠근 줄 모두)을 `SENDING`으로 먼저 커밋한다. 앱이 켜질 때 `SENDING`으로 남은 줄은 다시 보내지 않고, 조회 API에서 `customFields`의 통지 ID(`notice.batch_lead_id`)로 결과를 찾아 맞춘다. 찾지 못하면 FAILED로 두고 사람이 [다시 보내기]("자동으로 두 번 보내지 않는다"). `SENDING` 동안 `next_attempt_at`은 가져간 시각이고, 가져간 지 오래된 줄(OPS-1)은 결과 모름과 같이 통지를 "보냄"으로 둔다. 메시지 ID가 없어 업체에 묻지 못하므로 기한 뒤 최종 실패가 된다(decisions 2026-11-29, 업체에 통지 ID로 찾기는 #467 뒤). 통지 상태(03-상태 K)에는 SENDING을 두지 않는다(화면은 "발송 요청됨" 그대로). **CANCELLED**(문자만, #100 U2): 번호 고치기 트랜잭션은 작업자가 가져가기 전(`PENDING`)만 취소한다. 작업자는 발송 직전 초대 링크가 이미 무효인지 확인하고, 무효면 `SENDING`도 보내지 않고 취소한다. 이미 링크 유효성을 확인하고 업체 호출 단계에 들어간 줄은 막을 수 없다. 업체가 `RETRY`를 돌려주면 다음 시도에서 링크를 다시 확인해 무효인 줄을 취소한다. `attempts`·`next_attempt_at`은 취소 때 바꾸지 않는다. **AUDIT_WRITE FAILED → DONE**(#775 8번): 412로 운영 확인을 기다리는 줄은 작업자가 끝내지 않고, 일회성 명령 `--audit-write-confirm`이 객체 체크섬이 맞을 때만 `log.audit_write_check` 기록과 같은 트랜잭션에서 바꾼다 |
| `in_app_notification` 서비스 안 알림 | C | `member_id`, `kind`(RESPONSE/INFO/SERVICE), `topic`(INFO·SERVICE면 필수, RESPONSE면 NULL. 무슨 알림인지 정하고 문구는 저장하지 않음. 지금 값은 `PHONE_VERIFICATION_RELEASED`(번호 인증 해제, 계정 알림), `REPAIR_PHOTO_ADDED`(상대가 수리 건에 사진을 더함, 호실 알림, 대상 = 수리 건, #381), `PHOTO_MARKED_WRONG`(상대가 자기 사진에 잘못 올린 사진 표시를 붙임, 호실 알림, 대상 = 사진, #485·V20), `REPAIR_TOTAL_CHANGED`(같이 확인된 지불의 합이 바뀌어 수리비 합의가 풀렸거나 기다리던 안이 닫힘, 두 당사자에게 가는 호실 알림, 대상 = 수리 건, #224·V21), `COUNTERPART_OPTED_OUT`(초대받은 사람이 문자 그만 받기로 초대 번호를 비움, 링크를 발급한 회원에게 가는 호실 알림, 대상 없음, #83·V24), `REQUEST_UNCONFIRMED`(내가 보낸 확인 요청이 미확인이 됨, 요청한 측 호실 알림, 대상 = 그 요청의 대상, V26, K-11), `SMS_DAILY_LIMIT_REACHED`(보낸 사람 계정의 하루 문자 한도에 닿아 내일 아침으로 미룸, 계정 알림, 하루 한 번, NOTI-9b·V27), `PHOTO_ERASED`(상대가 자기 사진을 개인정보 때문에 지움, 호실 알림, 대상 없음, 하루 묶음, #485·V28), `PRIVACY_POLICY_CHANGED`(처리방침 새 판, 계정 알림, CONS-4c, #332·V29), `COUNTERPART_WITHDRAWN`(함께 쓰던 상대가 탈퇴함, 연결된 남은 회원에게 가는 호실 알림, 대상 없음, 건수·이름 없음, KEEP-4b·V30), `COUNTERPART_CONNECTED`(초대받은 사람이 연결함, 초대한 쪽에 가는 호실 알림, 대상 없음, 이름 없음, LINK-1g·V31), `PASSWORD_CHANGED`(비밀번호 변경·재설정, 계정 알림, 변경과 같은 트랜잭션, ACC-4a·5b, #606·V32), `PHOTO_ERASE_REQUESTED`(사진 속 다른 사람이 지워 달라고 요청함, 올린 측에만 가는 호실 알림, 대상 = 사진, 운영 명령, PHO-7·#691·V41), `PHOTO_ERASED_ON_REQUEST`(기한 뒤 운영 명령이 그 사진 파일을 지움, 올린 측에만 가는 호실 알림, 대상 = 사진, PHO-7a·#691·V41), `AUTOCLOSE_SOON`(정산 자동 마감 30일·7일 전 예고, 서비스 안내, 양쪽 당사자에게 가는 호실 알림, 대상 없음, KEEP-2b·#537·V44), `SHARING_STOPPED`(내가 공유를 그만둔 결과, 그만둔 회원에게 가는 호실 알림, 대상·건수 없음, 기간은 알림 시각, CONS-3·V46), `COUNTERPART_SHARING_STOPPED`(상대가 공유를 그만둠, 연결된 상대 회원에게, CONS-3·V46), `COUNTERPART_SHARING_RESUMED`(상대가 다시 공유함, 연결된 상대 회원에게, 하루 묶음, CONS-3·V46), `COUNTERPART_WITHDRAWN_REVEALED`(상대 탈퇴 + 내가 그만둔 동안 상대가 남긴 기록이 이제 보임, `COUNTERPART_WITHDRAWN` 대신, 건수·이름 없음, 03 6-4·#370 Q11·V46), `RESIDENCE_ENDED`(거주 종료 안내, 서비스 안내, 연결된 양쪽 회원에게 가는 호실 알림, 대상 없음, 같은 호실은 회원마다 한 줄 `group_key` `RESIDENCE_ENDED:<호실>`, 닫힌 건수·마감 예정일은 저장하지 않고 목록이 읽을 때 채움, 03 A 204·#821·V47), `DEFECT_CONFIRMED`·`DEFECT_MORE_REQUESTED`·`DEFECT_DISPUTED`(상대가 내가 등록한 하자에 맞아요·더 필요해요·사실과 달라요로 답함), `REPAIR_STARTED`(상대가 수리를 시작함), `REPAIR_NOT_DONE`(상대가 아직 안 됐어요를 남김, 종료 확인 대기·혼자 종료 뒤 이견), `REPAIR_CLOSE_CONFIRMED`(상대가 종료를 확인함, 늦게 종료 확인 포함), `CAUSE_NOTE_ANSWERED`(상대가 내 원인 설명에 답함), `REPAIR_COST_DISPUTED`(상대가 내 수리비 나누기 안에 이견을 남김) (모두 알려 줌, 행동한 측의 상대인 연결된 회원 한 사람에게 가는 호실 알림, 대상 = 수리 건, 사유 글 없음, 어느 쪽이든 공유 중단 제한이 있으면 만들지 않음, 원인 행동과 같은 트랜잭션, 03 D 334·335·366·371·372·375·376·388·E 433, V48), 주제를 더할 때마다 V 파일로 CHECK를 다시 만듦. V16, #116), `response_request_id`(응답 필요 알림의 요청. 알려 줌 중에는 미확인 알림 `REQUEST_UNCONFIRMED`만 그 요청을 함께 남겨 목록이 미확인 이유를 읽는다, #868. 그 밖에는 없음), `notice_id`(응답 필요 알림이 증거가 되는 통지 한 줄 `IN_APP`, 응답 필요면 필수·그 밖에는 없음, 호실 복합 FK, V18), 이동할 대상, `group_key`(하루 묶음 알림이면 `<주제>:<호실>:<app.zone 날짜>`, 예: `PHOTO_ERASED:<호실>:2026-11-30`. 키는 `JpaInAppNotifier`가 만든다. 한 번만 남기는 알림(`InAppNotifier.notifyOnce`)도 같은 칸에 키를 두고 이미 있으면 넣지 않는다: 자동 마감 예고 `AUTOCLOSE_SOON:<호실>:<30|7>`, 개수는 1 그대로, #537), `group_count`, `read_at`, `expires_at`(30일) | `UNIQUE(member_id, group_key) WHERE group_key IS NOT NULL`(같은 날 같은 묶음은 한 행에 개수만 더하고 다시 안 읽음으로 둠, 만든 시각·만료는 첫 줄 그대로: 사진 지우기 알림 등, NOTI-7b). 묶음 알림이면 `group_key`와 `group_count`가 함께 존재하고 개수는 1 이상이며, 일반 알림이면 둘 다 NULL이다. 만료(`expires_at` ≤ 지금)된 줄은 보이지 않고, 정리 작업(`InAppNotificationCleanup`, 켜진 뒤 1분·그 뒤 1시간마다, 500줄씩 최대 20묶음, 오래된 것부터, 잠긴 줄은 건너뜀)이 실제로 지운다(삭제 기록 없음). 탈퇴하면 바로 삭제 |
| `rate_counter` 횟수 세기 | C | `counter_key`(예: `upload:<회원>`, `rerequest:invite:<당사자 자리 ID>`(같은 번호로 초대 다시 보내기 7일, 8일 보관), `pw-check:<회원>`(현재 비밀번호 확인, 비밀번호 변경·탈퇴 합산, 06 0-1 `password.check.daily.member`. 확인 전에 본 트랜잭션과 따로 "한도 미만일 때만 +1"로 세어 본 요청이 실패해도 남김, #269), `verify-resend:<번호 HMAC>:<목적>`(실패·미발송으로 지운 인증 시도의 다시 받기 간격, #638. 횟수가 아니라 시각이라 +1로 세지 않는다: 시각 칸이 없어 `count`에 `window_date`(`app.zone`) 0시부터 지난 초를 올려 담고, 같은 날 두 번이면 늦은 쪽을 남긴다. 간격은 오늘과 어제 줄을 본다)). 기록의 다시 요청 7일([보충하고 다시 확인 요청]·[사진 더해서 다시 요청]·[상황이 바뀌었어요])은 여기서 세지 않고 행동 기록 시각으로 센다(decisions 2026-11-27), `window_date`, `count` | `UNIQUE(counter_key, window_date)`, `INSERT … ON CONFLICT DO UPDATE`로 하나씩 셈. 저장하지 않는 것(업로드 표)의 하루 한도를 셀 때 씀. **문자 발송 한도도 여기서 센다**: 실제로 문자 한 통을 보낼 때마다(모은 문자도 한 통) `sms:<번호 HMAC>`·`sms-member:<회원>`·`sms-total` 세 줄. 인증 문자와 계정 보안 문자(#261)는 `sms-total` 한 줄만 센다(06 0-1 "하루 문자 한도를 넘으면"). 인증 요청의 트랜잭션 안에서 커밋 전에 "한도 미만일 때만 +1"을 한 문장으로 하고(`INSERT … ON CONFLICT DO UPDATE SET count = count + 1 WHERE count < 한도`), 바뀐 줄이 없으면 `DAILY_LIMIT`이다(번호가 달라 잠금이 겹치지 않아도 한도를 넘지 않게). 솔라피가 실패로 답하거나 결과를 모르면 되돌리지 않고, 요청이 솔라피로 나가지 않은 것이 확실하면 인증 행을 지울 때 같은 트랜잭션에서 센 날짜 줄을 한 번 −1 한다(0 밑으로는 내리지 않음, 06 ACC-1j). 이틀 지나면 지움(`rerequest:` 키는 8일). 호실 기록 ID 없음(계정·번호 단위) |
| `deletion_log` 삭제 기록 | B | `target_kind`, `target_id`(UUID 대상, 번호 HMAC 대상은 NULL), `reason`(탈퇴 `WITHDRAWAL`, 탈퇴 초안을 판별하지 못해 남긴 머리 `WITHDRAWAL_KEPT`(#775 Q3, 머리 종류로 한 줄. `ACTION`으로는 남기지 않음). 탈퇴로 지운 것의 `target_kind`는 `ACTION`·`PHOTO`·`REPAIR_CASE`·`PAYMENT`·`INSPECTION`·`ROOM_RECORD`(#775 Q6, 판·딸린 행은 남기지 않음). ②가 지운 진행 상황은 `PROGRESS_NOTE`(#775 4번, 진행 상황 행 하나에 한 줄, B 7330965917 동의), 수신 거부 해제 `OWNER_VERIFIED`. CHECK 없음), `phone_hmac`(수신 거부일 때), `chain_room_id`·`room_seq`·`prev_hash`·`action_hash`(지운 행동일 때만 모두 필수, 두 해시는 bytea 32바이트) | 외래 키 없음(호실 삭제 뒤에도 보존). `target_id` 또는 `phone_hmac` 중 하나 이상 필수(DB CHECK). ACTION이면 `target_id`도 필수. `UNIQUE(chain_room_id, room_seq) WHERE target_kind = 'ACTION'`. ACTION이 아니면 체인 칸은 모두 NULL. S3 `audit/deletions/`에도 같은 내용(아웃박스). 호실 기록 칸을 `room_record_id`라 부르지 않아 연쇄 삭제에서 제외한다. 사진의 `target_kind`는 둘로 나눈다: `PHOTO`는 사진 행 삭제(파기), `PHOTO_FILE`은 탈퇴 때 지불 증빙의 `photo_visibility` 가림(`WITHDRAWAL`, 시각)과 파일 삭제(`S3_DELETE`)만 하는 것(`target_id` = 사진 ID, `reason` = `WITHDRAWAL`, 복원 뒤 삭제를 다시 적용할 때 행 삭제와 구분, 04 8장 복구 목표 ②). |
| `withdrawal_purge_target` 탈퇴 삭제 대상 | C | `member_id`, `room_record_id`, `target_kind`(`ROOM_RECORD`·`REPAIR_CASE`·`PAYMENT`·`INSPECTION`, ②는 `ACTION` = 행동 하나, V43), `target_id`(`ROOM_RECORD`면 호실 ID), `withdrawn_at`, `status`(PENDING/DONE), `outcome`(삭제 함수가 돌려준 값: `DELETED`·`NOT_FOUND`·`KEPT_*`), `done_at` | V38, #775. 탈퇴 트랜잭션이 넣고(혼자 쓴 호실·양쪽 다 탈퇴는 호실 한 줄, 공동 기록은 탈퇴하는 측의 보인 적 없는 머리마다 한 줄, 2-10 "목록은 탈퇴 트랜잭션에서 확정"), 삭제 작업(`--purge-withdrawals`)이 V37 함수를 부른 뒤 상태 칸만 바꾼다. 앱은 INSERT만(SELECT도 없음, 같은 대상을 다시 넣으면 `ON CONFLICT DO NOTHING`), 삭제 작업 역할은 SELECT와 `status`·`outcome`·`done_at` UPDATE만(#775 Q1 B·C·D 동의). 외래 키 없음(호실 삭제 뒤에도 남음). `UNIQUE(member_id, room_record_id, target_kind, target_id)`: 대상 ID까지 넣어 한 호실의 같은 종류 초안 여럿이 모두 들고, 탈퇴 다시 시도는 한 줄만 남는다. 함수가 거절하면 PENDING 그대로 다음 실행이 다시 한다. 기한은 `withdrawn_at`의 Asia/Seoul 날짜 + 5일 그날 끝까지. V38 전에 탈퇴한 자리(`party` `WITHDRAWN`)는 V38이 같은 기준으로 소급해 넣고 `withdrawn_at`은 회원의 실제 탈퇴 시각이다. 판별에 남긴 `KEPT_*`도 `DONE`이라 다시 돌지 않는다 |
| `audit_write_check` 삭제 기록 파일 확인 | B | `outbox_id`, `deletion_log_id`, `object_key`, `result`(`MATCH`/`MISMATCH`/`NOT_FOUND`/`UNVERIFIABLE`), `format`(`MATCH`일 때만), `expected_sha256`, `observed_sha256`, `version_id`, `checked_at` | `log` 스키마, 외래 키 없음. 412로 운영 확인을 기다리는 `AUDIT_WRITE` 줄을 `--audit-write-confirm`이 확인할 때마다 한 줄(결과와 관계없이). 본문·번호 HMAC은 담지 않음. 고치거나 지우지 않음(append-only 트리거). 앱은 INSERT만, 사람 읽기 역할은 SELECT (#775 8번) |

### 2-10. 탈퇴 때 초안 지우기

상대가 연결된 적 있는 호실에서 탈퇴하면 공동 기록은 가려서 남기고, **상대에게 보인 적 없는 초안은 행동 기록까지 지운다**(06 KEEP-4b, 03-상태 6-4, 불변식 1). 상대가 연결된 적 없는 호실은 통째 삭제라 여기에 해당하지 않는다(06 KEEP-4a).

| 무엇 | 규칙 |
|---|---|
| 초안 | 탈퇴하는 측이 만든 기록 가운데 **탈퇴하는 순간 상대가 볼 수 없는 것 전부**(03 3-1 보이는 범위 함수로 판단, 아래는 예): ① `repair_case`·`payment`·`inspection` 중 `first_shown_at IS NULL`인 것(작성 중 점검, 보내지 않은 초안 포함) ② **탈퇴하는 측 자신의 지금 `sharing_stopped_at`** 뒤에 남긴 `progress_note`·`photo`(이미 보인 기록에 붙은 사진도 사진 자체의 작성 시각으로 본다). 그만둔 사람은 지불·송금·정산 항목·제안·고친 내용·새 판을 남길 수 없어(03 B) 이 기준으로 지울 돈 기록·고친 내용은 없다. 다시 공유하면 그전 기록이 모두 보이고 한 번 보인 기록은 다시 숨겨지지 않으므로, 지난 중단·재개 이력 없이 "지금 안 보임 = 한 번도 안 보임"이다. 거주 종료 행동(`MOVE_OUT`·`REQUEST_END`·`CONFIRM_END`·`REJECT_END`)과 정산 완료는 양쪽에 보이고, 내 사진의 개인정보 지우기(`ERASE_PHOTO`)는 `photo_visibility`의 지운 표시(불변식 16)를 받치는 행동이라 둘 다 대상이 아니다. **상대 중단 동안 남긴 기록**: 상대가 공유를 그만둔 동안 탈퇴하는 측이 남긴 기록(지불·제안·고친 내용·진행 상황 등)은 초안이 아니라 지우지 않고 공동 기록으로 가려 남긴다(03 6-4). 이 가운데 아직 보인 적 없어 `first_shown_at`이 비어 있는 머리(그동안 만든 지불·새 수리 건·보낸 점검)는 ①에서 빼고, 탈퇴 트랜잭션에서 `first_shown_at`을 탈퇴 시각으로 채운다(남은 사람의 보기 고정이 그때 풀려 실제로 보이게 된다). 이것으로 어느 쪽에도 새 확인 요청을 열지 않는다. 작성 중 점검과 보내지 않은 초안은 ①대로 지운다. 공개와 실제 열람은 구별한다(보였으면 열지 않았어도 남긴다). `first_shown_at`은 실제로 보이게 된 시각에 채운다: 만들 때 상대가 연결돼 있고 공유 중이면 그 시각, 공유 중단 중에 만들었으면 다시 공유할 때, 연결 전이면 연결할 때. **목록은 탈퇴 트랜잭션에서 확정**해 바로 숨기고 삭제 작업은 그 목록만 지운다(탈퇴 뒤 자리 상태가 바뀌어도 다시 판단하지 않는다). **애매하면 남긴다**: 지불은 공개 시각만으로 초안이라 보지 않는다: #692·#716 전에는 상대가 볼 수 있었어도 `first_shown_at`을 채우지 않았으므로, 상대가 지금 공유를 그만둔 채이고 그 뒤에 기록한 지불만 초안이고 그 밖의 지불(증빙 사진 포함)이 딸리면 남긴다(#775 C 6132480824). 다른 기록(정산 항목 후보, 보충 `supplement`(상대가 보류·이견을 단 뒤에만 생김), 링크 `link`(링크로 연 사람이 봤을 수 있음), 다른 수리 건의 재발 `previous_case_id` 등, #775 B)이 가리키면 보인 것으로 보고 가려서 남기고, 판별에 실패하면 지우지 않고 가려서 남긴 뒤 삭제 기록에 실패를 남긴다(감지·재시도는 06 0장 탈퇴 파기 운영 검토안) |
| 지우는 것 | 초안과 딸린 행 전부: 머리(C), 판(B), 원인 설명·진행 상황, 제안·제안 줄, 사진 카드(파일은 아웃박스 `S3_DELETE`), **그 초안을 대상으로 한 행동 행**. 한 트랜잭션에서 소유자 권한을 가진 전용 경로로 처리한다(`state.purge_withdrawal_draft`, V37·V45. 머리 하나씩 받아 부를 때마다 위 조건을 다시 보고, 보였거나(`KEPT_SHOWN`) 애매하면(`KEPT_REFERENCED`, 아래 "애매하면 남긴다") 지우지 않는다. 지운 사진이 붙어 있으면 남기지만, 같은 탈퇴가 지불 증빙 파일을 지운 사진(`erase_reason = 'WITHDRAWAL'`, KEEP-4b)은 가리키는 `ERASE_PHOTO` 행동이 없어 남기는 이유로 보지 않는다(V45, #775 5번). 개인정보·다른 사람 요청으로 지운 사진은 그대로 남긴다. 지운 행동마다 체인 칸을 담은 삭제 기록, 지운 사진·머리마다 삭제 기록, 감사마다 `AUDIT_WRITE`, 사진마다 `S3_DELETE`. 판별 실패(`KEPT_REFERENCED`)는 머리 종류·`reason = 'WITHDRAWAL_KEPT'`로 삭제 기록 한 줄과 `AUDIT_WRITE`를 처음 한 번만 남긴다. 대상 목록은 2-9 `withdrawal_purge_target`, 부르는 쪽은 삭제 작업 `--purge-withdrawals`). 외래 키 때문에 행동 행 → 딸린 행 → 머리 순서로 지운다. 보인 적이 없어 상대의 행동은 없다. 응답 요청·통지도 생기지 않는다(상대가 볼 수 있을 때만 요청을 열기 때문, #775 Q5 D·C): 붙어 있으면 지우지 않고 남긴다. 고친 내용(`correction_request`)도 생기지 않는다: 도장 전 고치기는 확인 요청 없이 새 판과 `CORRECT` 행동만 남기고(`CorrectionService.correct`, #775 B), 그 둘은 위 "판"과 "행동 행"에 든다. 붙어 있으면 지우지 않고 남긴다 |
| 지우는 것 ② | 탈퇴자 측이 자기의 지금 `sharing_stopped_at` **뒤**에 남긴 행동 하나와 그 행동이 만든 행(#775 4번, `state.purge_withdrawal_stopped`, V43): 전에 보인 수리 건에 남긴 진행 상황(`NOTE_PROGRESS`, 같은 수리 건·시각·측의 진행 상황 행. 그 행이 없거나 여러 줄이면 거절하고 아무것도 지우지 않음)·사진 추가(`ADD_PHOTO`)와 payload `photos`의 사진, 거주 확인(`CONFIRM_LIVING`, 행동만. 03 6-4 "나만 보는 기록 전부". 상태 행에 남는 값이 없어 행동만 지운다, B 7330965917. `still-living` API가 아직 없어 실제로는 생기지 않음). ① 대상 목록(`REPAIR_CASE`)에 든 수리 건은 ①이 통째로 맡으므로 그 건의 행동은 ②가 지우지 않고 `KEPT_REFERENCED`로 돌려준다(삭제 기록은 ①이 건 단위로 남김). 공개 시각이 비었다는 것만으로는 맡기지 않는다: 연결 전에 상대가 만든 건은 연결 뒤 보여도 비어 있을 수 있고(#716 전) ① 대상이 아니라 그 건에 남긴 행동은 ②가 지운다(C 6143801504). 대상 고르기는 탈퇴 저장이 #314 `WithdrawalUnseen` 하나로 한다(탈퇴 전 안내 `unseenRecords`와 같은 규칙): `partialItems()`(진행 상황·사진 추가)와 `livingConfirmations()`(거주 확인)를 행동마다 목록 `ACTION` 한 줄로 넣고, ① 대상 수리 건은 규칙에 넘겨 그 건의 행동은 ②로 넣지 않는다. 공유를 그만둔 자리가 있는 호실의 탈퇴는 아직 #432 임시 막음으로 거절되어 실제로는 #314가 막음을 지운 뒤부터 생긴다. 남김(`KEPT_REFERENCED`): 붙은 사진 가운데 지운 사진이 있으면(누가 지웠든, `photo_visibility` 또는 `ERASE_PHOTO`) #314 규칙과 같이 남기고, 그만둔 동안 생기지 않아야 하는 참조(가린 사본·다른 행동이 가리킴·진행 상황 답·응답 요청·서비스 안 알림)가 있어도 남긴다. 지울 때는 ①과 같이 행동은 `ACTION`(체인 칸), 진행 상황 `PROGRESS_NOTE`, 사진마다 `PHOTO`와 `S3_DELETE`, 감사마다 `AUDIT_WRITE`. 남긴 것은 진행 상황·사진 단위로 `WITHDRAWAL_KEPT` 한 줄 |
| 남기는 것 | 보인 기록과 그 행동 전부(공동 기록, 회원 한 줄만 가림). 다른 행동 행은 고치지 않아 `prev_hash`도 그대로다. 체인 머리(`action_chain_head`, 2-3)도 고치지 않는다 |
| 지운 뒤 새 행동 | 지운 행동이 그 호실의 마지막이어도 번호를 다시 쓰지 않는다(#128). 다음 번호·이전 해시는 남은 행동이 아니라 체인 머리에서 정하므로, 41까지 남고 42가 지워졌으면 새 행동은 `room_seq` 43, `prev_hash` = 42의 해시(`deletion_log.action_hash`)다. 앱은 `deletion_log`를 읽지 않는다(INSERT만, 0장) |
| 해시 체인 | 번호 1부터 체인 머리의 `last_seq`까지 번호마다 `action` 또는 `deletion_log`(`target_kind = 'ACTION'`) 중 **정확히 한 곳**에 있어야 한다. 둘 다 있거나 둘 다 없으면 끊김이다. 번호 n의 `prev_hash`(행동이면 `action.prev_hash`, 지웠으면 `deletion_log.prev_hash`)는 n−1의 해시(행동이면 `action.hash`, 지웠으면 `deletion_log.action_hash`, n = 1이면 32바이트 0)와 같아야 하고, 남은 행동은 해시를 다시 계산해 `action.hash`와 같아야 한다. 연속 삭제 41 → 42도 이 비교를 생략하지 않는다. 마지막으로 `last_hash`가 `last_seq` 자리의 해시와 같아야 한다(머리가 있어 끝 행동이 기록 없이 사라진 것도 끊김으로 드러남). 검증은 `deletion_log`를 읽어야 해서 삭제 작업 역할(또는 같은 권한의 검증 작업)이 한다. 구현은 운영 명령 `--verify-chain`(`ActionChainVerifier`, #749)이고 사람 읽기 역할로 돌린다(앱 역할은 `deletion_log`를 읽지 못함). 둘 다 있는 번호는 `DUPLICATE`, 둘 다 없는 번호·머리보다 짧은 끝은 `GAP`으로 알린다 |

한계는 지금과 같다: DB를 다룰 수 있는 사람은 행동을 지우고 삭제 기록을 꾸밀 수 있어 관리자 위조까지 증명하지는 못한다(04 해시 체인).

---

## 3. 불변식은 어디서 지키나

| # | 불변식 | DB | 서비스(`apply`) + 테스트 |
|---|---|---|---|
| 1 | 행동 기록 수정·삭제 없음(지우는 것은 통째 삭제와 상대에게 보인 적 없는 초안만), 이름·번호 복사 없음 | 트리거(DELETE는 소유자 권한과 `app.purge`가 함께 있을 때만), `@Immutable` | 행동 기록에 이름·번호 칸이 없음. 초안 지우기는 빈 번호를 `deletion_log`에 남겨 체인 검증이 이어짐(2-10) |
| 2 | 합의됨은 같은 안에 양 측 행동이 있을 때만 | | `apply`: `agreed_proposal_id`는 상대 측 AGREE가 같은 `proposal_id`를 가리킬 때만 |
| 3 | 처리 완료(양측 확인)는 한쪽의 종료 행동(종료 요청 또는 혼자 종료) + 다른 쪽의 종료 확인 | | `apply` |
| 4 | 미확인은 통지 두 건 전달 + 시간 경과 | | 작업자: 같은 응답 요청의 `notice`가 DELIVERED(또는 VIEWED) 두 건이고 기한이 지났을 때만 `UNCONFIRMED`. 가짜 발송기로 전달됨·최종 실패·결과 없음 세 경우 테스트 |
| 5 | 링크 열람자는 기록의 내용과 상태를 바꿀 수 없음(예외: 열람 기록, 문자 그만 받기) | | 링크 토큰 인증은 읽기 API와 `links/stop`만. 남는 행동은 `LINK_VIEW`·`OPT_OUT`뿐 |
| 6 | 정산 계산은 합의된 항목만 | | 계산 쿼리가 `status = 'AGREED'`만 |
| 7 | 무효 링크로는 볼 수 없음(사진 주소 5분) | 무효 칸은 되돌리지 않음(트리거: `invalidated_at`이 채워진 뒤 바꾸기 거절) | 서명 함수 |
| 8 | 한 번호는 한 계정 | `UNIQUE(phone)` | |
| 9 | 거주 종료 뒤 새 수리 건 없음 | | `apply` |
| 10 | 시각은 서버가 | `created_at DEFAULT now()` 대신 앱 `Clock`(테스트용) | |
| 11 | 저장된 사진에 위치 정보(GPS 태그) 없음 | | 업로드 확정 검사 |
| 12 | 폐기된 리프레시 토큰 재사용 시 묶음 폐기 | `UNIQUE(token_hash)` | 서비스 |
| 13 | 한 계정은 한 호실에서 한 측 | `UNIQUE(room_record_id, member_id)` | 자기 번호 초대 검사 |
| 14 | 사진은 원본·썸네일이 검사를 통과해야, 제출 트랜잭션에서만 | `original_key`, `thumb_key` NOT NULL | 제출 처리(검사 → 복사 → 행 생성) |
| 15 | 양 측이 확인한 사실은 혼자 바꾸지 못함 | | `apply`: 확인된 판은 상대 확인 없이 머리를 옮기지 않음 |
| 16 | 사진은 올린 측만 지우고(예외: 다른 사람의 요청은 운영 명령), 지운 사진은 되돌릴 수 없음 | `photo` 행은 트리거로 보호(남음) | `apply`: `ERASE_PHOTO`는 올린 측 또는 `ops:<담당>`(운영 명령)만, `erased_at`이 있으면 거절·주소 발급 안 함 |
| 17 | 카드 없는 정식 사진 파일은 반드시 지워지고, 카드 있는 파일은 지우지 않음 | `outbox.dedupe_key` UNIQUE | 등록: 복사 전 시도별 정식 키의 확인 줄 저장, 카드 트랜잭션에서 확정한 시도의 줄 삭제. 확인 작업(#554): 줄 `FOR UPDATE` → 지우는 중(`SENDING`) 커밋(그동안 같은 키의 카드 저장·재등록 거절) → 카드 재확인 → 키마다 `stale-after`의 절반 안일 때만 삭제 → 끝냄. 실패·멈춤은 지우는 중으로 남아 `stale-after` 뒤 다시 |
| 18 | 상대가 공유를 그만둔 뒤 남긴 기록은 나에게 안 보임(보이는 범위 전체는 03-상태 3-1 표) | `party.sharing_stopped_at` | 권한 검사 함수 한 곳: 두 측 중 **어느 쪽이든** 공유를 그만둔 시각(둘 다면 이른 쪽) 이후의 상대 측 행동은 뺀다. 그만둔 사람에게도, 남은 사람에게도 같은 규칙(양방향). 그만둔 뒤의 상태는 C 행을 그대로 보여 주지 않고 **그 시각까지의 행동으로 다시 계산**해 보여 준다(03 6-6의 9, "○월 ○일 기준"). 돈 안건은 금액이 바뀌어 풀린 합의(rebase)가 행동이 아니라 다시 계산에 보이지 않아, 새 합의가 생길 때까지(그 사이 새 제안·이견이 있어도) 합의로 보인다(알려진 한계, decisions 2026-11-29). 예외: 거주 종료 행동(`MOVE_OUT`·`REQUEST_END`·`CONFIRM_END`·`REJECT_END`)과 `room_record.status`(ENDED·SETTLED)는 빼지 않는다. 요청을 만드는 곳(`notification`)은 공유를 그만둔 측에 응답 요청을 만들지 않는다(END_REQUEST만 예외). 이미 유효하게 기다리는 END_REQUEST도 공유 중단만으로 닫지 않고 기존 전달 이력·기한을 보존한다. 공유 중단과 응답·종료의 경합은 잠금 뒤 요청 상태·공개 범위를 다시 검사한다. 둘 다 그만뒀다가 한쪽만 다시 공유하면 남은 그만둔 시각이 기준이 되어, 그 전 기록은 서로 보이고 그 뒤 기록은 안 보인다 |
| 19 | 정산 끝내기는 상대가 본 정산 모습과 지금이 같을 때만 완료 | | 정산을 바꾸는 행동이 같은 트랜잭션에서 `settlement.snapshot_no`를 올리고 기다리는 끝내기 요청을 닫음. 확인(`CONFIRM_FINISH`)의 `seen_version_no`가 지금 `snapshot_no`와 다르면 `VERSION_CONFLICT` |
| 20 | 연결 전 상대에게 돈 확인 요청이 생기지 않고 링크에 돈 내용이 없음 | | 요청을 만드는 곳 한 곳(`notification`)에서 "돈 요청이고 `party.status <> CONNECTED`면 만들지 않음", 링크 응답은 `has_money`만 |
| 21 | 점검은 모든 항목에 쓰지 않은 쪽의 답 또는 미확인이 있을 때만 잠김(예외: 상대 사정으로 혼자 진행할 수 있으면 [혼자 잠그기], 03-상태 H) | `INSPECTION_CONFIRM` 부분 유니크(점검 × 방향) | 잠금 판단(`InspectionLock.decide`): 확인 요청 중이고 모든 항목이 네 상태(확인·보류·이견·상대 미확인) 중 하나일 때만 LOCKED(방향별 요청이 닫혔는지가 아니라 항목 상태로 봄, decisions 2026-11-27 #326). [혼자 잠그기]는 `WaitService.canGoSolo`·`canGoSoloDirectly`가 허용하고 그 점검에 기다리는 확인 요청이 없을 때만 LOCKED(`lock_reason` `SOLO`, 지금 판단하는 이유는 `SoloRule`을 따름: 상대 없음, 상대 공유 중단, KEEP-4 뒤 상대 탈퇴 `COUNTERPART_WITHDRAWN`) |

---

## 4. 한 장면이 테이블에 남는 모습

시나리오 1의 앞부분(세입자가 하자를 올리고 집주인에게 알림)을 예로 들어요.

| 단계 | A 행동 기록 | B 사실 행 | C 상태 행 | 작업 |
|---|---|---|---|---|
| 하자 등록 + 알리기 | `REGISTER`, `INVITE`, `SHARE_CONSENT` | `repair_content` 판 #1, `photo` 2장 | `repair_case`(NOT_STARTED, `defect_ack` PENDING, UNDECIDED), `party`(INVITED), `link`, `response_request`(DEFECT_CONFIRM, WAITING), `notice`(REQUESTED) | `outbox`(SMS) |
| (등록 전) 사진 확인 줄 | | | | `outbox`(ORPHAN_CHECK, 사진마다, 복사보다 먼저 커밋) |
| 문자 발송 | | | `notice`(SENT, `sent_at`, `next_poll_at`, `delivery_check_due_at`) | 작업자가 발송 |
| 전달 결과 조회 | | | `notice`(DELIVERED, `delivered_at`), `response_request`(`first_notified_at`, `renotify_due_at` = 전달 + 48h) | 1분·5분·15분마다 조회 |
| 집주인 링크 열람 | `LINK_VIEW` | | `notice`(VIEWED) | |
| 가입·연결 | `CONNECT`, `SHARE_CONSENT`(집주인) | | `party`(CONNECTED, `invite_phone` 지움), `room_record.counterpart_first_connected_at`(처음 한 번), `link`(무효, `invalidated_reason` = `CONNECTED`) | |
| (문구가 바뀐 뒤) 공유 다시 동의 | `SHARE_CONSENT`(지금 판) | | (상태 행 변경 없음. 옛 판 동의 줄은 그대로) | 06 CONS-2c |
| 확인 | `RESPOND_DEFECT`(ACK, 본 판 번호) | | `repair_case`(`defect_ack` ACK, 수리 진행은 그대로), `response_request`(ANSWERED) | 세입자에게 서비스 안 알림 |

한 줄마다 **A·B·C와 아웃박스가 한 트랜잭션**이에요.

---

## 5. 남은 것

| 항목 | 어디서 |
|---|---|
| 2026-11-16 설계 반영 | V1에 수신 거부 C 분류·탈퇴 전용 삭제 함수·부모 삭제 보호·링크 제약·원인 설명 수정 분기 제한·불필요 칼럼 제거를 반영한다. 운영 역할·GRANT 적용과 서비스의 인증·권한·감사 트랜잭션 연결은 후속 구현이다 |
| 하루 한 번 어긋남 검사 | 여유가 있을 때(선택) |

숫자(문자 하루 한도, 사진 장수·크기, 하루 업로드 한도)는 `06-요구사항-명세.md` 설정값 표에 정해져 있고, 해시 체인 칸은 첫 마이그레이션에 넣는다(검증 API·화면은 Should).
