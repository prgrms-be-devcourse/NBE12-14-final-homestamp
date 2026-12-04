# DB 보관 삭제

## 적용 범위

V1은 호실 통째 삭제 함수 `state.purge_room_record(uuid)`와 보호 제약을 만든다. 실제 운영 계정·접속 설정은 바꾸지 않는다. 탈퇴 때 보인 적 없는 초안만 지우는 부분 삭제 함수 `state.purge_withdrawal_draft(uuid, text, uuid, timestamptz)`와 탈퇴로 통째 지울 호실 함수 `state.purge_withdrawn_room(uuid, timestamptz)`는 V37이 만든다(05 2-10, 06 KEEP-4a). 탈퇴 삭제 대상 목록 `state.withdrawal_purge_target`은 V38이 만들고(탈퇴 트랜잭션이 넣음), 그 목록을 보고 두 함수를 부르는 일회성 명령 `--purge-withdrawals`가 있다(아래 「탈퇴 삭제 작업」). 운영 타이머·Purge 비밀 파일 연결(#775 7번) 전이라 운영에서는 아직 돌지 않는다. 보관 기한 판단은 후속 구현이다.

V1은 부모 삭제 보호·수신 거부 UPDATE 금지·회원 확인 기록 탈퇴 전용 함수를 포함한다. 앱의 가입·인증·탈퇴 서비스 연결과 실제 운영 역할·GRANT 적용은 배포 전에 완료한다.

## 역할 분리

- 소유자 역할(Owner, NOLOGIN): 보호 테이블과 삭제 함수의 동일한 소유자. 마이그레이션 역할(Migration, LOGIN)은 객체를 직접 소유하지 않고 `SET ROLE`로 Owner가 되어 Flyway·GRANT를 실행한다(아래 역할 표). 앱·삭제 작업·Human에는 Owner 멤버십을 주지 않는다.
- 앱 역할: superuser·소유권·관리 역할 멤버십·스키마 CREATE·TRUNCATE 없음. record의 A·B에는 SELECT·INSERT만, log의 삭제 감사에는 INSERT만 부여하고 직접 DELETE 및 `purge_room_record` EXECUTE는 주지 않는다. C의 DML과 신원 정보 삭제는 필요한 범위만 부여한다. 호실 밖 약관 확인 기록의 탈퇴 전용 함수만 아래 조건으로 EXECUTE를 허용한다.
- 삭제 작업 역할: superuser·소유권·역할 관리 권한 없이, 승인된 작업을 준비할 조회·감사 기록·아웃박스 INSERT 권한과 `purge_room_record(uuid)`·`purge_withdrawal_draft(uuid, text, uuid, timestamptz)`·`purge_withdrawn_room(uuid, timestamptz)`·`purge_withdrawal_stopped(uuid, uuid, timestamptz)`(V43, ②) EXECUTE만 부여한다. A·B 직접 DELETE 권한은 없다. 탈퇴 삭제 대상 목록은 SELECT와 `status`·`outcome`·`done_at` 칸 UPDATE만(표 DELETE 없음).

### 운영 Role Bootstrap

`infra/db/bootstrap_roles.sql`은 운영 DB의 역할과 최소 선행 권한을 준비한다. 운영 역할 이름은 Owner `hs_owner`, Migration `hs_migrator`, App `hs_app`, Purge `hs_purge`, Human 읽기 그룹 `hs_human_read`다(decisions 2026-11-28). 같은 이름을 Bootstrap 변수, 이미지의 `db/grants/roles.properties`, Migration 비밀 파일(`spring.datasource.username`·`app.migration.owner-role`), App SSM `spring.datasource.username`에 쓴다. 통합 테스트의 `homestamp_*`·`hs_login_*` 같은 이름(`DatabaseRoleBootstrapIntegrationTest`, `DatabaseGrantsIntegrationTest`, `MigrationRunnerIntegrationTest`의 접속용 역할)은 테스트 전용이다. 이미지의 `roles.properties`를 검사하는 테스트(`MigrationModeTest`, `MigrationRunnerIntegrationTest`의 `G_*`, `infra/deploy/test/integration-test.sh`)만 운영 이름을 쓴다. 실행할 때 다섯 이름을 `psql` 변수로 명시한다. `human_role`은 사람 계정이 아니라 NOLOGIN Human 읽기 그룹(decisions 2026-11-25)이다. GRANT는 이 그룹에 한 번만 주고, 사람별 LOGIN 역할은 Bootstrap이 만들지 않으며 아래 「사람별 Human 계정」 절차로 그룹에 넣고 뺀다.

**첫 운영 배포 이미지**: 첫 운영 배포는 `roles.properties`가 위 운영 이름인 이미지(#426 이후 커밋으로 만든 digest)로 한다. 그 전 이미지에는 테스트 이름 `homestamp_*`가 들어 있어, `hs_*`로 Bootstrap한 DB에서 `--apply-grants` 사전 검사가 역할을 찾지 못하고 실패한다(`DatabaseGrantsIntegrationTest` "없는 역할"). 그러면 `deploy.sh`는 종료 12로 멈추고 새 앱을 시작하지 않는다.
- 12로 멈춰도 DB가 자동으로 이전 상태로 돌아가지 않는다. GRANT는 한 트랜잭션이라 권한은 바뀌지 않지만, 그 이미지의 `--migrate`는 이미 반영됐을 수 있다. 활성 앱(있다면)은 그대로 돈다
- 다시 하기 전에 `deploy.sh --status`로 활성 서비스, 마스터 세션에서 Flyway 이력(`flyway_schema_history`)을 보고, 운영 이름을 가진 이미지가 그 이력을 모두 아는지(같거나 더 새 V 파일) 확인한다. 그 이미지 digest로 배포-블루그린의 보통 배포를 다시 한다(Migration은 할 일이 없거나 남은 것만, 이어서 GRANT). 같은 digest 재배포(noop)는 GRANT를 돌리지 않으므로 해결이 아니다

| 역할 | LOGIN | 상속 및 멤버십 |
|---|---:|---|
| Owner | 아니오 | `NOINHERIT`; 객체 소유 및 Flyway가 `SET ROLE`로 사용 |
| Migration | 예 | `NOINHERIT`; Owner에 `SET TRUE`, `INHERIT FALSE`, `ADMIN FALSE`인 직접 멤버십 하나만 허용 |
| App | 예 | `NOINHERIT`; Owner 멤버십 없음 |
| Purge | 예 | `NOINHERIT`; Owner 멤버십 없음 |
| Human 읽기 그룹 | 아니오 | `NOINHERIT`; Owner 멤버십 없음, 읽기 권한만 `grants.sql`에서 부여 |
| 사람별 Human 계정 | 예, 사람마다 | Bootstrap이 만들지 않음. `NOINHERIT`, `VALID UNTIL` 필수; Human 읽기 그룹에 `INHERIT TRUE`, `SET FALSE`, `ADMIN FALSE` 멤버십 하나만, 직접 권한 없음 |

모든 역할은 `NOSUPERUSER`, `NOCREATEDB`, `NOCREATEROLE`, `NOREPLICATION`, `NOBYPASSRLS`로 생성한다. PostgreSQL 18에서 비슈퍼유저 `CREATEROLE` 실행자는 생성한 역할마다 `ADMIN`만 가진 멤버십을 받으므로 Bootstrap 수행자도 신뢰된 DB 관리자여야 한다. 이 관리자 멤버십은 `INHERIT FALSE`, `SET FALSE`이며 App·Purge·Human·Migration 역할에 부여하지 않는다. Bootstrap은 로그인 역할의 비밀번호를 만들거나 변경하지 않는다. 운영 자격증명은 별도 안전한 계정 준비 절차에서 설정한다. 공급 경로는 역할마다 다르다. App은 앱 SSM 경로(`/homestamp/prod/app/`, #165)에서 읽는다. Migration은 SSM이 아니라 호스트가 Migration 컨테이너에만 마운트하는 전용 파일(`/run/secrets/homestamp-migration/`, B-1′, #173)에서 읽는다. 웹 EC2 역할은 앱 경로만 읽기 때문이다(#189). `hs_purge`는 LOGIN이지만 삭제 작업자를 만들 때까지 비밀번호를 정하지 않는다. 비밀번호가 없으면 비밀번호 인증이 실패하고 RDS IAM DB 인증은 꺼져 있어(`rds.tf` `iam_database_authentication_enabled = false`, `rds_iam` 부여 없음) 지금의 운영 인증 방식으로는 이 역할로 직접 로그인할 수 없다. 역할 자체는 관리자(마스터)가 그대로 관리할 수 있고, 비밀번호를 정하거나 `rds_iam`을 주는 것은 작업자를 도입할 때의 절차로 정한다. Purge 자격증명의 공급 경로와 비밀번호 최초 발급·교체·복구 절차는 그때 정한다. Human 자격증명은 `운영-DB-읽기-접속.md`(팀원이 만든 검증값을 1:1로 받아 관리자가 넣음, 분실 때 같은 절차로 다시)를 따른다. 비밀번호를 SQL, 셸 인자, 로그에 넣지 않는다.

실행 전용 DB 관리자는 역할 생성 권한(`CREATEROLE`) 외에도 대상 DB에 `CREATE`·`CONNECT` 권한을 부여할 수 있어야 하며, `public` 스키마 ACL을 바꿀 권한도 있어야 한다. 스크립트는 대상 데이터베이스에 Owner `CREATE`, Migration·App·Purge와 Human 읽기 그룹의 `CONNECT`(사람 계정은 그룹에서 상속)를 부여하고 `PUBLIC`의 임시 객체 생성 권한을 회수하며, `public` 스키마의 `PUBLIC` 권한을 회수한 뒤 Owner에 `USAGE, CREATE`를 준다. 따라서 App·Purge·Human은 임시 테이블도 만들 수 없다. 기존 역할 속성·역할 멤버십·직접 `public` ACL이 기대와 다르면 자동 수정하지 않고 실패한다. `public` 스키마 소유자가 Migration·App·Purge·Human 읽기 그룹이나 그 그룹의 사람 계정이면 소유권을 바꾸지 않고 실패한다(ACL 검사는 소유자의 암묵 권한을 보지 못하므로 따로 검사한다). 그룹을 만들 때 ADMIN 전용 멤버십을 받은 실행 관리자는 사람 계정으로 보지 않으므로(위 멤버십 검사와 같은 예외), 그 관리자가 `public`을 소유해도 통과한다. 사람 계정이 Human 읽기 그룹에 `INHERIT TRUE`, `SET FALSE`, `ADMIN FALSE`로 들어 있는 것만 허용하고, 다른 옵션의 그룹 멤버십은 실패한다. 이미 있는 `record`, `state`, `log` 스키마와 객체가 Owner 소유가 아니거나, `public.flyway_schema_history`가 Owner 소유가 아니면 소유권을 바꾸지 않고 중단한다. 실행은 `psql`에서 `ON_ERROR_STOP`을 켜고 트랜잭션으로 처리하므로 오류는 0이 아닌 종료와 롤백으로 이어져야 한다.

```sh
psql -X -v ON_ERROR_STOP=1 \
  -v owner_role=hs_owner \
  -v migration_role=hs_migrator \
  -v app_role=hs_app \
  -v purge_role=hs_purge \
  -v human_role=hs_human_read \
  -d '<dedicated database>' -f infra/db/bootstrap_roles.sql
```

이 명령에는 비밀번호를 전달하지 않는다. 실행자는 지정한 전용 DB가 맞는지, 기존 데이터·Flyway 이력·객체 소유자를 먼저 확인한다.

#### 사람별 Human 계정

사람 계정은 Bootstrap 밖에서 신뢰된 DB 관리자가 한 명씩 만든다. 실제 이름·비밀번호를 이 문서나 저장소, 셸 기록에 남기지 않는다. 계정 이름은 사람을 구별할 수 있되 실명이 아닌 식별자로 정한다.

1. 발급·비밀번호: `운영-DB-읽기-접속.md` "D: 발급" 1)~3)을 따른다. 계정은 `NOLOGIN`으로 만들고(`NOINHERIT`·관리 속성 없음·`VALID UNTIL` 필수, 그룹 멤버십 `INHERIT TRUE, SET FALSE, ADMIN FALSE`), 팀원이 자기 PC에서 만든 SCRAM 검증값을 1:1로 받아 확인 블록으로 넣은 뒤에만 `LOGIN`을 켠다. 팀원·관리자 모두 `\password`나 평문 비밀번호를 쓰지 않는다(값이 쿼리 기록·서버 로그에 남을 수 있음).
2. 확인: `psql -X -v ON_ERROR_STOP=1 -v human_role='<Human 읽기 그룹>' -d '<전용 DB>' -f infra/db/check_human_access.sql`. 읽기 전용 트랜잭션이라 아무것도 고치지 않고, 아래 중 하나라도 있으면 0이 아닌 종료로 실패한다.
   - 그룹이 LOGIN이거나 관리 속성·다른 역할 멤버십이 있음
   - 사람 계정이 LOGIN `NOINHERIT`가 아니거나 관리 속성이 있음, `VALID UNTIL`이 없음
   - 그룹 멤버십 옵션이 `INHERIT TRUE`·`SET FALSE`·`ADMIN FALSE`가 아님
   - 그룹 밖 멤버십(`pg_read_all_data`, Owner, App 등), 다른 역할이 사람 계정을 쓸 수 있는 멤버십
   - 사람 계정에 직접 준 테이블·컬럼·스키마·함수·DB·기본 권한, 사람 계정이 소유한 객체. 그 밖의 카탈로그(언어·타입·large object·파라미터 등)와 같은 클러스터의 다른 DB에 남은 소유·권한·정책은 `pg_shdepend`로 잡는다
   사람 추가·회수 뒤와 운영 배포 전에 실행한다. `grants.sql`은 사람 계정을 보지 않으므로 직접 권한은 이 점검으로만 잡는다. 점검 대상은 그룹의 멤버뿐이다. `PUBLIC`에 준 권한(Bootstrap·`grants.sql`이 관리)과, 그룹에서 빠졌지만 DROP되지 않은 LOGIN 역할은 보지 않으므로 회수 절차(4)를 끝까지 지킨다. 성공 메시지에는 점검한 사람 수와, 예외로 건너뛴 관리자(CREATEROLE·superuser의 ADMIN 전용 멤버십) 이름이 나온다. 사람 역할 자체를 다른 역할에 부여한 것도 같은 기준이다: CREATEROLE·superuser에게 준 ADMIN 전용(INHERIT·SET 없음)만 허용하고, 일반 LOGIN 역할의 ADMIN 전용을 포함해 나머지는 모두 실패한다.
3. 연장: 만료 전에 `ALTER ROLE <사람 식별자> VALID UNTIL '<새 만료 시각>';`
4. 회수: 아래 순서를 지킨다.
   1. `REVOKE <Human 읽기 그룹> FROM <사람 식별자>;` (권한 회수)
   2. `ALTER ROLE <사람 식별자> NOLOGIN;` (새 로그인 차단)
   3. `SELECT pg_terminate_backend(pid) FROM pg_stat_activity WHERE usename = '<사람 식별자>';` (열린 세션 종료)
   4. 남은 소유 객체가 없는지 확인한 뒤 `DROP ROLE <사람 식별자>;`

`VALID UNTIL`은 만료 뒤 **비밀번호 로그인만** 막는다. 이미 열린 세션은 끊지 않으며, 그 세션은 그룹 권한으로 계속 조회할 수 있다(PostgreSQL 18 통합 테스트에서 확인). 그래서 만료·회수 때는 세션 종료(4-3)를 따로 한다. 또 `session_user`로 누가 접속했는지는 알 수 있지만 어떤 SQL을 실행했는지는 남지 않는다. 사람별 조회 기록은 쿼리 로그와 RDS 로그 내보내기(04 「운영 접근」)로 남긴다.

최초 설정과 배포는 실행 주체와 방식이 서로 다른 네 단계다. 각 단계는 따로 성공해야 다음으로 넘어간다.

| 단계 | 실행 주체 | 방식 | 상태 |
|---|---|---|---|
| 1. Role Bootstrap | 신뢰된 DB 관리자(Migration 계정 아님) | `psql`로 `bootstrap_roles.sql` | 최초 한 번, 역할이 바뀔 때 |
| 2. Migration | Migration 로그인 → `SET ROLE` Owner | 앱 이미지 `--migrate`(Flyway) | 구현(#173 병합) |
| 3. GRANT | Migration 로그인 → `SET LOCAL ROLE` Owner | 앱 이미지 `--apply-grants`(JDBC 리소스 `db/grants/grants.sql`, 아래 "실행 방식") | 구현(#299, 로컬 PostgreSQL 18.6·UID 10002 CLI 검증). 운영 실행 전 |
| 4. Green 시작 | 배포 스크립트 `infra/deploy/deploy.sh` | 2·3이 모두 종료 코드 0일 때만 | 구현(#205, 런북 `배포-블루그린.md`). 운영 실행 전 |

Bootstrap의 `psql` 실행과 GRANT의 JDBC 실행은 다른 절차다. GRANT를 `psql`로 실행하지 않는다(`psql` 변수와 메타 명령을 쓰지 않는 SQL이고, 잠금·`set_config`를 실행기가 같은 트랜잭션에서 준비해야 한다).

Migration이나 GRANT가 실패하면 Green을 시작하지 않고 Blue를 유지한다. 다만 Blue 유지가 DB 스키마 호환성까지 보장하지는 않는다. Flyway는 버전마다 따로 커밋하므로, 실패 전에 적용된 앞 버전은 남는다. GRANT는 한 트랜잭션이라 실패하면 권한이 실행 전 상태로 돌아간다. 다만 앞 단계에서 적용된 Migration은 되돌리지 않는다.

새 빈 DB에서는 Bootstrap이 역할·DB 권한·public ACL을 준비한 뒤 이 순서를 진행한다. 기존 DB에는 이 스크립트를 바로 적용하지 않는다. 먼저 데이터 보존, Flyway 이력, 모든 기존 객체의 소유자와 역할 멤버십을 읽기 전용으로 조사한다. 기존 객체가 Owner 소유가 아니면 이 스크립트는 소유권을 이전하지 않으며, 별도 검토·백업·복구 계획이 정해질 때까지 중단한다. Testcontainers PostgreSQL 18.6 검증(`DatabaseRoleBootstrapIntegrationTest`: Bootstrap → `--migrate`와 같은 Flyway 설정 → JDBC GRANT → 역할별 실제 권한)은 로컬 동작만 보장한다. 실제 RDS 관리 계정에서의 Bootstrap 리허설, RDS CA 인증서 공급, EC2 비밀 파일 마운트, 운영 데이터 상태는 확인하지 않았다.

운영 배포 전에 다시 점검할 권한 위험:
- Purge는 인증 정보(`password_hash`·토큰 해시 등)를 포함한 모든 테이블을 SELECT한다.
- Human이 테이블 단위로 읽는 자유 서술 기록에는 사용자가 개인정보를 적을 수 있다.
- Human 조회 목적과 범위가 개인정보 처리방침과 맞는지 확인해야 한다.

호실 삭제 함수의 PUBLIC 실행 권한은 V1에서 제거한다. 운영 역할 이름을 확정한 뒤 배포 설정에서 USAGE와 호실 삭제 함수 EXECUTE를 삭제 작업 역할에만 부여한다. 앱이 소유자로 접속하면 보호 경계를 우회할 수 있으므로 운영 접속 계정도 반드시 확인한다. 사람별 접근 기록은 04 「운영 접근」을 따른다.

`room_record`는 C여도 일반 앱의 직접 삭제를 허용하지 않는다. 권한을 잘못 줬더라도 앱이 purge 플래그를 켜고 부모를 삭제해 A·B를 연쇄 삭제할 수 없어야 한다. 부모 삭제 진입점에서도 소유자와 플래그를 검사하며, 자식의 소유자 검사만으로 보호됐다고 판단하지 않는다.

### 스키마별 권한 적용

스키마 배치는 05 0장 「DB 스키마와 권한」이 원본이다. 실제 역할 이름은 배포에서 정하며 V1은 운영 역할을 만들거나 GRANT하지 않는다.

- 소유자 역할로 `ALTER DEFAULT PRIVILEGES FOR ROLE <소유자> IN SCHEMA record GRANT SELECT, INSERT ON TABLES TO <앱>`을 설정한다. 새 `state` 테이블에는 SELECT·INSERT만 기본 부여하고, UPDATE·DELETE는 분류된 기존 C 테이블에 명시적으로 부여한다. `log`에는 INSERT를 기본 부여한다. 이미 마이그레이션된 테이블에는 `GRANT ... ON ALL TABLES IN SCHEMA ...`와 객체별 C 권한을 함께 적용한다.
- `state.part_template`·`state.region`은 고정 조회 데이터이므로 앱의 INSERT·UPDATE·DELETE를 회수하고 SELECT만 남긴다. `state.sms_opt_out`은 SELECT·INSERT·DELETE만 허용한다. 체인 머리 `state.action_chain_head`(V9)는 SELECT·INSERT·UPDATE만 허용하고 DELETE는 주지 않는다(지우면 다음 행동이 지운 번호를 다시 쓸 수 있음, 05 2-10). 호실 통째 삭제 때 CASCADE로만 지워진다.
- 앱에 `record`, `state`, `log` USAGE를 주고, 스키마 CREATE·public 접근·소유자 멤버십은 주지 않는다. Flyway는 소유자로 실행하며 이력은 `public`, 관리 스키마는 `public,record,state,log`다.
- 삭제 작업 역할은 필요한 `record`·`state`·`log` 조회, 감사·아웃박스 INSERT와 `state.purge_room_record(uuid)`·`state.purge_withdrawal_draft(uuid, text, uuid, timestamptz)`·`state.purge_withdrawn_room(uuid, timestamptz)`·`state.purge_withdrawal_stopped(uuid, uuid, timestamptz)` EXECUTE만 받는다. 앱에는 네 함수 EXECUTE가 없다. `state.withdrawal_purge_target`은 앱이 INSERT(스키마 기본), 삭제 작업 역할이 SELECT와 상태 칸 UPDATE만 받는다.
- 사람별 읽기 전용 역할(Human)은 장애 대응 조회에 필요한 범위만 읽는다. 쓰기·TRUNCATE·함수 실행·다른 역할 전환은 없다.
  - 테이블 단위 SELECT는 `grants.sql`의 명시 목록(기록·상태·감사 테이블 32개)에만 준다. 기본 권한(Default Privileges)으로는 주지 않으므로 새 테이블은 분류하기 전까지 읽을 수 없고, 분류되지 않은 테이블이 있으면 GRANT가 실패한다.
  - 민감 테이블 7개는 컬럼 단위 SELECT만 준다. 읽을 수 없는 컬럼: `member`의 `email`·`password_hash`·`display_name`·`phone`, `refresh_token`의 `token_hash`·`device_label`, `phone_verification`의 `phone`·`code_hash`, `link`의 `token_hash`, `party`의 `invite_phone`, `outbox`의 `payload`·`dedupe_key`, `cause_note`의 `expert_name`(제3자의 실제 이름). 이 컬럼은 SELECT 목록·WHERE·`SELECT *`·행 전체 참조 어디에 써도 권한 오류(SQLState `42501`)로 거부된다.
  - 새 컬럼이 Human에게 보이는지는 테이블 분류에 따라 다르다.
    - 컬럼 단위 7개 테이블: 새 컬럼은 `grants.sql`의 허용 컬럼 목록에 넣고 GRANT를 다시 실행하기 전까지 읽을 수 없다.
    - 테이블 단위 31개 테이블: PostgreSQL의 테이블 SELECT는 나중에 추가된 컬럼에도 적용된다. Migration이 컬럼을 추가하는 순간 Human은 GRANT를 다시 실행하지 않아도 그 컬럼을 읽는다.
  - Human이 읽을 수 있는 컬럼 중 이름이 인증·연락처처럼 보이는 것(`phone`·`email`·`token`·`hash`·`hmac`·`code`·`name` 등)은 `grants.sql`의 승인 목록에 있어야 하고, 없으면 GRANT가 실패한다. 이 검사는 GRANT를 실행할 때 찾아내는 안전장치일 뿐이다. 위 테이블 단위 권한 때문에 그 전에 이미 보이는 것은 막지 못하고, 이름이 평범한 민감 컬럼(`memo`·`contact` 등)은 찾지 못한다.
  - **테이블 단위 31개 테이블에 컬럼을 추가하는 Migration PR은 Human이 그 컬럼을 읽어야 하는지와 개인정보가 들어가는지를 반드시 검토한다.** 민감한 컬럼이면 아래 순서를 따른다. Migration 뒤 GRANT가 실패하는 것으로는 대신할 수 없다(실패할 때는 이미 노출된 뒤다).
    1. 그 테이블의 Human 테이블 단위 SELECT를 먼저 줄여야 하는지 판단한다.
    2. 줄여야 하면 먼저 `grants.sql`에서 그 테이블을 컬럼 단위로 옮기는 변경만 배포한다(기존 컬럼은 그대로 허용).
    3. 실제 DB에 적용됐는지 확인한다(그 테이블에 Human 테이블 단위 SELECT가 없음).
    4. 그다음 배포에서 민감 컬럼을 추가하는 Migration을 적용한다.

    두 변경을 같은 배포에 묶지 않는다. 배포 순서가 Migration 다음 GRANT라면 그 사이에 노출되기 때문이다. 권한을 줄이는 것은 App·Purge 권한과 스키마를 바꾸지 않으므로 실행 중인 Blue 앱과 충돌하지 않고, 컬럼 추가도 기존 Expand 단계로 그대로 둔다. (GRANT 실행 진입점과 배포 순서는 #173 후속이며 아직 확정되지 않았다.)
  - 남은 위험: 테이블 단위 테이블에 있는 자유 서술(`cause_note.text`, `description`·`reason`·`progress_note.text` 등, `room_record.alias`)에는 사용자가 개인정보를 적을 수 있다. 서비스 기록 확인에 필요해 지금은 열어 두고, 보안 재점검 때 다시 본다.
- 앱에는 `record.purge_member_acknowledgements(uuid, timestamptz)` EXECUTE만 예외로 준다. 함수는 PUBLIC EXECUTE를 제거하며 B 직접 DELETE는 허용하지 않는다.
- 기본 함수 EXECUTE 권한도 소유자 역할에서 `ALTER DEFAULT PRIVILEGES ... REVOKE EXECUTE ON FUNCTIONS FROM PUBLIC`으로 회수한다. V1의 두 삭제 함수는 생성 직후 명시적으로 회수한다.
- SQL에는 스키마를 붙이며 `search_path`를 권한 경계로 믿지 않는다. 엔티티도 `@Table(schema = ...)`를 사용한다.

GRANT SQL은 `back/src/main/resources/db/grants/grants.sql` 하나다(앱 이미지에 함께 들어가고 Flyway 위치 `db/migration` 밖이라 Flyway가 실행하지 않는다). psql 메타 명령 없이 JDBC로 실행한다. 실행기는 Migration 로그인(NOINHERIT, Owner 멤버십 `SET TRUE`·`INHERIT FALSE`·`ADMIN FALSE`)으로 접속해 자동 커밋을 끄고 `SET LOCAL ROLE "<Owner>"`, `set_config('homestamp.grants.{app,purge,human}_role', ?, true)`, `pg_advisory_xact_lock(1752392040, 156)`을 같은 트랜잭션에서 실행한 뒤 DO 블록 하나를 실행하고 COMMIT한다. 어느 단계든 실패하면 ROLLBACK하므로 권한은 실행 전 상태로 남는다. DO 블록은 Owner로 전환하지 않았거나, 잠금이 없거나, Migration 로그인이 Owner를 상속·관리하면 아무것도 바꾸지 않고 실패한다. 테이블·함수 목록이 이 이미지의 Migration 결과와 다르면 실패하므로, 테이블이나 함수를 추가하는 V 파일은 같은 PR에서 이 파일의 목록과 권한도 고친다. 운영 진입점은 앱 이미지의 `--apply-grants`(실행기 `DatabaseGrants`)다. `--migrate`와 같은 4개 비밀 파일·Hikari·Flyway 구성으로 접속하지만 `migrate()`는 하지 않는다.

- 먼저 `flyway.validate()`로 DB 이력이 이 이미지의 Migration과 정확히 같은지 확인한다. 대기 중인 Migration(아직 `--migrate` 안 함), 미래 버전, 체크섬 차이, 이미지에 없는 적용 버전, 실패한 버전, 이력이 없는 DB는 모두 실패(종료 코드 1)이고 GRANT SQL을 실행하지 않는다.
- GRANT 트랜잭션 안에서 잠금을 잡은 뒤 Flyway 이력 지문을 다시 읽어 검증 때와 다르면 실패한다(검증과 GRANT 사이에 다른 Migration이 끼어든 경우).
- 대상 역할: Owner는 비밀 파일 `app.migration.owner-role`, App·Purge·Human은 이미지 안의 `db/grants/roles.properties`(`app-role`, `purge-role`, `human-role`)에서만 읽는다. 환경변수·Spring 설정으로 바꿀 수 없다. 모르는 키·중복 키·빠진 키·형식 밖 이름·겹치는 이름·Migration 로그인 이름은 DB에 닿기 전에 실패한다. **값은 운영 이름 `hs_app`·`hs_purge`·`hs_human_read`다(decisions 2026-11-28). 바꾸려면 Bootstrap 변수·Migration 비밀 파일·App SSM 사용자 이름과 함께 바꾼다.**
- Human은 NOLOGIN 읽기 그룹 하나(`human-role`, decisions 2026-11-25 "Human 그룹")이고 GRANT는 그 그룹에만 준다. LOGIN 역할을 넣으면 `grants.sql` 사전 검사가 실패하고 아무것도 바꾸지 않는다. 사람별 LOGIN 역할은 이 실행이 만들거나 바꾸지 않는다(아래 "사람별 Human 계정"의 발급·회수 절차). 그래서 사람이 바뀌어도 이 파일과 이미지는 바뀌지 않는다.
- 실패 로그에는 SQLState와 grants.sql 사전 검사의 고정 메시지(테이블·컬럼 이름 목록 포함, 앞 600자)만 남기고 비밀번호·SQL 본문은 남기지 않는다. Flyway가 INFO로 남기는 접속 주소 줄(`Database: <JDBC 주소>`)은 `--migrate`·`--apply-grants` 모두 끈다(호스트·DB 이름·인증서 경로를 로그에 남기지 않음).

배포 순서의 남은 위험(`deploy.sh`가 1~4를 서버 잠금 하나로 묶는다, #205):

- **잠금의 실제 범위**: `pg_advisory_xact_lock(1752392040, 156)`은 GRANT 트랜잭션 안에서만 잡는 트랜잭션 잠금이라 GRANT 실행끼리만 직렬화한다. 이 키를 잡는 코드는 GRANT 실행뿐이고 `--migrate`(Flyway)는 자기 잠금을 따로 쓰므로, DB 잠금으로는 Migration과 GRANT가 서로 막히지 않는다고 본다. 대신 GRANT는 잠금을 잡은 뒤 Flyway 이력 지문을 검증 때와 비교해, 검증과 잠금 사이에 커밋된 Migration이 있으면 실패한다. 잠금 뒤(GRANT 트랜잭션 중)에 커밋되는 Migration은 잡지 못하지만, 그 Migration이 만든 새 테이블에는 권한이 없어 다음 GRANT가 분류 검사로 실패하고, 기존 테이블에 더한 새 컬럼은 Human 컬럼 허용 목록 밖이라 보이지 않는다(검토해 목록에 넣을 때까지). **Migration과 GRANT를 묶은 배포 전체의 상호 배제는 #205의 서버 단위 배포 잠금**(단일 EC2에서 배포 한 번에 하나, decisions 2026-11-25)이 맡는다. 분산 잠금은 두지 않는다.
- `--migrate`가 앞 버전 몇 개를 적용한 뒤 실패하면 `--apply-grants`도 실행하지 않는다(대기 중인 버전이 남아 검증 실패). 이때 Blue가 쓰는 권한은 그대로지만, 이미 적용된 스키마 변경과의 호환성은 보장되지 않는다.
- GRANT 성공 뒤 Green이 실패해도 권한은 되돌리지 않는다. 새 권한 계약이 기존 Blue에 필요한 권한을 회수하는 변경이면(예: 테이블 권한 축소), GRANT 시점부터 Blue가 실패할 수 있다. 그런 변경은 Migration의 Expand–Contract처럼 Blue가 더 쓰지 않는 것을 확인한 다음 배포에서 회수한다.

## 호실 밖 삭제

| 대상 | 실행 주체·조건 | 함께 남기는 것 |
|---|---|---|
| `sms_opt_out` | 앱 역할. 번호 주인의 가입·번호 인증 완료와 같은 트랜잭션에서 해당 번호 HMAC의 행만 삭제. 인증 코드 발급·검증 단계에서는 삭제하지 않음 | `deletion_log`에 `target_kind = 'SMS_OPT_OUT'`, `target_id = NULL`, `reason = 'OWNER_VERIFIED'`, `phone_hmac = 지운 번호 HMAC`을 기록하고 `AUDIT_WRITE` 아웃박스를 함께 남긴다. 과거 `OPT_OUT` 행동은 유지 |
| `member_acknowledgement` | 앱이 탈퇴 처리 전용 함수를 호출. 함수는 소유자 권한으로 회원 행을 잠그고 `WITHDRAWN`인지 검사한 뒤 그 회원의 확인 기록만 삭제. 활성 회원이면 거절 | 확인 기록별 삭제 감사와 `AUDIT_WRITE` 아웃박스. 회원 개인정보 가림과 같은 트랜잭션에서 처리하며 하나라도 실패하면 롤백 |

탈퇴 전용 함수는 PUBLIC EXECUTE를 제거하고 앱에 해당 함수의 EXECUTE만 허용한다. 일반 B 삭제 권한이나 호실 삭제 함수 실행 권한으로 넓히지 않는다. 함수는 안전한 `search_path`와 명시적인 스키마 참조를 사용하고 purge 플래그는 호출 전 값으로 복구한다. 본인 인증과 탈퇴 권한은 계정 서비스가 확인한다. 함수는 `record.purge_member_acknowledgements(uuid, timestamptz)`다. 두 번째 인자는 서비스 Clock의 시각이며 NULL은 거절한다. 함수 안에서 기록별 UUID v7 삭제 감사와 `AUDIT_WRITE`를 만들고, 아웃박스 payload에는 `deletionLogId`만 담는다. 다시 호출해도 이미 지운 기록은 중복 감사하지 않는다.

## 호출 트랜잭션

1. 삭제 자격(보관 기한·탈퇴 규칙)을 확인하고 호실 행부터 잠근다. 모든 기록 작성자는 같은 호실 잠금 순서를 따른다.
2. 삭제 대상 행동마다 UUID를 발급해 `deletion_log`에 원본 ID·호실·번호·prev_hash·hash와 삭제 이유를 보존한다. 이 값 중 하나라도 원본과 다르면 함수가 거절한다. 탈퇴 때 초안만 지우는 부분 삭제(05 2-10)는 체인 머리 `action_chain_head`를 고치지 않는다(다음 행동이 지운 번호를 다시 쓰지 않게).
3. 원본 키를 읽을 수 있을 때 S3_DELETE 작업과 삭제 감사 보관용 AUDIT_WRITE 작업을 아웃박스에 넣는다. 파일 삭제와 DB 삭제를 별개 트랜잭션으로 먼저 실행하지 않는다.
4. 삭제 작업 역할로 `purge_room_record`를 호출하고 커밋한다. 함수는 호실을 잠그고 행동 감사 기록을 대조한 뒤 내부에서만 purge 플래그를 켠다. 종료 시 기존 플래그 값으로 되돌린다. 오류가 나면 전체 트랜잭션을 롤백한다.
탈퇴로 통째 지울 호실(혼자 쓴 호실·양쪽 다 탈퇴)은 1~4를 `state.purge_withdrawn_room(uuid, timestamptz)` 하나로 한다(V37). 삭제 작업 역할은 `room_record`에 UPDATE가 없어 스스로 `FOR UPDATE`를 잡지 못하므로, 표 권한을 넓히지 않고 함수가 호실 행부터 잠근 뒤 자격(연결됨·공유 중단 자리 없음, 탈퇴한 자리 있음, 합류해 온 호실 없음)을 다시 보고 2~4를 한다.
5. 아웃박스 작업자가 S3 파일 삭제와 감사 보관을 재시도한다. 함수는 아웃박스 생성 여부·삭제 기한을 검사하지 않으므로 이 단계까지 호출 서비스가 책임진다.

### 탈퇴 삭제 작업 (`--purge-withdrawals`, #775)

- 앱과 같은 이미지의 일회성 명령. 인자는 `--purge-withdrawals` 하나만 받고 다른 인자와 함께면 아무것도 하지 않고 종료 2다. Purge 역할 접속(Spring `spring.datasource.*`)으로 돌고 웹·작업자·JPA를 띄우지 않는다.
- `withdrawal_purge_target`의 `PENDING` 줄을 ID 순으로 읽어 줄마다 트랜잭션 하나로 `purge_withdrawn_room`(`ROOM_RECORD`), `purge_withdrawal_stopped`(`ACTION`, ② 탈퇴자 자기 공유 중단 뒤 행동 하나, V43) 또는 `purge_withdrawal_draft`를 부르고, 돌려준 값으로 줄을 `DONE`으로 바꾼다. 호실 잠금(함수 안) → 목록 줄 순서라 탈퇴(호실 잠금 → 목록 INSERT)와 같은 방향이다. 함수가 거절하면 그 줄만 되돌려 `PENDING`으로 두고 다음 실행이 다시 한다. 기한 넘긴 줄도 지운다.
- 기한: `withdrawn_at`을 Asia/Seoul 날짜로 바꿔 +5일 그날 끝까지(달력 기준, decisions 2026-11-15). V38 전에 탈퇴한 자리는 V38이 같은 기준으로 목록에 소급해 넣고, 기한은 회원의 실제 탈퇴 시각부터 센다.
- 마지막 한 줄(수만): `purge-withdrawals deleted= not_found= kept_shown= kept_referenced= kept_occupied= kept_not_withdrawn= kept_joined= failed= remaining= due_soon= overdue=`(앞은 두 함수의 반환값별 개수, #775 D 7311073035). 종료 코드: 0 모두 처리(남은 대상 없음), 4 남은 대상 있음(실패했거나 실행 중에 새로 들어옴), 5 기한 초과 있음(4보다 먼저. `failed=`·`remaining=`도 함께 본다), 3 DB 연결 실패(타이머가 다시 시도), 2 인자 오류, 1 그 밖의 DB 오류(권한 포함).
- 타이머(하루 2회)·비밀 파일 `/run/secrets/homestamp-purge/`·마지막 성공 시각 점검은 운영 연결(#775 7번, D)에서 정한다. 이 명령은 `AUDIT_WRITE` 작업자(#775 8번)를 기다리지 않는다. 작업자는 실제 삭제를 켜는 조건도 v0.2 릴리스의 선행 조건도 아니다(#775 Q4, decisions 2026-12-01).

호실 직접 소유 FK는 CASCADE지만 `joined_into_id`는 NO ACTION이다. 다른 호실이 합치기 대상으로 참조하면 삭제를 거절하며 참조 정리 정책을 먼저 적용해야 한다. 삭제 감사·아웃박스·계정·지역·템플릿은 호실과 함께 지워지지 않는다.

## 사진 파일 삭제 (`S3_DELETE`, #618)

개인정보로 지운 사진(06 PHO-5b)의 원본·썸네일은 작업자 `S3DeleteWorker`가 지운다. 지운 사실은 `ERASE_PHOTO` 행동이 원본이고, 파일을 다 지운 것은 그 줄의 `DONE`이다. 행을 지우지 않으므로 `deletion_log`·`audit/deletions/`에는 남기지 않는다(#618 D 추천, C가 #622 리뷰에서 확인).

**배포 전 설정 검사** (시작 단계)
- 사진 지우기는 설정 없이 열려 있다. 그래서 `prod`에서 `app.photo-erase.worker.enabled`가 정확히 `true`가 아니면 앱이 시작하지 않는다(`S3DeleteWorkerGuard`, 오류 "사진 파일 삭제 작업자 … 꺼져 있어 시작하지 않는다"). 블루/그린 상태 확인을 통과하지 못해 새 판은 트래픽을 받지 않고 이전 판이 그대로 받는다
- 이 판의 `application.yml` prod 구역에 `app.photo-erase.worker.enabled: true`·`paused: false`가 들어 있다(운영 문자 스위치와 같이 새 이미지로만 바뀜, SSM은 받지 않음). 그래서 이 판을 운영에 배포하면 작업자가 켜진다. 배포 여부는 운영 주인이 정하고, 배포 전 확인(권한·시험 버킷)을 먼저 마친다
- 넣기 전 확인: 앱 역할의 사진 버킷 `s3:DeleteObject`(`infra/terraform/iam_web.tf`), 사진 버킷 버전 관리 `Disabled`(`s3.tf`). 실제 삭제는 운영 버킷에서 시험하지 않았다(인프라 세션과 협의)
- local·test는 막지 않는다. 버킷이 있는데 꺼져 있으면 error 로그 "사진 파일 삭제 작업자가 꺼져 있음"과 지표 `homestamp.photo.erase.worker.off = 1`만 남는다

**실행 중 장애 대응** (시작한 뒤)
- **저장소 장애 때 스스로 쉼**: 사진 저장소 삭제가 실패하면 그 판을 멈추고, 그 앱의 작업자는 다시 시도 간격(1분부터 두 배, 1시간 상한)만큼 판 전체를 건너뛴다(warn 로그 "사진 파일 삭제를 잠시 쉼"). 한 번 성공하면 처음부터 센다. 판 간격(60초)이 첫 쉼과 같아 실제로 판을 거르는 것은 두 번째 실패부터다. 공용 스케줄러가 판마다 S3 제한 시간(호출당 30초)을 기다려 문자 작업이 막히지 않게 하는 것이다. 앱을 다시 띄우면 바로 다시 시도한다. 사람이 할 일은 없고, 오래 이어지면 `overdue` 경보로 드러난다
- **느린 저장소**: S3가 느리지만 성공하면 한 판은 50줄을 다 채우지 않고 새 줄을 꺼내는 시간 예산(`app.photo-erase.worker.run-budget`, 10초)이 지나면 멈춘다. 예산은 판의 최대 실행 시간이 아니다: 이미 꺼낸 줄은 S3 호출과 결과 저장까지 마쳐서, 한 판은 예산 + 줄 하나(호출 두 번, 호출당 제한 30초)까지 걸린다. 남은 줄은 대기 그대로 다음 판(1분 뒤)이 꺼낸다
- **긴급 중단**: `prod`는 작업자가 꺼진 채로 시작하지 않으므로 끄지 않고 멈춘다. `app.photo-erase.worker.paused: true`를 넣은 판을 배포한다(`enabled: true`는 그대로). 멈춘 동안 줄은 `PENDING`으로 남고(가져가지 않음, 시도 수도 늘지 않음) error 로그 "사진 파일 삭제 작업자가 멈춰 있음"과 지표 `homestamp.photo.erase.worker.off = 1`이 남는다. 이미 가져간 줄은 그 시도를 끝낸다(지운 파일은 되돌릴 수 없음, 버전 관리 꺼짐). 다시 켜려면 `paused`를 빼고 배포한다. 이전 판으로 되돌리기(블루/그린)도 같은 효과지만 그 판의 작업자 설정을 따른다
- 배포 뒤 확인: `homestamp.photo.erase.worker.off = 0`, `homestamp.photo.erase.overdue = 0`, `homestamp.photo.erase.failed = 0`

**추적** (키에는 호실 ID가 있어 조회에 키를 꺼내지 않는다)
```sql
SELECT status, count(*), min(created_at), max(attempts)
FROM state.outbox WHERE kind = 'S3_DELETE' GROUP BY status;

SELECT id, status, attempts, created_at, next_attempt_at
FROM state.outbox
WHERE kind = 'S3_DELETE' AND status <> 'DONE' AND created_at < now() - interval '24 hours'
ORDER BY created_at;
```
- `PENDING`이 오래 남음: 지우기가 계속 실패한다(권한·버킷 정책·S3 장애). 앱 로그 "사진 파일을 지우지 못해 다시 시도함"의 `error` 종류를 본다. 원인을 고치면 작업자가 다음 시도에서 지운다(포기하지 않음, 간격 1분 → 최대 1시간)
- `SENDING`이 오래 남음: 가져간 작업자가 멈췄다. `app.outbox.recovery.stale-after`(10분) 뒤 다시 가져가 다시 지운다. 그보다 오래면 작업자가 꺼졌는지 본다
- `FAILED`: 다시 대기로 돌리지 않는다(작업자가 다시 꺼내도 같은 키 검사에서 또 `FAILED`가 된다). 지울 키를 알 수 없는 줄이라 작업자가 지우지 않았다(지표 `homestamp.photo.erase.failed`). 사람이 `ERASE_PHOTO` 행동의 사진 ID로 사진 카드의 두 키를 찾아 payload와 비교한다. 다른 파일을 가리킬 수 있으니 payload를 고쳐 되살리지 않는다

**복구** (운영 DB 쓰기라 두 사람 확인)
- `FAILED` 줄: **payload의 키를 믿고 지우지 않는다.** 대상은 사진 카드(`record.photo`)에서만 정한다: 그 사진에 `ERASE_PHOTO` 행동이 있고, 카드의 `original_key`(UNIQUE)와 같은 폴더의 썸네일인지 확인한 두 키만 지운다. 사람 역할에는 S3 삭제 권한이 없으므로 직접 지우는 권한·실행자는 인프라 세션의 별도 긴급 운영 계약으로 정한다(정하기 전에는 줄을 `FAILED`로 두고 이슈로만 추적). 지운 뒤에도 줄은 `FAILED` 그대로 두고, 이슈에 줄 ID·사진 ID·확인한 것·지운 사람·시각을 남긴다(키·번호는 적지 않음)
- `PENDING`·`SENDING`은 고치지 않는다(작업자가 처리)
- 기록 보존: `S3_DELETE` 줄은 끝나도(`DONE`·`FAILED`) 지우지 않는다. 지금 아웃박스를 정리하는 작업은 없다. 정리 작업을 더하게 되면 파일 삭제 완료 기록을 어디에 남길지(감사 사본 등)를 먼저 정한다(#618, C 답 대기)

## 고아 사진 파일 확인 (`ORPHAN_CHECK`, OPS-2, #554·#699)

복사한 뒤 카드가 저장되지 않은 정식 사진 파일은 확인 작업자 `OrphanCheckWorker`가 확인 시각(복사 뒤 1시간)에 카드를 다시 보고, 카드가 없을 때만 지운다(사진 구현 `OrphanPhotoFiles`, C #715). 기본은 꺼져 있다(`app.orphan-check.worker.enabled: false`). 켜는 판은 운영 주인이 정한다(#699 ③, 실제 팀원 사진을 쓰는 전체 내부 시험 전).

**스케줄러 줄**
- `OrphanCheckPoller`가 공용 스케줄러에서 켜진 뒤 60초, 그 뒤 60초마다(`interval-ms`) 한 판을 돈다. 한 판은 한 줄씩 꺼내 최대 50줄(`batch-size`)이고, 새 줄을 꺼내는 시간 예산은 10초(`run-budget`)다
- 저장소가 실패하거나 절반 확인에 걸려 멈추면 그 판을 멈추고, 이어진 실패만큼 1분부터 두 배·1시간 상한으로 그 앱의 판을 건너뛴다

**배포 전 설정 검사** (시작 단계)
- `prod`에서 `app.orphan-check.worker.enabled`가 `true`인데 사진 저장소 구현이 없으면(사진 버킷 설정이 비었거나 photo 구현이 없는 판) 앱이 시작하지 않는다(`OrphanCheckWorkerGuard`, 오류 "고아 사진 확인 작업자 … 사진 저장소 구현(OrphanPhotoFiles)이 없어 시작하지 않는다"). 켰다고 믿는 동안 아무것도 지우지 않는 판을 막는다
- 꺼 두는 것은 막지 않는다. local·test는 막지 않고 warn 로그 "고아 사진 확인 작업자를 켰지만 사진 저장소 구현이 없어"만 남긴다

**계속 실패하는 줄** (끝내지 않음)
- 지우기가 계속 실패해도 줄은 지우는 중(`SENDING`)으로 남고 `stale-after`(10분) 뒤 다시 꺼낸다. 포기하거나 `DONE`·`FAILED`로 끝내지 않는다: 카드 없는 개인정보 사진이 남으면 안 된다
- 그래서 상한은 경고와 사람 확인으로만 쓴다. 지표 `homestamp.photo.orphan.check.overdue`(생긴 지 `app.orphan-check.overdue-after` 24시간이 지났는데 끝나지 않은 줄 수)가 0이 아니면 저장소 권한(`s3:DeleteObject`)·버킷·로그(`homestamp.photo.orphan.check` `result=failed`·`stopped`)를 본다
- `homestamp.photo.orphan.check.failed`는 지울 키를 몰라 실패로 둔 줄이다(payload 망가짐). 손으로 확인한다
- 배포 뒤 확인(켰을 때): `homestamp.photo.orphan.check.overdue = 0`, `homestamp.photo.orphan.check.failed = 0`. 작업자를 꺼 둔 판(기본)에서도 카드 저장 전에 멈춘 줄이 24시간 넘게 남으면 overdue가 그만큼 오른다(켜기 전 쌓인 양)
- 끝난 줄과 같은 사진을 다시 등록하면 줄은 다시 대기가 되지만 만든 시각은 처음 그대로라, 처음 만든 지 24시간이 지났으면 확인 시각(1시간 뒤)까지 overdue에 잠깐 잡힐 수 있다

**추적** (키에는 호실 ID가 있어 조회에 키를 꺼내지 않는다)
```sql
SELECT status, count(*), min(created_at), max(attempts)
FROM state.outbox WHERE kind = 'ORPHAN_CHECK' GROUP BY status;
```

## 배포 검증

일회용 PostgreSQL 테스트에서는 일반 역할의 플래그 우회 거절, 기본 함수 실행 거절, 전용 역할의 함수 실행, 감사 기록 누락·불일치 거절, 지문 수정·TRUNCATE 거절, 호실 연쇄 삭제와 다른 호실 보존을 확인한다. 운영에서도 앱 역할이 소유자가 아닌지와 함수 EXECUTE 권한 분리를 읽기 전용 권한 조회로 확인한 뒤 삭제 작업자를 연결한다.

추가할 회귀 시나리오는 앱에 잘못 부여된 부모 DELETE + purge 플래그의 우회 거절, 수신 거부 해제·감사 저장의 원자성, 활성 회원의 약관 기록 삭제 거절, 탈퇴한 회원의 확인 기록만 삭제, 다른 회원의 확인 기록·공동 호실의 공유 동의 보존이다.

## 전체 문자 보류 (`state.sms_send_hold`, #623)

- **보고 아는 것**: 지표 `homestamp.sms.send.hold = 1`(보류 중), `homestamp.sms.send.hold.read.failed`(상태를 못 읽어 보류로 본 횟수)., `homestamp.sms.send.hold.unsaved = 1`(설정 오류 보류를 DB에 저장하지 못해 **그 앱만** 멈춘 상태. 다시 저장될 때까지 그 앱은 아웃박스·인증 문자를 보내지 않음. 전체 보류가 걸린 것이 아니므로 DB 연결을 먼저 본다) 보류 중에는 아웃박스 문자가 `PENDING`으로 쌓이고(시도 수 그대로) 인증 문자는 `SMS_SEND_FAILED`로 거절된다. 이미 업체에 넘긴 문자의 전달 결과 조회는 계속 돈다
- **확인 SQL**(사람 읽기 역할): `SELECT reason, started_at, released_at FROM state.sms_send_hold ORDER BY started_at DESC LIMIT 5;`
- **시작**: 업체가 운영 설정 오류(`Refused(CONFIG)`: 403 인증 코드 셋·권한·IP 문구)로 거절하면 앱이 `PROVIDER_CONFIG`로 스스로 시작한다(아웃박스·인증 문자 모두). 서명 재사용·결과 모름·그 밖 거절·운영 문자 범위 밖 차단은 시작하지 않는다. 손으로 멈출 때는 운영 이미지 일회성 실행 `--sms-hold-start`(`MANUAL`, 이미 걸려 있으면 그대로). `disabled` 재배포는 대기 줄을 끝내 버리므로 긴급 중단으로 쓰지 않는다
- **푸는 법**: 원인을 고친 판의 배포가 끝나고 **운영이 정상인 것을 확인한 뒤**, `--sms-hold-status`로 지금 걸린 보류 ID를 보고 `--sms-hold-release=<그 ID>`를 돌린다(두 번째 사람이 상태 출력과 ID를 함께 확인하고 이슈에 남김). 앱은 기동할 때 보류를 풀지 않는다(새 판이 실패해도 발송이 다시 시작되지 않음). 그 ID가 이미 풀렸거나 그 뒤 새 보류가 걸렸으면 아무것도 바꾸지 않고 종료 3. DB에 닿지 못하면 종료 1이고 보류는 그대로다. 일회성 실행은 앱과 같은 이미지·같은 DB 설정(SSM)으로 돌리고 웹·작업자를 띄우지 않는다(정확한 실행 줄은 인프라 세션)
- **푼 뒤**: 쌓인 줄은 차례대로 꺼내지며 보내기 직전 검사(요청 상태·번호·수신 거부·링크·한도·밤 보류)를 모두 다시 거친다. 결과를 모르는(`UNKNOWN`) 문자는 다시 보내지 않는다. 요청의 기다림 기한은 보류 동안 멈추지 않는다
- **배포 순서·이전 판**: `GRANT UPDATE (released_at)`는 `--apply-grants`로 들어가므로 Migration → grants → 새 앱 순서를 지킨다(grants 없이 풀면 해제 명령이 권한 오류로 끝나고 보류는 남음). 이 표를 모르는 이전 판(v0.1 포함)은 보류 중에도 보낸다: 보류 중에는 이전 판으로 되돌리지 않고, 블루/그린 전환이 끝나 이전 판이 꺼진 뒤를 보류가 지켜지는 시점으로 본다
- **포기 기한**: 보류 동안 꺼내지 않은 줄은 포기 기한이 보류 시간만큼 늦어진다(줄이 생긴 뒤 겹친 보류만 셈). 설정 오류(`HELD`)를 받은 줄은 그 시각으로 기준을 옮기므로(#623) 보류가 풀린 뒤 업체 장애 기한을 새로 쓴다

## 묶음 ID 찾기 확인 (`--sms-lookup-check`, #686)

메시지 ID 없이 보낸 문자를 묶음 ID로 찾는 길(`app.sms.solapi.batch-lookup.enabled`, 기본 꺼짐)을 켜기 전에, 실제 업체 목록에서 그 문자를 찾는지 한 통으로 확인하는 일회성 읽기 명령이다. 실제 업체에 붙는 실행은 **매번 사용자 승인 뒤**에 한다.

- **돌리는 법**: 승인한 판 이미지로 `--sms-hold-status`처럼 `docker run --rm … --sms-lookup-check=<통지 ID>`. 인자는 이것 하나만 받는다(DB·업체 설정을 인자로 바꾸지 못함). 통지 ID는 업체에 보낸 시험 문자의 문자 통지 ID다. 묶음의 한 통이면 이끈 통지로 바꿔 본다
- **하지 않는 것**: 문자 보내기, DB 쓰기(읽기 전용 트랜잭션의 SELECT만), 작업자·스케줄러·Migration, 다시 시도. 업체에는 목록 조회만 한 번(최대 2쪽) 간다. 범위·쪽 수·예산은 조회기와 같은 코드다(보낸 시각 앞 `lookback`부터 뒤 10분)
- **출력**(한 줄): `lead=self|other found=<찾은 메시지 수> statuses=<결과 코드:수> stored_id=present|absent match=yes|no|n/a incomplete=true|false`. 번호·본문·키·메시지 ID는 쓰지 않고, `stored_id`는 저장된 메시지 ID가 있는지만 알린다. 다 보지 못함·한도·업체 오류(종료 5)면 `found=? statuses=?`로 찾은 것을 알리지 않는다
- **종료 코드**: 0 정확히 한 통을 찾았고 저장된 메시지 ID와 같음(또는 저장된 ID 없음), 3 조회기가 쓰지 않을 결과(찾은 한 통이 저장된 ID와 다름, 또는 같은 묶음 ID가 여러 통: 조회기는 한 통일 때만 씀), 4 다 보았지만 못 찾음, 5 다 보지 못함·호출 한도·업체 오류, 2 인자 오류·대상 아님(문자 통지가 아님, 보냄·전달됨·실패가 아님, 보낸 시각·묶음 ID 없음)·`app.sms.mode`가 `solapi`가 아니거나 솔라피 설정이 빔, 1 DB 오류
- **읽는 법**: 종료 0은 둘로 나눠 읽는다.
  - `stored_id=present match=yes`: 찾은 한 통이 결과 조회기가 저장한 메시지 ID와 정확히 같다. 찾기가 맞는 문자를 골랐다는 **확인**이다.
  - `stored_id=absent match=n/a`: 저장된 ID가 없어 비교하지 못했고, 같은 묶음 ID로 한 통을 찾았다는 것까지만 안다. 찾기를 켤 근거로는 `match=yes` 한 번을 먼저 본다.
  - 4·3이면 켜지 않고 범위(날짜 끝 포함·밀리초 형식)와 사용자 정의 칸을 업체 콘솔에서 본다.
- **호출 한도와 다시 시도**: 이 명령과 결과 조회기(#653)는 같은 솔라피 계정의 호출 한도를 함께 쓴다. 조회기가 돌고 있는 판에서 돌리면 서로의 한도를 줄인다. 429(호출 한도)나 다 보지 못한 조회는 종료 5이고 명령은 **스스로 다시 시도하지 않는다**. 다시 돌릴지는 사람이 정하고, 돌리기 전에 한도 창(5초)을 기다린다

## 행동 체인 검증 (`--verify-chain`, #749)

행동 기록(`record.action`)의 해시 체인과 수리 내용 지문을 다시 계산해 DB를 직접 고친 흔적을 찾는 일회성 읽기 명령이다(04 4-0 해시 체인, 05 2-10 「해시 체인」). 화면·API는 없다(decisions 2026-11-18).

- **돌리는 법**: 승인한 판 이미지로 `--sms-hold-status`처럼 `docker run --rm … --verify-chain=<호실 기록 ID>` 또는 `--verify-chain-all`. 인자는 이것 하나만 받는다. **앱 역할로는 돌릴 수 없다**: `log.deletion_log`를 읽어야 하는데 앱은 INSERT만 있다(05 0장). 사람 읽기 역할(`hs_human_read` 그룹의 사람 계정)의 접속 정보를 환경 변수(`SPRING_DATASOURCE_USERNAME`·`SPRING_DATASOURCE_PASSWORD`)로 주고 돌린다(정확한 실행 줄은 인프라 세션). 앱 역할이면 권한 오류로 종료 1이다. 로컬은 `cd back && ./gradlew bootRun --args='--verify-chain=<ID>'`
- **하지 않는 것**: DB 쓰기(호실마다 `REPEATABLE READ` 읽기 전용 트랜잭션의 SELECT만), 고치기, 알림. `--verify-chain-all`은 호실을 200개씩, 한 호실의 행동은 500개씩 번호 순으로 읽는다
- **출력**(호실마다 한 줄): `room=<ID> result=ok|broken|unverifiable checked=<n> content_checked=<n> content_skipped=<n> first_broken_seq=<n>|- kind=<종류>|-`. 이름·번호·사유·payload·해시·판 내용은 쓰지 않는다. `checked`는 체인을 확인한 번호 수(지운 번호 포함), `content_checked`는 판에서 지문을 다시 계산해 맞은 행동 수, `content_skipped`는 지문이 있지만 아직 다시 계산하지 않는 판(지불·점검 항목·송금·보충·진행 상황·원인 설명·고친 내용)의 행동 수다
- **종류**: `HASH_MISMATCH`(그 행동의 칸이 바뀜) · `PREV_MISMATCH`(앞 번호의 해시가 바뀜) · `GAP`(번호가 행동에도 삭제 기록에도 없음, 또는 머리보다 짧음) · `DUPLICATE`(둘 다 있음) · `HEAD_MISMATCH`(체인 머리와 다름·머리 없음) · `CONTENT_MISMATCH`(체인은 맞는데 본 수리 내용 판이 바뀌었거나 없음) · `UNSUPPORTED_VERSION`(이 판이 모르는 해시 형식, `result=unverifiable`). 처음 깨진 곳에서 그 호실은 멈춘다
- **종료 코드**: 0 모두 맞음, 3 깨졌거나 확인하지 못한 호실이 있음, 2 인자 오류, 1 DB 오류(권한 포함, 그때까지 본 호실의 줄은 나온다)
- **깨졌을 때**: 고치지 않는다. 호실 ID·번호·종류만 이슈에 남기고 유출 대응 런북(`유출-대응.md`)의 판단 절차로 넘긴다. 같은 시각의 DB 접속 기록(04 「운영 접근」)을 먼저 본다
- **한계**: DB 소유자 권한이 있는 사람이 체인 전체와 머리를 함께 다시 계산해 쓰면 서버 쪽 검증만으로는 잡지 못한다. 다음 단계는 마지막 해시를 당사자에게 주는 것이다(이번 범위 밖, 04 4-0)

## 삭제 기록 파일 412 확인 (`--audit-write-confirm`, #775 8번)

- **무엇**: 작업자가 운영 버킷 `audit/deletions/`에 파일을 만들려 했는데 같은 키가 이미 있어(412) `FAILED`(운영 확인 대기)로 둔 `AUDIT_WRITE` 줄을 확인한다. 412는 "파일이 있다"는 뜻일 뿐이라 작업자는 끝냄으로 바꾸지 않는다.
- **점검**: 지표 `homestamp.audit.write.exists`(DB에서 세는 값이라 앱을 다시 띄워도 남음) 또는 `SELECT id FROM state.outbox WHERE kind = 'AUDIT_WRITE' AND status = 'FAILED'`. 이 줄은 확인 전에 지우거나 끝내지 않는다.
- **돌리는 법**: 승인한 판 이미지로 `docker run --rm … --audit-write-confirm=<아웃박스 줄 ID>`. DB는 앱 역할(앱과 같은 설정)이고, S3 머리 읽기는 **환경 변수 세 개**(`AWS_ACCESS_KEY_ID`·`AWS_SECRET_ACCESS_KEY`·`AWS_SESSION_TOKEN`)의 확인 전용 역할 짧은 세션으로만 한다. 명령은 EC2 웹 역할로 떨어지지 않는다(세 값이 없으면 S3를 부르지 않음). 확인 전용 역할(운영 버킷 `audit/deletions/*` `s3:GetObject`만)은 인프라 Terraform과 사용자 승인 뒤에 생기고, 그 전에는 결과가 늘 `UNVERIFIABLE`이라 줄이 그대로 남는다. ops-admin 같은 넓은 역할의 자격 증명을 넘기지 않는다. 값은 명령줄에 쓰지 않는다(셸 기록·`ps`에 남음): `--env AWS_ACCESS_KEY_ID --env AWS_SECRET_ACCESS_KEY --env AWS_SESSION_TOKEN`처럼 이름만 주어 셸 환경에서 넘기거나, 권한 0600 env 파일을 `--env-file`로 주고 끝나면 지운다. SSM 셸 세션에서 값을 넣을 때는 `read -rs AWS_SECRET_ACCESS_KEY`처럼 화면에 보이지 않게 받는다(세션 기록 `logs/ssm/`에 값이 남지 않게). 역할을 맡을 때 `--duration-seconds 900`(15분)으로 정한다(역할 최대 세션은 1시간).
- **판정**: 작업자와 같은 직렬화로 그 줄의 삭제 기록에서 다시 만든 내용의 SHA-256(base64)과 객체의 전체 객체 `ChecksumSHA256`을 비교한다. 운영자가 해시를 넣는 인자는 없다. 지원하는 모양 번호마다 비교해 옛 판으로 쓴 파일도 확인한다(한 번 정한 모양의 바이트는 바꾸지 않음).
  - `MATCH` → 확인 기록을 남기고 줄을 `DONE`으로 바꿈, 종료 0
  - `MISMATCH`(다른 내용) → 사고. 줄은 그대로, 종료 4. 덮어쓰거나 지우지 않고 유출 대응·복구 절차로 조사한다
  - `NOT_FOUND`·`UNVERIFIABLE`(자격 증명·권한 없음, 체크섬 없이 올라간 파일, 멀티파트 합성 체크섬) → 줄은 그대로, 종료 3. 확인 전용 역할에는 `s3:ListBucket`이 없어 객체가 없어도 404가 아니라 403(`error=S3_403`)으로 온다. 그래서 운영에서 `NOT_FOUND`는 거의 나오지 않고, `S3_403`은 "권한 없음 또는 객체 없음"이다(둘 다 종료 3)
  - 확인 대기 줄이 아니거나 그 사이 바뀜 → 아무것도 바꾸지 않음, 종료 5. 인자·설정 오류 2, DB 오류 1
- **근거**: 결과와 관계없이 확인할 때마다 `log.audit_write_check`에 한 줄(키·결과·기대·실제 해시·버전·시각). 확인하는 사이 줄이 바뀌었으면 어떤 결과도 남기지 않는다(종료 5). 출력에도 같은 값만 있고 본문·번호 HMAC은 없다.
- **한계**: 이 기록은 앱 DB 역할이 쓰는 값이라 침해된 앱은 가짜 `MATCH` 줄을 넣고 아웃박스 줄을 `DONE`으로 바꿀 수 있다. 사고 조사 때는 기록의 `version_id`를 S3 객체 버전·CloudTrail과 맞춰 본다. 함수 `log.deletion_audit_failed_entry`도 `FAILED` 줄의 번호 HMAC(`SMS_OPT_OUT`만)을 주므로 V39 함수와 같은 한계다.

## 사진 속 다른 사람의 지우기 요청 (`--photo-third-party-*`, PHO-7, #691)

사진에 찍힌 다른 사람(당사자가 아닌 사람)이 권리 요청 창구로 사진 삭제를 요청했을 때 쓰는 운영 명령이다. 앱과 같은 판 이미지·같은 설정(prod는 SSM)으로 `--sms-hold-status`처럼 `docker run --rm …`으로 돌린다. 관리자 화면·API는 없다. 운영에서 처음 실행하기 전에 `PHOTO_ERASE_REQUESTED`와 `PHOTO_ERASED_ON_REQUEST`의 화면 문구가 배포됐는지 확인한다.

- **1. 요청을 받으면**: `--photo-third-party-request=<사진 ID>`를 돌리고 팀 작업 대장에 받은 날·사진 ID·담당·종료 코드·출력을 적는다. 종료 0은 올린 측에 서비스 안 알림(`PHOTO_ERASE_REQUESTED`, 대상 = 사진, 문구 03 6-1 "다른 사람의 정보")을 남겼다는 뜻이다. 읽음 여부는 이 명령으로 알 수 없다. 받은 날은 DB에 두지 않으므로 작업 대장이 기한의 기준이다. 종료 5로 알림을 남기지 못한 경우에는 지우기 명령을 보류하고 팀에 알린다
- **2. 기한 안**: 올린 측이 [사진 파일만 지우기]를 하면 보통의 개인정보 지우기(`PRIVACY`)로 끝난다. 운영은 할 것이 없다
- **3. 기한 뒤**: 같은 사진의 요청 명령이 종료 0으로 기록되어 있고, 받은 날 0시(`app.zone`)부터 `photo.third-party.deadline`(10일)이 지났으면 `--photo-third-party-erase=<사진 ID> --photo-third-party-operator=<GitHub 아이디> --photo-third-party-requested-on=<받은 날 YYYY-MM-DD>`를 돌린다. 개인정보 지우기와 같은 pipeline·아웃박스(`S3_DELETE`)를 지나 파일만 지우고(사진 카드·지문값·행동 기록은 남음), 행동 주체는 `ops:<담당>`, 사유는 `THIRD_PARTY`다. 흔적은 측 없이 "다른 사람의 요청으로 지운 사진 · 시각"이고 올린 측에만 `PHOTO_ERASED_ON_REQUEST`가 간다(상대에게 "상대가 지웠다" 알림 없음). 실제 파일은 위 "사진 파일 삭제" 작업자가 지운다
- **띄우는 것**: 사진 지우기를 서비스 코드로 해야 해서(OPS-3a, SQL로 고치는 길 없음) 다른 운영 명령과 달리 앱 문맥(JPA)을 띄운다. 웹 서버와 예약 작업(`app.scheduling.enabled=false`)은 켜지 않으므로 아웃박스·타이머가 이 명령 안에서 돌지 않는다. DB 연결이 하나 더 생긴다
- **인자**: 이 명령의 인자만 받는다. `--spring.datasource.url=…` 같은 다른 인자, 같은 인자 두 번, 요청·지우기 섞기, 날짜·담당 모양이 틀리면 앱을 띄우기 전에 종료 2다
- **종료 코드**: 0 성공(같은 담당이 다시 돌린 지우기는 처음 결과를 다시 알림), 3 바꿀 것이 없음(기한 전이면 지울 수 있는 시각을 알림, 이미 지운 사진), 4 없는 사진, 5 요청 알림을 남길 수 없음, 2 인자 오류, 1 그 밖의 오류(바뀐 것 없음). 번호·이름은 출력하지 않는다
- **작업 대장과 맞추기**: 지운 뒤 대장에 실행 시각·종료 코드를 적는다. 행동 기록 `record.action`의 `actor_key = 'ops:<담당>'` 줄과 하나씩 맞아야 한다(NFR-SEC-3)

