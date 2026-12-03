#!/usr/bin/env bash
# V38(운영 main) DB에 대표 데이터를 넣고 새 이미지로 올리는 업그레이드 사전 리허설(로컬 Docker만. AWS·운영 Secret·운영 데이터 없음)
#   upgrade-test.sh <저장소 루트> <빈 작업 폴더> <옛 이미지 태그> <새 이미지 태그>
#   예) docker build -t hs-upgrade-src:old <main 체크아웃>/back && docker build -t hs-upgrade-src:new back &&
#       infra/deploy/test/upgrade-test.sh . "$(mktemp -d)" hs-upgrade-src:old hs-upgrade-src:new
#   필요: node(room-seed.mjs·토큰 만들기에 back/gradlew), uuidgen(멱등 키), python3(pair()로 시드 결과 읽기), 이름이 hs-upgrade-test-로 시작하는 컨테이너가 없을 것, 포트 18310
# purge-test.sh와 같은 DB 모양: PostgreSQL 18.6 + verify-full TLS + bootstrap_roles.sql + 이미지의 --migrate·--apply-grants
#
# 순서
#   A. 옛 이미지로 Migration·권한(V38) → 옛 앱(hs_app, local 프로필, Flyway 끔)을 띄워 API로 데이터 만들기
#      (회원·호실·연결·행동·수리 건·초대 문자/아웃박스는 room-seed.mjs, 탈퇴·파기 대상은 탈퇴 API)
#      사진 행은 옛 앱의 가짜 사진이 DB에 남기지 않으므로 SQL로 넣는다(수리 건 BEFORE, 키 모양은 앱과 같게)
#   B. 바꾸기 전 스냅숏: record·state·log 표마다 행 수 + 옛 칸만으로 만든 내용 지문, 해시 사슬 확인(--verify-chain-all), 권한 표
#   C. 새 이미지로 --migrate·--apply-grants
#   D. 같은 칸으로 다시 지문 → 달라진 표 목록(Migration이 일부러 바꾼 것인지 사람이 V 파일과 맞춘다), 사슬 확인, 권한 표 비교
#   E. 새 앱(작업자 켬)으로 읽기·쓰기, 앱 오류
#   F. 옛 앱을 새 DB에 다시 붙여 읽기·쓰기·작업자 관찰(되돌리기가 안전하다는 근거가 아니다. 관찰만 적는다)
# 시험 값(비밀번호)은 출력하지 않는다. 끝나면 만든 컨테이너·이미지·비밀 폴더를 지운다(작업 폴더의 기록은 남긴다)
set -uo pipefail
SRC="$(cd "${1:?저장소 루트}" && pwd -P)"
W="${2:?빈 작업 폴더}"
OLD="${3:?옛 이미지 태그}"
NEW="${4:?새 이미지 태그}"
[ -d "$W" ] && [ -z "$(ls -A "$W")" ] || { echo "빈 폴더가 아닙니다: $W" >&2; exit 2; }
W="$(cd "$W" && pwd -P)"
T=hs-upgrade-test
PG_IMAGE=postgres:18.6
APP_PORT=18310
rnd() { od -An -tx1 -N12 /dev/urandom | tr -d ' \n'; }
PW_MIG="mig-$(rnd)"
PW_APP="app-$(rnd)"
PW_SEED="seed-$(rnd)"
PW_USER="user-$(rnd)"
passed=0
failed=0
ok() { passed=$((passed + 1)); echo "ok   $1"; }
bad() { failed=$((failed + 1)); echo "FAIL $1"; }
note() { echo "note $1"; }
expect() { if [ "$2" = "$3" ]; then ok "$1"; else bad "$1 (기대 $3, 실제 $2)"; fi; }

[ -z "$(docker ps -aq --filter "name=^$T-")" ] || { echo "이미 $T-* 컨테이너가 있습니다(지우지 않음)" >&2; exit 2; }
if lsof -nP -iTCP:$APP_PORT -sTCP:LISTEN >/dev/null 2>&1; then echo "포트 $APP_PORT 사용 중" >&2; exit 2; fi

