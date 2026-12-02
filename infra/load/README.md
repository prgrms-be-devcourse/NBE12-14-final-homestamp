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

## 한 호실 몰림·등록 뒤 읽기 2026-12-02 (#814)

action·repair 쪽 두 가지를 쟀다. ① 여러 사람이 **한 호실**에 동시에 쓰면(pipeline 1단계가 호실 행을 `FOR UPDATE`로 잠금) 얼마나 줄 서고 기록이 맞는가 ② 행동이 쌓인 호실의 타임라인·내려받기가 얼마나 무거워지는가. 문자를 보내지 않으므로 가짜 솔라피가 필요 없다.

| 파일 | 하는 일 |
|---|---|
| `room-seed.mjs` | 회원 2명(DB에 직접 넣고 `./gradlew localAccessToken`으로 토큰, 약관 동의는 API), 혼자 쓰는 호실 묶음 `RUSH_SETS`개(몰림 호실 1 + 나눔 호실 40, 호실마다 처리 중 수리 건 1), 행동 `READ_SIZES`개짜리 읽기 호실 → `room-seed.json` |
| `room-rush.js` | `MODE=hot`(모두 한 호실) · `spread`(호실 40개에 나눔) · `samekey`(같은 `Idempotency-Key`로 두 번 동시에). 하자 등록과 진행 기록을 번갈아 쓴다. `SET`으로 묶음을 고른다 |
| `room-check.mjs` | 몰림 뒤 호실마다 `room_seq` 빈틈, 행동 시각 역순(#804), 같은 회원·키 중복 행동을 센다 |
| `room-read-cost.mjs` | 부하 없이 20번 순서대로: 중앙값·p95, 응답 크기, 요청당 SQL 수(`pg_stat_statements`) |
| `room-read.js` | 한 읽기 호실(`SIZE`)의 타임라인·내려받기를 `VUS`명이 번갈아 읽는다 |

```sh
W=$(mktemp -d)
docker run -d --name hs-load-pg -e POSTGRES_USER=homestamp -e POSTGRES_PASSWORD=homestamp -e POSTGRES_DB=homestamp \
  -p 127.0.0.1:55434:5432 postgres:18.6 -c shared_preload_libraries=pg_stat_statements
(cd back && ./gradlew bootJar -x test)
java -Xms768m -Xmx768m -jar back/build/libs/back-0.0.1-SNAPSHOT.jar --spring.profiles.active=local,monitoring --spring.docker.compose.enabled=false \
  --spring.datasource.url=jdbc:postgresql://127.0.0.1:55434/homestamp --spring.datasource.username=homestamp --spring.datasource.password=homestamp \
  --server.port=18300 &
docker compose -f infra/monitoring/local/compose.yaml up -d      # 원격 쓰기 받기·postgres-exporter 포함
RUSH_SETS=9 node infra/load/room-seed.mjs 18300 "$W"              # 약 3분(읽기 호실 행동 3,600개를 하나씩 쌓음)
node infra/load/room-read-cost.mjs 18300 "$W"
K6="docker run --rm -v $PWD/infra/load:/s:ro -v $W:/w -e K6_PROMETHEUS_RW_SERVER_URL=http://host.docker.internal:9090/api/v1/write \
  -e K6_PROMETHEUS_RW_TREND_STATS=p(95),p(99),avg grafana/k6@sha256:3d8e5c7f1d53ec59408c2ffbd9943602a0985ffcbd4a2430ec00f3ffca89796e run -o experimental-prometheus-rw"
$K6 -e MODE=hot -e VUS=20 -e SET=0 /s/room-rush.js           # 회차마다 SET을 바꾼다(아래 "조건")
$K6 -e SIZE=2000 -e VUS=10 /s/room-read.js
node infra/load/room-check.mjs "$W"
```

- Windows Git Bash에서는 `docker run` 앞에 `MSYS_NO_PATHCONV=1`을 붙이고 볼륨 경로는 `$(cygpath -w ...)`로 넘긴다
- Grafana "HomeStamp 로컬 앱"의 **k6 부하 시험**·**호실 잠금·DB** 줄에서 회차별(`mode`·`vus` 이름표) 지연, `TRY_AGAIN`, 호실 잠금 대기, DB 잠금 대기 연결을 본다

**조건**: 이 브랜치(dev `9d05019b` + 호실 잠금 대기 지표), Windows 11 데스크톱 한 대(논리 코어 24)에 앱(JDK 25, `-Xmx768m`, Hikari 기본 10, Tomcat 기본)·PostgreSQL 18.6(Docker)·k6 v2.4.0(Docker)를 함께 띄움. 각 회차 1분, **회차마다 새 호실 묶음**(같은 호실에 이어 쓰면 쌓인 기록 때문에 요청 하나가 느려져 동시성 효과와 섞였다. 첫 시도에서 나눔 VUS 5가 94 → 새 호실 176 요청/초). 지표는 k6 요약 + Prometheus(`hikaricp_connections_*`, `homestamp_action_room_lock_wait_seconds`, `pg_stat_activity_count{wait_event_type="Lock"}`)

### 쓰기: 한 호실 몰림 vs 나눠 쓰기

| VUS | 나눔 요청/초 | 나눔 p95 | 몰림 요청/초 | 몰림 p95 | 몰림 p99 | 호실 잠금 대기 p95 | DB 잠금 대기 연결 최대 | 연결 사용·대기 최대(몰림) |
|---|---|---|---|---|---|---|---|---|
| 5 | 176 | 37ms | 49 | 133ms | 149ms | 109ms | 4 | 5 · 0 |
| 10 | 318 | 41ms | 50 | 251ms | 298ms | 221ms | 9 | 10 · 0 |
| 20 | 340 | 85ms | 50 | 586ms | 697ms | 223ms | 9 | 10 · 11 |
| 40 | 361 | 178ms | 50 | **1,257ms** | 1,537ms | 200ms | 9 | 10 · 30 |

- 실패 0%, `TRY_AGAIN` 0건(모든 회차). 앱 CPU 최대 8%(나눔)·1%(몰림)
- **한 호실은 초당 약 50건에서 막힌다**: 쓰기 하나가 호실 잠금을 약 20ms 쥐고, 같은 호실 쓰기는 한 줄로 선다. 그래서 VUS가 늘면 처리량은 그대로이고 지연만 VUS에 비례해 는다. 한 호실에 40명이 동시에 쓰면 p95가 NFR-PERF-2(1s, 06 NFR 표)를 넘는다
- 잠금을 기다리는 연결은 9개에서 멈추고(풀 10개 − 잠금을 쥔 1개), 나머지는 **풀에서** 연결을 기다린다. 그래서 잠금 대기 p95는 200ms 근처에 머물고 `lock_timeout`(3초)에 닿지 않아 `TRY_AGAIN`이 나오지 않는다
- **발견: 한 호실 몰림이 다른 호실 쓰기를 막는다.** 몰림 VUS 40을 걸어 둔 채 다른 묶음에 나눔 VUS 5를 함께 돌리면, 나눔 쪽이 176 → **8.3 요청/초**, p95 37ms → **951ms**(p99 1,262ms)가 됐다. 잠금을 기다리는 요청이 연결 10개를 다 쥐고 있어, 잠금과 상관없는 호실 요청도 연결부터 못 받는다. 고칠 방향(호실별 동시 대기 수 제한, 연결을 잡기 전에 줄 세우기, 잠금 대기 상한 줄이기 등)은 action 주인 판단으로 따로 이슈를 연다
- 같은 호실에 행동이 쌓이면 요청 하나가 조금씩 느려진다(진행 기록 한 번, 부하 없이 중앙값: 행동 100개 34ms → 2,000개 47ms, 약 10,000개 67~75ms). 원인은 아직 보지 않았다

### 같은 키 두 번 동시에, 기록 검사

- `samekey` VUS 10, 1분: 1,459쌍(2,918 요청) 모두 201, 재생 응답(`Idempotent-Replayed`) 1,459건, 몰림 호실 행동은 시드 3 + **1,459개**로 쌍마다 정확히 하나
- `room-check.mjs`: 위 회차를 모두 돈 호실 492개(행동 최대 3,034개)에서 `room_seq` 빈틈 0, 행동 시각 역순 0, 같은 키 중복 0

### 읽기: 행동 수에 따른 타임라인·내려받기

**한 번의 비용**(`room-read-cost.mjs`, 부하 없음, 20번. 부하 p95가 아니다)

| 행동 | 타임라인 중앙값·p95 | 내려받기 중앙값·p95 | 응답 크기 | SQL/요청(타임라인·내려받기) |
|---|---|---|---|---|
| 100 | 15 · 16ms | 15 · 24ms | 23KB | 7 · 9 |
| 500 | 15 · 19ms | 15 · 22ms | 116KB | 7 · 9 |
| 1,000 | 15 · 20ms | 15 · 18ms | 231KB | 7 · 9.2 |
| 2,000 | 31 · 35ms | 31 · 33ms | 463KB | 7 · 9 |

- SQL 수는 행동 수와 상관없이 그대로다(N+1 없음). 응답이 행동 하나에 약 0.23KB씩 커지고, 시간은 응답 크기를 따라 는다

**동시 읽기**(`room-read.js`, 타임라인·내려받기 번갈아, 1분)

| 행동 | VUS | 요청/초 | p50 | p95 | p99 | 연결 사용 최대 |
|---|---|---|---|---|---|---|
| 100 | 10 | 881 | 11ms | 15ms | 17ms | 7 |
| 100 | 40 | 904 | 35ms | 42ms | 56ms | 10(대기 23) |
| 2,000 | 10 | 91 | 103ms | 173ms | 216ms | 2 |
| 2,000 | 40 | 93 | 366ms | 1,088ms | 1,530ms | 6 |

- 행동 2,000개에서 k6 처리량이 초당 약 90(약 42MB/s)에서 멈췄는데 연결은 거의 비어 있었다. 같은 PC에서 **Node로 직접**(Docker 밖) 20초 읽으면 VUS 10은 211 요청/초·p95 59ms, VUS 40은 223 요청/초·p95 200ms였다. 큰 응답에서는 **k6 컨테이너 → 호스트 네트워크(Docker Desktop)가 먼저 막히므로** 위 2,000개 줄의 k6 값은 앱 한계가 아니다. 앱 한계는 초당 220 이상이다
- 타임라인·내려받기는 06 NFR-PERF-1의 대상(홈·호실·수리 건 상세)이 아니어서 기준선 판정은 하지 않았다

**재지 않은 것**: 운영 서버(t3.small)·RDS 왕복, 상대가 있는 호실(초대 문자·연결), 사진 5장 등록(local은 가짜 사진), 몰림 중 읽기 지연, 행동 10,000개 이상 읽기
