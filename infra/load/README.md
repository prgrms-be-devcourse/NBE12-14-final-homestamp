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