SEC_BASE=""
cleanup() {
  if [ -n "$SEC_BASE" ] && [ -d "$SEC_BASE" ] && docker image inspect $T-runner:local >/dev/null 2>&1; then
    docker run --rm -v "$SEC_BASE:$SEC_BASE" $T-runner:local sh -c 'rm -rf "$1"/* && chown "$2" "$1"' sh "$SEC_BASE" "$(id -u):$(id -g)" >/dev/null 2>&1
    rmdir "$SEC_BASE" 2>/dev/null
  fi
  ids="$(docker ps -aq --filter "name=^$T-")"
  [ -z "${ids// /}" ] || docker rm -f $ids >/dev/null 2>&1
  imgs="$(docker image ls -q --filter "reference=$T-*")"
  [ -z "$imgs" ] || docker image rm -f $imgs >/dev/null 2>&1
}
trap cleanup EXIT

SEC_BASE="$(cd "$(mktemp -d "${TMPDIR:-/tmp}/hs-upgrade-sec.XXXXXX")" && pwd -P)"
mkdir -p "$W/ca" "$W/pgtls" "$W/mig" "$W/out" "$W/seed" "$W/img-old" "$W/img-new"

# ---- 도구(purge-test.sh와 같은 runner + 해시 만들기)
cat >"$W/ca/Dockerfile" <<'EOF'
FROM docker:29-cli@sha256:34507eb5069d8be82c95dd3b6987d4250fd5fee49b82e2509b7d7a7030740d6d
RUN apk add --no-cache bash curl openssl python3 apache2-utils
EOF
docker build -q -t $T-runner:local "$W/ca" >/dev/null || { echo "runner 실패" >&2; exit 1; }
tools() { docker run --rm -v "$W:$W" -w "$W" $T-runner:local "$@"; }
tools sh -c "openssl req -x509 -newkey rsa:2048 -nodes -days 2 -subj /CN=hs-upgrade-test-ca -keyout ca/ca.key -out ca/ca.crt 2>/dev/null"

# ---- 이미지: 받은 이미지 + 시험 CA(앱 jar 같음)
for v in old new; do
  src=$OLD; [ $v = new ] && src=$NEW
  cp "$W/ca/ca.crt" "$W/img-$v/test-ca.crt"
  printf 'FROM %s\nCOPY --chmod=0444 test-ca.crt /app/certs/test-ca.crt\n' "$src" >"$W/img-$v/Dockerfile"
  docker build -q -t $T-$v:local "$W/img-$v" >/dev/null || { echo "$v 이미지 실패" >&2; exit 1; }
done

# ---- PostgreSQL + TLS + Role Bootstrap(purge-test.sh와 같음)
docker run -d --name $T-pg -e POSTGRES_PASSWORD=admin-local-only -e POSTGRES_DB=homestamp "$PG_IMAGE" >/dev/null
for _ in $(seq 1 30); do docker exec $T-pg pg_isready -q -U postgres -d homestamp && break; sleep 1; done
sleep 2
PGIP="$(docker inspect -f '{{range .NetworkSettings.Networks}}{{.IPAddress}}{{end}}' $T-pg)"
tools sh -c "openssl req -newkey rsa:2048 -nodes -subj /CN=$PGIP -keyout pgtls/server.key -out ca/pg.csr 2>/dev/null &&
  printf 'subjectAltName=IP:$PGIP\nextendedKeyUsage=serverAuth\n' >ca/pg.ext &&
  openssl x509 -req -in ca/pg.csr -CA ca/ca.crt -CAkey ca/ca.key -CAcreateserial -days 2 -extfile ca/pg.ext -out pgtls/server.crt 2>/dev/null"
docker cp "$W/pgtls/server.crt" $T-pg:/var/lib/postgresql/server.crt >/dev/null
docker cp "$W/pgtls/server.key" $T-pg:/var/lib/postgresql/server.key >/dev/null
docker exec $T-pg sh -c 'chown postgres:postgres /var/lib/postgresql/server.* && chmod 600 /var/lib/postgresql/server.key'
psqla() { docker exec -i $T-pg psql -X -q -v ON_ERROR_STOP=1 -U postgres -d homestamp "$@"; }
q() { psqla -At -c "$1"; }
psqla -c "ALTER SYSTEM SET ssl = on" -c "ALTER SYSTEM SET ssl_cert_file = '/var/lib/postgresql/server.crt'" \
  -c "ALTER SYSTEM SET ssl_key_file = '/var/lib/postgresql/server.key'" >/dev/null
