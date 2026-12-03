# 운영 DB 읽기 접속 (사람별 계정)

팀원이 운영 DB를 DBeaver·IntelliJ로 **읽기만** 하는 방법과, 운영 담당(D)이 계정을 발급·연장·회수하는 방법이다.
권한 설계는 `DB-보관-삭제.md` "사람별 Human 계정"과 decisions 2026-11-25를 따른다. 이 문서는 접속 경로와 순서만 적는다.

- 이 경로를 열기 전 조건: ① ops-read에 `homestamp-rds-forward` 허용 apply ② 사람별 쿼리 기록(아래 "쿼리 기록") 설정 확인 ③ 계정 발급 + `check_human_access.sql` 통과
- 비밀번호 원문은 본인만 안다. 검증값(SCRAM)도 민감 정보다: 채팅 채널·Issue·PR·명령행 인자에 붙이지 않는다
- 조회 목적은 **장애 대응과 기능 정합성 확인**뿐이다. 권한은 `hs_human_read` 그대로이고 이 문서로 넓히지 않는다
- 운영 데이터는 화면에서만 본다. 파일로 받거나 캡처해 공유하지 않는다(04 8장)
- 조회할 때마다 팀 작업 대장에 접근자·목적·시작·종료 시각을 남긴다(04 8장 "운영 접근")
- A(cheeerry0)의 기록 셸(#842, 파기 백업)은 이 문서와 별개인 임시 예외다. 이 문서의 DB 계정은 셸을 주지 않고, 셸 예외도 DB 계정을 주지 않는다

## 무엇이 보이고 무엇이 막히나

| 할 수 있음 | 막힘(`permission denied`가 정상) |
|---|---|
| `grants.sql`의 Human 목록 테이블 SELECT | 회원 번호·이메일·비밀번호 해시·표시 이름, 인증번호 해시, 토큰 해시, 링크 토큰, 아웃박스 본문·중복 키, 원인 메모 전문가 이름 |
| 칸 단위 7개 테이블은 허용 칸만 (`SELECT *` 는 막힘. 칸 이름을 적는다) | INSERT·UPDATE·DELETE·TRUNCATE·DDL·임시 테이블 |
| | 파기·감사 함수 실행, `SET ROLE`(그룹·앱 역할 모두), 자기 권한·만료 바꾸기 |

예) `SELECT id, status, phone_verified_at, withdrawn_at, created_at FROM state.member;` 는 되고, `SELECT * FROM state.member;` 는 막힌다.
자유 서술 칸(메모·행동 본문 등)은 보인다. 사용자가 개인정보를 적었을 수 있으니 조회 목적 밖으로 옮기지 않는다.

## 팀원: 처음 한 번

1. 도구: AWS CLI v2, Session Manager Plugin, Python 3.9+
2. 프로필 확인(파기 백업 안내와 같은 `homestamp-ops-read`, 세션 이름 = 내 GitHub 아이디)
   ```
   aws sts get-caller-identity --profile homestamp-ops-read --query Arn --output text
   ```
   정상: `arn:aws:sts::<계정>:assumed-role/homestamp-ops-read/<내 GitHub 아이디>`
3. 비밀번호 정하기와 검증값 만들기 (저장소 루트에서)
   ```
   python3 -I infra/db/scram_verifier.py ~/hs_h_<내 아이디>.scram
   ```
   - Windows에서 `python3`가 없거나 스토어 안내만 뜨면: `py -3 -I infra\db\scram_verifier.py %USERPROFILE%\hs_h_<내 아이디>.scram`
   - 비밀번호 관리자로 만든 무작위 16자 이상 ASCII를 두 번 붙여 넣는다(화면에 안 나옴)
   - 정상: `검증값을 ...에 썼어요(권한 0600)`. 파일 안의 한 줄만 D와 정한 1:1 경로로 보낸다. D가 받았다고 하면 내 PC의 파일을 지운다
4. D에게서 받을 것: 내 DB 계정 이름(`hs_h_cheeerry0` / `hs_h_yoo_sihun` / `hs_h_jinni1`), 만료 시각, RDS 주소(`<db_endpoint_address>`, 1:1로 받음)

## 팀원: 조회할 때마다

1. 터널 열기(조회하는 동안 이 창을 켜 둔다. 최대 1시간 = 역할 세션 길이)
   ```
   aws ssm start-session --profile homestamp-ops-read --target i-0b89f1d7e24f3494b --document-name homestamp-rds-forward --parameters localPortNumber=15432
   ```
   정상: `Port 15432 opened for sessionId <내 아이디>-...`, `Waiting for connections...`
   멈출 때: `AccessDeniedException` → D에게(권한 미적용), `InvalidParameters` → 명령을 그대로 다시 복사
