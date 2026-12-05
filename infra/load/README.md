# 로컬 부하 시험 (k6, 가짜 솔라피)

내 PC에서 띄운 앱(`local,monitoring` 프로필)에 k6로 읽기·쓰기를 걸고, 로컬 모니터링(`infra/monitoring/local`)으로 커넥션 풀·CPU·힙을 본다. **운영 서버 수치가 아니다**(06 NFR-PERF-1~4의 판정은 운영 서버 측정). 실제 사용자·운영 DB·실제 솔라피에는 요청하지 않는다.

## 지키는 것

- **로컬 주소만**: 아래 "기존 AWS 부하 시험"의 `aws.js`·`aws_seed.py`만 예외다(그 절의 조건). 나머지 스크립트는 AWS에서 검증하지 않았으므로 로컬 주소가 아니면 시작하지 않는다. `core.js`는 `BASE`가 `127.0.0.1`·`localhost`·`host.docker.internal`이 아니면 시작하지 않는다. `seed.py`는 `127.0.0.1`에만 요청한다. 로컬 스크립트에서는 가짜 솔라피를 `127.0.0.1`에서만 받는다(기존 AWS 시험만 `172.17.0.1`, 아래 절)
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

## 로그인·재발급과 인증 한도 동시 검증 (#833)

로그인(`POST /api/auth/login`)·재발급(`POST /api/auth/refresh`)을 단계적으로 높여 처리 한계와 병목을 찾고, 인증 횟수 한도가 실제 HTTP 동시 요청에서도 넘지 않는지 DB·가짜 솔라피 기록과 맞춘다. **사진·S3는 이 시험 범위 밖이다**(로그인·인증은 사진을 쓰지 않는다).

| 파일 | 하는 일 |
|---|---|
| `auth-seed.mjs` | 가짜 솔라피로 기준 회원 한 명만 가입하고, 앱이 만든 그 비밀번호 해시(BCrypt)를 시험 DB에서 회원 `ACCOUNTS`명(기본 2,000)과 같은 계정 몰림용 1명에게 복사 → `auth-seed.json` |
| `auth-load.js` | k6. `MODE`=`cost`(한 번의 비용)·`ramp`(동시 사용자 단계)·`rate`(초당 요청 단계)·`spike`(순간 몰림)·`soak`(지속)·`steady`(`ACCOUNT=many`·`hot` 비교)·`mix`(로그인 20%·재발급 60%·`GET /api/me` 20%)·`burst`(같은 쿠키 동시 재발급) |
| `auth-limits.mjs` | 인증 한도 동시 검증. `default`: 다시 받기 간격·틀린 인증번호 횟수·비밀번호 확인 하루 한도·같은 쿠키 동시 재발급·전체 문자 한도. `nointerval`: 한 번호 하루 인증 문자 수 |

로그인 제한은 nginx IP별 `limit_req`뿐이다(앱 안에는 없음, 04 3-2, `LoginService`). 한 IP에서 보내는 부하는 nginx를 통과하지 못하므로 **처리 한계는 앱에 직접** 잰다. 여러 사람이 각자 IP에서 동시에 로그인하는 경우가 앱에 그대로 닿는 부하다.

### 결과 나누기

| 분류 | 뜻 | 예 |
|---|---|---|
| `ok` | 기대한 성공 | 맞는 비밀번호 200, 재발급 200 |
| `expected_reject` | 시나리오가 일부러 만든 거절, 규칙대로의 한도 거절 | 틀린 비밀번호 401 `LOGIN_FAILED`, 만료된 액세스 토큰 401 `LOGIN_REQUIRED`, 한도 넘은 429 `DAILY_LIMIT`·`RATE_LIMITED` |
| `violation` | **인증 규칙·한도 위반**: 받아 주면 안 되는 것을 받아 줌 | 틀린 비밀번호가 200, 같은 쿠키 동시 재발급이 서로 다른 토큰, 한도보다 많은 성공·문자·DB 횟수 |
| `unexpected` | **예상하지 못한 서버 오류** | 5xx, `TRY_AGAIN`(503), 시간 초과(`TIMEOUT`, k6 `TIMEOUT` 기본 10s), 연결 실패(`NETWORK`), 기대와 다른 4xx. 로컬은 nginx가 없어 429도 여기 든다 |

k6는 `auth_outcome` 카운터(`outcome`·`code`·`name`·`step` 이름표)로 센다. 처리 한계를 넘었을 때 나온 `unexpected`도 결과로 적는다.

### 실행 전 확인(실제 문자·운영 데이터에 닿지 않는지)

- [ ] 시험 DB는 새 컨테이너 `hs-load-pg`이고 `docker port hs-load-pg 5432`가 `127.0.0.1:55434`만 보인다(스크립트도 아니면 멈춘다)
- [ ] 앱 인자에 `prod` 프로필이 없고, 문자는 `--app.sms.mode=solapi --app.sms.solapi.base-url=http://127.0.0.1:18998`(가짜 솔라피) 또는 local 기본 `fake`다. 키는 아무 글자(`load-test-key`)
- [ ] 셸에 운영 값이 없다: `env | grep -i -E 'solapi|spring_profiles|spring_datasource|aws_'`가 비어 있다
- [ ] 가짜 솔라피가 `127.0.0.1:18998`에서 받고 `fake.jsonl`이 생긴다(시드가 인증번호를 여기서 못 읽으면 멈춘다)
- [ ] k6 `BASE`·Node 스크립트 주소는 로컬만(스크립트가 막는다). Prometheus·Grafana는 `127.0.0.1`에만 열림
- [ ] 다른 무거운 작업(전체 빌드 등)이 돌고 있지 않다: 같은 PC 자원을 나눠 쓰면 수치가 흔들린다

### 띄우기

위 "띄우기"·#814와 같은 DB·모니터링을 쓴다. Windows Git Bash는 `docker run` 앞에 `MSYS_NO_PATHCONV=1`, 볼륨 경로는 `$(cygpath -w ...)`.

- PC에 Python이 없으면 가짜 솔라피를 컨테이너로 띄운다(파일은 그대로, 컨테이너 안에서만 0.0.0.0으로 받고 밖에는 127.0.0.1만 엶):
  `docker run -d --name hs-load-fake-solapi -p 127.0.0.1:18998:18998 -v <infra/load>:/s:ro -v <작업 폴더>:/w python:3.13-slim python -I -c "import sys; sys.argv=['fake_solapi.py','18998','/w/fake.jsonl']; src=open('/s/fake_solapi.py').read().replace('(\"127.0.0.1\", int(sys.argv[1]))','(\"0.0.0.0\", int(sys.argv[1]))'); exec(compile(src,'fake_solapi.py','exec'))"`
- `eclipse-temurin:25-jre-noble`에는 `jcmd`가 없어 ③ 컨테이너의 스레드 덤프는 지표(`hikaricp_*`·`process_cpu_usage`)로 대신했다