psqla -c "SELECT pg_reload_conf()" >/dev/null
sleep 1
docker cp "$SRC/infra/db/bootstrap_roles.sql" $T-pg:/tmp/bootstrap_roles.sql >/dev/null
docker exec $T-pg psql -X -q -U postgres -d homestamp -v owner_role=hs_owner -v migration_role=hs_migrator \
  -v app_role=hs_app -v purge_role=hs_purge -v human_role=hs_human_read -f /tmp/bootstrap_roles.sql >/dev/null 2>&1 &&
  ok "Role Bootstrap" || bad "Role Bootstrap"
# 시드 도구(room-seed.mjs)는 docker exec psql -U homestamp로 회원 행을 넣는다. 이 시험 DB에만 있는 슈퍼유저다(운영에 없음)
PW_HUMAN="human-$(rnd)"
# 사슬 확인(--verify-chain-all)은 사람 읽기 역할로 돈다(앱 역할은 삭제 기록을 못 읽음). 운영 런북처럼 hs_human_read에 든 사람 계정 하나를 만든다
printf "ALTER ROLE hs_migrator PASSWORD '%s';\nALTER ROLE hs_app PASSWORD '%s';\nCREATE ROLE homestamp LOGIN SUPERUSER PASSWORD '%s';\nCREATE ROLE hs_h_upgrade LOGIN NOINHERIT PASSWORD '%s' IN ROLE hs_human_read;\nALTER ROLE hs_h_upgrade SET role = 'hs_human_read';\n" \
  "$PW_MIG" "$PW_APP" "$PW_SEED" "$PW_HUMAN" | psqla >/dev/null
URL="jdbc:postgresql://$PGIP:5432/homestamp?sslmode=verify-full&sslrootcert=/app/certs/test-ca.crt"

printf '%s' "$URL" >"$W/mig/spring.datasource.url"
printf '%s' hs_migrator >"$W/mig/spring.datasource.username"
printf '%s' "$PW_MIG" >"$W/mig/spring.datasource.password"
printf '%s' hs_owner >"$W/mig/app.migration.owner-role"
runner_root() { docker run --rm --tmpfs /tmp:rw,mode=0755 -v "$W:$W" -v "$SEC_BASE:$SEC_BASE" -v "$SRC:$SRC:ro" $T-runner:local "$@"; }
runner_root sh "$SRC/infra/deploy/test/secrets-fixture.sh" "$SEC_BASE/migration" "$W/mig" >/dev/null || { echo "Migration 비밀 폴더 실패" >&2; exit 1; }
migrate() { # <old|new>
  for step in --migrate --apply-grants; do
    docker run --rm --user 10002:10002 --read-only --tmpfs /tmp:rw,nosuid,nodev,size=64m --cap-drop ALL \
      --security-opt no-new-privileges --mount "type=bind,src=$SEC_BASE/migration,dst=/run/secrets/homestamp-migration,readonly" \
      -e TZ=UTC $T-$1:local "$step" >"$W/out/$1$step" 2>&1 && ok "$1 이미지 $step" || bad "$1 이미지 $step ($(tail -n 2 "$W/out/$1$step"))"
  done
}
version() { q "SELECT max(version::int) FROM public.flyway_schema_history WHERE success"; }

# 앱(hs_app, local 프로필, Flyway 끔). 작업자는 local 기본 + 인자
APP_ENV=(-e TZ=UTC -e SPRING_PROFILES_ACTIVE=local -e SPRING_DOCKER_COMPOSE_ENABLED=false -e SPRING_FLYWAY_ENABLED=false
  -e "SPRING_DATASOURCE_URL=$URL" -e SPRING_DATASOURCE_USERNAME=hs_app -e "SPRING_DATASOURCE_PASSWORD=$PW_APP")
