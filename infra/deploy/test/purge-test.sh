#!/usr/bin/env bash
# purge-withdrawals.sh 실제 시험(로컬 Docker만. AWS·운영 Secret 없음). CI에서는 돌리지 않는다
#   purge-test.sh <저장소 루트> <빈 작업 폴더> <실제 이미지 태그>
#   예) docker build -t homestamp-purge-real:local back && infra/deploy/test/purge-test.sh . "$(mktemp -d)" homestamp-purge-real:local
#   필요: 이름이 homestamp-app-·homestamp-purge-로 시작하는 컨테이너가 없을 것(래퍼가 운영 이름을 그대로 씀), 포트 15200
# - 실제 이미지(back/Dockerfile + 시험 CA 파일 하나) + 실제 PostgreSQL 18.6(bootstrap_roles.sql, verify-full TLS)
# - 이미지의 --migrate·--apply-grants로 실제 스키마와 권한을 만든 뒤, hs_purge로 래퍼를 돌린다
# - 래퍼는 runner(Linux bash·flock·docker CLI·python3)에서 root로, 호스트 Docker 소켓으로 돈다
# - "활성 앱"은 같은 digest로 sleep만 하는 컨테이너다(래퍼는 이름·이미지만 본다)
# 시험 값(비밀번호)은 출력하지 않는다. 끝나면 만든 컨테이너·이미지·비밀 폴더를 지운다
# shellcheck disable=SC2016 # 작은따옴표 안 $1은 안쪽 sh가 받는다
set -uo pipefail
SRC="$(cd "${1:?저장소 루트}" && pwd -P)"
W="${2:?빈 작업 폴더}"
REAL="${3:?실제 이미지 태그}"
[ -d "$W" ] && [ -z "$(ls -A "$W")" ] || { echo "빈 폴더가 아닙니다: $W" >&2; exit 2; }
W="$(cd "$W" && pwd -P)"
T=hs-purge-test
REGISTRY_IMAGE=registry:3@sha256:82f6ff4a7f982960c8aa51617fea3aabc485df6e55cce80d22deb1de36f1bc3c
PG_IMAGE=postgres:18.6
REPO=127.0.0.1:15200/$T/app
ACTIVE=homestamp-app-blue
PURGE_C=homestamp-purge-withdrawals
PW_MIG="mig-$(od -An -tx1 -N12 /dev/urandom | tr -d ' \n')"
PW_PURGE="purge-$(od -An -tx1 -N12 /dev/urandom | tr -d ' \n')"
passed=0
failed=0
ok() { passed=$((passed + 1)); echo "ok   $1"; }
bad() { failed=$((failed + 1)); echo "FAIL $1"; }
expect() { if [ "$2" = "$3" ]; then ok "$1"; else bad "$1 (기대 $3, 실제 $2)"; fi; }

for n in homestamp-app- homestamp-purge-; do
  [ -z "$(docker ps -aq --filter "name=^$n")" ] || { echo "이미 $n* 컨테이너가 있습니다(지우지 않음)" >&2; exit 2; }
done

SEC_BASE=""
cleanup() {
  if [ -n "$SEC_BASE" ] && [ -d "$SEC_BASE" ] && docker image inspect $T-runner:local >/dev/null 2>&1; then
    docker run --rm -v "$SEC_BASE:$SEC_BASE" $T-runner:local sh -c 'rm -rf "$1"/* && chown "$2" "$1"' sh "$SEC_BASE" "$(id -u):$(id -g)" >/dev/null 2>&1
    rmdir "$SEC_BASE" 2>/dev/null
  fi
  ids="$(docker ps -aq --filter "name=^$T-") $(docker ps -aq --filter "name=^$ACTIVE\$") $(docker ps -aq --filter "name=^homestamp-app-green\$") $(docker ps -aq --filter "name=^$PURGE_C")"
  [ -z "${ids// /}" ] || docker rm -f $ids >/dev/null 2>&1
  imgs="$(docker image ls -q --filter "reference=$T-*"; docker image ls -q --filter "reference=$REPO")"
  [ -z "$imgs" ] || docker image rm -f $imgs >/dev/null 2>&1
}
trap cleanup EXIT
cleanup

SEC_BASE="$(cd "$(mktemp -d "${TMPDIR:-/tmp}/hs-purge-sec.XXXXXX")" && pwd -P)"
mkdir -p "$W/ca" "$W/pgtls" "$W/mig" "$W/purge" "$W/varlib/deploy" "$W/lock" "$W/out" "$W/oldimg"

