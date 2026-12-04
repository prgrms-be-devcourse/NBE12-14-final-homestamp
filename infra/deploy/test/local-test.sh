#!/usr/bin/env bash
# deploy.sh 로컬 격리 시험. AWS·EC2·운영 nginx 없음. 빈 작업 폴더를 인자로 준다.
#   mkdir -p /tmp/hs-deploy-work && infra/deploy/test/local-test.sh /tmp/hs-deploy-work
# - 이름이 hs-deploy-test- 로 시작하는 컨테이너·이미지·네트워크만 만들고 끝나면 지운다(포트 15000·18081·18082·18089·18090,
#   지표 포트는 시험 다리 네트워크 10.250.77.1의 19091·19092)
# - deploy.sh는 Linux 컨테이너(bash·util-linux flock·curl·docker CLI)에서 호스트 Docker 소켓으로 돈다
# - 가짜 앱 이미지는 시험용 로컬 레지스트리에 올려 운영처럼 digest로 받는다
# - nginx 전환은 가짜 전환기(test 안의 작은 nginx + upstream 파일)로 흉내 낸다. 실제 switch-upstream.sh는 #204
# macOS 기본 bash 3.2에서도 돌도록 쓴다.
# shellcheck disable=SC2154  # IMG_<이름>은 build()가 printf -v로 만든다
set -uo pipefail

W="${1:?빈 작업 폴더를 주세요}"
[ -d "$W" ] && [ -z "$(ls -A "$W")" ] || { echo "빈 폴더가 아닙니다: $W" >&2; exit 2; }
W="$(cd "$W" && pwd -P)"
DIR="$(cd "$(dirname "$0")/.." && pwd -P)"
T=hs-deploy-test
NGINX_IMAGE=nginx:1.28-alpine@sha256:a8b39bd9cf0f83869a2162827a0caf6137ddf759d50a171451b335cecc87d236
REGISTRY_IMAGE=registry:3@sha256:82f6ff4a7f982960c8aa51617fea3aabc485df6e55cce80d22deb1de36f1bc3c
REPO=127.0.0.1:15000/$T/app
CANARY="CANARY-$(od -An -tx1 -N8 /dev/urandom | tr -d ' \n')"
passed=0
failed=0

ok() { passed=$((passed + 1)); echo "ok   $1"; }
bad() { failed=$((failed + 1)); echo "FAIL $1"; }
expect() { if [ "$2" = "$3" ]; then ok "$1"; else bad "$1 (기대 $3, 실제 $2)"; fi; }

# Migration 비밀 폴더는 운영처럼 root 0755 상위 + 10002 0500 폴더로 만든다(secrets-fixture.sh, runner 안 root).
# 상위 경로가 runner 안에서 root 소유로 보이도록 작업 폴더 밖 새 폴더를 쓴다. 끝나면 runner로 비우고 지운다
SEC_BASE=""
cleanup() {
  if [ -n "$SEC_BASE" ] && [ -d "$SEC_BASE" ] && docker image inspect $T-runner:local >/dev/null 2>&1; then
    docker run --rm -v "$SEC_BASE:$SEC_BASE" $T-runner:local sh -c 'rm -rf "$1"/* && chown "$2" "$1"' sh "$SEC_BASE" "$(id -u):$(id -g)" >/dev/null 2>&1
    rmdir "$SEC_BASE" 2>/dev/null
  fi
  ids="$(docker ps -aq --filter "name=^$T-")"
  [ -z "$ids" ] || docker rm -f $ids >/dev/null 2>&1
  docker network rm $T-metrics >/dev/null 2>&1
  imgs="$(docker image ls -q --filter "reference=$T-*" ; docker image ls -q --filter "reference=$REPO")"
  [ -z "$imgs" ] || docker image rm -f $imgs >/dev/null 2>&1
}
trap cleanup EXIT
cleanup

# ---- 준비
mkdir -p "$W/secrets" "$W/upstream" "$W/flags" "$W/bin" "$W/state" "$W/lock" "$W/out"
for f in spring.datasource.url spring.datasource.username spring.datasource.password app.migration.owner-role; do
  printf '%s-%s' "$CANARY" "$f" >"$W/secrets/$f"
  chmod 0644 "$W/secrets/$f"
done

docker run -d --name $T-registry -p 127.0.0.1:15000:5000 "$REGISTRY_IMAGE" >/dev/null
docker build -q -t $T-runner:local "$DIR/test/runner" >/dev/null || { echo "runner 이미지 빌드 실패" >&2; exit 1; }
SEC_BASE="$(cd "$(mktemp -d "${TMPDIR:-/tmp}/hs-deploy-sec.XXXXXX")" && pwd -P)"
SEC=$SEC_BASE/migration

build() { # 이름 [build-arg...] → 변수 IMG_<이름>에 digest 참조
  local name=$1
  shift
  local args=()
  for a in "$@"; do args+=(--build-arg "$a"); done
  docker build -q --build-arg "BASE_IMAGE=$NGINX_IMAGE" "${args[@]}" -t "$REPO:$name" "$DIR/test/mock-app" >/dev/null &&
    docker push -q "$REPO:$name" >/dev/null || { echo "mock $name 빌드·푸시 실패" >&2; exit 1; }
  printf -v "IMG_$name" '%s' "$(docker image inspect -f '{{index .RepoDigests 0}}' "$REPO:$name")"
}
for _ in 1 2 3 4 5 6 7 8 9 10; do curl -fs http://127.0.0.1:15000/v2/ >/dev/null && break; sleep 1; done
build v1 VERSION=v1
build v2 VERSION=v2
build v3 VERSION=v3
build migfail VERSION=migfail MIGRATE_EXIT=1
build grantfail VERSION=grantfail GRANTS_EXIT=1
build crash VERSION=crash CRASH=1
build unhealthy VERSION=unhealthy HEALTH_CODE=503 HEALTH_STATUS=DOWN
build api503 VERSION=api503 API_CODE=503
build slow VERSION=slow MIGRATE_SLEEP=6
build slow2 VERSION=slow2 MIGRATE_SLEEP=10
build api404 VERSION=api404 API_CODE=404
build hang VERSION=hang MIGRATE_SLEEP=60
build oldimg VERSION=oldimg GRANTS_WEB=1
build hz1 VERSION=hz1 HEALTH_PATH=/healthz
build hz2 VERSION=hz2 HEALTH_PATH=/healthz
build hzdown VERSION=hzdown HEALTH_PATH=/healthz HEALTH_CODE=503 HEALTH_STATUS=DOWN

cat >"$W/edge.conf" <<'EOF'
pid /tmp/edge.pid;
events {}
http {
  access_log off;
  include /edge/upstream/upstream.conf;
  # 실제 nginx(infra/nginx)와 같은 확인 헤더 계약
  map $remote_addr $homestamp_upstream_probe { 127.0.0.1 $upstream_addr; default ""; }
  server {
    listen 127.0.0.1:18090;
    location /api/ {
      proxy_pass http://homestamp_app; proxy_next_upstream off;
      proxy_hide_header X-Homestamp-Upstream;
      add_header X-Homestamp-Upstream $homestamp_upstream_probe always;
      # 실제 nginx처럼 앱에 연결하지 못하면 nginx가 503(API 점검 주소도 이 길, 실제 nginx 확인은 infra/nginx/test)
      error_page 502 503 504 = @api_unavailable;
    }
    location @api_unavailable {
      add_header X-Homestamp-Upstream $homestamp_upstream_probe always;
      return 503 '{"status":503}';
    }
  }
}
EOF
# 가짜 전환기: #204 switch-upstream.sh와 같은 약속(주소 하나, 실패하면 이전 파일로 되돌리고 0이 아닌 값)
cat >"$W/bin/switch" <<EOF
#!/usr/bin/env bash
set -euo pipefail
addr=\$1
[[ \$addr =~ ^127\.0\.0\.1:[0-9]+\$ ]] || exit 2
if [[ -e $W/flags/switch-fail-to && "\$(cat $W/flags/switch-fail-to)" == "\$addr" ]]; then echo "mock: 이 주소로 전환 실패" >&2; exit 1; fi
conf=$W/upstream/upstream.conf
had=0; if [[ -f \$conf ]]; then cp "\$conf" "\$conf.prev"; had=1; fi
restore() { if ((had)); then mv "\$conf.prev" "\$conf"; else rm -f "\$conf"; fi; }
printf 'upstream homestamp_app {\n  server %s;\n  keepalive 8;\n}\n' "\$addr" >"\$conf.tmp"
mv "\$conf.tmp" "\$conf"
if [[ -e $W/flags/switch-test-fail ]]; then restore; echo "mock: nginx -t 실패" >&2; exit 1; fi
if ! docker container inspect $T-edge >/dev/null 2>&1; then
  docker run -d --name $T-edge --network host -v $W/edge.conf:/etc/nginx/nginx.conf:ro \\
    -v $W/upstream:/edge/upstream:ro $NGINX_IMAGE >/dev/null
else
  docker exec $T-edge nginx -t -q || { restore; exit 1; }
  if [[ -e $W/flags/switch-reload-fail ]]; then restore; echo "mock: reload 실패" >&2; exit 1; fi
  # reload가 아직 반영되지 않은 nginx 흉내: 파일만 바꾸고 0(이전 앱이 계속 답함)
  if [[ -e $W/flags/switch-no-reload ]]; then exit 0; fi
  docker exec $T-edge nginx -s reload