app_up() { # <old|new> <로그 이름> [앱 인자...]
  local v=$1 log=$2; shift 2
  docker run -d --name $T-app -p 127.0.0.1:$APP_PORT:8080 "${APP_ENV[@]}" $T-$v:local "$@" >/dev/null
  for _ in $(seq 1 90); do
    [ "$(curl -s -o /dev/null -w '%{http_code}' http://127.0.0.1:$APP_PORT/api/me)" = 401 ] && return 0
    docker ps -q --filter "name=^$T-app\$" | grep -q . || break
    sleep 1
  done
  docker logs $T-app >"$W/out/$log.log" 2>&1
  return 1
}
app_down() { docker logs $T-app >"$W/out/$1.log" 2>&1; docker rm -f $T-app >/dev/null 2>&1; }
errors() { grep -cE '"level":"ERROR"| ERROR ' "$W/out/$1.log"; }
oneoff() { # <old|new> <명령> → 종료 코드, 출력은 out/<이름>. 사람 읽기 역할로
  docker run --rm "${APP_ENV[@]}" -e SPRING_DATASOURCE_USERNAME=hs_h_upgrade -e "SPRING_DATASOURCE_PASSWORD=$PW_HUMAN" $T-$1:local "$2" >"$W/out/$1$2" 2>&1
}
http() { curl -s -o /dev/null -w '%{http_code}' "$@"; }

# ================= A. V38 + 옛 앱으로 데이터 만들기
migrate old
expect "옛 이미지 Migration 뒤 V38" "$(version)" 38
app_up old a-old-seed || { bad "옛 앱 기동"; exit 1; }
ok "옛 앱 기동(hs_app, V38)"
PG_CONTAINER=$T-pg PAIRS=4 READ_SIZES=30 node "$SRC/infra/load/room-seed.mjs" $APP_PORT "$W/seed" >"$W/out/seed.log" 2>&1 &&
  ok "room-seed(옛 앱 API: 회원·호실·연결·행동·수리 건)" || bad "room-seed ($(tail -n 2 "$W/out/seed.log"))"
SEED="$W/seed/room-seed.json"
pair() { python3 -c "import json,sys;print(json.load(open('$SEED'))['pairs'][$1]['$2'])"; }

# 사진 메타데이터: 짝 호실마다 수리 건 BEFORE 사진 2장(옛 앱의 가짜 사진은 DB에 남기지 않음). 키 모양은 앱과 같다
for i in 0 1 2 3; do
  room=$(pair $i room) rc=$(pair $i repair)
  for n in 1 2; do
    psqla >/dev/null <<SQL || bad "사진 행 넣기 $i-$n"
WITH k AS (SELECT gen_random_uuid() AS id, gen_random_uuid() AS up, gen_random_uuid() AS att)
, p AS (
  INSERT INTO record.photo (id, room_record_id, repair_case_id, stage, uploaded_by_side, original_key, thumb_key,
    original_sha256, thumb_sha256, size_bytes, sort_order, created_at)
  SELECT id, '$room', '$rc', 'BEFORE', 'LANDLORD',
    'photos/$room/' || up || '/attempt-' || att || '/original.jpg', 'photos/$room/' || up || '/attempt-' || att || '/thumb.jpg',
    encode(sha256(id::text::bytea), 'hex'), encode(sha256(up::text::bytea), 'hex'), 1228800, $n - 1, now()
  FROM k RETURNING id, room_record_id)
INSERT INTO state.photo_visibility (photo_id, room_record_id, created_at, version) SELECT id, room_record_id, now(), 0 FROM p;
SQL
  done
done
expect "사진 행 8개" "$(q "SELECT count(*) FROM record.photo")" 8

# 탈퇴 → 파기 대상: 짝 0의 세입자, 이어서 임대인(V38 규칙: 공동 호실은 양쪽 다 탈퇴해야 호실 한 줄 ROOM_RECORD, RoomWithdrawalService)
# 시드 회원은 비밀번호가 없어 시험 해시를 넣는다(BCrypt, 값은 출력하지 않음)
hash=$(tools htpasswd -bnBC 10 "" "$PW_USER" | tr -d ':\n')
for side in TENANT LANDLORD; do
  id=$(q "SELECT member_id FROM state.party WHERE room_record_id = '$(pair 0 room)' AND side = '$side'")
  q "UPDATE state.member SET password_hash = '{bcrypt}$hash' WHERE id = '$id'" >/dev/null # PasswordConfig: DelegatingPasswordEncoder
  tok=$(pair 0 "$( [ $side = TENANT ] && echo tenant || echo landlord )")
  expect "탈퇴 API 204(옛 앱, $side)" "$(http -X POST http://127.0.0.1:$APP_PORT/api/me/withdraw -H "Authorization: Bearer $tok" \
    -H 'Content-Type: application/json' -H "Idempotency-Key: $(uuidgen)" -d "{\"password\":\"$PW_USER\"}")" 204