```sh
W=$(mktemp -d)
docker run -d --name hs-load-pg -e POSTGRES_USER=homestamp -e POSTGRES_PASSWORD=homestamp -e POSTGRES_DB=homestamp \
  -p 127.0.0.1:55434:5432 postgres:18.6 -c shared_preload_libraries=pg_stat_statements
docker exec hs-load-pg psql -U homestamp -d homestamp -c 'CREATE EXTENSION IF NOT EXISTS pg_stat_statements'
python3 -I infra/load/fake_solapi.py 18998 "$W/fake.jsonl" &
(cd back && ./gradlew bootJar -x test)
DB="--spring.datasource.username=homestamp --spring.datasource.password=homestamp --spring.docker.compose.enabled=false"
FAKE_SMS="--app.sms.mode=solapi --app.sms.solapi.base-url=http://127.0.0.1:18998 --app.sms.solapi.api-key=load-test-key \
  --app.sms.solapi.api-secret=load-test-secret --app.sms.solapi.sender=0200000000 --app.sms.solapi.recipients=all"

# ① 앱(호스트, CPU 제한 없음): 시드·한도 검증·부하 "host" 조건
java -Xms768m -Xmx768m -jar back/build/libs/back-0.0.1-SNAPSHOT.jar --spring.profiles.active=local,monitoring $DB \
  --spring.datasource.url=jdbc:postgresql://127.0.0.1:55434/homestamp $FAKE_SMS --server.port=18300 &
docker compose -f infra/monitoring/local/compose.yaml up -d
node infra/load/auth-seed.mjs 18300 "$W"                       # 기준 회원 가입(인증 문자 1통) + 2,001명 복사
node infra/load/auth-limits.mjs 18300 "$W" default             # 한도 검증(그날 전체 문자 한도를 다 씀, 맨 끝 total)

K6="docker run --rm -v $PWD/infra/load:/s:ro -v $W:/w -e K6_PROMETHEUS_RW_SERVER_URL=http://host.docker.internal:9090/api/v1/write \
  -e K6_PROMETHEUS_RW_TREND_STATS=p(95),p(99),avg grafana/k6@sha256:3d8e5c7f1d53ec59408c2ffbd9943602a0985ffcbd4a2430ec00f3ffca89796e run -o experimental-prometheus-rw"
$K6 -e MODE=cost --summary-export /w/cost.json /s/auth-load.js
$K6 -e MODE=ramp -e LABEL=host --summary-export /w/ramp-host.json /s/auth-load.js     # 회차마다 summary 파일 이름을 바꾼다

# ② 한 번호 하루 인증 문자 수: 앱을 간격 0으로 다시 띄운다
java -Xms768m -Xmx768m -jar back/build/libs/back-0.0.1-SNAPSHOT.jar --spring.profiles.active=local,monitoring $DB \
  --spring.datasource.url=jdbc:postgresql://127.0.0.1:55434/homestamp $FAKE_SMS --server.port=18300 \
  --verify.resend.interval=0s --sms.daily.total=100000 &
node infra/load/auth-limits.mjs 18300 "$W" nointerval

# ③ 앱(컨테이너, 운영 근사: t3.small 2 vCPU·컨테이너 메모리 800m, 04·06 NFR-PERF-4): 부하 "cpu2" 조건
#    문자는 local 기본 fake(밖으로 나가지 않음). JVM 인자는 back/Dockerfile ENTRYPOINT와 같다
docker run -d --name hs-load-app --cpus=2 --memory=800m -p 127.0.0.1:18300:18300 -p 127.0.0.1:9091:9091 \
  -v "$PWD/back/build/libs:/app:ro" eclipse-temurin:25-jre-noble \
  java -XX:MaxRAMPercentage=60 -Duser.timezone=UTC -XX:+ExitOnOutOfMemoryError -jar /app/back-0.0.1-SNAPSHOT.jar \
  --spring.profiles.active=local,monitoring $DB --spring.datasource.url=jdbc:postgresql://host.docker.internal:55434/homestamp \
  --server.port=18300 --management.server.address=0.0.0.0
$K6 -e MODE=ramp -e LABEL=cpu2 -e STAGES=5,10,20,40,80,160 --summary-export /w/ramp-cpu2.json /s/auth-load.js
```

### 회차 (순서대로, 회차 사이 30초 쉼)

| 회 | 명령(`-e`) | 보는 것 | 대략 시간 |
|---|---|---|---|
| 1 | `MODE=cost` | 맞는 비밀번호·틀린 비밀번호·없는 이메일 한 번의 비용(중앙값), 요청당 SQL 수 | 1분 |
| 2 | `MODE=ramp`(10→25→50→100→200→400 VUs, 단계마다 1분) | 처리량이 멈추는 지점, p95가 꺾이는 지점, 한계에서 나오는 오류 | 7분 |
| 3 | `MODE=rate`(20→40→…→200 요청/초) | 열린 모델에서 한계를 넘었을 때 시간 초과·오류율 | 8분 |
| 4 | `MODE=spike SPIKE=<한계의 2배>` | 몰림 중 오류, 평소로 돌아간 뒤 회복 시간 | 2.5분 |
| 5 | `MODE=steady RATE=<한계의 70%> ACCOUNT=many` ↔ `ACCOUNT=hot` | 같은 계정 몰림(회원 행 `FOR SHARE`)의 차이 | 2 × 1분 |
| 6 | `MODE=mix RATE=<한계의 70%>` | 로그인·재발급·읽기 섞임. 로그인 몰림이 다른 요청을 막는지 | 2분 |
| 7 | `MODE=burst` | 같은 묶음 재발급 동시(묶음 잠금) 지연, 유예 위반 0 | 1분 |
| 8 | `MODE=soak RATE=<한계의 70%>` | 15분 동안 힙·GC·연결 풀, `refresh_token` 행 증가 | 15분 |
| 9 | ③ 컨테이너로 2·4·6 다시(`LABEL=cpu2`) | 운영 근사 CPU에서의 한계 | 15분 |

회차마다 `SELECT pg_stat_statements_reset()`로 SQL 통계를 비우고, 끝나면 아래를 남긴다.

### 지표