2. 인증서 이름 맞추기(verify-full). JDBC는 접속 주소와 인증서 확인 이름을 따로 줄 수 없어서 hosts로 RDS 주소를 127.0.0.1에 잠깐 묶는다
   - Mac: `sudo sh -c 'echo "127.0.0.1 <db_endpoint_address>  # homestamp-db-read" >> /etc/hosts'`
   - Windows: 관리자 메모장으로 `C:\Windows\System32\drivers\etc\hosts` 끝에 같은 줄
   - 이 줄이 있는 동안에는 이 PC에서 RDS 주소가 터널로만 간다. 끝나면 꼭 지운다(아래 "끝내기")
3. DBeaver(새 연결 PostgreSQL) / IntelliJ(Database → PostgreSQL)

   | 칸 | 값 |
   |---|---|
   | Host | `<db_endpoint_address>` |
   | Port | `15432` |
   | Database | `homestamp` |
   | User | `hs_h_<내 아이디>` |
   | Password | 3번에서 정한 값(저장하지 않기 권장) |
   | SSL | 사용, SSL mode `verify-full`, Root/CA certificate = `back/certs/rds-ca-ap-northeast-2.crt` |
   | 읽기 전용 | DBeaver "Read-only connection" / IntelliJ "Read-only" 체크 |

   - 연결 초기화 SQL(Bootstrap queries, `SET ROLE` 등)은 넣지 않는다. 그룹 권한은 자동으로 따라온다
   - **비밀번호를 내가 직접 바꾸지 않는다**: 이 계정의 SQL은 모두 쿼리 기록에 남는다. `ALTER ROLE ... PASSWORD '원문'`이면 원문이, psql `\password`이면 검증값이 로그에 남는다(로컬 확인). DBeaver·IntelliJ의 비밀번호 바꾸기 기능은 무엇을 보내는지 확인하지 않았으니 쓰지 않는다. 바꾸려면 처음 한 번 3번으로 새 검증값을 만들어 D에게
4. 확인 쿼리: `SELECT current_user, ssl FROM pg_stat_ssl WHERE pid = pg_backend_pid();` → `hs_h_<내 아이디> | true`

## 팀원: 끝내기

1. 클라이언트에서 Disconnect
2. 터널 창에서 `Ctrl-C` → `Exiting session`
3. hosts의 `# homestamp-db-read` 줄 삭제
   - Mac: `sudo sed -i '' '/# homestamp-db-read$/d' /etc/hosts`
   - 확인: `grep -c homestamp-db-read /etc/hosts` → `0`
   - Windows: 관리자 메모장으로 `C:\Windows\System32\drivers\etc\hosts`를 열어 `# homestamp-db-read`로 끝나는 줄을 지우고 저장
   - 확인: `findstr homestamp-db-read C:\Windows\System32\drivers\etc\hosts` → 아무것도 안 나옴
4. 운영 대장에 이름·목적·시작·종료 시각

## D: 발급 (한 사람씩, 마스터 세션)

`RDS-Bootstrap-접속.md` 1~5단계로 마스터 세션을 연다. 검증값 파일은 `~/hs-human/<계정>.scram`(권한 0600)에 둔다.