done
sleep 15 # 옛 앱 작업자(아웃박스 등)가 한 판 이상 돌게
app_down a-old-seed
note "A 데이터: $(q "SELECT 'member ' || (SELECT count(*) FROM state.member) || ', room ' || (SELECT count(*) FROM state.room_record) || ', action ' || (SELECT count(*) FROM record.action) || ', photo ' || (SELECT count(*) FROM record.photo) || ', notice ' || (SELECT count(*) FROM state.notice) || ', outbox ' || (SELECT count(*) FROM state.outbox) || ', purge_target ' || (SELECT count(*) FROM state.withdrawal_purge_target) || ', deletion_log ' || (SELECT count(*) FROM log.deletion_log)")"
[ "$(q "SELECT count(*) FROM state.withdrawal_purge_target")" -gt 0 ] && ok "파기 대상 생김" || bad "파기 대상 없음"
[ "$(q "SELECT count(*) FROM state.outbox")" -gt 0 ] && ok "아웃박스 줄 있음" || bad "아웃박스 줄 없음"

# ================= B. 바꾸기 전 스냅숏
# 표마다 옛 칸 목록을 지금 정해 두고, 같은 칸으로 전후 지문을 만든다(새 칸은 보지 않음)
q "SELECT format('SELECT %L, count(*), md5(coalesce(string_agg(t::text, %L ORDER BY t::text), %L)) FROM (SELECT %s FROM %I.%I) t;',
    c.table_schema || '.' || c.table_name, '|', '', string_agg(quote_ident(c.column_name), ', ' ORDER BY c.ordinal_position), c.table_schema, c.table_name)
  FROM information_schema.columns c JOIN information_schema.tables t USING (table_schema, table_name)
  WHERE c.table_schema IN ('record', 'state', 'log') AND t.table_type = 'BASE TABLE'
  GROUP BY c.table_schema, c.table_name ORDER BY 1" >"$W/out/fingerprint.sql"