fi
sleep 1
EOF
chmod 0755 "$W/bin/switch"

# docker CLI 덮개(점검 경로의 멈춤 실패·상태 확인 실패 흉내). 깃발이 없으면 그대로 넘긴다.
# 깃발은 그 뒤에 쓴 점검 기록이 있을 때만(점검에 들어간 뒤의 호출만) 실패한다
mkdir -p "$W/shim"
cat >"$W/shim/docker" <<EOF
#!/bin/bash
# 호출 순서 기록(계획된 점검 배포: 이전 앱 멈춤 확인 → Migration 순서를 본다)
printf '%s\n' "\$*" >>$W/calls.log
after() { [[ -e \$1 && -e $W/state/maintenance.json && $W/state/maintenance.json -nt \$1 ]]; }
if [[ \$1 == stop ]]; then for a in "\$@"; do after "$W/flags/stop-fail-\$a" && { echo "mock: docker stop 실패" >&2; exit 1; }; done; fi
# stop-fail-always-: 점검과 상관없이 docker stop만 실패(앱은 계속 돈다)
if [[ \$1 == stop ]]; then for a in "\$@"; do [[ -e "$W/flags/stop-fail-always-\$a" ]] && { echo "mock: docker stop 실패" >&2; exit 1; }; done; fi
if [[ \$1 == container && \$2 == inspect && "\$*" == *'{{.State.Running}}'* ]]; then
  for a in "\$@"; do after "$W/flags/inspect-fail-\$a" && { echo "mock: inspect 실패" >&2; exit 1; }; done
fi
# always-: 점검 기록과 상관없이 늘 실패. nomaint-: 점검 기록이 없을 때만(점검을 끝낸 뒤의 재확인) 실패
if [[ \$1 == container && \$2 == inspect && "\$*" == *'{{.State.Running}}'* ]]; then
  for a in "\$@"; do [[ -e "$W/flags/inspect-fail-always-\$a" ]] && { echo "mock: inspect 실패" >&2; exit 1; }; done
  for a in "\$@"; do [[ -e "$W/flags/inspect-fail-nomaint-\$a" && ! -e $W/state/maintenance.json ]] && { echo "mock: inspect 실패" >&2; exit 1; }; done
fi
exec /usr/local/bin/docker "\$@"
EOF
chmod 0755 "$W/shim/docker"

cat >"$W/deploy.env" <<EOF
IMAGE_REPOSITORY=$REPO
MIGRATION_UID=10002:10002
POST_SWITCH_URL=http://127.0.0.1:18090/api/
BLUE_PORT=18081
GREEN_PORT=18082
NAME_PREFIX=$T-app
MIGRATION_SECRETS_DIR=$SEC
UPSTREAM_FILE=$W/upstream/upstream.conf
SWITCH_CMD=$W/bin/switch
STATE_DIR=$W/state
LOCK_FILE=$W/lock/deploy.lock
HEALTH_TIMEOUT=12
STOP_TIMEOUT=5
MAINTENANCE_PORT=18089
EOF