1) 계정. **`NOLOGIN`으로 만든다.** 비밀번호 확인이 끝난 뒤에만 2)에서 `LOGIN`을 켠다
```
CREATE ROLE hs_h_jinni1 NOLOGIN NOINHERIT NOSUPERUSER NOCREATEDB NOCREATEROLE NOREPLICATION NOBYPASSRLS VALID UNTIL '<과정 종료 시각>';
GRANT hs_human_read TO hs_h_jinni1 WITH INHERIT TRUE, SET FALSE, ADMIN FALSE;
ALTER ROLE hs_h_jinni1 SET log_statement = 'all';
```
2) 비밀번호(검증값). 아래 블록을 그대로 붙여 넣는다. 조건이 하나라도 안 맞으면 `ALTER`를 보내지 않고 `STOP`만 찍는다
```
\set role hs_h_jinni1
SELECT current_setting('log_statement') = 'none' AND current_setting('log_min_duration_statement') = '-1' AS quiet_ok \gset
\if :quiet_ok
\set v `cat ~/hs-human/hs_h_jinni1.scram`
SELECT EXISTS (SELECT 1 FROM pg_roles WHERE rolname = :'role' AND NOT rolcanlogin) AS role_ok,
       :'v' ~ '^SCRAM-SHA-256\$4096:[A-Za-z0-9+/]{22}==\$[A-Za-z0-9+/]{43}=:[A-Za-z0-9+/]{43}=$' AS shape_ok,
       has_table_privilege('pg_catalog.pg_authid', 'SELECT') AS can_read_authid \gset
\if :role_ok
\if :shape_ok
ALTER ROLE :"role" PASSWORD :'v';
\if :can_read_authid
SELECT rolpassword = :'v' AS stored_exact FROM pg_authid WHERE rolname = :'role' \gset
\if :stored_exact
ALTER ROLE :"role" LOGIN;
\echo 'OK: 저장값 일치, 로그인 켬'
\else
ALTER ROLE :"role" PASSWORD NULL;
\echo 'STOP: 저장값이 달라 비밀번호를 지웠어요(로그인은 계속 꺼짐)'
\endif
\else
\echo 'WAIT: 저장값을 읽을 수 없어요. 모양 검사만 통과. 팀원 접속 시험 때 LOGIN을 켜요'
\endif
\else
\echo 'STOP: 검증값 모양이 아니에요. 비밀번호로 설정하지 않았어요. 팀원에게 다시 만들어 달라고 해요'
\endif
\else
\echo 'STOP: 역할이 없거나 이미 LOGIN이에요. 1)을 확인해요'
\endif
\unset v
\else
\echo 'STOP: 이 세션의 문장이 서버 로그에 남는 설정이에요. 검증값을 읽지도 보내지도 않았어요'
\endif
SELECT rolname, rolcanlogin FROM pg_roles WHERE rolname = :'role';
```
- 왜 이렇게 하나 (로컬 PG 18.6, 버리는 값으로 확인 2026-12-02)
  - **실패한 문장은 서버 오류 로그에 문장 전체가 남는다**(`log_min_error_statement` 기본 error). 그래서 역할·값 모양·로그 설정을 먼저 보고, 맞을 때만 `ALTER`를 보낸다. 역할 이름 오타·모양이 틀린 값은 비밀번호 설정 문장으로 가지 않았고 서버 로그에도 남지 않았다(모양 확인 쿼리에는 값이 들어가므로, 로그 설정이 꺼진 세션이라는 전제에서)
  - 모양 검사는 PostgreSQL이 값을 검증값으로 읽는 조건(반복 4096, salt 16바이트, 키 32바이트 두 개)을 그대로 본다. 이 조건을 못 맞춘 문자열은 **일반 비밀번호로 저장돼 그 문자열 자체로 로그인된다**. 키 길이만 틀린 값도 막히는 것을 확인했다
  - `pg_authid`는 슈퍼유저가 아니면 보통 읽을 수 없다(CREATEROLE만 가진 계정은 `permission denied`). RDS 마스터도 슈퍼유저가 아니라서, 읽을 수 없는데 `SELECT`를 보내면 그 실패 문장과 검증값이 오류 로그에 남는다. 그래서 `can_read_authid`가 true일 때만 저장값을 비교한다
- 결과별
  - `OK`: 끝. 3)으로 간다
  - `WAIT`: 팀원과 함께 접속 시험할 때 `ALTER ROLE hs_h_jinni1 LOGIN;` → 팀원이 접속. **접속이 안 되면 곧바로 `ALTER ROLE hs_h_jinni1 NOLOGIN PASSWORD NULL;`** 후 새 검증값을 받는다
    - `LOGIN`은 팀원이 지금 접속을 시도할 수 있을 때만 켜고, 켠 같은 마스터 세션에서 결과를 기다린다. 팀원 연락이 끊기거나 시험을 끝까지 못 하거나 마스터 세션을 닫아야 하면, 접속 성공을 확인하지 못한 것으로 보고 위와 같이 `NOLOGIN PASSWORD NULL`로 되돌린다
    - 끝나면 `SELECT rolname, rolcanlogin FROM pg_roles WHERE rolname = 'hs_h_jinni1';`로 확인한다. 접속 성공을 확인했을 때만 `t`이고, 그 밖에는 `f`여야 한다
  - `STOP`: 메시지대로 고친다. 로그인은 꺼진 채로 남는다
