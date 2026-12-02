# 로컬 부하 시험 (k6, 가짜 솔라피)

내 PC에서 띄운 앱(`local,monitoring` 프로필)에 k6로 읽기·쓰기를 걸고, 로컬 모니터링(`infra/monitoring/local`)으로 커넥션 풀·CPU·힙을 본다. **운영 서버 수치가 아니다**(06 NFR-PERF-1~4의 판정은 운영 서버 측정). 실제 사용자·운영 DB·실제 솔라피에는 요청하지 않는다.

## 지키는 것

- **로컬 주소만**: `core.js`는 `BASE`가 `127.0.0.1`·`localhost`·`host.docker.internal`이 아니면 시작하지 않는다. `seed.py`는 `127.0.0.1`에만 요청한다. 가짜 솔라피는 `127.0.0.1`에서만 받는다
- **실제 솔라피 금지**: 앱의 `app.sms.solapi.base-url`은 가짜 솔라피(`http://127.0.0.1:18998`)로, 키는 아무 글자로 둔다. 실제 키·발신번호·허용 목록·운영 DB 주소를 넣지 않는다
- **가짜 번호**: 시험 번호는 `010100…`·`010200…`·`01030000000`~`01039999999`·`0109000…`(`home.py`) 범위의 만든 값이고, 실제로 보내지지 않는다(가짜 솔라피가 받기만 함). 토큰·결과 파일(`seed.json`·`fake.jsonl`)은 작업 폴더에만 두고 저장소에 넣지 않는다

## 띄우기

```sh
W=$(mktemp -d)                                   # 작업 폴더(seed.json·fake.jsonl)
docker run -d --name hs-load-pg -e POSTGRES_USER=homestamp -e POSTGRES_PASSWORD=homestamp -e POSTGRES_DB=homestamp \
  -p 127.0.0.1:55434:5432 postgres:18.6
python3 -I infra/load/fake_solapi.py 18998 "$W/fake.jsonl" &
(cd back && ./gradlew bootJar -x test)
java -jar back/build/libs/back-0.0.1-SNAPSHOT.jar --spring.profiles.active=local,monitoring --spring.docker.compose.enabled=false \
  --spring.datasource.url=jdbc:postgresql://127.0.0.1:55434/homestamp --spring.datasource.username=homestamp --spring.datasource.password=homestamp \
  --app.sms.mode=solapi --app.sms.solapi.base-url=http://127.0.0.1:18998 --app.sms.solapi.api-key=load-test-key \
  --app.sms.solapi.api-secret=load-test-secret --app.sms.solapi.sender=0200000000 --app.sms.solapi.recipients=all \
  --app.delivery.poller.enabled=true --server.port=18300 \
  --notice.quiet-hours.start=04:00 --notice.quiet-hours.end=04:01 \
  --sms.daily.total=1000000 --sms.daily.recipient=1000 --sms.daily.member=100000 &
docker compose -f infra/monitoring/local/compose.yaml up -d     # Prometheus 127.0.0.1:9090, Grafana 127.0.0.1:3000
python3 -I infra/load/seed.py 18300 "$W"                         # 회원 30·호실 90
docker run --rm -v "$PWD/infra/load:/s:ro" -v "$W:/w" -e READ_RPS=50 -e WRITE_RPS=5 -e DUR=2m \
  grafana/k6@sha256:3d8e5c7f1d53ec59408c2ffbd9943602a0985ffcbd4a2430ec00f3ffca89796e run /s/core.js   # k6 v2.4.0, 아래 결과를 낸 판
```

- 밤 보류·하루 문자 한도는 **시험에서만** 넓힌다. 기본값(전체 40, 인증 몫 10)이면 가입 인증 30통 뒤 업무 문자가 다음 날로 밀려 아웃박스를 잴 수 없다
- `recipients=all`은 가짜 솔라피 주소일 때만 쓴다(prod는 `SmsModeGuard`가 `team-only` 허용 목록을 요구)

## 가짜 솔라피 결과 모드 (통합 QA)