# ---- 도구: runner(래퍼용) = deploy 시험 runner + python3·openssl
cat >"$W/ca/Dockerfile" <<'EOF'
FROM docker:29-cli@sha256:34507eb5069d8be82c95dd3b6987d4250fd5fee49b82e2509b7d7a7030740d6d
RUN apk add --no-cache bash curl util-linux-misc flock openssl python3
EOF
docker build -q -t $T-runner:local "$W/ca" >/dev/null || { echo "runner 실패" >&2; exit 1; }
tools() { docker run --rm -v "$W:$W" -w "$W" $T-runner:local "$@"; }
tools sh -c "openssl req -x509 -newkey rsa:2048 -nodes -days 2 -subj /CN=hs-purge-test-ca -keyout ca/ca.key -out ca/ca.crt 2>/dev/null"

docker run -d --name $T-registry -p 127.0.0.1:15200:5000 "$REGISTRY_IMAGE" >/dev/null
for _ in $(seq 1 10); do curl -fs http://127.0.0.1:15200/v2/ >/dev/null && break; sleep 1; done

# ---- 이미지: 실제 이미지 + 시험 CA(앱 jar 같음), 명령이 없는 옛 이미지 흉내
mkdir -p "$W/realimg"
cp "$W/ca/ca.crt" "$W/realimg/test-ca.crt"
printf 'FROM %s\nCOPY --chmod=0444 test-ca.crt /app/certs/test-ca.crt\n' "$REAL" >"$W/realimg/Dockerfile"
docker build -q -t "$REPO:real" "$W/realimg" >/dev/null && docker push -q "$REPO:real" >/dev/null || { echo "실제 이미지 푸시 실패" >&2; exit 1; }
IMG_REAL="$(docker image inspect -f '{{index .RepoDigests 0}}' "$REPO:real")"
python3 -c "import zipfile;z=zipfile.ZipFile('$W/oldimg/app.jar','w');z.writestr('BOOT-INF/classes/com/chilsuitjo/back/BackApplication.class','x');z.close()"
printf 'FROM %s\nCOPY app.jar /app/app.jar\n' "$REAL" >"$W/oldimg/Dockerfile"
docker build -q -t "$REPO:old" "$W/oldimg" >/dev/null && docker push -q "$REPO:old" >/dev/null || { echo "옛 이미지 푸시 실패" >&2; exit 1; }
IMG_OLD="$(docker image inspect -f '{{index .RepoDigests 0}}' "$REPO:old")"

# ---- 실제 PostgreSQL + TLS + Role Bootstrap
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
psqla -c "ALTER SYSTEM SET ssl = on" -c "ALTER SYSTEM SET ssl_cert_file = '/var/lib/postgresql/server.crt'" \
  -c "ALTER SYSTEM SET ssl_key_file = '/var/lib/postgresql/server.key'" >/dev/null
psqla -c "SELECT pg_reload_conf()" >/dev/null
sleep 1
docker cp "$SRC/infra/db/bootstrap_roles.sql" $T-pg:/tmp/bootstrap_roles.sql >/dev/null
docker exec $T-pg psql -X -q -U postgres -d homestamp -v owner_role=hs_owner -v migration_role=hs_migrator \
  -v app_role=hs_app -v purge_role=hs_purge -v human_role=hs_human_read -f /tmp/bootstrap_roles.sql >/dev/null 2>&1 &&
  ok "Role Bootstrap" || bad "Role Bootstrap"
printf "ALTER ROLE hs_migrator PASSWORD '%s';\nALTER ROLE hs_purge PASSWORD '%s';\n" "$PW_MIG" "$PW_PURGE" | psqla >/dev/null
URL="jdbc:postgresql://$PGIP:5432/homestamp?sslmode=verify-full&sslrootcert=/app/certs/test-ca.crt"

# ---- Migration·권한: 이미지의 일회성 명령(deploy.sh run_once와 같은 옵션)
printf '%s' "$URL" >"$W/mig/spring.datasource.url"
printf '%s' hs_migrator >"$W/mig/spring.datasource.username"
printf '%s' "$PW_MIG" >"$W/mig/spring.datasource.password"
printf '%s' hs_owner >"$W/mig/app.migration.owner-role"
runner_root() { docker run --rm --tmpfs /tmp:rw,mode=0755 -v "$W:$W" -v "$SEC_BASE:$SEC_BASE" -v "$SRC:$SRC:ro" $T-runner:local "$@"; }
runner_root sh "$SRC/infra/deploy/test/secrets-fixture.sh" "$SEC_BASE/migration" "$W/mig" >/dev/null || { echo "Migration 비밀 폴더 실패" >&2; exit 1; }
for step in --migrate --apply-grants; do
  docker run --rm --user 10002:10002 --read-only --tmpfs /tmp:rw,nosuid,nodev,size=64m --cap-drop ALL \
    --security-opt no-new-privileges --mount "type=bind,src=$SEC_BASE/migration,dst=/run/secrets/homestamp-migration,readonly" \
    -e TZ=UTC "$IMG_REAL" "$step" >"$W/out/mig$step" 2>&1 && ok "이미지 $step" || bad "이미지 $step ($(tail -n 2 "$W/out/mig$step"))"