- 화면·기록 파일: 검증값은 `\set` 변수로만 넣어 psql 기록 파일에는 `\set v \`cat 파일\``과 `:'v'`만 남고, 화면에도 나오지 않는다(로컬 확인)
- **서버 로그는 psql 변수로 막을 수 없다.** 서버에는 값이 그대로 간다. 지금은 마스터 세션의 성공한 문장이 기록되지 않는 설정(`log_statement` none, `log_min_duration_statement` -1)이라 남지 않을 뿐이고, 블록 첫 줄의 `quiet_ok`가 검증값을 읽기 **전에** 그것을 확인한다(검증값이 든 확인 쿼리도 로그 설정이 켜져 있으면 남기 때문, 로컬 확인). 이 설정이 바뀌면(예: DB 전체 `log_statement`) 검증값이 로그에 남는다
- 검증값 파일: 팀원 PC에서 0600으로 생긴다. D 쪽 `~/hs-human/`도 `chmod 700`, 설정이 끝나면 바로 `rm ~/hs-human/hs_h_jinni1.scram`. 받은 메시지도 지운다
3) 확인
```
SELECT rolname, rolcanlogin, rolinherit, rolvaliduntil, rolconfig FROM pg_roles WHERE rolname = 'hs_h_jinni1';
```
- 정상: `t | f | <만료> | {log_statement=all}` (`WAIT`였다면 접속 시험 전까지 첫 칸이 `f`)
- 세 사람 모두 만들고 LOGIN까지 켠 뒤(`WAIT` 계정이 NOLOGIN이면 이 검사가 실패한다): `psql -X -v ON_ERROR_STOP=1 -v human_role=hs_human_read -f infra/db/check_human_access.sql` → 실패 없이 끝남

## D: 연장·회수

- 연장: `ALTER ROLE hs_h_jinni1 VALID UNTIL '<새 만료 시각>';`
- 만료는 **새 로그인만** 막는다. 열린 세션은 계속된다
- 회수(순서대로): `REVOKE hs_human_read FROM hs_h_jinni1;` → `ALTER ROLE hs_h_jinni1 NOLOGIN;` → `SELECT pg_terminate_backend(pid) FROM pg_stat_activity WHERE usename = 'hs_h_jinni1';` → 소유 객체 0 확인 → `DROP ROLE hs_h_jinni1;`
- 비밀번호 분실: `ALTER ROLE hs_h_jinni1 NOLOGIN;` 뒤 새 검증값을 받아 2) 블록을 다시

## 쿼리 기록

- 사람 계정에만 `log_statement = 'all'`(역할 설정). 앱 계정(`hs_app` 등)의 SQL은 기록되지 않는다
- 사람 계정은 이 설정을 끄거나(`SET`·`ALTER ROLE ... SET/RESET`) 자기 만료·속성을 바꿀 수 없다(`permission denied`)
- 기록은 RDS 로그 → CloudWatch `/aws/rds/instance/homestamp-db/postgresql`(365일). 줄 앞 `%u@%d`에 DB 계정이 남는다
- 실패한 문장도 남는다. 직접 적은 값(WHERE 조건의 값 등)과 JDBC 바인딩 값도 남으니 민감한 값을 조건에 직접 적지 않는다
- 한계: 사람 계정은 자기 비밀번호를 SQL로 바꿀 수 있다(PostgreSQL 기본 동작, 막을 수 없음). 그래서 위 "직접 바꾸지 않는다" 약속과 로그 점검으로 다룬다. 로그에서 `PASSWORD` 문장이 보이면 그 계정의 비밀번호를 D가 다시 설정한다
- 쿼리 기록이 보여 주는 것은 "그 DB 계정으로 무엇을 실행했는가"까지다. 결과로 무엇을 봤는지, 화면을 찍거나 옮겼는지는 남지 않는다. 사람 신원은 DB 계정 비밀번호를 본인만 안다는 전제에 기댄다
- 쿼리 로그를 볼 수 있는 사람: CloudWatch Logs를 읽을 수 있는 공용 팀 사용자(과정이 준 Admin). 읽기 역할(ops-read)에는 로그 읽기 권한이 없다. 오류 로그는 운영 설정 `log_error_verbosity=terse`라 오류 상세의 값이 줄지만, 실패한 문장 자체는 남는다

## 운영 적용 전 남은 확인 (2026-12-02 기준)

| 항목 | 상태 |
|---|---|
| 목적지 고정(`homestamp-rds-forward`) | 확인함 2026-12-02: `host`·`portNumber` 덮어쓰기가 `InvalidParameters`로 세션 전에 거절 |
| 사람별 `log_statement` 설정 가능 여부(RDS 마스터) | 미확인. 마스터 읽기 세션에서 `has_parameter_privilege('log_statement','SET')` 조회 → true여도 실제 설정·CloudWatch 한 줄 확인 전에는 미완료 |
| 개인정보 처리방침의 내부 조회 목적 | 처리방침 문서 없음(03 "처리방침에 적을 것"만). 조회 목적(장애 대응·기능 정합성 확인)·접근자 범위·기록 보관을 적을 곳이 필요 |
| 마스터가 `pg_authid`를 읽을 수 있는지 | 미확인. 2) 블록이 스스로 확인해 `OK`/`WAIT`로 나뉘므로 발급을 막지는 않는다 |
| 계정 발급·권한 개방 | 위 `log_statement`·처리방침 확인이 끝난 뒤 별도 승인 |