echo 0 >"$W/n"
next_out() { local i; i=$(($(cat "$W/n") + 1)); echo "$i" >"$W/n"; echo "$W/out/$i"; }
lastout() { echo "$W/out/$(cat "$W/n")"; }
# /tmp는 이미지에서 1777이라, Linux에서 비밀 폴더가 /tmp 아래면 상위 경로 검사에 걸린다. runner 안에서만 root 0755로 덮는다
runner() { docker run --rm --network host --tmpfs /tmp:rw,mode=0755 -v /var/run/docker.sock:/var/run/docker.sock -v "$W:$W" -v "$SEC_BASE:$SEC_BASE" -v "$DIR:$DIR:ro" $T-runner:local "$@"; }
asroot() { runner sh -c "$1"; }
sec_reset() { asroot "rm -rf '$SEC_BASE/via' '$SEC_BASE/mlink' '$SEC_BASE/pw' && sh '$DIR/test/secrets-fixture.sh' '$SEC' '$W/secrets'"; }
deploy() { # 출력은 $W/out/N, 종료 코드를 돌려준다. ROLLBACK(기본 safe)을 --previous-rollback으로, ROLLBACK=omit이면 넘기지 않는다
  local out
  local pr=(--previous-rollback "${ROLLBACK:-safe}")
  [ "${ROLLBACK:-safe}" = omit ] && pr=()
  out="$(next_out)"
  runner env "PATH=$W/shim:/usr/local/sbin:/usr/local/bin:/usr/sbin:/usr/bin:/sbin:/bin" bash "$DIR/deploy.sh" --config "$W/deploy.env" ${pr[@]+"${pr[@]}"} "$@" >"$out" 2>&1
  echo $?
}
active() { grep -oE '127\.0\.0\.1:[0-9]+' "$W/upstream/upstream.conf" 2>/dev/null || echo none; }
edge_code() { runner curl -s --max-time 3 -o /dev/null -w '%{http_code}' http://127.0.0.1:18090/api/; }
# nginx(가짜 입구)는 Docker host 네트워크에 있어 runner 안에서 부른다
edge_version() { runner curl -s --max-time 3 -D - -o /dev/null http://127.0.0.1:18090/api/ | tr -d '\r' | awk -F': ' 'tolower($1)=="x-mock-version"{print $2}'; }
state() { docker container inspect -f '{{.State.Status}}' "$T-app-$1" 2>/dev/null || echo none; }
cimage() { docker container inspect -f '{{.Config.Image}}' "$T-app-$1" 2>/dev/null || echo none; }
last() { tail -n 1 "$W/state/history.jsonl"; }
fmode() { stat -c '%a' "$1" 2>/dev/null || stat -f '%Lp' "$1"; } # GNU·busybox, 없으면 BSD(macOS)
has() { case "$1" in *"$2"*) return 0 ;; esac; return 1; }
check_last() { if has "$(last)" "$2"; then ok "$1"; else bad "$1 ($(last))"; fi; }

sec_reset || { echo "비밀 폴더 준비 실패" >&2; exit 1; }

echo "== 입력 검사"
expect "태그만 준 이미지 거절" "$(deploy "$REPO:v1")" 2
expect "다른 저장소 이미지 거절" "$(deploy "ghcr.io/other/app@sha256:$(printf '%064d' 0)")" 2
expect "--previous-rollback 없으면 거절(기본값 없음)" "$(ROLLBACK=omit deploy "$IMG_v1")" 2
if grep -q 'previous-rollback safe|unsafe가 필요합니다' "$(lastout)"; then ok "출력: 되돌리기 판단이 필요하다고 밝힘"; else bad "출력: 되돌리기 판단 안내"; fi
expect "--previous-rollback 모르는 값 거절" "$(ROLLBACK=maybe deploy "$IMG_v1")" 2
cp "$W/deploy.env" "$W/deploy.env.bak"
grep -v '^MIGRATION_UID=' "$W/deploy.env.bak" >"$W/deploy.env"
expect "MIGRATION_UID 없으면 거절" "$(deploy "$IMG_v1")" 2
for bad in 'POST_SWITCH_URL=https://homestamp.cloud/api/' \
  'POST_SWITCH_URL=https://homestamp.cloud/api/
POST_SWITCH_RESOLVE=homestamp.cloud:443:10.0.0.5' \
  'POST_SWITCH_URL=https://homestamp.cloud/api/
POST_SWITCH_RESOLVE=other.cloud:443:127.0.0.1' \
  'POST_SWITCH_URL=https://homestamp.cloud/api/
POST_SWITCH_RESOLVE=homestamp.cloud:8443:127.0.0.1'; do
  { grep -v '^POST_SWITCH_URL=' "$W/deploy.env.bak"; printf '%s\n' "$bad"; } >"$W/deploy.env"
  expect "확인 요청이 127.0.0.1로 가지 않는 설정 거절($(tr '\n' ' ' <<<"$bad"))" "$(deploy "$IMG_v1")" 2
done
mv "$W/deploy.env.bak" "$W/deploy.env"
expect "입력 거절은 기록·잠금 전에 끝남" "$([ -e "$W/state/history.jsonl" ] && echo yes || echo no)" no

echo "== 1. 첫 배포(활성 슬롯 없음)"
expect "종료 0" "$(deploy "$IMG_v1")" 0
expect "upstream=blue" "$(active)" 127.0.0.1:18081
expect "nginx 경유 응답=v1" "$(edge_version)" v1
expect "blue 실행 중" "$(state blue)" running
check_last "기록: success, active blue" '"result":"success","exit_code":0,"failed_step":null,"prev_slot":"none","prev_running":false,"active_slot":"blue","rolled_back":false,"db_changes_rolled_back":false'
expect "앱 포트는 127.0.0.1에만" "$(docker port $T-app-blue 8080/tcp)" 127.0.0.1:18081
expect "메모리 한도 800m" "$(docker container inspect -f '{{.HostConfig.Memory}}' $T-app-blue)" 838860800
expect "재시작 정책" "$(docker container inspect -f '{{.HostConfig.RestartPolicy.Name}}' $T-app-blue)" unless-stopped
expect "읽기 전용 루트·권한 없음" "$(docker container inspect -f '{{.HostConfig.ReadonlyRootfs}} {{.HostConfig.CapDrop}} {{.HostConfig.SecurityOpt}}' $T-app-blue)" "true [ALL] [no-new-privileges]"
expect "앱 환경변수는 프로필·시간대뿐(비밀값 없음)" "$(docker container inspect -f '{{range .Config.Env}}{{println .}}{{end}}' $T-app-blue | grep -E '^(SPRING_|TZ=)' | sort | tr '\n' ' ')" "SPRING_PROFILES_ACTIVE=prod TZ=UTC "
expect "앱에는 비밀 폴더를 묶지 않음" "$(docker container inspect -f '{{len .Mounts}}' $T-app-blue)" 0
expect "기록 파일 권한 0640·폴더 0750" "$(fmode "$W/state/history.jsonl") $(fmode "$W/state")" "640 750"

echo "== 2. Blue → Green"
blue_id="$(docker container inspect -f '{{.Id}}' $T-app-blue)"
expect "종료 0" "$(deploy "$IMG_v2")" 0
expect "upstream=green" "$(active)" 127.0.0.1:18082
expect "nginx 경유 응답=v2" "$(edge_version)" v2
expect "이전 blue는 멈추고 남김" "$(state blue)" exited
expect "남긴 blue는 같은 컨테이너" "$(docker container inspect -f '{{.Id}}' $T-app-blue)" "$blue_id"
check_last "기록: prev blue → active green" '"prev_slot":"blue","prev_running":true,"active_slot":"green","rolled_back":false'

echo "== 3. Green → Blue"
expect "종료 0" "$(deploy "$IMG_v3")" 0
expect "upstream=blue" "$(active)" 127.0.0.1:18081
expect "nginx 경유 응답=v3" "$(edge_version)" v3
expect "blue는 새 컨테이너(이전 것 지움)" "$([ "$(docker container inspect -f '{{.Id}}' $T-app-blue)" != "$blue_id" ] && echo new)" new
expect "green 멈춤" "$(state green)" exited

echo "== 3b. 정상 전환 뒤 이전 앱이 멈춘 것을 확인하지 못하면 0이 아니라 17(새 판은 정상)"
touch "$W/flags/stop-fail-always-$T-app-blue"
expect "종료 17" "$(deploy "$IMG_v2")" 17
rm -f "$W/flags/stop-fail-always-$T-app-blue"
if grep -q "이전 앱($T-app-blue)이 멈춘 것을 확인하지 못했습니다. 정상 배포로 보지 않습니다" "$(lastout)"; then ok "출력: 정상 배포 아님과 이전 앱 이름"; else bad "출력: 이전 앱 멈춤 확인 실패 ($(tail -3 "$(lastout)"))"; fi
expect "새 판 green v2가 답하고 이전 blue는 아직 실행 중" "$(active) $(edge_version) $(state blue)" "127.0.0.1:18082 v2 running"
check_last "기록: 17, 성공 아님" '"result":"failed","exit_code":17'
docker stop -t 5 $T-app-blue >/dev/null
expect "기준 복구: v3 → blue 0" "$(deploy "$IMG_v3")" 0

echo "== 14. 같은 이미지 다시 배포"
blue_id="$(docker container inspect -f '{{.Id}}' $T-app-blue)"
expect "종료 0" "$(deploy "$IMG_v3")" 0
check_last "기록: noop" '"result":"noop","exit_code":0'
expect "blue 그대로" "$(docker container inspect -f '{{.Id}}' $T-app-blue)" "$blue_id"
expect "green 그대로 멈춤" "$(state green)" exited
if grep -q -- '--migrate' "$(lastout)"; then bad "noop은 Migration을 돌리지 않음"; else ok "noop은 Migration을 돌리지 않음"; fi

wait_up() { for _ in $(seq 1 30); do runner curl -fsS --max-time 2 "http://127.0.0.1:$1/actuator/health" >/dev/null 2>&1 && return 0; sleep 1; done; return 1; }
echo "== 14b. 같은 이미지, 전환 뒤 확인 전에 멈춘 배포(두 앱 실행 중) → 확인 통과 뒤 noop, 남은 이전 앱 멈춤"
docker start $T-app-green >/dev/null && wait_up 18082
runner bash "$W/bin/switch" 127.0.0.1:18082 >/dev/null 2>&1 # 전환까지 하고 배포가 죽은 상태(green=v2)
green_id="$(docker container inspect -f '{{.Id}}' $T-app-green)"
expect "종료 0" "$(deploy "$IMG_v2")" 0
check_last "기록: noop" '"result":"noop","exit_code":0'
expect "green 그대로(같은 컨테이너)" "$(docker container inspect -f '{{.Id}}' $T-app-green)" "$green_id"
expect "남아 있던 blue는 멈춤(지우지 않음)" "$(state blue)" exited
if grep -q '멈춘 배포가 남긴 이전 슬롯' "$(lastout)"; then ok "출력: 중단된 배포의 마무리를 밝힘"; else bad "출력: 마무리 안내"; fi

echo "== 14b2. 같은 이미지 마무리에서 남은 이전 앱이 멈춘 것을 확인하지 못하면 noop이 아니라 17"
docker start $T-app-blue >/dev/null && wait_up 18081
touch "$W/flags/stop-fail-always-$T-app-blue"
expect "종료 17" "$(deploy "$IMG_v2")" 17
rm -f "$W/flags/stop-fail-always-$T-app-blue"
if grep -q "이전 슬롯 앱($T-app-blue)이 멈춘 것을 확인하지 못했습니다" "$(lastout)"; then ok "출력: 남은 이전 앱 이름"; else bad "출력: noop 마무리 실패 ($(tail -3 "$(lastout)"))"; fi
expect "green 그대로(같은 컨테이너), blue 아직 실행 중" "$(docker container inspect -f '{{.Id}}' $T-app-green) $(state blue)" "$green_id running"
docker stop -t 5 $T-app-blue >/dev/null

echo "== 14c. 같은 이미지지만 활성 슬롯이 확인을 통과하지 못함 → noop 아님(4), 아무것도 바꾸지 않음"
expect "404 이미지 → 되돌림 16(blue에 멈춰 남음)" "$(deploy "$IMG_api404")" 16
docker start $T-app-blue >/dev/null && wait_up 18081
runner bash "$W/bin/switch" 127.0.0.1:18081 >/dev/null 2>&1 # 확인을 통과한 적 없는 blue로 전환된 채 멈춘 상태
blue_id="$(docker container inspect -f '{{.Id}}' $T-app-blue)"
expect "종료 4(noop 아님)" "$(deploy "$IMG_api404")" 4
check_last "기록: noop-check에서 4" '"exit_code":4,"failed_step":"noop-check"'
if grep -q 'noop으로 보지 않고' "$(lastout)"; then ok "출력: noop으로 보지 않음"; else bad "출력: noop 거절 안내"; fi
expect "upstream 그대로 blue" "$(active)" 127.0.0.1:18081
expect "두 앱 그대로 실행, blue 같은 컨테이너" "$(state blue) $(state green) $(docker container inspect -f '{{.Id}}' $T-app-blue)" "running running $blue_id"
if grep -q -- '--migrate' "$(lastout)"; then bad "noop 확인 실패는 Migration을 돌리지 않음"; else ok "noop 확인 실패는 Migration을 돌리지 않음"; fi
# 런북처럼 손으로 확인된 green으로 돌리고, 다음 시험의 기준(blue=v3 활성, green 멈춤)으로 다시 배포
runner bash "$W/bin/switch" 127.0.0.1:18082 >/dev/null 2>&1
docker stop -t 5 $T-app-blue >/dev/null
expect "다시 v3 배포 → 0" "$(deploy "$IMG_v3")" 0
expect "기준 복구: upstream=blue" "$(active)" 127.0.0.1:18081
expect "기준 복구: green 멈춤" "$(state green)" exited

after_fail() { # 실패 뒤 공통: 활성 그대로 blue(v3), nginx 응답 v3
  expect "$1: upstream 그대로 blue" "$(active)" 127.0.0.1:18081
  expect "$1: nginx 경유 응답 그대로 v3" "$(edge_version)" v3
  expect "$1: blue 계속 실행" "$(state blue)" running
}

echo "== 4. Migration 실패"
green_id="$(docker container inspect -f '{{.Id}}' $T-app-green)"
expect "종료 11" "$(deploy "$IMG_migfail")" 11
after_fail migrate
expect "green 슬롯 손대지 않음" "$(docker container inspect -f '{{.Id}}' $T-app-green)" "$green_id"
check_last "기록: failed_step migrate, DB 롤백 없음 표시" '"result":"failed","exit_code":11,"failed_step":"migrate","prev_slot":"blue","prev_running":true,"active_slot":"blue","rolled_back":false,"db_changes_rolled_back":false'

echo "== 4b. Migration 비밀 폴더 모양이 다르면 Migration 전에 11(DB·슬롯·nginx 그대로)"
sec_case() { # 이름 기대-문구 root로-바꿀-명령 [MIGRATION_SECRETS_DIR 값]
  if [ -n "${4:-}" ]; then
    cp "$W/deploy.env" "$W/deploy.env.bak"
    { grep -v '^MIGRATION_SECRETS_DIR=' "$W/deploy.env.bak"; echo "MIGRATION_SECRETS_DIR=$4"; } >"$W/deploy.env"
  fi
  [ -z "$3" ] || asroot "$3"
  expect "$1: 종료 11" "$(deploy "$IMG_v1")" 11
  if grep -qF "$2" "$(lastout)"; then ok "$1: 이유($2)"; else bad "$1: 이유 $(grep '비밀' "$(lastout)" | head -n 2)"; fi
  if grep -q -- '--migrate' "$(lastout)"; then bad "$1: Migration을 돌림"; else ok "$1: Migration 안 돌림"; fi
  expect "$1: upstream·blue·green 그대로" "$(active) $(state blue) $(docker container inspect -f '{{.Id}}' $T-app-green)" "127.0.0.1:18081 running $green_id"
  check_last "$1: 기록 migrate" '"result":"failed","exit_code":11,"failed_step":"migrate","prev_slot":"blue","prev_running":true,"active_slot":"blue","rolled_back":false'
  [ -z "${4:-}" ] || mv "$W/deploy.env.bak" "$W/deploy.env"
  sec_reset
}
sec_case "폴더 없음" "없거나 링크입니다" "rm -rf '$SEC'"
sec_case "폴더가 링크" "없거나 링크입니다" "ln -s migration '$SEC_BASE/mlink'" "$SEC_BASE/mlink"
sec_case "중간 경로가 링크" "상위 경로가 폴더가 아니거나 링크" "ln -s . '$SEC_BASE/via'" "$SEC_BASE/via/migration"
sec_case "경로에 .." "경로에 .. 이나" "" "$SEC_BASE/x/../migration"
sec_case "폴더 권한 0700" "비밀 폴더의 소유자·권한" "chmod 0700 '$SEC'"
sec_case "폴더 소유자 root" "비밀 폴더의 소유자·권한" "chown 0:0 '$SEC'"
sec_case "파일 권한 0444(남이 읽음)" "비밀 파일의 소유자·권한" "chmod 0444 '$SEC/spring.datasource.password'"
sec_case "파일 소유자 root" "비밀 파일의 소유자·권한" "chown 0:0 '$SEC/spring.datasource.password'"
sec_case "파일 하나 없음" "비밀 파일이 없거나 일반 파일이 아닙니다" "rm '$SEC/app.migration.owner-role'"
sec_case "파일이 링크" "비밀 파일이 없거나 일반 파일이 아닙니다" "mv '$SEC/spring.datasource.password' '$SEC_BASE/pw' && ln -s ../pw '$SEC/spring.datasource.password'"
sec_case "다른 이름 항목" "4개 이름 밖" "touch '$SEC/extra' && chown 10002:10002 '$SEC/extra' && chmod 0400 '$SEC/extra'"
sec_case "숨김 항목" "4개 이름 밖" "touch '$SEC/.x' && chown 10002:10002 '$SEC/.x' && chmod 0400 '$SEC/.x'"
sec_case "빈 비밀번호 파일" "비어 있습니다" ": >'$SEC/spring.datasource.password'"
sec_case "상위 폴더를 남이 쓸 수 있음" "상위 경로가 root 소유가 아니거나" "chmod 0777 '$SEC_BASE'"
sec_case "상위 폴더 소유자 root 아님" "상위 경로가 root 소유가 아니거나" "chown 10002:10002 '$SEC_BASE'"
expect "되돌린 뒤에는 검사를 지나 Migration까지 감(migfail → 11)" "$(deploy "$IMG_migfail")" 11
if grep -q 'mock migrate exit=1' "$(lastout)"; then ok "검사 통과 뒤 Migration 실행"; else bad "검사 통과 뒤 Migration 실행"; fi

echo "== 5. GRANT 실패"
expect "종료 12" "$(deploy "$IMG_grantfail")" 12
after_fail grants
expect "green 슬롯 손대지 않음(새 앱 시작 안 함)" "$(docker container inspect -f '{{.Id}}' $T-app-green)" "$green_id"
if grep -q 'mock migrate exit=0' "$(lastout)"; then ok "GRANT 전에 Migration 성공"; else bad "GRANT 전에 Migration 성공"; fi
check_last "기록: failed_step grants" '"exit_code":12,"failed_step":"grants"'

echo "== 6. 새 컨테이너 시작 실패"
expect "종료 13" "$(deploy "$IMG_crash")" 13
after_fail start
expect "실패한 green은 멈춰 남김" "$(state green)" exited
expect "남긴 green이 실패 이미지" "$(cimage green)" "$IMG_crash"
check_last "기록: failed_step start" '"exit_code":13,"failed_step":"start"'

echo "== 7. 헬스 체크 실패(DOWN 503)"
expect "종료 14" "$(deploy "$IMG_unhealthy")" 14
after_fail health
expect "실패한 green은 멈춤" "$(state green)" exited
check_last "기록: failed_step health" '"exit_code":14,"failed_step":"health"'

echo "== 8. nginx 설정 검사 실패"
touch "$W/flags/switch-test-fail"
expect "종료 15" "$(deploy "$IMG_v1")" 15
rm -f "$W/flags/switch-test-fail"
after_fail nginx-t
expect "새 green은 멈춤" "$(state green)" exited
check_last "기록: failed_step switch" '"exit_code":15,"failed_step":"switch"'

echo "== 9. nginx reload 실패"
touch "$W/flags/switch-reload-fail"
expect "종료 15" "$(deploy "$IMG_v1")" 15
rm -f "$W/flags/switch-reload-fail"
after_fail reload

echo "== 10. 전환 직후 요청 확인 실패(새 앱이 503) → 자동 되돌림"
expect "종료 16" "$(deploy "$IMG_api503")" 16
after_fail verify
expect "새 green은 멈춤" "$(state green)" exited
check_last "기록: verify, rolled_back true, DB 롤백 없음" '"exit_code":16,"failed_step":"verify","prev_slot":"blue","prev_running":true,"active_slot":"blue","rolled_back":true,"db_changes_rolled_back":false'
if grep -q '새 앱이 받은 요청의 DB 변경은 그대로' "$(lastout)"; then ok "출력에 DB 변경 안내"; else bad "출력에 DB 변경 안내"; fi

echo "== 10b. 전환 뒤 nginx·앱이 401이 아닌 답(404)도 실패로 보고 되돌림"
expect "종료 16" "$(deploy "$IMG_api404")" 16
after_fail verify-404
check_last "기록: verify, rolled_back true" '"exit_code":16,"failed_step":"verify","prev_slot":"blue","prev_running":true,"active_slot":"blue","rolled_back":true'

echo "== 10f. reload가 반영되기 전(이전 앱의 401)은 새 슬롯 성공이 아님 → 되돌림"
touch "$W/flags/switch-no-reload"
expect "종료 16(이전 blue의 401을 green 성공으로 보지 않음)" "$(deploy "$IMG_v1")" 16
rm -f "$W/flags/switch-no-reload"
if grep -q '답한 앱 127.0.0.1:18081' "$(lastout)"; then ok "출력: 실제로 답한 앱(blue)을 밝힘"; else bad "출력: 답한 앱 $(grep '전환 뒤 확인 실패' "$(lastout)" | head -n 1)"; fi
check_last "기록: verify, rolled_back true(되돌린 blue도 같은 식별로 확인)" '"exit_code":16,"failed_step":"verify","prev_slot":"blue","prev_running":true,"active_slot":"blue","rolled_back":true'
expect "upstream=blue" "$(active)" 127.0.0.1:18081

echo "== 10c. 되돌리기 실패 → 두 앱 남김(17)"
echo 127.0.0.1:18081 >"$W/flags/switch-fail-to"
expect "종료 17" "$(deploy "$IMG_api503")" 17
rm -f "$W/flags/switch-fail-to"
expect "upstream은 새 슬롯(green)에 남음" "$(active)" 127.0.0.1:18082
expect "두 앱 모두 실행 중(지우지 않음)" "$(state blue) $(state green)" "running running"
check_last "기록: rollback 단계, rolled_back false" '"exit_code":17,"failed_step":"rollback","prev_slot":"blue","prev_running":true,"active_slot":"green","rolled_back":false'
# 런북 "손으로 되돌리기"처럼 이전 슬롯으로 되돌린다
runner bash "$W/bin/switch" 127.0.0.1:18081 >/dev/null 2>&1
docker stop -t 5 $T-app-green >/dev/null
after_fail manual-rollback

cp "$W/deploy.env" "$W/deploy.env.bak"
printf 'MIGRATE_TIMEOUT=4\nGRANTS_TIMEOUT=4\n' >>"$W/deploy.env"
echo "== 10d. Migration 시간 초과"
expect "종료 11" "$(deploy "$IMG_hang")" 11
after_fail migrate-timeout
expect "Migration 컨테이너는 멈춰 남김(실행 중 아님)" "$(docker container inspect -f '{{.State.Running}}' $T-app-migrate 2>/dev/null)" false
check_last "기록: failed_step migrate" '"exit_code":11,"failed_step":"migrate"'
if grep -q '4초 안에 끝나지 않았습니다' "$(lastout)"; then ok "출력에 시간 초과 안내"; else bad "출력에 시간 초과 안내"; fi

echo "== 10e. --apply-grants를 모르는 이미지(웹 앱으로 뜸) → 시간 초과로 끝냄"
expect "종료 12" "$(deploy "$IMG_oldimg")" 12
after_fail grants-old-image
expect "멈춰 남긴 Migration 컨테이너는 이번 배포가 지움" "$(docker ps -aq --filter "name=^$T-app-migrate$" | wc -l | tr -d ' ')" 0
expect "GRANT 컨테이너는 멈춰 남김" "$(docker container inspect -f '{{.State.Running}}' $T-app-grants 2>/dev/null)" false
expect "새 앱은 만들지 않음(green은 앞 시험의 멈춘 앱)" "$(state green) $(cimage green)" "exited $IMG_api503"
check_last "기록: failed_step grants" '"exit_code":12,"failed_step":"grants"'
mv "$W/deploy.env.bak" "$W/deploy.env"

echo "== 11. 동시 배포"
deploy "$IMG_slow" >"$W/first.rc" &
first=$!
sleep 4
expect "두 번째는 바로 거절(3)" "$(deploy "$IMG_v1")" 3
wait $first
expect "첫 번째는 성공" "$(cat "$W/first.rc")" 0
expect "upstream=green(slow)" "$(active)" 127.0.0.1:18082

echo "== 12. 배포 중 강제 종료(kill -9)"
runner bash -c "bash '$DIR/deploy.sh' --config '$W/deploy.env' --previous-rollback safe '$IMG_slow2' & p=\$!; sleep 4; kill -9 \$p; wait \$p; exit 0" >"$(next_out)" 2>&1
expect "in-progress 기록이 남음" "$([ -f "$W/state/in-progress.json" ] && echo yes)" yes
expect "upstream 그대로 green" "$(active)" 127.0.0.1:18082
expect "Migration 컨테이너가 남아 있으면 거절(5)" "$(deploy "$IMG_v1")" 5
check_last "기록: 이전 배포를 interrupted로 남긴 뒤 이번은 failed" '"exit_code":5'
if grep -q '"result":"interrupted"' "$W/state/history.jsonl"; then ok "강제 종료된 배포가 interrupted로 기록됨"; else bad "강제 종료된 배포가 interrupted로 기록됨"; fi
# Migration 컨테이너는 끝나도 남는다(--rm 아님, 다음 배포가 지움). 실행이 끝날 때까지만 기다린다
for _ in $(seq 1 30); do [ "$(docker container inspect -f '{{.State.Running}}' $T-app-migrate 2>/dev/null)" = true ] || break; sleep 1; done
expect "남은 Migration이 끝난 뒤 다시 실행하면 성공" "$(deploy "$IMG_v1")" 0
expect "upstream=blue" "$(active)" 127.0.0.1:18081
expect "nginx 경유 응답=v1" "$(edge_version)" v1

echo "== 13. 서버 재시작 뒤(재부팅 흉내: 잠금 파일 사라짐, 활성만 자동 재시작 정책)"
rm -f "$W/lock/deploy.lock"
expect "활성 blue는 unless-stopped·실행" "$(docker container inspect -f '{{.HostConfig.RestartPolicy.Name}} {{.State.Status}}' $T-app-blue)" "unless-stopped running"
expect "비활성 green은 손으로 멈춘 상태(재부팅해도 안 뜸)" "$(state green)" exited
status_out="$(runner bash "$DIR/deploy.sh" --config "$W/deploy.env" --status 2>&1)"
if has "$status_out" "active: blue"; then ok "--status가 upstream으로 활성 슬롯을 보여 줌"; else bad "--status ($status_out)"; fi
expect "잠금 파일 없이도 다음 배포 성공" "$(deploy "$IMG_v2")" 0

echo "== upstream이 모르는 주소"
cp "$W/upstream/upstream.conf" "$W/upstream.keep"
printf 'upstream homestamp_app {\n  server 127.0.0.1:9999;\n}\n' >"$W/upstream/upstream.conf"
expect "종료 4(추측하지 않음)" "$(deploy "$IMG_v3")" 4
mv "$W/upstream.keep" "$W/upstream/upstream.conf"
expect "아무것도 바꾸지 않음(green v2 실행)" "$(state green) $(cimage green)" "running $IMG_v2"

echo "== 17. API 점검: unsafe에서 전환 뒤 확인 실패 → 되돌리지 않고 503(18), 두 앱 멈춤"
# 기준: green(v2) 활성·실행, blue 멈춤
green_id="$(docker container inspect -f '{{.Id}}' $T-app-green)"
expect "unsafe + 503 이미지 → 18" "$(ROLLBACK=unsafe deploy "$IMG_api503")" 18
expect "upstream = 점검 주소" "$(active)" 127.0.0.1:18089
expect "nginx 경유 /api/ = 503(앱이 아니라 nginx)" "$(edge_code) $(edge_version)" "503 "
expect "실패한 새 blue와 이전 판 green 모두 멈춤(지우지 않음)" "$(state blue) $(state green)" "exited exited"
expect "이전 판 green은 같은 컨테이너" "$(docker container inspect -f '{{.Id}}' $T-app-green)" "$green_id"
expect "두 앱 재시작 정책 unless-stopped(손으로 멈춘 것이라 재부팅해도 뜨지 않음)" "$(docker container inspect -f '{{.HostConfig.RestartPolicy.Name}}' $T-app-blue $T-app-green | tr '\n' ' ')" "unless-stopped unless-stopped "
check_last "기록: 18, 되돌리지 않음, 점검" '"exit_code":18,"failed_step":"verify","prev_slot":"green","prev_running":true,"active_slot":"maintenance","rolled_back":false,"db_changes_rolled_back":false,"previous_rollback":"unsafe","maintenance":true,"planned_maintenance":false}'
expect "점검 기록: 이전 판 green, 실패 슬롯 blue" "$(grep -oE '"prev_slot":"[a-z]+","failed_slot":"[a-z]+"' "$W/state/maintenance.json")" '"prev_slot":"green","failed_slot":"blue"'
if grep -q 'API 점검(503)으로 바꿨습니다' "$(lastout)"; then ok "출력: 점검으로 바꾼 이유와 다음 할 일"; else bad "출력: 점검 안내"; fi
status_out="$(runner bash "$DIR/deploy.sh" --config "$W/deploy.env" --status 2>&1)"
if has "$status_out" "active: maintenance" && has "$status_out" "maintenance(API 점검 기록)"; then ok "--status가 점검과 기록을 보여 줌"; else bad "--status ($status_out)"; fi

echo "== 17b. 점검 중 배포 실패는 이전 판으로 돌아가지 않음"
expect "점검 중 헬스 실패 → 14" "$(ROLLBACK=safe deploy "$IMG_unhealthy")" 14
expect "14 뒤: upstream 점검 그대로, 503" "$(active) $(edge_code)" "127.0.0.1:18089 503"
expect "14 뒤: 이전 판 green 멈춘 채 같은 컨테이너" "$(state green) $(docker container inspect -f '{{.Id}}' $T-app-green)" "exited $green_id"
touch "$W/flags/switch-test-fail"
expect "점검 중 nginx 전환 실패 → 15" "$(ROLLBACK=safe deploy "$IMG_v1")" 15
rm -f "$W/flags/switch-test-fail"
expect "15 뒤: upstream 점검 그대로(전환기가 점검 주소로 되돌림)" "$(active) $(edge_code)" "127.0.0.1:18089 503"
expect "점검 중 전환 뒤 확인 실패 → safe여도 되돌리지 않고 18" "$(ROLLBACK=safe deploy "$IMG_api404")" 18
expect "18 뒤: 점검 그대로, 두 앱 멈춤, green 같은 컨테이너" "$(active) $(state blue) $(state green) $(docker container inspect -f '{{.Id}}' $T-app-green)" "127.0.0.1:18089 exited exited $green_id"
expect "다시 점검: 이전 판 슬롯은 처음 그대로 green" "$(grep -oE '"prev_slot":"[a-z]+","failed_slot":"[a-z]+"' "$W/state/maintenance.json")" '"prev_slot":"green","failed_slot":"blue"'
check_last "기록: 점검에서 시작, 18" '"exit_code":18,"failed_step":"verify","prev_slot":"maintenance","prev_running":false,"active_slot":"maintenance","rolled_back":false'

echo "== 17b2. 점검에서 앱이 멈춘 것을 확인하지 못하면 18이 아니라 17(이름을 알림)"
touch "$W/flags/stop-fail-$T-app-blue"
expect "점검 중 새 앱 docker stop 실패 → 17" "$(ROLLBACK=unsafe deploy "$IMG_api404")" 17
rm -f "$W/flags/stop-fail-$T-app-blue"
expect "17 뒤: 점검 그대로 503, 남은 새 blue 실행 중" "$(active) $(edge_code) $(state blue)" "127.0.0.1:18089 503 running"
if grep -q "멈춘 것을 확인하지 못한 앱이 있습니다: $T-app-blue\." "$(lastout)"; then ok "출력: 남은 앱 이름"; else bad "출력: 남은 앱 이름 ($(tail -3 "$(lastout)"))"; fi
check_last "기록: 17, 점검" '"exit_code":17,"failed_step":"verify","prev_slot":"maintenance","prev_running":false,"active_slot":"maintenance","rolled_back":false,"db_changes_rolled_back":false,"previous_rollback":"unsafe","maintenance":true,"planned_maintenance":false}'
expect "점검 기록: 이전 판 green 그대로" "$(grep -oE '"prev_slot":"[a-z]+","failed_slot":"[a-z]+"' "$W/state/maintenance.json")" '"prev_slot":"green","failed_slot":"blue"'
docker stop $T-app-blue >/dev/null
touch "$W/flags/inspect-fail-$T-app-green"
expect "점검 중 이전 판 상태 확인(inspect) 실패 → 17" "$(ROLLBACK=unsafe deploy "$IMG_api404")" 17
rm -f "$W/flags/inspect-fail-$T-app-green"
if grep -q "멈춘 것을 확인하지 못한 앱이 있습니다: $T-app-green\." "$(lastout)"; then ok "출력: 확인하지 못한 이전 판 이름"; else bad "출력: 이전 판 이름 ($(tail -3 "$(lastout)"))"; fi
expect "inspect 실패 뒤: 점검 그대로, 새 blue는 멈춤 확인, green 같은 컨테이너" "$(active) $(state blue) $(state green) $(docker container inspect -f '{{.Id}}' $T-app-green)" "127.0.0.1:18089 exited exited $green_id"
expect "깃발이 없으면 같은 실패가 18(앞 두 17은 덮개 때문)" "$(ROLLBACK=unsafe deploy "$IMG_api404")" 18

touch "$W/flags/inspect-fail-always-$T-app-green"
expect "점검 중 배포: 이전 판 앱이 멈춘 것을 확인하지 못하면 4(시작 전)" "$(ROLLBACK=unsafe deploy "$IMG_v3")" 4
rm -f "$W/flags/inspect-fail-always-$T-app-green"
expect "4 뒤: 점검 그대로, 새 blue 만들지 않음(멈춘 채)" "$(active) $(state blue) $(cimage blue)" "127.0.0.1:18089 exited $IMG_api404"

echo "== 17c. 점검에서 고친 이미지 → 정상으로(점검 기록 지움, 이전 판 앱은 멈춘 채 남김)"
# 점검으로 바꾼 뒤 앱을 멈추기 전에 끊긴 배포 흉내: 이전 판 green이 트래픽 없이 돈다
docker start $T-app-green >/dev/null
expect "고친 이미지(v3) → 0" "$(ROLLBACK=unsafe deploy "$IMG_v3")" 0
if grep -q "점검 중인데 이전 판 앱($T-app-green)이 돌고 있어 멈춥니다" "$(lastout)"; then ok "점검 중 돌던 이전 판 앱을 시작 전에 멈춤"; else bad "점검 중 이전 판 앱 멈춤 안내"; fi
expect "upstream = 실패했던 슬롯 blue, nginx 경유 v3" "$(active) $(edge_version)" "127.0.0.1:18081 v3"
expect "점검 기록 지움" "$([ -e "$W/state/maintenance.json" ] && echo yes || echo no)" no
expect "이전 판 green은 멈춘 채 같은 컨테이너(손 되돌리기용)" "$(state green) $(docker container inspect -f '{{.Id}}' $T-app-green)" "exited $green_id"
check_last "기록: 점검에서 성공" '"result":"success","exit_code":0,"failed_step":null,"prev_slot":"maintenance","prev_running":false,"active_slot":"blue","rolled_back":false,"db_changes_rolled_back":false,"previous_rollback":"unsafe","maintenance":false,"planned_maintenance":false}'

echo "== 17c2. 점검을 끝낸 뒤 이전 판 앱이 멈춘 것을 다시 확인하지 못하면 17(새 판은 정상)"
expect "unsafe + 404 이미지 → 점검(18)" "$(ROLLBACK=unsafe deploy "$IMG_api404")" 18
# 시작할 때 확인은 지나고(점검 기록 있음) 점검 기록을 지운 뒤의 재확인만 실패: 그 사이 누가 이전 판을 다시 띄운 경우 흉내
touch "$W/flags/inspect-fail-nomaint-$T-app-blue"
expect "고친 이미지(v3) → 17" "$(ROLLBACK=unsafe deploy "$IMG_v3")" 17
rm -f "$W/flags/inspect-fail-nomaint-$T-app-blue"
if grep -q "새 판(green)으로 바꿔 점검을 끝냈지만 이전 판 앱($T-app-blue)이 멈춘 것을 확인하지 못했습니다" "$(lastout)"; then ok "출력: 점검을 끝냈고 이전 판 이름"; else bad "출력: 재확인 실패 안내 ($(tail -3 "$(lastout)"))"; fi
expect "17 뒤: upstream 새 판 green v3, 점검 기록 지움" "$(active) $(edge_version) $([ -e "$W/state/maintenance.json" ] && echo yes || echo no)" "127.0.0.1:18082 v3 no"
# 다음 절의 시작 상태(blue v3 실행·활성, green 멈춤)로 손으로 돌림(같은 이미지 재배포는 바꾸지 않음)
docker start $T-app-blue >/dev/null && wait_up 18081
runner bash "$W/bin/switch" 127.0.0.1:18081 >/dev/null 2>&1
docker stop -t 5 $T-app-green >/dev/null
expect "기준 복구: blue v3 활성" "$(active) $(state blue) $(cimage blue) $(state green)" "127.0.0.1:18081 running $IMG_v3 exited"

echo "== 17d. 점검 주소인데 점검 기록이 없으면 추측하지 않음(4)"
runner bash "$W/bin/switch" 127.0.0.1:18089 >/dev/null 2>&1
expect "종료 4" "$(ROLLBACK=unsafe deploy "$IMG_v1")" 4
expect "아무것도 바꾸지 않음(blue v3 실행, upstream 점검)" "$(state blue) $(cimage blue) $(active)" "running $IMG_v3 127.0.0.1:18089"
runner bash "$W/bin/switch" 127.0.0.1:18081 >/dev/null 2>&1

echo "== 17e. 점검 포트에서 무언가 답하면 점검으로 바꾸지 않음(17, 두 앱 남김)"
docker run -d --name $T-squat -p 127.0.0.1:18089:8080 "$IMG_v1" >/dev/null
wait_up 18089
expect "unsafe + 503 이미지 → 17" "$(ROLLBACK=unsafe deploy "$IMG_api503")" 17
expect "upstream은 새 슬롯 green에 남고 두 앱 실행 중" "$(active) $(state blue) $(state green)" "127.0.0.1:18082 running running"
if grep -q '점검 포트 18089에 연결이 거절되지 않습니다' "$(lastout)"; then ok "출력: 점검 포트가 비어 있지 않음"; else bad "출력: 점검 포트 안내"; fi
expect "점검 포트를 확인하기 전이라 점검 기록을 쓰지 않음" "$([ -e "$W/state/maintenance.json" ] && echo yes || echo no)" no
docker rm -f $T-squat >/dev/null
# 런북 "손으로 되돌리기"
runner bash "$W/bin/switch" 127.0.0.1:18081 >/dev/null 2>&1
docker stop -t 5 $T-app-green >/dev/null
echo 127.0.0.1:18089 >"$W/flags/switch-fail-to"
expect "점검 주소로 전환 실패 → 17" "$(ROLLBACK=unsafe deploy "$IMG_api503")" 17
rm -f "$W/flags/switch-fail-to"
expect "upstream은 새 슬롯 green, 두 앱 실행 중" "$(active) $(state blue) $(state green)" "127.0.0.1:18082 running running"
runner bash "$W/bin/switch" 127.0.0.1:18081 >/dev/null 2>&1
docker stop -t 5 $T-app-green >/dev/null
expect "남은 점검 기록은 upstream 기준으로 다음 배포가 지움" "$(ROLLBACK=safe deploy "$IMG_v1") $([ -e "$W/state/maintenance.json" ] && echo yes || echo no)" "0 no"
if grep -q '점검 기록이 남아 있지만 upstream이 점검 주소가 아닙니다' "$(lastout)"; then ok "출력: 남은 점검 기록을 지운 이유"; else bad "출력: 남은 점검 기록"; fi
expect "기준 복구: green v1 활성·실행" "$(active) $(state green)" "127.0.0.1:18082 running"
asroot "mkdir '$W/state/maintenance.json.tmp'"
expect "점검 기록을 쓰지 못함 → 17(점검으로 바꾸지 않음)" "$(ROLLBACK=unsafe deploy "$IMG_api503")" 17
asroot "rmdir '$W/state/maintenance.json.tmp'"
expect "기록 실패 뒤: upstream 새 슬롯 blue, 두 앱 실행, 점검 기록 없음" "$(active) $(state blue) $(state green) $([ -e "$W/state/maintenance.json" ] && echo yes || echo no)" "127.0.0.1:18081 running running no"
if grep -q '점검 기록(.*)을 쓰지 못해 점검으로 바꾸지 않았습니다' "$(lastout)"; then ok "출력: 점검 기록 실패"; else bad "출력: 점검 기록 실패 ($(tail -3 "$(lastout)"))"; fi
runner bash "$W/bin/switch" 127.0.0.1:18082 >/dev/null 2>&1
docker stop -t 5 $T-app-blue >/dev/null
expect "기준 복구: green v1 활성·실행" "$(active) $(state green)" "127.0.0.1:18082 running"

echo "== 17f. safe는 지금처럼 되돌림(16)"
expect "safe + 503 이미지 → 16" "$(ROLLBACK=safe deploy "$IMG_api503")" 16
check_last "기록: safe, 되돌림" '"exit_code":16,"failed_step":"verify","prev_slot":"green","prev_running":true,"active_slot":"green","rolled_back":true,"db_changes_rolled_back":false,"previous_rollback":"safe","maintenance":false,"planned_maintenance":false}'

echo "== 19. 계획된 점검 배포(--maintenance): 503 → 이전 앱 멈춤 확인 → Migration"
# 기준: green(v1) 활성·실행, blue 멈춤
mdeploy() { deploy --maintenance "$@"; }
: >"$W/calls.log"
nomaint() { [ -e "$W/state/maintenance.json" ] && echo yes || echo no; }
expect "--status에 --maintenance는 거절" "$(runner bash "$DIR/deploy.sh" --config "$W/deploy.env" --status --maintenance >/dev/null 2>&1; echo $?)" 2
expect "같은 이미지(v1)·확인 통과 → 2, 점검으로 들어가지 않고 noop도 아님" "$(ROLLBACK=unsafe mdeploy "$IMG_v1")" 2
check_last "기록: 2, noop-check 뒤, 점검 아님" '"exit_code":2,"failed_step":"noop-check"'
expect "아무것도 바꾸지 않음(green v1 실행, 점검 기록 없음)" "$(active) $(state green) $(nomaint)" "127.0.0.1:18082 running no"
docker run -d --name $T-squat -p 127.0.0.1:18089:8080 "$IMG_v1" >/dev/null
wait_up 18089
expect "점검 포트에서 무언가 답함 → 4, 아무것도 바꾸지 않음" "$(ROLLBACK=unsafe mdeploy "$IMG_v2") $(active) $(state green) $(nomaint)" "4 127.0.0.1:18082 running no"
docker rm -f $T-squat >/dev/null
echo 127.0.0.1:18089 >"$W/flags/switch-fail-to"
expect "점검 주소로 전환 실패 → 15, 이전 앱 그대로" "$(ROLLBACK=unsafe mdeploy "$IMG_v2") $(active) $(state green) $(nomaint)" "15 127.0.0.1:18082 running no"
rm -f "$W/flags/switch-fail-to"
if grep -q -- '--migrate' "$W/calls.log"; then bad "앞 거절들에서 Migration이 돌았음"; else ok "앞 거절들에서 Migration 없음"; fi

: >"$W/calls.log"
touch "$W/flags/stop-fail-always-$T-app-green"
expect "이전 앱 멈춤 실패 → 17(Migration 안 함)" "$(ROLLBACK=unsafe mdeploy "$IMG_v2")" 17
check_last "기록: 17, 계획된 점검 진입 단계" '"exit_code":17,"failed_step":"maintenance"'
check_last "기록: 점검으로 들어감(maintenance true)" '"maintenance":true,"planned_maintenance":true}'
rm -f "$W/flags/stop-fail-always-$T-app-green"
expect "점검(503)에 남음, 이전 앱은 돌고 있음, 점검 기록 있음" "$(active) $(edge_code) $(state green) $(nomaint)" "127.0.0.1:18089 503 running yes"
if grep -q -- '--migrate' "$W/calls.log"; then bad "멈춤 확인 실패인데 Migration이 돌았음"; else ok "멈춤 확인 실패 → Migration 컨테이너 없음"; fi
if grep -q '이전 앱(.*)이 멈춘 것을 확인하지 못했습니다. Migration하지 않았습니다' "$(lastout)"; then ok "출력: 멈춤 실패와 다음 할 일"; else bad "출력: 멈춤 실패 ($(tail -2 "$(lastout)"))"; fi
expect "점검 기록: 이전 판 green, 실패 슬롯 blue, 계획됨" "$(grep -oE '"prev_slot":"[a-z]+","failed_slot":"[a-z]+"' "$W/state/maintenance.json") $(grep -c '"planned":true' "$W/state/maintenance.json")" '"prev_slot":"green","failed_slot":"blue" 1'

: >"$W/calls.log"
seen="$W/seen503"; : >"$seen"
( for _ in $(seq 1 40); do edge_code >>"$seen"; echo >>"$seen"; sleep 0.5; done ) &
poll=$!
expect "같은 명령 다시(점검 중 배포): 남은 이전 앱을 멈추고 확인 → slow 이미지 Migration → 0" "$(ROLLBACK=unsafe mdeploy "$IMG_slow")" 0
kill $poll 2>/dev/null; wait $poll 2>/dev/null
if grep -qx 503 "$seen"; then ok "배포 중 nginx 경유 /api/ = 503(Migration 동안)"; else bad "배포 중 503을 보지 못함 ($(sort "$seen" | uniq -c | tr '\n' ' '))"; fi
stop_line="$(grep -n "^stop .*$T-app-green" "$W/calls.log" | head -1 | cut -d: -f1)"
run_line="$(grep -n -- "--migrate" "$W/calls.log" | head -1 | cut -d: -f1)"
insp_line="$(awk -v s="${stop_line:-0}" 'NR>s && /container inspect -f \{\{\.State\.Running\}\}/ && /'"$T"'-app-green/ {print NR; exit}' "$W/calls.log")"
if [ -n "$stop_line" ] && [ -n "$insp_line" ] && [ -n "$run_line" ] && [ "$stop_line" -lt "$insp_line" ] && [ "$insp_line" -lt "$run_line" ]; then ok "순서: 이전 앱 stop → Running 확인 → Migration"; else bad "순서 (stop=$stop_line inspect=$insp_line migrate=$run_line)"; fi
expect "새 판 blue(slow) 활성, 이전 판 green 멈춤, 점검 기록 지움" "$(active) $(edge_version) $(state green) $(nomaint)" "127.0.0.1:18081 slow exited no"
check_last "기록: 성공, 계획된 점검" '"result":"success","exit_code":0,"failed_step":null,"prev_slot":"maintenance","prev_running":false,"active_slot":"blue","rolled_back":false,"db_changes_rolled_back":false,"previous_rollback":"unsafe","maintenance":false,"planned_maintenance":true}'

: >"$W/calls.log"
docker start $T-app-green >/dev/null
expect "다른 슬롯 green이 (끊긴 배포처럼) 떠 있음" "$(state green) $(active)" "running 127.0.0.1:18081"
expect "한 번에 성공하는 계획된 점검 배포(v2) → 0" "$(ROLLBACK=unsafe mdeploy "$IMG_v2")" 0
stop_line="$(grep -n "^stop .*$T-app-blue" "$W/calls.log" | head -1 | cut -d: -f1)"
run_line="$(grep -n -- "--migrate" "$W/calls.log" | head -1 | cut -d: -f1)"
if [ -n "$stop_line" ] && [ -n "$run_line" ] && [ "$stop_line" -lt "$run_line" ]; then ok "순서: 이전 앱 blue stop → Migration"; else bad "순서 (stop=$stop_line migrate=$run_line)"; fi
gstop="$(grep -n "^stop .*$T-app-green" "$W/calls.log" | head -1 | cut -d: -f1)"
if [ -n "$gstop" ] && [ -n "$run_line" ] && [ "$gstop" -lt "$run_line" ]; then ok "순서: 떠 있던 다른 슬롯 green도 stop → Migration"; else bad "다른 슬롯 순서 (stop=$gstop migrate=$run_line)"; fi
expect "새 판 green(v2) 활성, 이전 blue 멈춤, 점검 기록 없음" "$(active) $(edge_version) $(state blue) $(nomaint)" "127.0.0.1:18082 v2 exited no"
check_last "기록: 성공, 이번에 점검으로 들어감(maintenance true), 계획됨" '"prev_slot":"blue","prev_running":true,"active_slot":"green","rolled_back":false,"db_changes_rolled_back":false,"previous_rollback":"unsafe","maintenance":true,"planned_maintenance":true}'

expect "새 앱 헬스 실패 → 14, 점검(503) 유지" "$(ROLLBACK=safe mdeploy "$IMG_unhealthy") $(active) $(edge_code)" "14 127.0.0.1:18089 503"
expect "safe여도 이전 판 green을 다시 띄우지 않음(멈춤·unless-stopped)" "$(state green) $(docker container inspect -f '{{.HostConfig.RestartPolicy.Name}}' $T-app-green)" "exited unless-stopped"
expect "점검 중 전환 뒤 확인 실패(404) → 18, 두 앱 멈춤" "$(ROLLBACK=safe mdeploy "$IMG_api404") $(active) $(state blue) $(state green)" "18 127.0.0.1:18089 exited exited"
expect "재부팅 흉내: 잠금 파일이 없어도 upstream 점검 그대로·두 앱 멈춤(손으로 멈춘 unless-stopped는 뜨지 않음)" "$(rm -f "$W/lock/deploy.lock"; active) $(state blue) $(state green)" "127.0.0.1:18089 exited exited"
docker start $T-app-blue >/dev/null
touch "$W/flags/stop-fail-always-$T-app-blue"
expect "점검 중 배포: 실패했던 슬롯 blue가 떠 있고 멈추지 못함 → 4, 아무것도 바꾸지 않음" "$(ROLLBACK=unsafe mdeploy "$IMG_v3") $(active) $(state blue)" "4 127.0.0.1:18089 running"
rm -f "$W/flags/stop-fail-always-$T-app-blue"
expect "고친 이미지(v3) → 0, 점검 끝" "$(ROLLBACK=unsafe mdeploy "$IMG_v3") $(active) $(edge_version) $(nomaint)" "0 127.0.0.1:18081 v3 no"

deploy "$IMG_slow2" >"$W/first.rc" &
first=$!
sleep 4
expect "다른 배포 중 계획된 점검 배포 → 3(잠금), 점검으로 들어가지 않음" "$(ROLLBACK=unsafe mdeploy "$IMG_v1") $(nomaint)" "3 no"
wait $first
expect "먼저 시작한 배포는 성공" "$(cat "$W/first.rc")" 0
expect "기준: green(slow2) 활성" "$(active) $(state green)" "127.0.0.1:18082 running"

echo "== 16. 비밀값이 출력·기록·컨테이너 설정에 없는지"
leak=0
grep -rqF "$CANARY" "$W/out" "$W/state" && leak=1
for c in $(docker ps -aq --filter "name=^$T-app-"); do
  docker container inspect "$c" | grep -qF "$CANARY" && leak=1
done
expect "canary 값 노출 없음" "$leak" 0
if grep -q 'mock migrate exit=0' "$W/out/"*; then ok "Migration 컨테이너는 비밀 폴더를 읽을 수 있었음(값은 출력 안 함)"; else bad "Migration 비밀 폴더 연결"; fi
# 앱(10001)은 폴더를 묶지 않는 것이 1차 방어(1번 시험). 실제 앱 컨테이너 안에도 그 경로가 없는지 본다
expect "실행 중인 앱 컨테이너 안에 Migration 비밀 파일 없음" "$(docker exec $T-app-green sh -c 'test -e /run/secrets/homestamp-migration/spring.datasource.password && echo found || echo none' 2>/dev/null)" none
# Migration처럼 읽기 전용으로 묶으면 10002·root 모두 쓰지 못한다(커널의 읽기 전용 mount, 어디서나 강제)
wr() { docker run --rm --user "$1" --mount "type=bind,src=$SEC,dst=/s,readonly" $T-runner:local sh -c 'echo x >/s/new' >/dev/null 2>&1 && echo wrote || echo denied; }
expect "읽기 전용 mount: 10002·root 모두 쓰기 실패" "$(wr 10002:10002) $(wr 0:0)" "denied denied"
# 묶이더라도 파일 권한(0500·0400)으로 10001이 못 읽는지는 권한을 실제로 강제하는 Linux 경로에서만 볼 수 있다.
# Docker Desktop은 macOS·Windows에서 공유한 경로의 소유자·권한을 보여 주기만 하고 강제하지 않는다.
# 그래서 Docker Desktop이면서 실제로 강제되지 않을 때만 건너뛴다(Linux에서는 언제나 검사해 실패를 숨기지 않는다)
# 읽은 내용은 컨테이너 안에서 버린다(가짜 값이어도 컨테이너 로그·출력에 남기지 않는 실서버 런북과 같은 방식)
rd() { docker run --rm --user "$1" -v "$SEC:/s:ro" $T-runner:local sh -c 'cat /s/spring.datasource.password >/dev/null 2>&1' && echo read || echo denied; }
reads="$(rd 10002:10002) $(rd 10001:10001)"
if [ "$reads" = "read read" ] && docker info -f '{{.OperatingSystem}}' 2>/dev/null | grep -q 'Docker Desktop'; then
  echo "skip 앱 UID 10001의 비밀 파일 읽기 거절(이 Docker Desktop 경로는 권한을 강제하지 않음, Linux에서 확인)"
else
  expect "UID 10002는 읽음, 앱 UID 10001은 못 읽음" "$reads" "read denied"
fi
expect "끝난 Migration·GRANT 컨테이너는 다음 배포가 지워 남지 않음" "$(docker ps -aq --filter "name=^$T-app-(migrate|grants)$" | wc -l | tr -d ' ')" 0

echo "== 20. 지표 포트(METRICS_ADDRESS)와 /healthz 이미지"
cp "$W/deploy.env" "$W/deploy.env.bak"
for bad in 'METRICS_ADDRESS=0.0.0.0' 'METRICS_ADDRESS=127.0.0.1' 'METRICS_ADDRESS=52.78.1.1' 'METRICS_ADDRESS=10.0.1.5
METRICS_GREEN_PORT=9091'; do
  { cat "$W/deploy.env.bak"; printf '%s\n' "$bad"; } >"$W/deploy.env"
  expect "지표 주소·포트 거절($(tr '\n' ' ' <<<"$bad"))" "$(deploy "$IMG_hz1")" 2
done
mv "$W/deploy.env.bak" "$W/deploy.env"
# 사설 IP 흉내: Docker 다리 네트워크(10.250.77.0/24)를 만들면 Linux Docker 호스트에 10.250.77.1이 생긴다(앱 EC2의 사설 IP 자리).
# Docker Desktop(macOS·Windows)은 공개 포트를 VM이 아니라 바깥 OS에서 열어 그 주소에 묶지 못한다. 그때는 넘긴 인자와 안전한 실패만 본다
docker network create --subnet 10.250.77.0/24 --gateway 10.250.77.1 $T-metrics >/dev/null
mport() { if [ "$(active)" = 127.0.0.1:18081 ]; then echo 19091; else echo 19092; fi; }
oport() { if [ "$(active)" = 127.0.0.1:18081 ]; then echo 19092; else echo 19091; fi; }
scrape() { runner curl -s --max-time 3 "http://$1/actuator/prometheus" 2>/dev/null | grep -oE 'version="[a-z0-9]+"' || echo none; }
if docker run --rm -d --name $T-bindprobe -p 10.250.77.1:19099:80 "$NGINX_IMAGE" >/dev/null 2>&1; then
  docker rm -f $T-bindprobe >/dev/null 2>&1
  bindable=yes
else
  docker rm -f $T-bindprobe >/dev/null 2>&1
  bindable=no
fi
{ cat "$W/deploy.env"; printf 'METRICS_ADDRESS=10.250.77.1\nMETRICS_BLUE_PORT=19091\nMETRICS_GREEN_PORT=19092\n'; } >"$W/deploy.env.m"
mv "$W/deploy.env" "$W/deploy.env.bak"; mv "$W/deploy.env.m" "$W/deploy.env"
before="$(active)"
if [ $bindable = yes ]; then
  expect "/healthz만 주는 이미지 배포 → 0" "$(deploy "$IMG_hz1")" 0
  expect "전환됨(활성 슬롯 바뀜)" "$([ "$(active)" != "$before" ] && echo yes || echo no)" yes
  expect "nginx 경유 응답=hz1" "$(edge_version)" hz1
  expect "활성 슬롯의 지표 포트(사설 주소)=hz1" "$(scrape 10.250.77.1:$(mport))" 'version="hz1"'
  expect "지표 포트는 127.0.0.1에 열리지 않음" "$(scrape 127.0.0.1:$(mport))" none
  expect "/healthz 이미지 → /healthz 이미지 배포 → 0" "$(deploy "$IMG_hz2")" 0
  expect "새 활성 슬롯 지표=hz2" "$(scrape 10.250.77.1:$(mport))" 'version="hz2"'
  expect "이전 슬롯 지표 포트는 닫힘(이전 앱 멈춤)" "$(scrape 10.250.77.1:$(oport))" none
else
  echo "skip 사설 주소 연결(이 Docker Desktop은 10.250.77.1에 공개 포트를 묶지 못함, Linux에서 확인)"
  want="$( [ "$before" = 127.0.0.1:18081 ] && echo 19092 || echo 19091)"
  : >"$W/calls.log"
  expect "묶지 못하면 13, 이전 앱 그대로" "$(deploy "$IMG_hz1") $(active)" "13 $before"
  expect "새 슬롯에 넘긴 지표 연결 인자(사설 주소:슬롯 포트:9091)" "$(grep -c -- "-p 10.250.77.1:$want:9091" "$W/calls.log")" 1
fi
mv "$W/deploy.env.bak" "$W/deploy.env"
# 새 이미지의 /healthz가 DOWN(DB에 닿지 못함, 503)이면 /actuator/health(새 이미지에는 없음, 404)로 대신 통과하지 않는다
before="$(active)"; vbefore="$(edge_version)"
expect "/healthz DOWN 이미지 → 14, 전환하지 않음" "$(deploy "$IMG_hzdown") $(active)" "14 $before"
expect "nginx 경유 응답은 이전 앱 그대로($vbefore)" "$(edge_version)" "$vbefore"
expect "/healthz만 주는 이미지(지표 연결 없음) 배포 → 0" "$(deploy "$IMG_hz2")" 0
expect "nginx 경유 응답=hz2" "$(edge_version)" hz2
expect "/actuator/health 이미지로 다시 배포(되돌리기 대상 계약) → 0" "$(deploy "$IMG_v3")" 0
expect "nginx 경유 응답=v3" "$(edge_version)" v3
expect "METRICS_ADDRESS가 없으면 지표 포트를 내보내지 않음" "$(docker container inspect -f '{{json .HostConfig.PortBindings}}' "$T-app-$( [ "$(active)" = 127.0.0.1:18081 ] && echo blue || echo green)" | grep -c '9091/tcp')" 0
docker network rm $T-metrics >/dev/null

echo "== 기록 형식"
lines="$(wc -l <"$W/state/history.jsonl" | tr -d ' ')"
bad_lines="$(grep -cvE '^\{"deploy_id":"[0-9TZ-]+","image":"[^"]*","started_at":"[0-9TZ:-]+",' "$W/state/history.jsonl")"
expect "모든 줄이 같은 머리 형식(${lines}줄)" "$bad_lines" 0

echo "passed=$passed failed=$failed"
[ "$failed" -eq 0 ]