done
expect "V 파일에 탈퇴 삭제 목록 표(state.withdrawal_purge_target)가 있음" \
  "$(psqla -At -c "SELECT to_regclass('state.withdrawal_purge_target') IS NOT NULL")" t
expect "Purge: 목록 상태 칸 UPDATE, 앱: 삭제 함수 EXECUTE 없음" \
  "$(psqla -At -c "SELECT has_column_privilege('hs_purge','state.withdrawal_purge_target','status','UPDATE')
    AND NOT has_function_privilege('hs_app','state.purge_withdrawn_room(uuid, timestamptz)','EXECUTE')
    AND has_function_privilege('hs_purge','state.purge_withdrawn_room(uuid, timestamptz)','EXECUTE')")" t

# ---- Purge 비밀 폴더(운영 모양: 10003 0500, 파일 세 개 10003 0400)
SECP=$SEC_BASE/purge
purge_secrets() { # [비밀번호] [추가 파일]
  printf '%s' "$URL" >"$W/purge/spring.datasource.url"
  printf '%s' hs_purge >"$W/purge/spring.datasource.username"
  printf '%s' "${1:-$PW_PURGE}" >"$W/purge/spring.datasource.password"
  runner_root sh -c 'rm -rf "$1" && mkdir -m 0700 "$1" && cp "$2"/spring.datasource.* "$1"/ &&
    if [ -n "$3" ]; then echo x >"$1/$3"; fi && chown -R 10003:10003 "$1" && chmod 0400 "$1"/* && chmod 0500 "$1"' \
    sh "$SECP" "$W/purge" "${2:-}"
}
purge_secrets

# ---- 래퍼 실행: runner 안 root, 기록·잠금 폴더는 작업 폴더에(시험 사이에 남음)
active() { # 이미지
  docker rm -f $ACTIVE >/dev/null 2>&1
  docker run -d --name $ACTIVE --entrypoint sleep "$1" infinity >/dev/null
}
wrap() { # 출력 파일 이름, 래퍼에 줄 환경 변수...
  local name=$1
  shift
  docker run --rm --name $T-wrap -v /var/run/docker.sock:/var/run/docker.sock -v "$SRC:$SRC:ro" -v "$SEC_BASE:$SEC_BASE" \
    -v "$W/varlib:/var/lib/homestamp" -v "$W/lock:/run/lock" -e PURGE_SECRETS_DIR="$SECP" "${@/#/-e}" \
    $T-runner:local bash "$SRC/infra/deploy/purge-withdrawals.sh" >"$W/out/$name.out" 2>"$W/out/$name.err"
  echo $?
}
hist_last() { tail -n 1 "$W/varlib/purge/history.jsonl" 2>/dev/null; }
target() { # 탈퇴 시각 간격 → 없는 호실을 가리키는 목록 줄(함수가 NOT_FOUND로 끝냄)
  psqla -At -c "INSERT INTO state.withdrawal_purge_target (id, member_id, room_record_id, target_kind, target_id, withdrawn_at, created_at)
    SELECT r, gen_random_uuid(), r, 'ROOM_RECORD', r, now() - interval '$1', now() FROM (SELECT gen_random_uuid() AS r) x RETURNING id"
}
pending() { psqla -At -c "SELECT count(*) FROM state.withdrawal_purge_target WHERE status = 'PENDING'"; }

echo "== P. 정상"
active "$IMG_REAL"
expect "P1 대상 0건 → 0" "$(wrap p1)" 0
grep -qE '^purge-withdrawals deleted=0 .* overdue=0$' "$W/out/p1.out" && ok "P1 결과 한 줄" || bad "P1 결과 줄: $(cat "$W/out/p1.out")"
hist_last | grep -q '"exit_code":0' && ok "P1 history.jsonl" || bad "P1 기록: $(hist_last)"
[ -s "$W/varlib/purge/last-success" ] && ok "P1 last-success" || bad "P1 last-success 없음"
[ -z "$(docker ps -aq --filter "name=^$PURGE_C\$")" ] && ok "P1 일회성 컨테이너 지움" || bad "P1 컨테이너 남음"
t1=$(target '1 day')
expect "P2 기한 안 대상(없는 호실) → 0" "$(wrap p2)" 0
expect "P2 목록 줄 DONE·NOT_FOUND" "$(psqla -At -c "SELECT status || ',' || outcome FROM state.withdrawal_purge_target WHERE id = '$t1'")" DONE,NOT_FOUND
grep -q 'not_found=1' "$W/out/p2.out" && ok "P2 결과 줄 not_found=1" || bad "P2 결과 줄: $(cat "$W/out/p2.out")"
cp "$W/varlib/purge/last-success" "$W/out/ls.before"
target '10 days' >/dev/null
rc=$(wrap p3)
expect "P3 기한 넘긴 대상도 지우고 종료 5" "$rc" 5
expect "P3 남은 PENDING 0" "$(pending)" 0
cmp -s "$W/varlib/purge/last-success" "$W/out/ls.before" && ok "P3 종료 5는 last-success를 바꾸지 않음" || bad "P3 last-success 바뀜"

echo "== Q. 거절"
expect "Q1 활성 앱 이미지에 명령 없음 → 66" "$(active "$IMG_OLD"; wrap q1)" 66
docker ps -a --format '{{.Names}}' | grep -q "^$PURGE_C" && bad "Q1 검사용 컨테이너 남음" || ok "Q1 검사·실행 컨테이너 없음"
active "$IMG_REAL"
docker run -d --name homestamp-app-green --entrypoint sleep "$IMG_REAL" infinity >/dev/null
expect "Q2 활성 앱 둘 → 66" "$(wrap q2)" 66
docker rm -f homestamp-app-green >/dev/null
purge_secrets "" extra-file
expect "Q3 비밀 폴더에 다른 파일 → 65" "$(wrap q3)" 65
purge_secrets
runner_root chmod 0440 "$SECP/spring.datasource.password"
expect "Q4 파일 권한 0440 → 65" "$(wrap q4)" 65
purge_secrets
echo '{}' >"$W/varlib/deploy/in-progress.json"
expect "Q5 끝나지 않은 배포 기록 → 67" "$(wrap q5)" 67
rm -f "$W/varlib/deploy/in-progress.json"
docker run -d --rm --name $T-holder -v "$W/lock:/run/lock" $T-runner:local sh -c 'exec 9>>/run/lock/homestamp-deploy.lock; flock 9; sleep 30' >/dev/null
sleep 1
expect "Q6 배포 잠금 쥠 → 대기 제한 뒤 67" "$(wrap q6 PURGE_LOCK_WAIT=2)" 67
docker rm -f $T-holder >/dev/null
purge_secrets wrong-password
rc=$(wrap q7 PURGE_RETRIES=1 PURGE_RETRY_GAP=1)
expect "Q7 비밀번호 틀림 → 3(다시 시도 뒤)" "$rc" 3
hist_last | grep -q '"attempts":2' && ok "Q7 시도 2번 기록" || bad "Q7 기록: $(hist_last)"
purge_secrets

echo "== R. 제한 시간·중단(목록 표를 잠가 명령을 붙잡음)"
lock_table() { docker exec -d $T-pg psql -X -U postgres -d homestamp -c "BEGIN; LOCK TABLE state.withdrawal_purge_target IN ACCESS EXCLUSIVE MODE; SELECT pg_sleep($1); COMMIT;"; sleep 1; }
target '1 day' >/dev/null
lock_table 40
expect "R1 제한 시간 넘김 → 68" "$(wrap r1 PURGE_TIMEOUT=8)" 68
[ -z "$(docker ps -q --filter "name=^$PURGE_C\$")" ] && ok "R1 컨테이너 멈춤" || bad "R1 컨테이너가 돌고 있음"
expect "R1 대상은 PENDING 그대로" "$(pending)" 1
psqla -c "SELECT pg_terminate_backend(pid) FROM pg_stat_activity WHERE query LIKE 'BEGIN; LOCK TABLE%'" >/dev/null
lock_table 40
( sleep 6; docker kill --signal TERM $T-wrap >/dev/null 2>&1 ) &
rc=$(wrap r2)
wait
expect "R2 중단 신호 → 68" "$rc" 68
[ -z "$(docker ps -q --filter "name=^$PURGE_C\$")" ] && ok "R2 컨테이너 멈춤" || bad "R2 컨테이너가 돌고 있음"
hist_last | grep -q '"result":"interrupted"' && ok "R2 중단 기록" || bad "R2 기록: $(hist_last)"
psqla -c "SELECT pg_terminate_backend(pid) FROM pg_stat_activity WHERE query LIKE 'BEGIN; LOCK TABLE%'" >/dev/null
expect "R3 잠금 풀린 뒤 다시 돌리면 0" "$(wrap r3)" 0
expect "R3 남은 PENDING 0" "$(pending)" 0

echo "== I. 컨테이너 조회 실패·경고·시작 실패·응답 없음에도 멈춤을 확인할 때까지 배포 잠금을 쥔다(#791·#795 리뷰)"
# runner 안에서만 docker를 감싼다. /flag의 파일로 고장을 고른다(실제 docker는 그대로)
#   on: 'container inspect' 실패(데몬 응답 없음 흉내)   warn: 성공하면서 stderr에 경고
#   hang: 'container inspect'가 30초 멈춤
#   startfail: 'start'가 컨테이너를 띄운 뒤 실패로 답함   createfail: 'create'가 컨테이너를 만든 뒤 실패로 답함
#   nostop: 'stop'·'kill'이 아무것도 안 하고 성공으로 답함  nosetsid: 감시를 띄우는 setsid가 바로 실패
mkdir -p "$W/shim" "$W/flag"
cat >"$W/shim/docker" <<'SHIM'
#!/bin/sh
# on·hang은 파기 컨테이너 조회에만 건다(활성 앱 조회는 그대로라 래퍼가 파기 컨테이너 판정까지 간다)
if [ "$1" = container ] && [ "$2" = inspect ]; then
  case "$*" in *homestamp-purge-withdrawals*)
    if [ -e /flag/hang ]; then exec sleep 30; fi
    if [ -e /flag/on ]; then echo "Cannot connect to the Docker daemon (test)" >&2; exit 1; fi
  esac
  if [ -e /flag/warn ]; then
    /usr/local/bin/docker "$@"
    rc=$?
    echo "WARNING: test warning on stderr" >&2
    exit $rc
  fi
fi
if { [ "$1" = stop ] || [ "$1" = kill ]; } && [ -e /flag/nostop ]; then exit 0; fi
# createfail은 파기 컨테이너 만들기에만 건다(이미지 검사용 -probe 컨테이너는 그대로)
if { [ "$1" = start ] && [ -e /flag/startfail ]; } ||
  { [ "$1" = create ] && [ -e /flag/createfail ] && case " $* " in *" --name homestamp-purge-withdrawals "*) true ;; *) false ;; esac; }; then
  /usr/local/bin/docker "$@" >/dev/null 2>&1
  echo "error during connect (test)" >&2
  exit 1
fi
exec /usr/local/bin/docker "$@"
SHIM
cat >"$W/shim/setsid" <<'SHIM'
#!/bin/sh
[ -e /flag/nosetsid ] && exit 1
exec /usr/bin/setsid "$@"
SHIM
chmod 755 "$W/shim/docker" "$W/shim/setsid"
lock_free() { docker run --rm -v "$W/lock:/run/lock" $T-runner:local flock -n /run/lock/homestamp-deploy.lock true >/dev/null 2>&1; }
purge_running() { [ -n "$(docker ps -q --filter "name=^$PURGE_C\$")" ]; }
unlock_table() { psqla -c "SELECT pg_terminate_backend(pid) FROM pg_stat_activity WHERE query LIKE 'BEGIN; LOCK TABLE%'" >/dev/null; }
wait_free() { for _ in $(seq 1 30); do lock_free && { echo yes; return; }; sleep 1; done; echo no; }
# 감싼 docker로 래퍼를 띄우고(runner는 끝난 뒤에도 남겨 감시 프로세스가 살아 있게), 종료 코드를 /flag/rc에 적는다
wrapi_start() { # 래퍼에 더 줄 docker run 인자(-e …)
  rm -f "$W/flag/rc"
  docker rm -f $T-wrapi >/dev/null 2>&1
  docker run -d --name $T-wrapi -v /var/run/docker.sock:/var/run/docker.sock -v "$SRC:$SRC:ro" -v "$SEC_BASE:$SEC_BASE" \
    -v "$W/varlib:/var/lib/homestamp" -v "$W/lock:/run/lock" -v "$W/shim:/shim:ro" -v "$W/flag:/flag" \
    -e PURGE_SECRETS_DIR="$SECP" -e PURGE_TIMEOUT=8 -e PURGE_INSPECT_TIMEOUT=2 \
    -e PATH=/shim:/usr/local/sbin:/usr/local/bin:/usr/sbin:/usr/bin:/sbin:/bin "$@" \
    $T-runner:local bash -c "bash $SRC/infra/deploy/purge-withdrawals.sh ${WRAPI_OUT:->/dev/null 2>&1}; echo \${PIPESTATUS[0]} >/flag/rc; sleep 180" >/dev/null
}
wrapi_rc() { for _ in $(seq 1 120); do [ -s "$W/flag/rc" ] && break; sleep 1; done; cat "$W/flag/rc" 2>/dev/null; }
wait_purge_up() { for _ in $(seq 1 60); do purge_running && return; sleep 1; done; }

# I1~I3: 실행 중 조회 실패 → 제한 시간 → 멈춤 확인 못 함 → 잠금 유지 → 조회 회복(멈춤) → 잠금 해제
target '1 day' >/dev/null
lock_table 90
wrapi_start
wait_purge_up
touch "$W/flag/on"
expect "I1 조회 실패 중 제한 시간 → 68" "$(wrapi_rc)" 68
purge_running && bad "I1 컨테이너가 돌고 있음" || ok "I1 컨테이너는 실제로 멈춤(stop·kill 진행)"
lock_free && bad "I1 조회 실패 동안 배포 잠금이 풀림" || ok "I1 멈춤을 확인할 때까지 배포 잠금을 쥠"
rm -f "$W/flag/on"
expect "I2 조회가 돌아와 멈춤이 확인되면 잠금을 놓음" "$(wait_free)" yes
unlock_table
expect "I3 멈춘 이전 컨테이너를 지우고 다시 돌리면 0" "$(wrap i3)" 0

# I4: 조회 실패 중 컨테이너가 밖에서 지워짐 → 조회 회복 때 '없음'으로 확인되면 잠금 해제(gone 경로)
target '1 day' >/dev/null
lock_table 90
wrapi_start
wait_purge_up
touch "$W/flag/on"
expect "I4 조회 실패 중 제한 시간 → 68" "$(wrapi_rc)" 68
lock_free && bad "I4 조회 실패 동안 배포 잠금이 풀림" || ok "I4 잠금을 쥠"
docker rm -f "$PURGE_C" >/dev/null 2>&1
rm -f "$W/flag/on"
expect "I4 컨테이너가 없어진 것이 확인되면 잠금을 놓음" "$(wait_free)" yes
unlock_table

# I5: 시작 전 이전 컨테이너 상태를 조회하지 못하면 띄우지 않고 68, 상태를 알 때까지 잠금은 감시가 쥔다
touch "$W/flag/on"
wrapi_start
expect "I5 시작 전 상태 조회 실패 → 68" "$(wrapi_rc)" 68
purge_running && bad "I5 컨테이너를 띄움" || ok "I5 컨테이너를 띄우지 않음"
lock_free && bad "I5 상태를 모르는데 잠금이 풀림" || ok "I5 상태를 알 때까지 잠금을 쥠"
rm -f "$W/flag/on"
expect "I5 없음이 확인되면 잠금 해제" "$(wait_free)" yes

# I5b: 이전 래퍼가 죽고 컨테이너만 돌고 있음(SIGKILL 흉내) → 띄우지 않고 68, 그 컨테이너가 멈출 때까지 잠금 유지
docker run -d --name "$PURGE_C" $T-runner:local sleep 300 >/dev/null
wrapi_start
expect "I5b 이전 컨테이너가 돎 → 68" "$(wrapi_rc)" 68
lock_free && bad "I5b 이전 컨테이너가 도는데 잠금이 풀림" || ok "I5b 이전 컨테이너가 멈출 때까지 잠금을 쥠"
docker stop -t 1 "$PURGE_C" >/dev/null
expect "I5b 이전 컨테이너가 멈추면 잠금 해제" "$(wait_free)" yes
docker rm -f "$PURGE_C" >/dev/null 2>&1

# I6: 조회가 성공하면서 stderr에 경고를 내도 '돌고 있음'을 놓치지 않는다(정상 끝까지 기다려 0)
t6=$(target '1 day')
touch "$W/flag/warn"
wrapi_start
expect "I6 stderr 경고가 섞여도 끝까지 기다려 0" "$(wrapi_rc)" 0
expect "I6 대상 DONE" "$(psqla -At -c "SELECT status FROM state.withdrawal_purge_target WHERE id = '$t6'")" DONE
rm -f "$W/flag/warn"
expect "I6 잠금 해제" "$(wait_free)" yes

# I7: docker start가 컨테이너를 띄우고도 실패로 답함 → 멈춤을 확인한 뒤에만 68로 끝남
target '1 day' >/dev/null
lock_table 90
touch "$W/flag/startfail"
wrapi_start
expect "I7 시작 실패 응답 → 68" "$(wrapi_rc)" 68
rm -f "$W/flag/startfail"
purge_running && bad "I7 띄워진 컨테이너가 남아 돎" || ok "I7 띄워진 컨테이너를 멈춤"
expect "I7 멈춤 확인 뒤 잠금 해제" "$(wait_free)" yes
unlock_table

# I7b: docker create가 만들고도 실패로 답함 → 시작하지 않고 지운 뒤 68
touch "$W/flag/createfail"
wrapi_start
expect "I7b 만들기 실패 응답 → 68" "$(wrapi_rc)" 68
rm -f "$W/flag/createfail"
expect "I7b 만들어진 컨테이너를 지움" "$(docker ps -aq --filter "name=^$PURGE_C\$" | wc -l | tr -d ' ')" 0
expect "I7b 잠금 해제" "$(wait_free)" yes

# I8: 조회가 응답 없이 멈춤(hang) → 조회 제한 시간으로 빠져나와 68, 멈춤 확인 전까지 잠금 유지
target '1 day' >/dev/null
lock_table 120
wrapi_start
wait_purge_up
touch "$W/flag/hang"
t8=$SECONDS
expect "I8 조회가 멈춰도 제한 시간 뒤 68로 끝남" "$(wrapi_rc)" 68
[ $((SECONDS - t8)) -le 60 ] && ok "I8 60초 안에 끝남($((SECONDS - t8))초)" || bad "I8 조회 제한이 듣지 않음($((SECONDS - t8))초)"
lock_free && bad "I8 조회가 멈춘 동안 잠금이 풀림" || ok "I8 잠금을 쥠"
rm -f "$W/flag/hang"
expect "I8 조회가 돌아오면 잠금 해제" "$(wait_free)" yes
purge_running && bad "I8 컨테이너가 돌고 있음" || ok "I8 컨테이너 멈춤"
unlock_table

# I10: 멈추는 중에 INT·TERM·HUP이 거듭 와도 감시 없이 끝나지 않는다(멈춤 실패·조회 멈춤 흉내, 컨테이너는 계속 돎)
sig() { docker exec $T-wrapi pkill "-$1" -f '^bash /[^ ]*/purge-withdrawals\.sh$' >/dev/null 2>&1; }
target '1 day' >/dev/null
lock_table 120
wrapi_start -e PURGE_TIMEOUT=300
wait_purge_up
touch "$W/flag/hang" "$W/flag/nostop"
sig INT; sleep 1; sig INT; sleep 1; sig TERM; sleep 1; sig HUP
expect "I10 거듭된 신호에도 68로 끝남" "$(wrapi_rc)" 68
expect "I10 기록은 interrupted" "$(tail -1 "$W/varlib/purge/history.jsonl" | grep -c '"result":"interrupted"')" 1
# 컨테이너는 앱의 DB 잠금 대기 제한으로 스스로 끝날 수 있다. 조회가 멈춘 동안(상태 모름) 잠금을 쥐는지만 본다
lock_free && bad "I10 상태를 모르는데 배포 잠금이 풀림" || ok "I10 감시가 잠금을 쥠"
rm -f "$W/flag/hang" "$W/flag/nostop"
unlock_table
expect "I10 컨테이너가 끝나면 잠금 해제" "$(wait_free)" yes

# I11: 감시를 띄우지 못하면(인계 확인 실패) 래퍼가 직접 기다리며 잠금을 쥔다
target '1 day' >/dev/null
lock_table 90
wrapi_start
wait_purge_up
touch "$W/flag/on" "$W/flag/nosetsid"
sleep 25
expect "I11 인계 실패 때 래퍼가 끝나지 않음" "$(cat "$W/flag/rc" 2>/dev/null)" ""
lock_free && bad "I11 감시 없이 잠금이 풀림" || ok "I11 래퍼가 잠금을 쥠"
rm -f "$W/flag/on" "$W/flag/nosetsid"
expect "I11 멈춤 확인 뒤 68로 끝남" "$(wrapi_rc)" 68
expect "I11 잠금 해제" "$(wait_free)" yes
unlock_table

# I12: 출력 파이프가 먼저 닫힌 채(SSM 끊김 흉내) 중단 신호 → SIGPIPE로 죽지 않고 감시를 남긴다
target '1 day' >/dev/null
lock_table 120
WRAPI_OUT='2>&1 | true' wrapi_start -e PURGE_TIMEOUT=300
wait_purge_up
touch "$W/flag/hang"
# 파이프 안 명령은 SIGINT가 무시된 채 시작될 수 있어(셸 규칙) 끊김에 따라오는 TERM으로 보낸다
sig TERM
expect "I12 파이프가 끊겨도 68로 끝남" "$(wrapi_rc)" 68
lock_free && bad "I12 상태를 모르는데 잠금이 풀림" || ok "I12 감시가 잠금을 쥠"
rm -f "$W/flag/hang"
unlock_table
expect "I12 잠금 해제" "$(wait_free)" yes
expect "I 준비 표시 파일이 남지 않음" "$(docker run --rm -v "$W/varlib:/v:ro" $T-runner:local sh -c 'ls -a /v/purge | grep -c "^watch-ready\." || true')" 0
docker rm -f $T-wrapi >/dev/null 2>&1
expect "I9 정리 뒤 다시 돌리면 0" "$(wrap i9)" 0

echo "== U. 한 대상만 실패(시험 DB 전용 트리거가 그 줄의 완료 표시를 거절)"
cp "$W/varlib/purge/last-success" "$W/out/ls.before"
t8=$(target '1 day')
psqla -c "CREATE FUNCTION public.hs_test_reject() RETURNS trigger LANGUAGE plpgsql AS \$\$ BEGIN
  IF NEW.id = '$t8' THEN RAISE EXCEPTION 'test reject'; END IF; RETURN NEW; END \$\$;
  CREATE TRIGGER hs_test_reject BEFORE UPDATE ON state.withdrawal_purge_target FOR EACH ROW EXECUTE FUNCTION public.hs_test_reject();" >/dev/null
expect "U1 한 대상 실패 → 4" "$(wrap u1)" 4
grep -qE 'failed=1 remaining=1 ' "$W/out/u1.out" && ok "U1 결과 줄 failed=1 remaining=1" || bad "U1 결과 줄: $(cat "$W/out/u1.out")"
cmp -s "$W/varlib/purge/last-success" "$W/out/ls.before" && ok "U1 종료 4는 last-success를 바꾸지 않음" || bad "U1 last-success 바뀜"
expect "U1 실패한 대상은 PENDING 그대로" "$(pending)" 1
psqla -c "DROP TRIGGER hs_test_reject ON state.withdrawal_purge_target; DROP FUNCTION public.hs_test_reject();" >/dev/null
expect "U2 원인을 없앤 뒤 다시 → 0" "$(wrap u2)" 0
expect "U2 남은 PENDING 0" "$(pending)" 0

echo "== V. 런북 '실행 뒤 확인' SQL이 사람 읽기 역할 권한으로 실제 스키마에서 돈다(읽기 전용, SET ROLE로 슈퍼유저 권한을 버림)"
psqla -c "SET ROLE hs_human_read" -c "SELECT email FROM state.member LIMIT 0" >/dev/null 2>&1 &&
  bad "V0 사람 읽기 역할이 회원 이메일 칸을 읽음(SET ROLE이 권한을 안 바꿈)" || ok "V0 사람 읽기 역할은 회원 이메일 칸 거절"
awk '/^## 실행 뒤 확인/{f=1} /^## 복구와의 관계/{f=0} f&&/^ *```sql/{g=1;next} g&&/^ *```/{g=0;next} g' "$SRC/docs/runbooks/탈퇴-파기-실행.md" >"$W/out/runbook.sql"
expect "V1 런북 SQL 블록에 사진 키 조회 포함" "$(grep -c 'FROM record.photo' "$W/out/runbook.sql")" 1
[ -s "$W/out/runbook.sql" ] || bad "V1 런북 SQL 못 찾음"
{ echo "SET default_transaction_read_only = on;"; echo "SET ROLE hs_human_read;"; cat "$W/out/runbook.sql"; } |
  docker exec -i $T-pg psql -X -q -v ON_ERROR_STOP=1 -U postgres -d homestamp \
    -v room="$(od -An -tx1 -N16 /dev/urandom | tr -d ' \n' | sed -E 's/(.{8})(.{4})(.{4})(.{4})(.{12})/\1-\2-\3-\4-\5/')" -v started="$(date -u -d '-1 hour' '+%F %T' 2>/dev/null || date -u -v-1H '+%F %T')" -v finished="$(date -u '+%F %T')" >"$W/out/runbook.res" 2>&1 &&
  ok "V1 런북 SQL 오류 없음" || bad "V1 런북 SQL: $(grep -m1 ERROR "$W/out/runbook.res")"

echo "== S. 새는 것"
grep -rqF -e "$PW_PURGE" -e "$PW_MIG" -e "wrong-password" "$W/out" "$W/varlib" && bad "출력·기록에 비밀번호" || ok "출력·기록에 비밀번호 없음"
grep -rqF "jdbc:postgresql" "$W/out"/*.out "$W/out"/*.err "$W/varlib" && bad "출력·기록에 JDBC 주소" || ok "출력·기록에 JDBC 주소 없음"

echo "통과 $passed, 실패 $failed"
[ "$failed" -eq 0 ]