- 지연·처리량·오류: k6 요약(`--summary-export`)의 `http_req_duration{name,step}` p50·p95·p99, `http_reqs{name,step}`, `auth_outcome{outcome}`, `dropped_iterations`. 단계 값은 유지 구간만 센다(올리는 10초는 `step=ramp`)
- Grafana "HomeStamp 로컬 앱": **로그인·인증(#833)** 줄(결과 분류, 예상 밖 오류·위반 코드, k6 p95·p99, 앱 히스토그램 p95, **커넥션 받기까지·쥔 시간**), 위쪽 CPU·JVM 힙·GC·Hikari·스레드, #814 줄의 DB 연결 상태·잠금
- Prometheus: `max_over_time(hikaricp_connections_active[1m])`·`hikaricp_connections_pending`, `process_cpu_usage`, `jvm_memory_used_bytes{area="heap"}`, `rate(hikaricp_connections_usage_seconds_sum[1m]) / rate(hikaricp_connections_usage_seconds_count[1m])`
- DB: `SELECT calls, round(mean_exec_time::numeric,2), query FROM pg_stat_statements ORDER BY calls DESC LIMIT 15`, `SELECT count(*) FROM state.refresh_token`, 컨테이너는 `docker stats hs-load-app --no-stream`
- 어디서 기다리는지: 부하 중 `jcmd <pid> Thread.print`(컨테이너는 `docker exec hs-load-app jcmd 1 Thread.print`)에서 `HikariPool.getConnection` 대기 스레드 수와 `BCrypt` 계산 중 스레드 수

### 미리 본 가설(측정으로 확인)

- 비밀번호 확인(BCrypt, 기본 강도 10)이 `MemberLoginService.authenticate`의 읽기 전용 트랜잭션 안에서 돌아 그동안 커넥션을 쥔다. 그러면 CPU보다 커넥션 풀(10)이 먼저 막히고, 로그인이 몰리면 다른 API도 커넥션을 기다린다(#814의 "한 호실 몰림이 다른 호실을 막는다"와 같은 모양)
- 로그인 한 번에 트랜잭션 3개(확인 읽기, 발급, 처리방침 알림 `REQUIRES_NEW`)라 커넥션을 세 번 받는다
- 운영(2 vCPU)에서는 BCrypt CPU가 한계를 정한다. 호스트 결과를 운영 수치로 쓰지 않는다

### 결과 2026-12-02 (개선 전 기준)

이 절의 수치는 **로그인 개선 전 기준선**이다. 개선(BCrypt를 트랜잭션 밖으로, 별도 이슈) 뒤 측정은 이 절을 고치지 않고 아래에 새 절로 더해 비교한다.

**조건**: 이 브랜치(dev `fce7018b` + 시험 스크립트, 서비스 코드는 dev 그대로), Windows 11 데스크톱 한 대(논리 코어 24)에 앱·PostgreSQL 18.6(Docker, 새 DB)·k6 v2.4.0(Docker, 위 digest)·가짜 솔라피를 함께 띄움. 앱은 JDK 25, Hikari 기본 10, Tomcat 기본(스레드 200), BCrypt 기본 강도 10
- **host**: 앱을 호스트에서 `-Xms768m -Xmx768m`, CPU 제한 없음
- **cpu2**: 앱을 컨테이너(`eclipse-temurin:25-jre-noble`, `--cpus=2 --memory=800m`, `back/Dockerfile`과 같은 JVM 인자 → JVM이 CPU 2개·힙 480MB로 인식)에서. 운영 t3.small(2 vCPU)·컨테이너 메모리 800m의 **근사**다(RDS 왕복·EBS·버스트 크레딧은 없음)
- 데이터: 로그인 계정 2,001명(기준 회원 해시 복사), 틀린 비밀번호 10% 섞음(같은 BCrypt 비용, 401이 정상). 처리방침 알림은 모두 이미 알린 상태(알림 행을 만들지 않음)
- 가짜 솔라피는 PC에 Python이 없어 `python:3.13-slim` 컨테이너에서 같은 파일을 실행했다(컨테이너 안에서 0.0.0.0, 밖에는 `127.0.0.1:18998`만 엶)
- 지표는 k6 요약 + Prometheus(회차 시작·끝 구간). 커넥션 "쥔 시간"은 `hikaricp_connections_usage_seconds` 평균, "받기까지"는 `hikaricp_connections_acquire_seconds` 평균

#### 인증 한도 동시 검증(`auth-limits.mjs`, N=30): 위반 0 · 예상 밖 0

| 검증 | 보낸 것 | 응답 | DB·가짜 솔라피 대조 |
|---|---|---|---|
| 다시 받기 간격(60s) | 같은 번호·목적 30 동시 | 201 ×1, 429 `RATE_LIMITED` ×29 | 문자 1통 |
| 틀린 인증번호(5번) | 한 인증번호에 틀린 번호 30 동시 | 400 `CODE_INVALID` ×5, 400 `CODE_EXPIRED` ×25 | `attempt_count` 5, 그 뒤 맞는 번호도 `CODE_EXPIRED` |
| 비밀번호 확인(하루 10번) | 틀린 현재 비밀번호로 변경 30 동시 | 400 `PASSWORD_MISMATCH` ×10, 429 `RATE_LIMITED` ×20 | `pw-check` 10, 옛 비밀번호로 여전히 로그인 |
| 같은 쿠키 재발급(유예 10s) | 같은 리프레시 쿠키 30 동시 | 200 ×30, 모두 같은 다음 토큰 | 토큰 행 2개, 11초 뒤 옛 쿠키 401 `REFRESH_REUSED`, 묶음 살아 있는 토큰 0 |
| 전체 문자 한도(40) | 서로 다른 번호 58 동시(이미 2 사용) | 201 ×38, 429 `DAILY_LIMIT` ×20 | `sms-total` 40, 문자 38통 |
| 한 번호 하루(5번) | 간격 0으로 띄우고 같은 번호 30 동시 | 201 ×5, 429 `DAILY_LIMIT` ×25 | 문자 5통 |

- 첫 회에는 "전체 문자 한도"에서 성공 37건 중 가짜 솔라피 기록이 27통뿐이었다. 앱 로그·DB(인증 행 40)는 정상이었고, 가짜 솔라피에 직접 50건을 동시에 보내도 응답은 50인데 줄은 23뿐이었다: **여러 스레드가 같은 파일에 덧붙이는 쓰기가 Windows의 Docker 공유 폴더에서 사라졌다**. `fake_solapi.py` 기록에 잠금을 넣은 뒤 동시 100건 ×2가 모두 남았고, 위 표는 잠금 뒤 다시 잰 것이다(시험 DB의 오늘 `sms-total` 줄만 지우고 다시)

#### 로그인 한 번의 비용(`MODE=cost`, 부하 없이 20번씩)

| | host p50 · p95 | cpu2 p50 · p95 | SQL |
|---|---|---|---|
| 맞는 비밀번호 | 60 · 69ms | 64 · 78ms | 트랜잭션 3개(읽기 전용 확인, 발급, 처리방침 `REQUIRES_NEW`)에 문장 4개(회원 조회, 회원 행 `FOR SHARE`, 토큰 INSERT, 처리방침 UPDATE 0줄) |
| 틀린 비밀번호 | 52 · 54ms | 55 · 56ms | 회원 조회 1 |
| 없는 이메일 | 52 · 56ms | 54 · 58ms | 회원 조회 1(가짜 해시와 비교해 시간이 같음, ACC-2d 의도대로) |

BCrypt 한 번이 약 52ms이고 로그인 시간의 대부분이다.

#### 동시 사용자 단계(`MODE=ramp`, 단계마다 1분 유지, 값은 유지 구간)

| host VUs | 요청/초 | p50 | p95 | p99 | 예상 밖 | | cpu2 VUs | 요청/초 | p50 | p95 | p99 | 예상 밖 |
|---|---|---|---|---|---|---|---|---|---|---|---|---|
| 10 | 162.5 | 62 | 64 | 67 | 0 | | 5 | 38.5 | 115 | 177 | 186 | 0 |
| 25 | 167.4 | 122 | 289 | 407 | 4 | | 10 | 37.7 | 288 | 303 | 373 | 0 |
| 50 | 167.1 | 237 | 668 | 990 | 0 | | 20 | 38.0 | 492 | 990 | 1,311 | 0 |
| 100 | 169.8 | 447 | 1,413 | 2,065 | 0 | | 40 | 39.0 | 803 | 2,413 | 3,495 | 0 |
| 200 | 167.2 | 877 | 2,936 | 4,520 | 1 | | 80 | 39.4 | 1,592 | 4,905 | 7,240 | 3 |
| 400 | 165.9 | 2,095 | 4,164 | 5,571 | 1 | | 160 | 39.2 | 3,207 | 10,000 | 10,001 | 186 |

| | 연결 사용·대기 최대 | 연결 쥔 시간 | 받기까지 | 앱 CPU 최대 | 힙 최대 | 앱 5xx |
|---|---|---|---|---|---|---|
| host ramp | 10 · 191 | 20.8ms | 178ms | **39%**(24코어 중 약 9.4) | 561MB | 0 |
| cpu2 ramp | 10 · 30 | 80.9ms | 394ms | **100%**(2코어) | 134MB | 2(아래) |

- **로그인 처리 한계: host 초당 약 165~180, cpu2 초당 약 38~39**. 동시 사용자를 늘려도 처리량은 그대로이고 지연만 VUs에 비례해 는다. 단계 사이 `rate`(열린 모델)에서는 host 초당 150까지 p95 62ms, 200을 보내면 실제 182.5에서 멈추고 p95 7,009ms·시간 초과 20·시작 못 한 반복 1,054
- 예상 밖은 모두 k6 시간 초과(10s)였다. 앱 히스토그램에서 10초를 넘은 로그인은 0건이라, host 25 VUs의 4건은 #814에서 본 k6 컨테이너 → 호스트 연결 문제로 추정하고, 200·400 VUs는 Tomcat 스레드(200) 밖에서 기다린 시간이 더해진 것으로 본다(앱이 재지 않는 구간)
- cpu2 160 VUs·몰림에서 커넥션을 30초 동안 받지 못한 요청 2건이 `CannotCreateTransactionException` → 500(`처리하지 못한 예외`)이 됐다(`hikaricp_connections_timeout_total` 2, 대기 192). 클라이언트는 이미 10초에 끊어 k6에는 시간 초과로 보였다

#### 순간 몰림·회복(`MODE=spike`, 평소 5/초 → 10초 만에 한계의 약 2배 → 30초 유지 → 평소)

| | 몰림 | 몰림 30초 요청 | 몰림 p50 · p95 | 예상 밖(전체) | 시작 못 한 반복 | 회복 |
|---|---|---|---|---|---|---|
| host | 330/초 | 6,958 | 8,555 · 10,001ms | 4,143(모두 TIMEOUT) | 3,427 | 몰림이 끝나고 약 30초 뒤 앱 p95 56ms로 돌아옴 |
| cpu2 | 80/초 | 1,855 | 9,999 · 10,001ms | 1,568 | 564 | 회복 구간 p50 57ms, 첫머리 밀린 요청이 p95 9,999ms |

#### 계정 나눔·한 계정 몰림(`MODE=steady`, 115/초 = host 한계의 약 70%, 1분)

| | p50 | p95 | p99 | 예상 밖 | 연결 대기 최대 |
|---|---|---|---|---|---|
| 계정 2,000개 | 60 | 68 | 74 | 0 | 0 |
| 한 계정 | 60 | 63 | 67 | 0 | 0 |

한 계정에 몰려도(회원 행 `FOR SHARE`·처리방침 UPDATE 0줄이 겹침) 차이가 없다.

#### 로그인·재발급·읽기 혼합, 로그인 과부하와 함께(`MODE=mix`, 1분)

| | 로그인 p50 · p95 | 재발급 p50 · p95 | `GET /api/me` p50 · p95 | 예상 밖 | 연결 사용·대기 |
|---|---|---|---|---|---|
| host mix 115/초만 | 54 · 63 | 7 · 9 | 3 · 4 | 0 | 2 · 0 |
| host mix 115/초 + 로그인 200/초 동시 | 9,998 · 10,000 | **7,161** · 10,001 | **9,366** · 10,001 | 3,126 | 10 · 191 |
| cpu2 mix 27/초만 | 57 · 67 | 11 · 13 | 5 · 6 | 0 | 1 · 0 |
| cpu2 mix 27/초 + 로그인 60/초 동시 | 9,999 · 10,000 | **9,299** · 10,001 | **9,999** · 10,001 | 1,118 | (수집 실패) |

같은 쿠키로 5건씩 동시 재발급(`MODE=burst`, 초당 10묶음, host)은 p50 13ms·p95 19ms, 모두 같은 다음 토큰(위반 0). 묶음 잠금으로 한 줄로 서서 단건(7ms)보다 조금 길다.

#### 지속(`MODE=soak`, host 115/초, 15분)

- 요청 103,450건, p50 60 · p95 96 · p99 1,775 · 최대 8,501ms, 예상 밖 3(TIMEOUT), 앱 5xx 0
- p99는 한 구간 때문이다: 06:19:30~06:20:20에 **앱 CPU는 26% 그대로인데 PC 전체 CPU가 38% → 86%**로 올랐다(같은 PC의 다른 작업). BCrypt가 느려진 만큼 커넥션을 오래 쥐어 대기가 50까지 올랐다. 그 구간 밖은 대기 0
- 힙은 GC 뒤 바닥 114MB·최대 588MB로 늘어나는 모양이 없었다. `refresh_token`은 15분에 93,106줄·35MB 늘었다(로그인마다 묶음 한 줄, 만료 14일 전에는 지우지 않음)

### 병목과 발견

1. **비밀번호 확인(BCrypt)이 커넥션을 쥔 채 돈다 → 로그인 한계가 커넥션 풀로 정해진다(host)**. `MemberLoginService.authenticate`가 `@Transactional(readOnly = true)` 안에서 `passwordEncoder.matches`를 부른다. 로그인 한 번이 커넥션을 쥔 시간 합은 약 59ms(확인 52 + 발급·처리방침 약 7)이고, 10 ÷ 0.059 ≈ 초당 170이 측정값(165~182)과 맞는다. 이때 BCrypt를 계산 중인 스레드는 스레드 덤프에서 늘 8~10개, 커넥션을 기다리는 스레드는 최대 384개였고 앱 CPU는 39%였다(CPU는 남음)
2. **로그인이 몰리면 커넥션이 필요한 다른 API가 모두 막힌다**. 위 혼합 표처럼 평소 7ms인 재발급과 3ms인 `GET /api/me`가 7~10초가 되고 시간 초과가 난다. #814의 "한 호실 몰림이 다른 호실 쓰기를 막는다"와 같은 원인(한 종류 요청이 풀을 다 쥠)이다
3. **운영 근사(2 vCPU)에서는 CPU가 한계다(초당 약 38)**. 2코어 ÷ 52ms ≈ 38. 그런데 BCrypt 스레드 10개가 코어 2개를 나눠 쓰는 동안 커넥션을 쥐어(쥔 시간 평균 21 → 81ms) 2번이 그대로 일어난다. 운영에서 초당 40 이상 로그인이 몰리면(여러 IP에서) 로그인뿐 아니라 서비스 전체가 느려진다. nginx 로그인 제한은 IP별(분당 10, burst 5)이라 여러 IP의 합은 막지 않는다
4. **과부하 중에는 지표 수집이 멈춘다**. 서비스 숫자 게이지(`SmsOutboxBacklog`·`AuditWriteBacklog`·`DeliveryPollBacklog` 등)가 수집 때 DB를 읽어 커넥션을 기다린다. host 몰림에서 Prometheus 수집이 30~40초 실패(`up=0`, 수집 10초 초과)했고, 호스트에서 관리 포트를 직접 불러도 8번 중 3번이 10초를 넘었다. cpu2 과부하 혼합에서는 그 1분의 앱 지표가 통째로 비었다. 운영 경보에서는 "앱 꺼짐"으로 보일 수 있다
5. 오래 기다린 요청은 30초 뒤 500이 된다(Hikari `connectionTimeout` 기본 30s). 클라이언트 쪽에서는 그 전에 끊긴다

### 고칠 방향(결정 전, 원인과 선택지만)

| | 무엇 | 기대 효과 | 비용·주의 |
|---|---|---|---|
| A | 해시는 짧은 읽기 트랜잭션으로 읽고 `matches`는 트랜잭션 밖에서. 발급 트랜잭션의 `confirmUnchanged`가 이미 해시가 그대로인지 다시 보므로 #262 보장은 그대로 | 로그인이 커넥션을 쥐는 시간 59 → 약 7ms. host 한계가 CPU 쪽(이론상 24 ÷ 0.052 ≈ 초당 460)으로 올라가고, 로그인이 몰려도 다른 API의 커넥션이 남는다(발견 1·2) | `MemberLoginService`·`LoginService` 작은 수정 + 테스트. cpu2에서는 CPU가 한계라 로그인 처리량은 그대로(약 38)다 |
| B | 로그인 동시 처리 수 제한(세마포어 등, 코어 수 정도). 넘으면 짧게 기다린 뒤 429·503 | 2 vCPU에서 BCrypt가 CPU를 다 먹어 다른 요청이 느려지는 것을 막음(발견 3) | 몰릴 때 로그인은 빨리 거절된다(정상 거절로 셈). 값은 운영에서 다시 잼 |
| C | nginx에 로그인 서버 전체 한도(키를 고정한 `limit_req` 영역) 더하기 | 여러 IP의 합을 앱 앞에서 자름(발견 3) | 설정만. 값(예: 초당 30)은 cpu2 한계 38 아래로, 운영 담당과 정함 |
| D | 서비스 숫자 게이지를 주기적으로 계산해 두고 수집 때는 그 값만 읽기, 또는 게이지 조회에 짧은 시간 제한 | 과부하 중에도 지표가 남음(발견 4) | notification 쪽 게이지 몇 개 |
| E | BCrypt 강도 낮추기 | 처리량 증가 | **권하지 않음**(보안 수준 저하) |

A와 C가 작고 효과가 크다. B·D는 A 뒤에 다시 재서 정한다.

**재지 않은 것**: 운영 서버(t3.small)·RDS 왕복(cpu2는 근사), nginx를 거친 로그인(IP별 제한 429는 운영 스모크에서 몇 번만), cpu2 지속 부하, 사진·S3(로그인·인증은 쓰지 않음), 실제 솔라피, 처리방침 판이 바뀐 직후의 첫 로그인(알림 행 INSERT)

## 사진 5장 하자 등록 (`photo5.js`, NFR-PERF-2)

대표 대상은 06 REP-1 하자 등록 `POST /api/rooms/{id}/repair-cases`(사진 1~10장 필수)다. 같은 업로드 경로를 쓰는 점검 항목·진행 상황 등은 따로 재지 않는다.

```bash
W=$(mktemp -d)   # room-seed와 같은 작업 폴더
PG_CONTAINER=hs-load-pg PAIRS=<VUS 이상> node infra/load/room-seed.mjs 18300 "$W"   # 실제 S3(photo.service=jpa) 앱이면 NO_REPAIR=1을 앞에 붙인다
node infra/load/photo5-files.mjs "$W"     # 원본 1200KB·썸네일 40KB × 5쌍(ORIGINAL_KB·THUMB_KB)
docker run --rm -v "$PWD/infra/load:/s:ro" -v "$W:/w" grafana/k6@sha256:3d8e5c7f1d53ec59408c2ffbd9943602a0985ffcbd4a2430ec00f3ffca89796e \
  run -e VUS=1 -e ITER=1 /s/photo5.js
PG_CONTAINER=hs-load-pg node infra/load/photo5-clean.mjs "$W"   # 개발용 버킷에 남은 photos/ 키 수(APPLY=1이면 지움)
```

| 지표 | 무엇 |
|---|---|
| `photo5_ticket` | 업로드 표 발급(5장) |
| `photo5_upload` | 원본·썸네일 10개 presigned POST를 동시에, 모두 끝날 때까지(S3 직접, 앱을 거치지 않음) |
| `photo5_register` = `http_req_duration{name:register}` | 서버 등록: 표 검사 → S3 머리·앞 64KB 읽기 → 복사 → 저장. **NFR-PERF-2 p95 ≤ 1s는 이 값** |
| `photo5_flow` | ①~③ 벽시계(멱등 재전송·상세 확인은 넣지 않음) |
| `photo5_upload_skipped` | 가짜 사진이라 건너뛴 업로드 수 |

- 확인: 등록 201, 같은 멱등 키 재전송이 같은 ID + `Idempotent-Replayed: true`, 상세 사진 5장
- **가짜 사진(local 기본)에서는** 업로드를 건너뛰고 등록도 검사·복사 없이 붙인다. 이때 숫자는 흐름이 돈다는 확인일 뿐 성능 근거가 아니다. 실제 값은 `photo.service=jpa` + 개발용 버킷(`infra/terraform-dev/photos`, 과정 허락·apply 뒤)에서만 잰다. 업로드 주소가 개발용 버킷이 아니면 스크립트가 멈춘다
- **k6가 재지 않는 것**: 브라우저의 사진 다시 그리기(위치 정보 제거)·썸네일 만들기·SHA-256 계산·고르는 시간. 파일은 크기만 맞춘 가짜 JPEG다(48×24 이미지 + EOI 뒤 임의 바이트, 서버 `PhotoContentRules`로 통과 확인). 브라우저 체감은 개발자 도구 Performance로 [사진 고르기]부터 등록 응답까지를 따로 재서 k6 값과 나란히 적는다
- 업로드 표 하루 한도 `upload.daily.member` 100(= 등록 20번/회원). 넘기면 429라 큰 회차는 앱 인자로 올리고 결과에 적는다
- 실제 S3 업로드는 요청·저장 비용이 든다. 대량 회차(예: 사진 1,000장, 약 1.2GB)는 사용량 승인 뒤에만, 끝나면 `photo5-clean.mjs`로 지운다(`pending/`은 수명 규칙 1일)

### 실제 S3 단일 흐름 2026-12-03 (도구 호환 확인, 성능 근거 아님)
**조건**: dev `3299ff65` jar, `photo.service=jpa`, 버킷 `homestamp-photos-dev`(역할 `homestamp-photos-dev` 세션), 앱·DB는 D 노트북(서울 리전 S3까지 가정용 네트워크), VUS 1. 시드는 `NO_REPAIR=1 PAIRS=1`
- 파일: 원본 1200KB·썸네일 40KB × 5쌍, presigned POST 10개 동시(`file` 마지막 칸, 체크섬·크기 조건 포함) → 모두 2xx
- 확인: 표 200, 등록 201, 같은 키 재전송 같은 ID + `Idempotent-Replayed: true`, 상세 5장. 등록 뒤 버킷 `photos/` 10개, `pending/` 0개(복사 뒤 앱이 지움)
- 시간(ms, 1회 + 이어서 3회): 등록 1,220(첫 요청) / 783~1,110, 업로드 10개 1,270~1,880, 흐름 2,100~3,240
- 노트북→서울 S3 왕복이라 EC2(같은 리전)보다 느리다. NFR-PERF-2 판정은 RC에서 같은 리전으로 다시 잰다
- 정리: `APPLY=1 photo5-clean.mjs` 뒤 팀 키 목록으로 `photos/` 10 → 0, 지운 키 HEAD 404 확인. 개발 역할로는 없는 키 HEAD가 403이고 S3 삭제는 없는 키도 204라, 삭제 확인은 팀 키 목록으로 한다

## 사진 및 지불 조회 부하 (`photo-query.js`)

로컬 앱을 `--photo.service=jpa`로 띄우고 [개발용 S3](../terraform-dev/photos/README.md#팀원-연결-로컬-백엔드--실제-s3)를 연결한다. 각 가상 사용자가 별도 계정으로 자기 호실을 조회한다. 업로드와 지불 등록은 준비 단계에서만 한다.

| `MODE` | 측정 |
|---|---|
| `photos` | 같은 호실의 사진 여러 장에 대해 한 번에 `POST /api/photos/view-urls` 호출 → 실제 S3 이미지 내려받기. `VARIANT=THUMB`(기본)과 `ORIGINAL`을 따로 실행한다. |
| `room` | 사진이 있는 호실 상세 → 수리 건 목록 → 대표 썸네일 주소 발급과 내려받기. 호실 상세, 수리 목록, 주소 발급, S3를 따로 볼 수 있다. |
| `money` | 지불이 누적된 수리 건 상세. `RepairMoneyReader`가 만드는 `money.payments`가 설정한 건수 이상인지 확인한다. 제안 이력이나 정산이 많이 쌓인 사례는 이 시드에 포함되지 않는다. |

저장소 루트에서 작은 회차로 확인한다. 아래 준비는 계정 2개, 계정마다 수리 건 2개와 사진 10장을 만든다. 사진 파일은 원본 64KB와 썸네일 8KB로 맞춘다. `photo5.js`의 검사에 모두 성공하고 등록 시간 기준만 초과하면 사진 시드는 이미 만들어진 상태다.

```sh
PHOTO_W=$(mktemp -d /private/tmp/homestamp-photo-query.XXXXXXXX)
NO_REPAIR=1 PAIRS=0 SOLOS=2 PG_CONTAINER=hs-load-pg node infra/load/room-seed.mjs 18300 "$PHOTO_W"
ORIGINAL_KB=64 THUMB_KB=8 node infra/load/photo5-files.mjs "$PHOTO_W"

photo_k6() {
  docker run --rm -v "$PWD/infra/load:/s:ro" -v "$PHOTO_W:/w:ro" \
    grafana/k6@sha256:3d8e5c7f1d53ec59408c2ffbd9943602a0985ffcbd4a2430ec00f3ffca89796e run "$@"
}
photo_k6 -e VUS=2 -e ITER=2 /s/photo5.js
MIN_PAYMENTS=5 node infra/load/payment-read-seed.mjs 18300 "$PHOTO_W"

photo_k6 -e MODE=photos -e VUS=2 -e ITER=3 -e CASES=2 -e PHOTOS=10 /s/photo-query.js
photo_k6 -e MODE=room   -e VUS=2 -e ITER=3 -e CASES=2 /s/photo-query.js
photo_k6 -e MODE=money  -e VUS=2 -e ITER=3 -e CASES=2 -e MIN_PAYMENTS=5 /s/photo-query.js
```

- `SOLOS`는 각자 호실을 가진 시험 계정 수다. `VUS`는 그중 동시에 조회하는 계정 수, `ITER`는 계정별 반복 횟수다. `CASES`와 `PHOTOS`는 각각 호실에서 읽을 수리 건 수와 한 번에 주소를 요청할 사진 수다(각 1~50, 준비한 수 이내). `MIN_PAYMENTS`는 최신 수리 건에 필요한 최소 지불 수다. 시드 스크립트로 실제 지불을 먼저 채운다.
- `http_req_duration{name:...}`으로 앱 API별 p95를 보고, `photo_download_batch`로 사진 묶음 전송, `read_flow`로 회차당 전체 시간을 본다. S3는 HTTP 성공과 이미지 응답을 확인한다. 브라우저 캐시·이미지 렌더링은 측정 범위 밖이다. 소규모 회차의 수치는 기능 확인용이다.
- **판정 기준**: `photos` 모드의 p95 300ms 미만 기준은 `photo-sign`(주소 발급)에 적용한다. `photo_download_batch`와 `read_flow`는 측정 지표다. 기준을 건 앱 API나 실패율·검사 성공률이 기준을 벗어나면 k6는 종료 코드 99를 반환한다. 회차 기록에는 어떤 기준을 넘었는지 남긴다.
- **SQL 비용**: `pg_stat_statements`를 켠 시험 DB에서 `money` 실행 전후에 아래 조회를 저장한다. 같은 쿼리의 `calls`·`total_exec_time` 차이를 비교한다. 추가로 `MIN_PAYMENTS`를 높여 시드를 채운 뒤 같은 k6 설정으로 실행하면 지불 건수에 따른 차이를 볼 수 있다. 백그라운드 요청의 SQL도 들어갈 수 있다.

```sql
SELECT queryid, calls, rows, round(total_exec_time::numeric, 2) AS total_ms, query
FROM pg_stat_statements
WHERE query ~* 'payment(_version)?|proposal(_line)?'
ORDER BY total_exec_time DESC, queryid;
```

`PG_CONTAINER=hs-load-pg node infra/load/photo5-clean.mjs "$PHOTO_W"`로 시험 호실의 사진 객체 수를 확인한다. 정리할 때는 개발 사진 역할을 맡은 셸에서 같은 명령 앞에 `APPLY=1`을 붙이면 그 시드에 속한 사진 객체만 삭제한다.

### 로컬 측정 결과 2026-12-04

- **사진 조회**: 노트북의 로컬 앱과 서울 리전 개발용 S3에서 8계정이 각자 썸네일 50장(8KB)을 30번씩 조회했다. 두 회차의 주소 발급 p95는 **27.12ms·21.11ms**, 전체 `read_flow` p95는 **611.25ms·622.44ms**였다. HTTP 실패율은 두 회차 모두 0%였다. 같은 조건으로 다시 잴 때는 `SOLOS=8`로 시드를 만들고 `photo5.js`를 `VUS=8 ITER=10`으로 실행한 뒤 `photo-query.js`에서 `MODE=photos VUS=8 ITER=30 CASES=10 PHOTOS=50`을 설정한다.
- **지불 버전과 제안 줄 조회**: `pg_stat_statements`를 켠 복제 시험 DB에서 상세 API를 회차당 80회 호출했다. SQL 통계에는 준비용 상세 조회 2회가 포함된다.

| 바꾼 데이터 | SQL | 회차당 호출 수 | 상세 조회당 호출 수 |
|---|---|---:|---:|
| 지불 5건 → 20건 | `record.payment_version WHERE id IN (...)` | 82 → 82 | 1 → 1 |
| 제안 1개 → 5개 → 20개 | `record.proposal_line WHERE proposal_id = $1` | 82 → 410 → 1,640 | 1 → 5 → 20 |

지불 버전의 배치 조회는 호출 수가 유지됐고, 제안 줄 조회는 제안 수만큼 호출이 늘었다. 제안 회차는 지불을 20건으로 고정하고 수리 건에 일반 제안과 제안당 줄 하나를 시험 DB에 넣은 결과다. 후속 N+1 개선의 수정 전 기준으로 사용한다.

## 아웃박스 적체·복구 (`outbox-watch.mjs`)

보류 해제 뒤(또는 부하 중) 문자 아웃박스가 언제 비는지, 중복·누락이 없는지 시간 줄로 남긴다. 가짜 솔라피와 시험 DB만 읽는다.

1. 앱을 하루 문자 한도를 올려 띄운다(`--sms.daily.total=1000000 --sms.daily.recipient=1000 --sms.daily.member=100000`, 밤이면 `--notice.quiet-hours.*`도). 결과 조회 간격·poller는 운영 값(`1m,5m,15m`, 30초)과 시험 값 중 무엇으로 쟀는지 적는다
2. 보류 시작(`--sms-hold-start`, QA 가이드 "전체 문자 보류") → 문자가 생기는 행동을 N번(번호만 있는 자리에 요청 등) → `outbox_PENDING`이 N인지 본다
3. `UNTIL_IDLE=1 PG_CONTAINER=… node infra/load/outbox-watch.mjs "$W"`를 켠 채 보류 해제(`--sms-hold-release=<ID>`)
4. 요약: 최대 적체, 기한 지난 대기의 최대 나이, 적체 해소 시간, DONE 증가 ↔ 가짜 솔라피 접수 증가(다르면 중복·누락 의심), FAILED 증가, SENDING(업체 결과 불확정) 남은 수
5. 요약의 중복·누락은 **의심**일 뿐이다(수만 비교하므로 측정 전후에 다른 문자가 섞이면 어긋난다). 결함으로 적으려면 같은 건을 행 단위로 대조해 확정한다
   - 가짜 솔라피 기록 파일(실행 때 둘째 인자)의 `kind: send` 줄에는 `customFields.batchLeadId`(통지의 묶음 ID `state.notice.batch_lead_id`, 아웃박스 ID가 아님)와 `messageId`가 있다. 이 값과 통지 행을 맞춘다
   - 중복: 같은 `batchLeadId`의 `send` 줄이 2개 이상(같은 묶음을 업체에 두 번 보냄)
   - 누락: 통지가 `SENT`·`DELIVERED`인데 그 묶음 ID의 `send` 줄이 없음, 또는 보류 해제 뒤에도 기한 지난 대기가 줄지 않음(`oldest_due_s`가 계속 늘어남)
   - 예(묶음 ID만 비교): `jq -r 'select(.kind=="send")|.customFields.batchLeadId' fake.jsonl | sort > sent.ids`, `SELECT DISTINCT batch_lead_id FROM state.notice WHERE status IN ('SENT','DELIVERED')` → `sort > notice.ids`, `uniq -d sent.ids`(중복), `comm -3 notice.ids <(sort -u sent.ids)`(한쪽에만 있음)
   - 대조는 ID·상태·시각만 뽑아서 한다. 번호(`to`)·본문(`text`)은 출력하지 않는다
- `outbox_PENDING`에는 아직 기한이 안 된 줄(밤 보류·한도로 미룬 줄)도 들어간다. 기한이 지났는데 남은 것은 `oldest_due_s`로 본다
- 실패·불확정을 섞으려면 가짜 솔라피 모드(`POST /__fake/config`)를 번호별로 바꾼다. 403·429·5xx·응답 유실은 가짜 솔라피에 없다(back 단위 시험 몫)

## 같은 시간대로 비교하기

새 도구 없이 이미 있는 것을 같은 벽시계(UTC)로 맞춘다.
- k6 → Prometheus 원격 쓰기(위 "action·repair" 실행 줄의 `-o experimental-prometheus-rw`), 앱 지표는 `infra/monitoring/local` Prometheus가 수집: `process_cpu_usage`, `jvm_memory_used_bytes`, `jvm_gc_pause_seconds`, `jvm_threads_live_threads`, `hikaricp_connections_active`·`_pending`, `http_server_requests_seconds`, `homestamp_sms_outbox_due`·`homestamp_sms_outbox_oldest_due_seconds`, `homestamp_action_room_lock_wait`
- SQL·잠금: 회차 전 `SELECT pg_stat_statements_reset();`, 회차 뒤 `SELECT calls, mean_exec_time, query FROM pg_stat_statements ORDER BY total_exec_time DESC LIMIT 15;`. 잠금 대기 세션 수는 `outbox-watch.mjs`의 `lock_wait`
- 부하 발생기 자원: k6 컨테이너에 `--name hs-k6`를 주고 같은 시간에 `while docker stats --no-stream --format '{{.Name}},{{.CPUPerc}},{{.MemUsage}}' hs-k6 hs-load-pg 2>/dev/null | sed "s/^/$(date -u +%FT%TZ),/" >> "$W/stats.csv"; do sleep 1; done`. k6 CPU가 코어 수 × 80%를 넘으면 그 회차의 지연은 앱이 아니라 발생기 탓일 수 있다
- 전후 비교는 같은 시드·같은 JVM(`-Xms768m -Xmx768m`)·같은 인자로, 바뀐 것 하나만

## 기존 AWS 부하 시험 (`aws.js`, `aws_seed.py`)

v0.3 시험 버전을 기존 AWS(웹 EC2·RDS·`homestamp-photos`)에 배포하고, **가짜 업체 시험 표시**(#897 `app.sms.solapi.fake-target`)를 켠 동안에만 돌린다. 실행·SSM 변경·초기화는 회차마다 사용자 승인을 받는다. 새 AWS 자원은 만들지 않는다.

### 지키는 것
- `aws.js` 대상은 로컬 주소 또는 `https://homestamp.cloud` + `TARGET_CONFIRM=existing-aws-fake-solapi`뿐이다. 다른 주소·확인 문구 없음이면 시작하지 않는다. `DUR`은 13분 이하
- `aws_seed.py`는 앱 EC2 안에서 `http://127.0.0.1:8081|8082`(nginx를 거치지 않음)에만 요청한다. 가짜 업체는 `http://172.17.0.1:18998`(앱 컨테이너가 닿는 docker 다리 주소)만 받는다
- 첫 문자를 보내기 전에 그 포트의 앱(`homestamp-app-blue|green`) 시작 로그에 `가짜 업체 시험 중`(SmsModeGuard가 표시를 받아들였을 때 남김)이 있는지 본다. 없으면 아무것도 보내지 않고 멈춘다. 계정마다 인증 문자를 보낸 뒤 가짜 업체 접수가 늘었는지도 확인한다
- **시험 번호는 실제 누군가의 번호일 수 있다**(만든 `0109xxxxxxx`도 일반 가입자 대역이고, 국내 공식 시험 대역은 확인하지 못함). 그래서 오발송은 번호가 아니라 경로로 막는다: ① 시험 표시가 있으면 업체 주소는 가짜 업체 하나뿐(SmsModeGuard) ② SSM 솔라피 키는 업체가 발급한 적 없는 시험 값 ③ **허용 목록은 건드리지 않는다** — 시험 동안 받는 범위는 SSM `app.sms.solapi.recipients=all`(#897, 표시와 함께일 때만 받음)이고, 표시를 지우면 team-only + 기존 허용 목록이 시험 번호를 막는다. 번호로 실제 존재 여부를 확인하려고 문자·전화하지 않는다
- 시험 동안 SSM의 솔라피 키·비밀은 시험 값으로 둔다(발신번호는 그대로)(가짜 업체로 가는 요청에도 키와 서명이 실린다). 실제 키 값은 보존하지 않는다: 시험 뒤 사용자가 솔라피 콘솔에서 SECRET을 다시 만들거나 새 키를 발급해 SSM에 넣는다(키의 권한 3개·허용 IP 설정은 그대로). 값은 읽거나 출력하지 않는다
- 사진은 배포 버킷 `homestamp-photos`에만 올린다(다른 업로드 주소면 멈춤). `aws-seed.json`(리프레시 토큰)·`fake.jsonl`(인증번호)은 저장소·S3·채팅에 올리지 않고, 시험 데이터 초기화 뒤 지운다(초기화하면 토큰도 쓸 수 없다)

### 준비 순서(앱 EC2)
1. SSM 솔라피 키·비밀을 업체가 발급하지 않은 시험 값으로 바꾼다(실제 값은 읽지 않고 보존하지 않는다. 시험 뒤 콘솔에서 다시 만든다)
2. SSM에 시험 값(가짜 업체 표시 `app.sms.solapi.fake-target=true`, `app.sms.solapi.base-url=http://172.17.0.1:18998`, `app.sms.solapi.recipients=all`, 늘린 `sms.daily.*`)을 넣는다. 허용 목록은 바꾸지 않는다. 한도는 `0 ≤ sms.daily.verify-reserve < sms.daily.total`이어야 시작한다(`SmsSendGate`)
3. SSM 값은 앱이 시작할 때만 읽고 같은 이미지 배포는 noop이므로, **두 슬롯 모두** 다시 띄워(떠 있지 않은 슬롯은 그대로) 같은 설정인지 시작 로그 `가짜 업체 시험 중`으로 확인한다. 이전 설정으로 떠 있는 앱이 없어야 한다
4. 가짜 업체를 `172.17.0.1`에 띄운다: `python3 -I fake_solapi.py 18998 <작업 폴더>/fake.jsonl 172.17.0.1`
5. `python3 -I aws_seed.py <활성 포트> <작업 폴더>/fake.jsonl <번호 파일> <작업 폴더>` → 계정·혼자 쓰는 호실(`SOLO`)·짝 호실(`PAIRS`, 초대 → 연결)·호실마다 사진 1장 하자. AWS 통합 QA 시드는 `SOLO=1 PAIRS=1`, 번호 3개(초대만 한 상태는 화면에서 손으로)
6. (돈 조회 비교만) `MONEY=0,1,5,20 PAIRS=4`(번호 8개)를 더하면 짝 호실 수리 건마다 정상 API로 돈 시드를 쌓는다. 운영 DB에 직접 넣지 않는다
   - 지불 `MONEY_PAYMENTS`건(기본 20): 임대인이 남기고 세입자가 [맞아요]로 확인한다(확인된 합 = 나누기 금액). 혼자 쓰는 호실은 지불이 확인되지 않아 비용 없음 안만 되므로 짝 호실을 쓴다(03 1-2 "혼자 할 수 있는 것")
   - 제안 N개: 임대인 안 하나 + [바꾸기] N-1번(06 4-6, 같은 확인 요청에 묶임). 0은 지불만 있고 제안이 없는 대조군(단계 차이가 제안 수에서만 생기게, #952 로컬 기준과 같음). 짝 호실 순서대로 돌려 쓴다
   - 문자: 지불마다 세입자 금액 확인 요청이 열리고 답으로 닫히며, 첫 제안이 확인 요청 하나를 연다. 모두 가짜 업체로 가고 같은 사람 문자는 묶인다. 시드는 API 응답으로만 판정한다
   - 다시 돌리기: 회차마다 새 계정·호실을 만든다(이메일에 `RUN`). 같은 번호 파일로 바로 다시 돌리면 첫 인증 문자에서 `429 RATE_LIMITED`로 멈추고 아무것도 늘지 않는다. 단계를 바꾸려면 새 번호 파일로 돌리고, 이전 회차 데이터는 시험 데이터 초기화로 지운다
   - 중간에 멈추면: 그때까지 만든 계정·호실·지불·제안은 남고 `aws-seed.json`은 쓰지 않는다(끝에서 한 번 씀). 고쳐서 이어 붙이지 않고, 새 번호로 다시 돌린 뒤 남은 것은 초기화로 지운다. 출력은 단계 이름·상태 코드·오류 코드만(토큰·본문 없음)

### 시나리오(`MODE`)
| MODE | 하는 것 | 기대 |
|---|---|---|
| `read` | 혼자 쓰는 호실의 홈·호실 목록·상세·타임라인·수리 건 | 문자 0, 실패 0 |
| `write-quiet` | 혼자 쓰는 호실에 진행 기록 | 문자 0 |
| `write-notify` | **복합**: 업로드 표 → 배포 버킷에 사진 1장(원본·썸네일) → 짝 호실에 하자 등록 → 세입자 확인 요청 + 문자 | 등록 201. 지연은 업로드·S3 복사를 포함한 등록 시간으로 적는다(`photo5.js`의 5장 흐름과 다름) |
| `money` | 돈 시드가 있는 짝 호실의 수리 건 상세(`GET /api/repair-cases/{id}`, 임대인)만. `TIER=<제안 수>`로 한 단계만 고른다(단계마다 회차를 나눠 p50·p95·p99를 비교) | 문자 0, 실패 0, 응답의 지불 수 ≥ 시드 지불 수 |
| `race` | 같은 수리 건에 임대인·세입자가 동시에 진행 기록 | **둘 다 201**(진행 기록은 상태를 바꾸지 않아 충돌이 없다). 409·5xx는 결함. `race_created` = 늘어난 `record.action` 수, `room_seq` 빈틈 0. 상태 바꾸기 경합의 정상 409(`이미 상태가 바뀌었어요`)는 로컬 `room-race.js`가 본다 |

진행 기록 `asksCheck=true`(상대 확인 요청)는 한 건에 7일 한 번이라 반복 부하에 쓰지 않는다.

### 토큰과 시험 시간
- 운영 액세스 토큰은 15분(`application.yml` `auth.access.ttl`, SSM으로 바꾸지 않음), 리프레시는 14일
- `setup()`이 계정마다 리프레시를 한 번(차례대로) 받고, 실행 중에는 재발급하지 않는다(같은 계정을 여러 VU가 동시에 재발급하면 재사용으로 보아 그 계정 토큰이 모두 폐기될 수 있음). 그래서 한 회차는 `DUR` 13분 이하
- 실행 중 401은 `auth_expired`로 세고 0이 아니면 회차 실패다. 끝나면 돌려받은 리프레시 토큰을 `aws-seed.json`에 다시 쓴다(다음 회차가 이어 씀)
- k6를 앱 EC2 밖(노트북)에서 돌릴 때는 리프레시 토큰을 옮기지 않는다. EC2에서 토큰을 뺀 시드 파일(`accounts`에 `email`만)을 만들어 k6 작업 폴더의 `aws-seed.json`으로 두고, 시드 때 준 `PASSWORD`를 환경 변수로만 준다(`-e PASSWORD`). `setup()`이 계정마다 로그인 1번(순서대로)으로 토큰을 받고, 이때 `aws-seed.json`은 다시 쓰지 않는다. 로그인은 `kind:auth` 태그라 측정 기준에서 빠진다

### 아웃박스·통지 판정(가짜 업체 접수 수만으로 판정하지 않는다)
같은 사람에게 가는 문자는 묶여 보내지므로 **API 성공 수 ≠ 아웃박스 줄 수 ≠ 업체 접수 수**다. 회차 시작·끝 시각(UTC)을 적고 셋을 따로 본다.
- 지표(모니터링 EC2 Prometheus, `METRICS_ADDRESS` 적용 뒤): `homestamp_sms_outbox_due`(기한 지난 대기 수), `homestamp_sms_outbox_oldest_due_seconds`(가장 오래 밀린 줄의 나이 = 처리 지연), `homestamp_sms_recipient_blocked_total`(허용 목록 밖으로 막힘), `homestamp_sms_daily_total_reached_total`(하루 전체 한도)
- DB(사람 읽기 계정, 읽을 수 있는 칸만. AI 세션은 접속하지 않는다. `state.outbox`·`state.member`는 열 단위 권한이라 셀 때도 읽을 수 있는 칸 `id`로 적는다):
  - `SELECT status, count(id) FROM state.outbox WHERE kind='SMS' AND created_at >= :start GROUP BY 1` → 생성·`DONE`·`FAILED`·`PENDING`·`SENDING`
  - `SELECT count(id), max(now() - next_attempt_at) FROM state.outbox WHERE kind='SMS' AND status='PENDING' AND next_attempt_at < now()` → 밀린 줄과 지연
  - `SELECT channel, status, count(*) FROM state.notice WHERE created_at >= :start GROUP BY 1, 2` → 전달 결과(`DELIVERED`·`FAILED`)와 앱 알림 대신 알림
- 아웃박스 `DONE`은 "업체에 넘김"이지 전달이 아니다. 업체의 전달 실패는 통지 `FAILED`로 남고, 아웃박스 `FAILED`는 재시도 기한이 지나 포기했을 때만 생긴다. 가짜 업체 모드(`fail-recipient` 등)로 통지 실패를 섞을 수 있다
- 끝: `PENDING`·`SENDING` 0이 될 때까지 기다린 뒤 다음 회차·초기화로 넘어간다(시험 문자가 실제 업체로 늦게 나가지 않게)

### 로컬 검증 2026-12-03 (#897 브랜치 앱, 별도 시험 DB)
`local` 프로필 앱(8081) + 별도 PostgreSQL + 가짜 업체(127.0.0.1), `team-only` + 시험 번호 6개 HMAC(로컬 키), 가짜 사진(S3 안 씀). 받는 범위 `all`(#897 추가분)은 back 시험(`SsmAppParameterMapperFakeTargetTest`·`ProdStartupIntegrationTest`)으로 확인. 노트북 한 대·짧은 회차라 지연 수치는 판정에 쓰지 않는다.
| 항목 | 결과 |
|---|---|
| 시드 | 6명 가입(인증 문자 6통 가짜 업체), 혼자 12·짝 3, 사진 1장 하자 15 |
| `read`·`write-quiet` | 실패 0, 문자 0 |
| `write-notify` | 등록 201 151건 → 아웃박스 151줄 `DONE` → 가짜 업체 접수 9통(받는 사람별 묶음) |
| `write-notify` + 세입자 `fail-recipient` | 아웃박스 24줄 `DONE` → 접수 3통 → 통지 SMS `FAILED` 24 + 앱 알림 24 |
| `race` | 301회 × 2 = 602건 모두 201, `record.action` +602, `room_seq` 빈틈·역순 0 |
| 토큰 | 회차 4번 이어서 `auth_expired` 0. 액세스 1분으로 줄인 회차는 `auth_expired` 151 → 회차 실패 |
| 돈 시드(2026-12-04, dev 6afb4daf jar) | 8명·`MONEY=0,1,5,20` → 제안 0·1·5·20개(줄 0·2·10·40), 지불 20건 × 4 = 80(모두 세입자 확인). 마지막 안이 기다리는 안인지 상세로 확인 |
| 돈 시드 다시 돌리기 | 같은 번호 2개로 두 번째 회차 → 첫 인증 문자 `429 RATE_LIMITED`로 멈춤, 회원·지불·제안 수 그대로 |
| `money` | `RATE=10 DUR=30s` 301건 실패 0, 확인 301/301, `auth_expired` 0. 요약에 `http_req_duration{name:money-p0·p1·p5·p20}`가 따로 남는다(노트북 수치라 판정에 쓰지 않음) |
| 돈 시드 문자 | 아웃박스 91줄 = 금액 확인 요청 답으로 취소 84 + 보냄 7, 끝에 `PENDING`·`SENDING` 0. 가짜 업체 접수 12통(인증 8 + 통지 4) |
| 막힘 | 확인 문구 없는 원격·다른 주소·`DUR` 20m·짝 없는 `race`는 시작 전 멈춤 |
| 받는 범위 `all`, 허용 목록 없음(#897 추가분과 같은 상태) | 번호 3개 `SOLO=1 PAIRS=1` 시드 → 인증 3통 가짜 업체. `write-notify` 등록 201 21건 → 아웃박스 DONE, 막힘 0. 요약 파일에 토큰(`setup_data`) 없음 |

AWS 첫 시드에서 꼭 볼 것: 운영 프로필에서 SSM `recipients=all`이 실제로 적용됐는지(시작 로그 `가짜 업체 시험 중`, 첫 인증 문자가 가짜 업체에 접수, `homestamp_sms_recipient_blocked_total` 0). 로컬은 `local` 프로필 인자로 `all`을 줬으므로 SSM 경로는 #897 back 시험이 근거다

### 끝내기(실제 솔라피로 돌아가기 전)
1. 부하·새 요청을 멈추고 앱은 가짜 업체 상태 그대로 둔 채 `PENDING`·`SENDING` 0 확인 → 시험 사진 식별(호실 ID·객체 수만, 초기화 뒤에는 찾을 수 없음) → 앱 멈춤(두 슬롯, 작업자·예약 작업 포함) → 0 다시 확인. 0이 되지 않으면(밤 보류·실패 재시도) 남은 줄의 상태·개수만 적고 앱을 멈춘 뒤 초기화로 함께 폐기한다(#901 팀 합의, 시험 번호로만 가는 가짜 시험 데이터)
2. 시험 데이터 초기화(별도 승인, 절차는 `docs/runbooks/시험-데이터-초기화.md`, #901): Owner 역할로 `record`·`state`·`log` 스키마와 Flyway 이력을 지운 뒤 같은 이미지 배포(활성 슬롯이 멈춰 있어 `--migrate`·`--apply-grants`로 다시 만듦). 스키마를 지우지 않으면 `--migrate`는 할 일이 없어 시험 회원·아웃박스가 남고, 실제 솔라피로 돌아간 뒤 다시 알림 같은 늦은 문자가 시험 번호로 나갈 수 있다. 확인: 사람 읽기 계정으로 `SELECT count(id) FROM state.member` 0, `SELECT count(id) FROM state.outbox` 0
3. SSM 시험 키 삭제: `fake-target`·`base-url`·`recipients`·`sms.daily.*`. 하나라도 남으면 앱이 시작하지 않는다(표시 없는 시험 키 거절)
4. 사용자가 솔라피 콘솔에서 SECRET 재생성(또는 새 키 발급) → SSM에 직접 입력 → 두 슬롯 다시 띄움 → 시작 로그에 `가짜 업체 시험 중`이 없고 받는 범위가 team-only인지 확인 → 소량 실제 발송 검증(별도 승인)
5. 작업 폴더의 `aws-seed.json`·`fake.jsonl` 삭제, 배포 버킷의 시험 사진 정리(별도 승인)