fp() { docker exec -i $T-pg psql -X -At -F ' ' -v ON_ERROR_STOP=1 -U postgres -d homestamp <"$W/out/fingerprint.sql"; }
fp >"$W/out/fp-before.txt" && ok "전 지문 $(wc -l <"$W/out/fp-before.txt" | tr -d ' ')개 표" || bad "전 지문"
grants() { q "SELECT r || ' ' || n.nspname || '.' || c.relname || ' ' || p
  FROM pg_class c JOIN pg_namespace n ON n.oid = c.relnamespace
  CROSS JOIN unnest(ARRAY['hs_app', 'hs_purge', 'hs_human_read']) r
  CROSS JOIN unnest(ARRAY['SELECT', 'INSERT', 'UPDATE', 'DELETE']) p
  WHERE n.nspname IN ('record', 'state', 'log') AND c.relkind IN ('r', 'p') AND has_table_privilege(r, c.oid, p) ORDER BY 1"; }
grants >"$W/out/grants-before.txt"
oneoff old --verify-chain-all; chain_before=$?
note "옛 이미지 --verify-chain-all 종료 $chain_before ($(grep -vE '^\s*$' "$W/out/old--verify-chain-all" | tail -n 1 | cut -c1-160))"

# ================= C. 새 이미지로 올리기
migrate new
expect "새 이미지 Migration 뒤 최고 V" "$(version)" "$(ls "$SRC/back/src/main/resources/db/migration" | sed -nE 's/^V([0-9]+)__.*/\1/p' | sort -n | tail -n 1)"

# ================= D. 전후 비교
fp >"$W/out/fp-after.txt" && ok "후 지문" || bad "후 지문"
diff "$W/out/fp-before.txt" "$W/out/fp-after.txt" >"$W/out/fp-diff.txt"
if [ -s "$W/out/fp-diff.txt" ]; then
  note "옛 칸 내용이 바뀐 표(Migration V39~ 의도와 맞춰 볼 것):"
  grep -E '^[<>]' "$W/out/fp-diff.txt" | awk '{print $2}' | sort -u | while read -r t; do
    echo "       $t 행 $(grep "^$t " "$W/out/fp-before.txt" | awk '{print $2}') → $(grep "^$t " "$W/out/fp-after.txt" | awk '{print $2}')"
  done
else
  ok "옛 칸 내용은 모든 표에서 그대로"
fi
oneoff new --verify-chain-all; chain_after=$?
note "새 이미지 --verify-chain-all 종료 $chain_after ($(grep -vE '^\s*$' "$W/out/new--verify-chain-all" | tail -n 1 | cut -c1-160))"
expect "올리기 전 해시 사슬 확인 통과(종료 0)" "$chain_before" 0
expect "올린 뒤 해시 사슬 확인 통과(종료 0)" "$chain_after" 0
grants >"$W/out/grants-after.txt"
note "권한 변화(+ 새로 생김, - 사라짐): $(diff "$W/out/grants-before.txt" "$W/out/grants-after.txt" | grep -E '^[<>]' | sed 's/^</-/;s/^>/+/' | tr '\n' ';' | cut -c1-900)"
expect "앱 역할은 삭제 기록을 직접 읽지 못함" "$(q "SELECT has_table_privilege('hs_app', 'log.deletion_log', 'SELECT')")" f

# ================= E. 새 앱
NEW_WORKERS=(--app.wait.renotify-worker.enabled=true --app.wait.unconfirmed-worker.enabled=true --app.settlement.autoclose-worker.enabled=true
  --app.opt-out-seat.worker.enabled=true --app.audit-write.worker.enabled=true)
readwrite() { # <이름 접두>
  local tok room rc part
  tok=$(pair 1 landlord) room=$(pair 1 room) rc=$(pair 1 repair) part=$(pair 1 part)
  expect "$1: 내 호실 목록 200" "$(http http://127.0.0.1:$APP_PORT/api/rooms -H "Authorization: Bearer $tok")" 200
  expect "$1: 기록 타임라인 200" "$(http http://127.0.0.1:$APP_PORT/api/rooms/$room/timeline -H "Authorization: Bearer $tok")" 200
  expect "$1: 수리 건 상세(사진 행 있는 건) 200" "$(http http://127.0.0.1:$APP_PORT/api/repair-cases/$rc -H "Authorization: Bearer $tok")" 200
  expect "$1: 하자 등록 201" "$(http -X POST http://127.0.0.1:$APP_PORT/api/rooms/$room/repair-cases -H "Authorization: Bearer $tok" \
    -H 'Content-Type: application/json' -H "Idempotency-Key: $(uuidgen)" -d "{\"roomPartId\":\"$part\",\"title\":\"업그레이드 뒤\",\"uploadTickets\":[\"fake-$(uuidgen)\"]}")" 201
  expect "$1: 탈퇴한 세입자 토큰은 거절" "$(http http://127.0.0.1:$APP_PORT/api/me -H "Authorization: Bearer $(pair 0 tenant)")" 401
}
if app_up new e-new "${NEW_WORKERS[@]}"; then
  ok "새 앱 기동(작업자 켬)"
  readwrite "새 앱"
  sleep 20
  app_down e-new
  expect "새 앱 로그 ERROR 0" "$(errors e-new)" 0
else
  bad "새 앱 기동 ($(tail -n 3 "$W/out/e-new.log"))"
fi
oneoff new --verify-chain-all; expect "새 앱 쓰기 뒤 해시 사슬 확인 통과" "$?" 0

# ================= F. 옛 앱을 새 DB에(관찰만. 되돌리기 안전 판정 아님)
if app_up old f-old-on-new; then
  note "옛 앱이 V$(version) DB에서 기동함"
  readwrite "옛 앱(새 DB)" | sed 's/^FAIL/obs /;s/^ok  /obs /'
  sleep 20
  app_down f-old-on-new
  note "옛 앱 로그 ERROR $(errors f-old-on-new)개(out/f-old-on-new.log)"
else
  note "옛 앱이 새 DB에서 기동하지 못함(out/f-old-on-new.log)"
fi

echo "통과 $passed, 실패 $failed (기록: $W/out)"
[ "$failed" -eq 0 ]