기본(`normal`)은 위 시험과 같다: 보내기 접수 `2000`, 결과 조회 `4000`(전달됨), `customFields`(`batchLeadId`)를 그대로 돌려준다. 통합 QA에서 받는 사람마다 다른 결과가 필요하면 같은 `127.0.0.1` 서버의 제어 주소로 정한다. 문자는 **접수할 때의 모드를 그 문자에 고정**한다(나중에 바꿔도 이미 접수한 문자의 결과는 그대로).

| 모드 | 결과 조회 | 앱이 보는 뜻(`SolapiSmsGateway`) |
|---|---|---|
| `normal` | `4000` | 전달됨 |
| `delay` | 접수 뒤 `delaySeconds`(기본 5초) 동안 `2000`, 그 뒤 `4000` | `2000`은 발송대기 = 결과 없음(계속 기다림) → 전달됨 |
| `fail-recipient` | `3010` | 받는 사람 탓 최종 실패(3000 아닌 3xxx, `OPERATIONAL_RESULT_CODES` 밖) |
| `fail-operational` | `3059` | 운영 원인 최종 실패(`OPERATIONAL_RESULT_CODES` 안, 운영 로그를 남김, #588) |

```sh
F=http://127.0.0.1:18998
curl -s -X POST $F/__fake/config -H 'Content-Type: application/json' \
  -d '{"default":"normal","numbers":{"01090000001":"fail-recipient","01090000002":"delay"},"delaySeconds":30}'  # 준 칸만 바꿈(numbers는 표 전체를 바꿈). 모르는 모드는 400
curl -s $F/__fake/stats        # accepted(전체)·acceptedByNumber(번호별 접수)·lookupCalls(조회 호출)·lookupIds(물은 ID 수)·config
curl -s -X POST $F/__fake/reset  # 접수한 문자·횟수·설정을 처음으로
python3 -I infra/load/test_fake_solapi.py   # 이 가짜의 시험(표준 라이브러리, 빈 포트)
```

- 번호는 만든 값만 쓴다. 실제 키·번호·운영 DB 주소를 넣지 않는다
- 403·429·5xx·시간 초과·응답 유실은 여기서 만들지 않는다(RC 이후 집중 시험. 판정은 back의 `MockSolapi` 단위 시험이 본다)

## 시나리오 (`core.js`)

| 이름 | 내용 | 기준(06) |
|---|---|---|
| `read` | `GET /api/me/home`·`/api/rooms`·`/api/rooms/{id}`를 같은 비율로 | p95 < 300ms (NFR-PERF-1) |
| `write` | 호실 만들기 + 초대(아웃박스 문자 1통 → 가짜 솔라피 → 결과 조회) | p95 < 1s (NFR-PERF-2) |
| 공통 | | 실패율 < 1% (NFR-PERF-3) |

사진 5장 하자 등록(NFR-PERF-2 본래 시나리오)은 실제 사진 서비스(#275·#647) 뒤에 더한다.

## 결과 2026-12-01

**조건**: dev `d072ce31`, Apple Silicon 노트북 한 대에 앱(JDK 25, `-Xmx768m`, Hikari 기본 10, Tomcat 기본)·PostgreSQL 18.6(Docker)·k6 v2.4.0(Docker, 위 digest)를 함께 띄움. 가짜 솔라피, 결과 조회 작업자 켬, 아웃박스 작업자 5초 간격. 처음 데이터는 회원 30·호실 90이고, 쓰기 시나리오가 호실을 계속 늘린다(1회 뒤 약 690호실, 2·3회는 더 늘어남, 정확한 수는 기록하지 않음). 한 회원이 가진 호실은 1회 뒤 평균 약 23개

| 회 | 설정(읽기/쓰기 반복/초) | 실제 요청/초 | 읽기 p95 | 쓰기 p95 | 실패 | 비고 |
|---|---|---|---|---|---|---|
| 1 | 50 / 5, 2분 | 60.0(쓰기는 요청 2개) | 75ms | 34ms | 0% | 기준 통과. 아웃박스 601통 모두 `DONE`, 통지 접수까지 p50 2.5s·p95 4.8s(작업자 5초 간격), 결과 조회로 `DELIVERED` |
| 2 | 200 / 20, 1분 | 153.4, 못 한 반복 66.7/초 | 3.1s | 6.9s | 0% | 넘침(못 보낸 반복 4,256). 오류 없이 줄 섬 |
| 3 | 100 / 10, 1분 | 81.4, 못 한 반복 29.5/초 | 5.9s | 10.3s | 0% | 2보다 나쁨: 데이터가 늘어 홈이 느려짐(아래). 커넥션 10개 모두 사용, 대기 최대 191, 앱 CPU 최대 10% |

**발견: 홈(`GET /api/me/home`)이 호실 수에 비례해 느려진다**(N+1). 회원 한 명, 부하 없이 5번 중앙값:

| 호실 | DB 스캔/요청 | 응답 |
|---|---|---|
| 1 | 20 | 14ms |
| 5 | 79 | 26ms |
| 10 | 138 | 39ms |
| 20 | 267 | 73ms |
| 40 | 525 | 148ms |

- 호실마다 약 13번 조회·3.5ms. `HomeService.home`이 호실마다 `waits.awaiting`·`repairs.stale`을 부른다
- 부하 중에는 이 요청이 커넥션을 오래 쥐어 풀(10)이 막히고, 다른 읽기·쓰기가 커넥션을 기다린다(스레드 덤프: 대기 384, 중첩 커넥션 대기 0). CPU가 아니라 커넥션 보유 시간이 병목
- 호실 수 상한이 없어(06) 여러 호실 임대인에게 그대로 나타난다. 고칠 방향(묶어 읽기)은 respond 주인 판단

## 홈 전후 비교 2026-12-01 (dev `d072ce31` ↔ #682 `cdd09e6e`)

`compare.sh`로 같은 노트북에서 이어서 쟀다. 둘 다 새 DB(PostgreSQL 18.6 + `pg_stat_statements`), JVM `-Xms768m -Xmx768m`, Hikari 기본 10, 같은 시드(회원 30·호실 90)와 같은 k6 설정.

**한 번의 비용**(`home.py`, 부하 없음, 20번 순서대로. 이 값은 부하 p95가 아니다). SQL은 `pg_stat_statements` 호출 수 차이 ÷ 20(작업자 잡음 포함). 후보 수리 건 = 처리 중이거나 보충 요청된 수리 건(오래 멈춘 건 후보)

| 후보 수리 건 | 호실 | dev SQL/요청 | dev 중앙값 | #682 SQL/요청 | #682 중앙값 |
|---|---|---|---|---|---|
| 없음 | 1 / 10 / 40 | 16 / 79 / 289 | 20 / 54 / 138ms | **11 / 11 / 11** | **14 / 12 / 12ms** |
| 절반 호실 | 1 / 10 / 40 | 25 / 124 / 469 | 18 / 63 / 209ms | 26 / 86 / 311 | 22 / 54 / 150ms |
| 모든 호실 | 1 / 10 / 40 | 25 / 169 / 649 | 14 / 78 / 360ms | 26 / 161 / 611 | 14 / 76 / 263ms |

(5·20개 값은 결과 json. 모든 호실 40개의 #682 p95는 429ms)

**부하**(`core.js`, 시드 회원은 수리 건 없는 호실만이라 "없음"에 해당)

| | 설정 | 실제 요청/초 | 못 한 반복 | 실패 | 읽기 p95 | 쓰기 p95 | 연결 사용·대기 최대 |
|---|---|---|---|---|---|---|---|
| dev | 50/5 2분 | 60.0 | 0 | 0% | 78ms | 34ms | 5 · 0 |
| #682 | 50/5 2분 | 60.0 | 0 | 0% | 13ms | 37ms | 5 · 0 |
| dev | 100/10 1분 | 113.6 | 138 | 0% | 1,284ms | 3,794ms | 10 · 161 |
| #682 | 100/10 1분 | 89.5 | 0 | 0.06% | 11ms | 33ms | 3 · 0 |

- #682 100/10의 실패 4건은 k6 컨테이너가 호스트에 연결하지 못한 것(`dial: i/o timeout`, Docker Desktop 네트워크)이고 앱 오류는 없었다. 그 30초 연결 대기 때문에 실제 요청/초가 낮게 나왔다
- **남은 병목**: 후보 수리 건이 있는 호실은 호실마다 약 15개 SQL이 그대로다(오래 멈춘 건 줄을 호실마다 만든다). 처리 중 수리 건이 있는 호실 40개면 홈 한 번이 263ms(p95 429ms)라 NFR-PERF-1(300ms)에 걸린다. 이 데이터로 부하를 건 측정은 아직 없다

**측정 방법(개선 전후 비교에 같은 것을 쓴다)**
- 한 번의 비용: `home.py`(호실 1·5·10·20·40 × 후보 수리 건 없음·절반·모두)
- 지연·실패: k6 요약(`--summary-export`)의 `http_req_duration{kind:read|write}` p95, `http_req_failed`, `http_reqs` rate, `dropped_iterations`
- 연결 대기: Prometheus `max_over_time(hikaricp_connections_active[2m])`·`max_over_time(hikaricp_connections_pending[2m])`, 앱 `process_cpu_usage`
- 요청당 조회 수: 요청 전후 `SELECT sum(seq_scan)+sum(idx_scan) FROM pg_stat_user_tables` 차이 ÷ 요청 수(작업자 잡음이 섞이므로 같은 조건에서 비교만)
- 어디서 기다리는지: 부하 중 `jcmd <pid> Thread.print`에서 `HikariPool.getConnection` 스레드 수, DB `pg_stat_activity`의 `state`·`wait_event`

**재지 않은 것**: 운영 서버(t3.small)·RDS 왕복, 사진, 두 앱 겹침 중 부하, 컨테이너 메모리 한도(NFR-PERF-4)

## action·repair 부하 검증 2026-12-02 (#814)

action·repair 쓰기(pipeline 1단계가 호실 행을 `FOR UPDATE`로 잠금)와 읽기를 **세 가지 검증**으로 나눠 쟀다. 모든 조합을 매번 돌릴 수 없으므로, 검증마다 묻는 것과 통과 기준, 다시 돌릴 때를 정해 둔다.

| 검증 | 묻는 것 | 사람 수 | 기준 | 스크립트 | 언제 다시 돌리나 |
|---|---|---|---|---|---|
| **현실** | 실제 쓰임새(호실당 1~2명)로 동시에 쓰이는 호실이 몇 개까지 버티나 | 호실당 2명(임대인·세입자), 동작 사이 1~5초, 호실 수를 늘려 감 | 06 6장 NFR-PERF-1·2·3: 읽기 p95 ≤ 300ms, 쓰기 p95 ≤ 1s, 실패 < 1%. 통과하는 가장 큰 호실 수가 NFR-PERF-3의 N 후보 | `room-real.js` | 읽기·쓰기 경로, 연결 풀 설정을 바꿀 때와 출시 전. 보통은 지금 한계 근처(400호실) 한 회차만 |
| **동시성** | 같은 순간 두 사람(또는 한 사람의 두 기기)이 누르면 규칙대로 끝나나 | 호실당 2명, 쉬지 않고 동시에 | **결함 0**: 5xx 0, 상태 바꾸기는 하나만 성공(다른 하나 409), 같은 키는 행동 1개, `room_seq` 빈틈·시각 역순·키 중복 0, 성공한 쓰기 수 = 늘어난 행동 수 | `room-race.js` + `room-check.mjs` | action·repair 쓰기 코드를 바꿀 때마다(1분) |
| **한계·결함** | 현실보다 세게 밀면 어디서 무엇이 먼저 막히나 | 한 호실 5→40명, 호실 40개에 나눠 5→40명, 행동 100→2,000개 호실 읽기 | 통과 기준 없음. 처리량이 멈추는 곳, p95가 1s를 넘는 곳, 처음 나오는 실패·`TRY_AGAIN`, 먼저 찬 자원(연결·잠금·CPU)을 남기고 다음 측정과 비교 | `room-rush.js`, `room-read-cost.mjs`, `room-read.js` | pipeline·잠금·연결 풀을 바꿀 때만 |

| 파일 | 하는 일 |
|---|---|
| `room-seed.mjs` | 회원은 DB에 직접 넣고 토큰은 `./gradlew localAccessToken --args=--file=…`로 한 번에 만든다(약관 동의는 API). `PAIRS`(기본 200): 임대인·세입자가 연결된 짝 호실(세입자는 확인된 가짜 번호 0109…, 초대 → 연결, local 문자는 fake). `RUSH_SETS`: 혼자 쓰는 몰림 호실 1 + 나눔 호실 40 묶음. `READ_SIZES`: 행동 수를 채운 읽기 호실. 모든 호실에 처리 중 수리 건 1 → `room-seed.json` |
| `room-real.js` | 현실: `ROOMS`개 짝 호실(`OFFSET`부터), 가상 사용자 하나 = 한 사람. 홈 25%·수리 건 상세 25%·타임라인 15%·진행 기록 25%·하자 등록 10%(쓰기를 실제보다 많게 잡음), 동작 사이 `THINK`초. 기준을 넘으면 k6가 0이 아닌 코드로 끝난다 |
| `room-race.js` | 동시성: 가상 사용자마다 자기 짝 호실(뒤쪽부터)에서 반복마다 새 수리 건을 만들고, 6가지 경우(아래)를 돌아가며 `http.batch`로 동시에 보낸다. 기대와 다르면 `race_bad` |
| `room-check.mjs` | 시드의 모든 호실에서 `room_seq` 빈틈, 시각 역순(다른 요청이면 앞 행동보다 늦어야 하고 한 요청의 행동끼리는 같은 시각, 05 2장 "시각"), 같은 회원·키 중복을 센다. 마지막 줄 "짝 호실 행동 합계"를 시험 전후로 비교한다 |
| `room-rush.js` | 한계: `MODE=hot`(모두 한 호실)·`spread`(호실 40개에 나눔)·`samekey`(같은 키로 두 번 동시에). `SET`으로 묶음을 고른다 |
| `room-read-cost.mjs` · `room-read.js` | 한계(읽기): 부하 없이 20번 순서대로 잰 한 번의 비용(SQL 수 포함), 동시 읽기 |

```sh
W=$(mktemp -d)
docker run -d --name hs-load-pg -e POSTGRES_USER=homestamp -e POSTGRES_PASSWORD=homestamp -e POSTGRES_DB=homestamp \
  -p 127.0.0.1:55434:5432 postgres:18.6 -c shared_preload_libraries=pg_stat_statements
(cd back && ./gradlew bootJar -x test)
java -Xms768m -Xmx768m -jar back/build/libs/back-0.0.1-SNAPSHOT.jar --spring.profiles.active=local,monitoring --spring.docker.compose.enabled=false \
  --spring.datasource.url=jdbc:postgresql://127.0.0.1:55434/homestamp --spring.datasource.username=homestamp --spring.datasource.password=homestamp \
  --server.port=18300 &
docker compose -f infra/monitoring/local/compose.yaml up -d      # 원격 쓰기 받기·postgres-exporter 포함
PAIRS=1200 node infra/load/room-seed.mjs 18300 "$W"               # 짝 호실 1,200개 약 4분
K6="docker run --rm -v $PWD/infra/load:/s:ro -v $W:/w -e K6_PROMETHEUS_RW_SERVER_URL=http://host.docker.internal:9090/api/v1/write \
  -e K6_PROMETHEUS_RW_TREND_STATS=p(95),p(99),avg grafana/k6@sha256:3d8e5c7f1d53ec59408c2ffbd9943602a0985ffcbd4a2430ec00f3ffca89796e run -o experimental-prometheus-rw"
node infra/load/room-check.mjs "$W"                             # 전: 짝 호실 행동 합계
$K6 -e VUS=20 /s/room-race.js                                   # 동시성(뒤쪽 짝 호실 20개)
node infra/load/room-check.mjs "$W"                             # 후: 문제 0, 합계 증가 = k6 created
$K6 -e ROOMS=400 -e OFFSET=0 /s/room-real.js                    # 현실. 회차마다 OFFSET을 바꿔 새 호실을 쓴다
# 한계: RUSH_SETS=9 READ_SIZES=100,500,1000,2000 으로 시드를 더 만든 뒤
$K6 -e MODE=hot -e VUS=20 -e SET=0 /s/room-rush.js
node infra/load/room-read-cost.mjs 18300 "$W"
$K6 -e SIZE=2000 -e VUS=10 /s/room-read.js
```

- Windows Git Bash에서는 `docker run` 앞에 `MSYS_NO_PATHCONV=1`을 붙이고 볼륨 경로는 `$(cygpath -w ...)`로 넘긴다
- Grafana "HomeStamp 로컬 앱"의 **k6 부하 시험**·**호실 잠금·DB** 줄에서 회차별(`mode`·`vus`·`rooms` 이름표) 지연, `TRY_AGAIN`, 호실 잠금 대기, DB 잠금 대기 연결을 본다

**조건**: 이 브랜치(dev `9d05019b` + 호실 잠금 대기 지표), Windows 11 데스크톱 한 대(논리 코어 24)에 앱(JDK 25, `-Xmx768m`, Hikari 기본 10, Tomcat 기본)·PostgreSQL 18.6(Docker)·k6 v2.4.0(Docker)를 함께 띄움. **회차마다 새 호실**을 쓴다(아래 "쌓인 기록"). 지표는 k6 요약 + Prometheus(`hikaricp_connections_*`, `process_cpu_usage`, `homestamp_action_room_lock_wait_seconds`, `pg_stat_activity_count{wait_event_type="Lock"}`). 현실 검증 중에는 시드가 만든 초대 문자 아웃박스(local fake, 1만여 줄)를 작업자가 처리하고 있었다(같은 조건 안에서만 비교)

### 1. 현실 검증 (`room-real.js`, 회차 2분, 동작 사이 1~5초)

| 동시에 쓰이는 호실(사람) | 요청/초 | 읽기 p95 | 쓰기 p95 | 전체 p99 | 실패 | 연결 사용·대기 최대 | 앱 CPU 최대 | 06 기준 |
|---|---|---|---|---|---|---|---|---|
| 50 (100) | 32 | 66ms | 38ms | 75ms | 0% | 5 · 0 | 1% | 통과 |
| 100 (200) | 63 | 84ms | 34ms | 94ms | 0% | 6 · 0 | 2% | 통과 |
| 200 (400) | 126 | 81ms | 49ms | 96ms | 0% | 8 · 0 | 3% | 통과 |
| 300 (600) | 188 | 96ms | 122ms | 169ms | 0% | 10 · 1 | 5% | 통과 |
| **400 (800)** | 247 | 203ms | 481ms | 624ms | 0% | 10 · 54 | 5% | **통과(한계 근처)** |
| 500 (1,000) | 288 | 465ms | 1,268ms | 1,434ms | 0% | 10 · 177 | 5% | 넘음 |

- **로컬 N ≈ 400호실**(800명이 1~5초마다 한 번, 약 250 요청/초)이다. 먼저 막히는 곳은 **연결 풀(10개)**이고 CPU는 5%다. 400에서 이미 연결 대기가 생기고, 500에서는 대기가 177까지 늘며 기준을 넘는다
- 운영은 요청 하나가 연결을 더 오래 쥔다(RDS 왕복, t3.small). 그래서 이 N은 운영 서버에서 다시 잰다(NFR-PERF-3 "3주차 1차 측정"). 로컬 값은 시나리오가 맞는지와 무엇이 먼저 막히는지를 보는 용도다
- **쌓인 기록**: 첫 시도는 회차마다 같은 호실(앞쪽 짝 호실)을 이어 썼고, 300호실에서 이미 넘었다(읽기 p95 577ms·쓰기 1,516ms, 연결 대기 129). 진행 기록·수리 건이 쌓여 아래 두 읽기가 무거워졌기 때문이다
  - **수리 건 상세**(`GET /api/repair-cases/{id}`, repair): 부하 없이 진행 기록 8개에서 SQL 약 70개/요청이고, 진행 기록마다 2개가 더 붙는다(`progress_note_response`와 `record.action WHERE progress_note_id`를 기록마다 따로 읽음, N+1). 부하 없이 중앙값이 진행 기록 12개 61ms → 103개 170ms다. 한 건에 진행 기록이 수십 개 쌓이면 부하 아래에서 NFR-PERF-1(300ms)을 위협한다. 따로 이슈로 고친다
  - **홈**: 처리 중 수리 건이 235개인 호실(동시성 시험이 만든 것)에서 부하 없이 298ms. 위 "홈 전후 비교"의 남은 병목(후보 수리 건마다 SQL)과 같은 것이다

### 2. 동시성 검증 (`room-race.js` VUS 20 = 짝 호실 20개, 1분)

| 경우 | 동시에 보내는 것 | 기대 |
|---|---|---|
| `start` | 임대인 시작 + 세입자 시작 | 하나만 200, 다른 하나 409(행동 1개) |
| `request-close` | 임대인 종료 요청 + 세입자 종료 요청 | 하나만 200, 다른 하나 409 |
| `answer-close` | (임대인 종료 요청 뒤) 세입자 종료 확인 + 세입자 아직 안 됐어요(두 기기) | 하나만 200, 다른 하나 409 |
| `notes` | 임대인 진행 기록 + 세입자 진행 기록 | 둘 다 201 |
| `note-close` | 세입자 진행 기록 + 임대인 종료 요청 | 둘 다 성공(진행 기록은 상태와 상관없이 된다, 06 4장 progress-notes) |
| `samekey` | 세입자 진행 기록 두 번(같은 `Idempotency-Key`) | 둘 다 201, 하나는 재생, 행동 1개 |

- 겨룸 **4,588번 모두 기대대로**(`race_bad` 0, 5xx 0, 실패 0%)
- 성공해 새로 남긴 쓰기 **15,278건 = 짝 호실 행동 증가 15,278개**(19,478 − 시드 4,200). 지는 쪽은 행동을 남기지 않았다
- `room-check.mjs`: 짝 호실 600개에서 `room_seq` 빈틈 0, 시각 역순 0, 같은 키 중복 0
- 차례로 불러 본 응답: 늦은 상태 바꾸기는 409("이미 상태가 바뀌었어요"), 종료 확인 뒤에도 진행 기록은 201(06 4장 progress-notes "처리 완료 뒤에도 된다")
- 한 호실에 같은 키 두 번 동시(`room-rush.js samekey`, VUS 10, 1분): 1,459쌍 모두 201, 재생 1,459건, 행동은 쌍마다 정확히 하나

### 3. 한계·결함 검증

**쓰기: 한 호실 몰림 vs 나눠 쓰기**(`room-rush.js`, 혼자 쓰는 호실, 회차 1분)

| VUS | 나눔 요청/초 | 나눔 p95 | 몰림 요청/초 | 몰림 p95 | 몰림 p99 | 호실 잠금 대기 p95 | DB 잠금 대기 연결 최대 | 연결 사용·대기 최대(몰림) |
|---|---|---|---|---|---|---|---|---|
| 5 | 176 | 37ms | 49 | 133ms | 149ms | 109ms | 4 | 5 · 0 |
| 10 | 318 | 41ms | 50 | 251ms | 298ms | 221ms | 9 | 10 · 0 |
| 20 | 340 | 85ms | 50 | 586ms | 697ms | 223ms | 9 | 10 · 11 |
| 40 | 361 | 178ms | 50 | **1,257ms** | 1,537ms | 200ms | 9 | 10 · 30 |

- 실패 0%, `TRY_AGAIN` 0건(모든 회차). 앱 CPU 최대 8%(나눔)·1%(몰림)
- **나눠 쓰기는 VUS 20에서 연결 풀이 차고**(대기 10) 초당 약 340~360에서 멈춘다. 현실 검증의 한계(연결 풀)와 같은 자원이다
- **한 호실은 초당 약 50건에서 막힌다**: 쓰기 하나가 호실 잠금을 약 20ms 쥐고, 같은 호실 쓰기는 한 줄로 선다. VUS가 늘면 처리량은 그대로이고 지연만 VUS에 비례해 는다
- **정상 사용에서는 생기지 않는 부하다**: 한 호실에 쓰는 사람은 임대인·세입자 둘뿐이라 화면으로는 동시 쓰기가 2개(두 번 누름·다시 보내기를 더해도 몇 개, 같은 키라 행동은 하나)를 넘지 않는다. 이 범위(VUS 5)는 p95 133ms다. VUS 10 이상은 잠금 비용과 기록 정확성을 보려고 일부러 만든 부하다
- 잠금을 기다리는 연결은 9개에서 멈추고(풀 10개 − 잠금을 쥔 1개), 나머지는 **풀에서** 연결을 기다린다. 그래서 잠금 대기 p95는 200ms 근처에 머물고 `lock_timeout`(3초)에 닿지 않아 `TRY_AGAIN`이 나오지 않는다
- **한 계정이 요청을 쏟아낼 때만: 한 호실 몰림이 다른 호실 쓰기를 막는다.** 몰림 VUS 40을 걸어 둔 채 다른 묶음에 나눔 VUS 5를 함께 돌리면, 나눔 쪽이 176 → **8.3 요청/초**, p95 37ms → **951ms**(p99 1,262ms)가 됐다. 잠금을 기다리는 요청이 연결 10개를 다 쥐고 있어, 잠금과 상관없는 호실 요청도 연결부터 못 받는다. 정상 사용(호실당 2명)으로는 만들 수 없고, 로그인한 한 계정이 스크립트로 같은 호실에 동시 요청을 10개 가까이 이어 보낼 때 생긴다(쓰기 API에는 요청 수 제한이 없고, 제한은 인증·문자·사진 업로드에만 있다). 호실 잠금만의 문제가 아니라 쓰기 요청을 쏟아내는 악용 전반의 문제라 지금은 고치지 않고 기록만 남긴다
- 같은 호실에 행동이 쌓이면 쓰기 하나도 조금씩 느려진다(진행 기록 한 번, 부하 없이 중앙값: 행동 100개 34ms → 2,000개 47ms, 약 10,000개 67~75ms). 원인은 아직 보지 않았다

**읽기: 행동 수에 따른 타임라인·내려받기**

한 번의 비용(`room-read-cost.mjs`, 부하 없음, 20번. 부하 p95가 아니다)

| 행동 | 타임라인 중앙값·p95 | 내려받기 중앙값·p95 | 응답 크기 | SQL/요청(타임라인·내려받기) |
|---|---|---|---|---|
| 100 | 15 · 16ms | 15 · 24ms | 23KB | 7 · 9 |
| 500 | 15 · 19ms | 15 · 22ms | 116KB | 7 · 9 |
| 1,000 | 15 · 20ms | 15 · 18ms | 231KB | 7 · 9.2 |
| 2,000 | 31 · 35ms | 31 · 33ms | 463KB | 7 · 9 |

- SQL 수는 행동 수와 상관없이 그대로다(N+1 없음). 응답이 행동 하나에 약 0.23KB씩 커지고, 시간은 응답 크기를 따라 는다

동시 읽기(`room-read.js`, 타임라인·내려받기 번갈아, 1분)

| 행동 | VUS | 요청/초 | p50 | p95 | p99 | 연결 사용 최대 |
|---|---|---|---|---|---|---|
| 100 | 10 | 881 | 11ms | 15ms | 17ms | 7 |
| 100 | 40 | 904 | 35ms | 42ms | 56ms | 10(대기 23) |
| 2,000 | 10 | 91 | 103ms | 173ms | 216ms | 2 |
| 2,000 | 40 | 93 | 366ms | 1,088ms | 1,530ms | 6 |

- 행동 2,000개에서 k6 처리량이 초당 약 90(약 42MB/s)에서 멈췄는데 연결은 거의 비어 있었다. 같은 PC에서 **Node로 직접**(Docker 밖) 20초 읽으면 VUS 10은 211 요청/초·p95 59ms, VUS 40은 223 요청/초·p95 200ms였다. 큰 응답에서는 **k6 컨테이너 → 호스트 네트워크(Docker Desktop)가 먼저 막히므로** 위 2,000개 줄의 k6 값은 앱 한계가 아니다. 앱 한계는 초당 220 이상이다
- 타임라인·내려받기는 06 NFR-PERF-1의 대상(홈·호실·수리 건 상세)이 아니어서 기준 판정은 하지 않았다

**재지 않은 것**: 운영 서버(t3.small)·RDS 왕복, 사진 5장 등록(local은 가짜 사진), 정정 요청(correction) 겨룸, 몰림 중 읽기 지연, 행동 10,000개 이상 읽기
