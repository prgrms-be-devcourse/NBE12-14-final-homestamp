#!/usr/bin/env bash
# HomeStamp 블루/그린 배포 실행기(앱 EC2). CD가 SSM 문서로 부른다(04 9-2, 런북 docs/runbooks/배포-블루그린.md).
#
#   deploy.sh [--config 파일] --previous-rollback safe|unsafe <IMAGE_REPOSITORY>@sha256:<64자>   배포
#   deploy.sh [--config 파일] --status                                                         지금 상태 보기
#
# --previous-rollback(기본값 없음, 빠지면 아무것도 바꾸기 전에 2): 지금 판(이전 판)이 이번 배포로 DB에 생길 수 있는 값을 모두 읽어
#   되돌려도 되는지. 근거는 04 8장 "저장하는 enum 값 추가"와 배포 대장이다. unsafe면 전환 뒤 확인이 실패해도 이전 판으로 되돌리지 않고
#   API 점검(503)으로 둔다(18). 점검 중에 하는 배포는 값과 상관없이 실패하면 다시 점검이다
#
# 순서: 잠금 → 활성 슬롯 → 이미지 받기 → --migrate → --apply-grants → 비활성 슬롯에 새 앱 → 헬스 체크
#       → nginx 전환 → 전환 뒤 확인(실패하면 safe는 이전 슬롯으로 되돌림, unsafe·점검 중은 API 점검) → 이전 앱 멈춤 → 기록 → 잠금 해제
#
# - 활성 슬롯은 nginx upstream 파일이 가리키는 주소로만 판단한다(트래픽이 실제로 가는 곳)
# - DB 변경(Migration·GRANT)은 어떤 실패에서도 되돌리지 않는다. 스키마는 이전 앱과도 맞게 쓴다(04 8장)
# - 비밀값은 읽지도 출력하지도 않는다. 앱은 SSM을 직접 읽고(prod 프로필), Migration 비밀 폴더는 내용을 보지 않고
#   읽기 전용으로 넘기기만 한다. 웹 앱 로그는 이 출력에 옮기지 않는다(docker logs로 따로 본다). Migration·GRANT 출력은
#   끝난 뒤 마지막 100줄만 옮긴다(#173·#299: 값을 넣지 않는 문장)
#
# 종료 코드: 0 성공·이미 배포됨 | 2 인자·설정 | 3 다른 배포 중 | 4 활성 슬롯을 알 수 없음 | 5 이전 Migration 컨테이너가 아직 실행 중
#            10 이미지 | 11 --migrate(비밀 폴더 검사·실패·시간 초과) | 12 --apply-grants(실패·시간 초과) | 13 새 앱 시작 | 14 헬스 체크 | 15 nginx 전환(이전 앱 유지)
#            16 전환 뒤 확인 실패(safe: 되돌림) | 17 되돌리기·점검 전환 실패(두 앱 모두 남김, 손으로 복구)
#            18 전환 뒤 확인 실패, 이전 판은 되돌리기 대상이 아님 → API 점검(503, 두 앱 멈춤, 고친 이미지로 다시 배포) | 129·130·143 신호로 중단
set -euo pipefail
set +x
umask 027

readonly EXIT_USAGE=2 EXIT_BUSY=3 EXIT_STATE=4 EXIT_LEFTOVER=5
readonly EXIT_IMAGE=10 EXIT_MIGRATE=11 EXIT_GRANTS=12 EXIT_START=13 EXIT_HEALTH=14
readonly EXIT_SWITCH=15 EXIT_VERIFY=16 EXIT_ROLLBACK=17 EXIT_MAINTENANCE=18

log() { printf '%s deploy: %s\n' "$(date -u +%Y-%m-%dT%H:%M:%SZ)" "$*"; }
die() {
  local code=$1
  shift
  log "실패: $*" >&2
  exit "$code"
}

here="$(cd "$(dirname "$0")" && pwd)"
config="$here/deploy.env"
mode=deploy
image=""
previous_rollback=""
# 계획된 API 점검 배포(--maintenance): 이전 앱의 쓰기를 멈춘 뒤에만 Migration한다(V34처럼 이전 앱과 같은 줄을 다루는 데이터 Migration, 런북 "계획된 점검 배포")
planned=false
while (($#)); do
  case "$1" in
    --config)
      (($# >= 2)) || die $EXIT_USAGE "--config 뒤에 파일이 없습니다"
      config=$2
      shift 2
      ;;
    --status)
      mode=status
      shift
      ;;
    --previous-rollback)
      (($# >= 2)) || die $EXIT_USAGE "--previous-rollback 뒤에 safe 또는 unsafe가 없습니다"
      previous_rollback=$2
      shift 2
      ;;
    --maintenance)
      planned=true
      shift
      ;;
    -*) die $EXIT_USAGE "모르는 옵션입니다" ;;
    *)
      [[ -z $image ]] || die $EXIT_USAGE "이미지는 하나만 줍니다"
      image=$1
      shift
      ;;
  esac
done

# ---- 설정: KEY=value 줄만 읽는다(source 하지 않음). 비밀값은 넣지 않는 파일이다
KEYS="IMAGE_REPOSITORY BLUE_PORT GREEN_PORT NAME_PREFIX MIGRATION_UID MIGRATION_SECRETS_DIR UPSTREAM_FILE SWITCH_CMD
POST_SWITCH_URL POST_SWITCH_RESOLVE POST_SWITCH_EXPECT STATE_DIR LOCK_FILE HEALTH_TIMEOUT APP_MEMORY STOP_TIMEOUT
MIGRATE_TIMEOUT GRANTS_TIMEOUT VERIFY_TIMEOUT MAINTENANCE_PORT METRICS_ADDRESS METRICS_BLUE_PORT METRICS_GREEN_PORT"
BLUE_PORT=8081
GREEN_PORT=8082
# API 점검 주소의 포트: 아무 앱도 듣지 않는 127.0.0.1 포트. nginx가 연결하지 못해 /api/ 전체에 503 Problem Details를 준다(@api_unavailable)
MAINTENANCE_PORT=8089
NAME_PREFIX=homestamp-app
MIGRATION_SECRETS_DIR=/etc/homestamp/migration
UPSTREAM_FILE=/opt/homestamp/nginx/run/upstream/upstream.conf
SWITCH_CMD=/opt/homestamp/nginx/switch-upstream.sh
POST_SWITCH_RESOLVE=""
# 인증 없이 /api/에 가면 앱(Spring Security)만 401을 준다. nginx 자신의 404·503은 통과하지 못한다
POST_SWITCH_EXPECT=401
# 일회성 실행의 제한 시간(초). --apply-grants를 모르는 이미지는 웹 앱으로 떠 끝나지 않으므로 반드시 끝을 둔다
MIGRATE_TIMEOUT=900
GRANTS_TIMEOUT=300
# 전환 뒤 확인을 다시 묻는 시간(초). switch-upstream.sh가 reload 끝을 기다린 뒤라 보통 첫 요청에서 끝난다
VERIFY_TIMEOUT=20
STATE_DIR=/var/lib/homestamp/deploy
LOCK_FILE=/run/lock/homestamp-deploy.lock
HEALTH_TIMEOUT=120
APP_MEMORY=800m
STOP_TIMEOUT=30
IMAGE_REPOSITORY=""
MIGRATION_UID=""
POST_SWITCH_URL=""
# 지표 수집(04 11장 "수집 경로"): 앱 컨테이너의 관리 포트 9091(prod 이미지)을 이 EC2 사설 IP의 슬롯별 포트로 내보낸다.
# 비우면 내보내지 않는다(이전 동작). 보안 그룹이 모니터링 EC2에서만 9091~9092를 받는다. 127.0.0.1·0.0.0.0·공인 IP는 받지 않는다
METRICS_ADDRESS=""
METRICS_BLUE_PORT=9091
METRICS_GREEN_PORT=9092

[[ -f $config ]] || die $EXIT_USAGE "설정 파일이 없습니다: $config"
while IFS= read -r line || [[ -n $line ]]; do
  [[ -z $line || $line == \#* ]] && continue
  [[ $line =~ ^([A-Z_]+)=(.*)$ ]] || die $EXIT_USAGE "설정 줄 형식이 아닙니다(KEY=value)"
  key=${BASH_REMATCH[1]}
  case " ${KEYS//$'\n'/ } " in
    *" $key "*) printf -v "$key" '%s' "${BASH_REMATCH[2]}" ;;
    *) die $EXIT_USAGE "모르는 설정입니다: $key" ;;
  esac
done <"$config"

check() { [[ $2 =~ $3 ]] || die $EXIT_USAGE "$1 값이 형식에 맞지 않습니다"; }
check IMAGE_REPOSITORY "$IMAGE_REPOSITORY" '^[a-z0-9]([a-z0-9._:-]*[a-z0-9])?(/[a-z0-9]([a-z0-9._-]*[a-z0-9])?)+$'
check BLUE_PORT "$BLUE_PORT" '^[1-9][0-9]{3,4}$'
check GREEN_PORT "$GREEN_PORT" '^[1-9][0-9]{3,4}$'
((BLUE_PORT != GREEN_PORT && BLUE_PORT <= 65535 && GREEN_PORT <= 65535)) || die $EXIT_USAGE "BLUE_PORT·GREEN_PORT가 잘못됐습니다"
check MAINTENANCE_PORT "$MAINTENANCE_PORT" '^[1-9][0-9]{3,4}$'
((MAINTENANCE_PORT != BLUE_PORT && MAINTENANCE_PORT != GREEN_PORT && MAINTENANCE_PORT <= 65535)) ||
  die $EXIT_USAGE "MAINTENANCE_PORT는 BLUE_PORT·GREEN_PORT와 다른 포트여야 합니다"
check NAME_PREFIX "$NAME_PREFIX" '^[a-z][a-z0-9-]{0,40}$'
check MIGRATION_UID "$MIGRATION_UID" '^[1-9][0-9]*:[1-9][0-9]*$'
for key in MIGRATION_SECRETS_DIR UPSTREAM_FILE SWITCH_CMD STATE_DIR LOCK_FILE; do
  check "$key" "${!key}" '^/[A-Za-z0-9._/-]+$'
done
check POST_SWITCH_URL "$POST_SWITCH_URL" '^https?://[A-Za-z0-9.-]+(:[0-9]+)?/[A-Za-z0-9._/-]*$'
# nginx는 127.0.0.1에서 온 요청에만 확인 헤더를 붙인다. 다른 곳으로 가면 매 배포가 16으로 끝나므로 처음부터 2로 막는다
[[ $POST_SWITCH_URL =~ ^https?://([A-Za-z0-9.-]+)(:([0-9]+))?/ ]] || die $EXIT_USAGE "POST_SWITCH_URL 값이 형식에 맞지 않습니다"
url_host=${BASH_REMATCH[1]}
url_port=${BASH_REMATCH[3]:-$([[ $POST_SWITCH_URL == https:* ]] && echo 443 || echo 80)}
if [[ -n $POST_SWITCH_RESOLVE ]]; then
  check POST_SWITCH_RESOLVE "$POST_SWITCH_RESOLVE" '^[A-Za-z0-9.-]+:[0-9]+:127\.0\.0\.1$'
  [[ ${POST_SWITCH_RESOLVE%:127.0.0.1} == "$url_host:$url_port" ]] ||
    die $EXIT_USAGE "POST_SWITCH_RESOLVE의 이름·포트가 POST_SWITCH_URL과 다릅니다(그러면 curl이 이 값을 쓰지 않음)"
elif [[ $url_host != 127.0.0.1 ]]; then
  die $EXIT_USAGE "POST_SWITCH_RESOLVE가 없으면 POST_SWITCH_URL이 127.0.0.1이어야 합니다(nginx가 127.0.0.1 요청에만 확인 헤더를 붙임)"
fi
check HEALTH_TIMEOUT "$HEALTH_TIMEOUT" '^[1-9][0-9]{0,2}$'
check APP_MEMORY "$APP_MEMORY" '^[1-9][0-9]*[mg]$'
check STOP_TIMEOUT "$STOP_TIMEOUT" '^[1-9][0-9]{0,2}$'
check POST_SWITCH_EXPECT "$POST_SWITCH_EXPECT" '^[1-5][0-9][0-9]$'
check MIGRATE_TIMEOUT "$MIGRATE_TIMEOUT" '^[1-9][0-9]{0,4}$'
check GRANTS_TIMEOUT "$GRANTS_TIMEOUT" '^[1-9][0-9]{0,4}$'
check VERIFY_TIMEOUT "$VERIFY_TIMEOUT" '^[1-9][0-9]{0,2}$'
if [[ -n $METRICS_ADDRESS ]]; then
  check METRICS_ADDRESS "$METRICS_ADDRESS" '^10\.([0-9]{1,3}\.){2}[0-9]{1,3}$'
  check METRICS_BLUE_PORT "$METRICS_BLUE_PORT" '^[1-9][0-9]{3,4}$'
  check METRICS_GREEN_PORT "$METRICS_GREEN_PORT" '^[1-9][0-9]{3,4}$'
  ((METRICS_BLUE_PORT != METRICS_GREEN_PORT && METRICS_BLUE_PORT <= 65535 && METRICS_GREEN_PORT <= 65535)) ||
    die $EXIT_USAGE "METRICS_BLUE_PORT·METRICS_GREEN_PORT가 잘못됐습니다"
fi
for tool in docker curl flock; do
  command -v "$tool" >/dev/null || die $EXIT_USAGE "$tool 명령이 없습니다"
done

slot_port() { if [[ $1 == blue ]]; then echo "$BLUE_PORT"; else echo "$GREEN_PORT"; fi; }
slot_name() { echo "$NAME_PREFIX-$1"; }
other_slot() { if [[ $1 == blue ]]; then echo green; else echo blue; fi; }

# upstream 파일의 server 주소 하나 → blue/green/maintenance(API 점검)/none. 그 밖이면 unknown
read_active() {
  [[ -e $UPSTREAM_FILE ]] || {
    echo none
    return
  }
  local servers
  servers="$(grep -oE 'server[[:space:]]+[^;[:space:]]+;' "$UPSTREAM_FILE" | awk '{print $2}' | tr -d ';' || true)"
  case "$servers" in
    "127.0.0.1:$BLUE_PORT") echo blue ;;
    "127.0.0.1:$GREEN_PORT") echo green ;;
    "127.0.0.1:$MAINTENANCE_PORT") echo maintenance ;;
    *) echo unknown ;;
  esac
}

c_field() { docker container inspect -f "$2" "$1" 2>/dev/null || true; }
c_exists() { docker container inspect "$1" >/dev/null 2>&1; }
c_running() { [[ "$(c_field "$1" '{{.State.Running}}')" == true ]]; }
# 멈추고 멈춘 것을 확인한다. 컨테이너가 없으면 멈춘 것, 목록·inspect가 실패하거나 Running이 false가 아니면 1
stop_confirmed() {
  local n="$1" ids running
  ids="$(docker container ls -a -q --filter "name=^/${n}\$" 2>/dev/null)" || return 1
  [[ -n $ids ]] || return 0
  docker stop -t "$STOP_TIMEOUT" "$n" >/dev/null 2>&1 || true
  running="$(docker container inspect -f '{{.State.Running}}' "$n" 2>/dev/null)" || return 1
  [[ $running == false ]]
}


if [[ $mode == status ]]; then
  [[ -z $image ]] || die $EXIT_USAGE "--status에는 이미지를 주지 않습니다"
  [[ $planned == false ]] || die $EXIT_USAGE "--status에는 --maintenance를 주지 않습니다"
  echo "active: $(read_active)"
  for s in blue green; do
    n="$(slot_name "$s")"
    if c_exists "$n"; then
      echo "$s: $(c_field "$n" '{{.State.Status}} restart={{.HostConfig.RestartPolicy.Name}} image={{.Config.Image}}')"
    else
      echo "$s: 없음"
    fi
  done
  if [[ -f $STATE_DIR/last.json ]]; then echo "last: $(cat "$STATE_DIR/last.json")"; fi
  if [[ -f $STATE_DIR/in-progress.json ]]; then echo "in-progress(끝나지 않은 배포): $(cat "$STATE_DIR/in-progress.json")"; fi
  if [[ -f $STATE_DIR/maintenance.json ]]; then echo "maintenance(API 점검 기록): $(cat "$STATE_DIR/maintenance.json")"; fi
  exit 0
fi

[[ -n $image ]] || die $EXIT_USAGE "배포할 이미지가 없습니다"
[[ $image == "$IMAGE_REPOSITORY@sha256:"* && ${image#"$IMAGE_REPOSITORY@sha256:"} =~ ^[0-9a-f]{64}$ ]] ||
  die $EXIT_USAGE "이미지는 $IMAGE_REPOSITORY@sha256:<64자>만 받습니다(태그만으로는 배포하지 않음)"
# 이전 판을 되돌려도 되는지는 배포마다 사람이 정해 넘긴다. 모르게 되돌리지 않도록 기본값을 두지 않는다
[[ $previous_rollback == safe || $previous_rollback == unsafe ]] ||
  die $EXIT_USAGE "--previous-rollback safe|unsafe가 필요합니다(04 8장, 런북 \"이전 판 되돌리기 판단\")"

# ---- 잠금: 배포 전체를 직렬화한다. 기다리지 않고 거절한다(CD가 다시 실행). 프로세스가 끝나면 커널이 풀어 준다
mkdir -p "$(dirname "$LOCK_FILE")"
exec 9>>"$LOCK_FILE"
flock -n 9 || die $EXIT_BUSY "다른 배포가 진행 중입니다"

# ---- 기록
mkdir -p "$STATE_DIR"
chmod 0750 "$STATE_DIR"
history="$STATE_DIR/history.jsonl"
deploy_id="$(date -u +%Y%m%dT%H%M%SZ)-$$"
started_at="$(date -u +%Y-%m-%dT%H:%M:%SZ)"
step=state
result=failed
prev_slot=none
prev_running=false
rolled_back=false
maintenance=false
interrupted=0
maint_file="$STATE_DIR/maintenance.json"

append() {
  printf '%s\n' "$1" >>"$history"
  chmod 0640 "$history"
}

if [[ -f $STATE_DIR/in-progress.json ]]; then
  log "끝나지 않은 이전 배포 기록이 있습니다(강제 종료로 추정). 중단으로 남깁니다"
  left="$(cat "$STATE_DIR/in-progress.json")"
  append "${left%\}},\"result\":\"interrupted\",\"detected_at\":\"$started_at\",\"db_changes_rolled_back\":false}"
fi
printf '{"deploy_id":"%s","image":"%s","started_at":"%s"}\n' "$deploy_id" "$image" "$started_at" >"$STATE_DIR/in-progress.json"

finish() {
  local rc=$? failed_step=null active
  trap - EXIT
  if ((rc == 0)); then
    [[ $result == noop ]] || result=success
  elif ((interrupted)); then
    result=interrupted
  else
    result=failed
  fi
  ((rc == 0)) || failed_step="\"$step\""
  active="$(read_active)"
  local record
  record="$(printf '{"deploy_id":"%s","image":"%s","started_at":"%s","finished_at":"%s","result":"%s","exit_code":%d,"failed_step":%s,"prev_slot":"%s","prev_running":%s,"active_slot":"%s","rolled_back":%s,"db_changes_rolled_back":false,"previous_rollback":"%s","maintenance":%s,"planned_maintenance":%s}' \
    "$deploy_id" "$image" "$started_at" "$(date -u +%Y-%m-%dT%H:%M:%SZ)" "$result" "$rc" "$failed_step" \
    "$prev_slot" "$prev_running" "$active" "$rolled_back" "$previous_rollback" "$maintenance" "$planned")"
  append "$record"
  printf '%s\n' "$record" >"$STATE_DIR/last.json.tmp" && mv "$STATE_DIR/last.json.tmp" "$STATE_DIR/last.json"
  rm -f "$STATE_DIR/in-progress.json"
  log "끝: result=$result exit=$rc active=$active"
  exit "$rc"
}
trap finish EXIT
trap 'interrupted=1; exit 143' TERM
trap 'interrupted=1; exit 130' INT
trap 'interrupted=1; exit 129' HUP

log "시작: $deploy_id $image"

# 전환 뒤 확인(8단계·되돌리기·noop 확인에서 같이 쓴다): upstream이 그 슬롯이고, nginx를 거친 요청에 그 슬롯의 앱이 답한다.
#   응답 코드가 POST_SWITCH_EXPECT(기본 401)이고 nginx가 붙인 X-Homestamp-Upstream(127.0.0.1에서 온 요청에만, 앱이 보낸
#   같은 이름은 nginx가 지움)이 정확히 한 줄로 그 슬롯 주소일 때만 통과한다. 이전 슬롯의 401, nginx 자신의 404·503,
#   헤더 없음·여러 줄·다른 주소는 통과하지 못한다. 매번 새 연결(curl 새 실행)로 VERIFY_TIMEOUT초 안에서 다시 묻는다
# API 점검(maintenance)은 같은 방식으로 503과 점검 주소를 본다: nginx가 연결하지 못해 @api_unavailable로 답했다는 뜻이다(앱의 503이 아님)
verify() { # <슬롯|maintenance>
  [[ "$(read_active)" == "$1" ]] || return 1
  local want hdr code got n deadline=$((SECONDS + VERIFY_TIMEOUT)) expect=$POST_SWITCH_EXPECT
  local args=(-sS -o /dev/null -D - --max-time 5)
  if [[ $1 == maintenance ]]; then
    want="127.0.0.1:$MAINTENANCE_PORT"
    expect=503
  else
    want="127.0.0.1:$(slot_port "$1")"
  fi
  [[ -z $POST_SWITCH_RESOLVE ]] || args+=(--resolve "$POST_SWITCH_RESOLVE")
  while :; do
    hdr="$(curl "${args[@]}" "$POST_SWITCH_URL" 2>/dev/null | tr -d '\r' || true)"
    code="$(awk 'NR==1{print $2}' <<<"$hdr")"
    n="$(grep -ci '^x-homestamp-upstream:' <<<"$hdr" || true)"
    got="$(grep -i '^x-homestamp-upstream:' <<<"$hdr" | head -n 1 | cut -d: -f2- | tr -d ' ' || true)"
    [[ $code == "$expect" && $n == 1 && $got == "$want" ]] && return 0
    if ((SECONDS >= deadline)); then
      log "전환 뒤 확인 실패($1): 응답 ${code:-없음}, 답한 앱 ${got:-알 수 없음}(헤더 ${n:-0}줄), 기대 $expect·$want"
      return 1
    fi
    sleep 1
  done
}
# <포트>의 앱이 UP인지 한 번 본다. 관리 포트를 뗀 이미지(prod 지표 수집 뒤)는 앱 포트의 /healthz, 그 전 이미지는 /actuator/health에
# 같은 전체 상태를 준다. 되돌리기 대상(이전 이미지)도 보므로 둘 다 본다
health_up() {
  local path
  for path in /healthz /actuator/health; do
    [[ "$(curl -fsS --max-time 3 "http://127.0.0.1:$1$path" 2>/dev/null || true)" == *'"status":"UP"'* ]] && return 0
  done
  return 1
}
healthy() { # <포트>: VERIFY_TIMEOUT초 안에 health_up
  local deadline=$((SECONDS + VERIFY_TIMEOUT))
  until health_up "$1"; do
    ((SECONDS < deadline)) || return 1
    sleep 1
  done
}

# ---- 1. 활성 슬롯
active="$(read_active)"
[[ $active != unknown ]] || die $EXIT_STATE "upstream이 blue·green·점검 주소가 아닙니다. 손으로 확인하세요(런북 복구)"
prev_slot=$active
in_maintenance=false
# 이전 판의 슬롯(점검으로 들어갈 때 기록하고, 점검 중 배포는 이 슬롯을 건드리지 않는다)
old_slot=$active
if [[ $active == maintenance ]]; then
  # 점검 중: 어느 슬롯이 이전 판인지는 점검 기록으로만 안다. 없거나 모양이 다르면 추측하지 않는다
  m="$(cat "$maint_file" 2>/dev/null || true)"
  [[ $m =~ \"prev_slot\":\"(blue|green|none)\",\"failed_slot\":\"(blue|green)\" ]] ||
    die $EXIT_STATE "API 점검 중인데 점검 기록($maint_file)이 없거나 형식이 아닙니다. 손으로 확인하세요(런북 \"API 점검\")"
  in_maintenance=true
  old_slot=${BASH_REMATCH[1]}
  target=${BASH_REMATCH[2]}
  log "API 점검 중입니다(이전 판 슬롯=$old_slot). 실패했던 슬롯($target)에 새 앱을 띄우고 이전 판 앱은 되돌리지 않습니다"
  # 점검에서는 이전 판 앱이 트래픽을 받지 않는다. 돌고 있으면(점검으로 바꾼 뒤 멈추기 전에 끊긴 배포, 손으로 띄움) 예약 작업만 도니 멈춘다.
  # 멈춘 것을 확인하지 못하면 아무것도 바꾸지 않고 4. 9단계에서 점검을 끝낼 때 한 번 더 확인한다
  if [[ $old_slot != none ]]; then
    if c_running "$(slot_name "$old_slot")"; then log "점검 중인데 이전 판 앱($(slot_name "$old_slot"))이 돌고 있어 멈춥니다"; fi
    stop_confirmed "$(slot_name "$old_slot")" ||
      die $EXIT_STATE "점검 중 이전 판 앱($(slot_name "$old_slot"))이 멈춘 것을 확인하지 못했습니다. 아무것도 바꾸지 않았습니다. 손으로 멈추고 확인한 뒤 다시 배포하세요(런북 \"API 점검\")"
  fi
  # 실패했던 슬롯의 앱도 Migration 전에 멈춘다(17로 두 앱이 남은 경우 등). 트래픽은 받지 않아도 예약 작업이 쓸 수 있다. 5단계에서 지우고 새로 띄운다
  stop_confirmed "$(slot_name "$target")" ||
    die $EXIT_STATE "점검 중 실패했던 슬롯의 앱($(slot_name "$target"))이 멈춘 것을 확인하지 못했습니다. 아무것도 바꾸지 않았습니다. 손으로 멈추고 확인한 뒤 다시 배포하세요(런북 \"API 점검\")"
else
  # upstream이 기준이다: 점검 주소가 아니면 남은 점검 기록은 끝난 것이다(점검 전환이 실패해 17로 끝난 경우 등)
  if [[ -f $maint_file ]]; then
    log "점검 기록이 남아 있지만 upstream이 점검 주소가 아닙니다. 기록을 지웁니다"
    rm -f "$maint_file"
  fi
  if [[ $active == none ]]; then
    target=blue
  else
    target="$(other_slot "$active")"
    if c_running "$(slot_name "$active")"; then prev_running=true; fi
  fi
fi
if [[ $planned == true ]]; then
  [[ $active != none ]] || die $EXIT_USAGE "활성 슬롯이 없어 계획된 점검 배포가 필요 없습니다(--maintenance 없이 배포)"
  [[ $active != maintenance ]] || log "이미 API 점검 중입니다. --maintenance는 점검 중 배포와 같습니다"
fi
target_name="$(slot_name "$target")"
target_port="$(slot_port "$target")"
log "활성=$active(실행 중=$prev_running) → 새 슬롯=$target(127.0.0.1:$target_port), 이전 판 되돌리기=$previous_rollback"

for once in migrate grants; do
  n="$NAME_PREFIX-$once"
  if c_running "$n"; then die $EXIT_LEFTOVER "이전 $once 컨테이너가 아직 실행 중입니다. 끝난 뒤 다시 배포하세요"; fi
  if c_exists "$n"; then docker rm "$n" >/dev/null; fi
done

# ---- 2. 이미지: digest로 받고, 받은 이미지가 그 digest인지 확인한다
step=image
docker pull -q "$image" >/dev/null || die $EXIT_IMAGE "이미지를 받지 못했습니다"
docker image inspect -f '{{range .RepoDigests}}{{println .}}{{end}}' "$image" | grep -qxF "$image" ||
  die $EXIT_IMAGE "받은 이미지의 digest가 다릅니다"

# 같은 이미지라도 바로 noop으로 끝내지 않는다. 전환 뒤 확인 전에 배포가 멈췄으면(SSM 제한 시간·재시작) upstream은
# 확인한 적 없는 슬롯을 가리킬 수 있다. 활성 슬롯의 헬스와 전환 뒤 확인을 통과해야 noop이고, 아니면 바꾸지 않고 4로 멈춘다
# 계획된 점검 배포는 바꿀 것이 있을 때만 한다. 같은 이미지가 활성 슬롯에서 돌면 점검으로 들어가지 않고 noop으로도 끝내지 않는다.
# 다만 끊긴 배포가 확인하지 않은 슬롯일 수 있어 noop과 같은 확인을 먼저 한다: 통과하면 2(바꾼 것 없음), 아니면 4.
# 활성 앱이 멈춰 있으면(prev_running=false) 같은 이미지라도 복구 배포로 진행한다
if [[ $planned == true && $prev_running == true && "$(c_field "$(slot_name "$active")" '{{.Config.Image}}')" == "$image" ]]; then
  step=noop-check
  if ! healthy "$(slot_port "$active")" || ! verify "$active"; then
    die $EXIT_STATE "같은 이미지가 활성 슬롯($active)에 있지만 헬스나 전환 뒤 확인을 통과하지 못했습니다. 점검으로 들어가지 않고 아무것도 바꾸지 않습니다(런북 \"같은 이미지인데 확인 실패\")"
  fi
  die $EXIT_USAGE "활성 슬롯($active)이 이미 이 이미지이고 확인을 통과했습니다. 계획된 점검 배포를 하지 않습니다(아무것도 바꾸지 않음)"
fi
if [[ $prev_running == true && "$(c_field "$(slot_name "$active")" '{{.Config.Image}}')" == "$image" ]]; then
  step=noop-check
  if ! healthy "$(slot_port "$active")" || ! verify "$active"; then
    die $EXIT_STATE "같은 이미지가 활성 슬롯($active)에 있지만 헬스나 전환 뒤 확인을 통과하지 못했습니다. noop으로 보지 않고 아무것도 바꾸지 않습니다(런북 \"같은 이미지인데 확인 실패\")"
  fi
  # 확인을 통과한 슬롯이 활성인데 다른 슬롯도 떠 있으면 멈춘 배포가 9단계를 못 한 것이다. 그 단계만 마친다(지우지 않음)
  other_name="$(slot_name "$(other_slot "$active")")"
  if c_running "$other_name"; then
    log "확인을 통과했고, 멈춘 배포가 남긴 이전 슬롯 앱이 실행 중입니다. 멈춥니다(지우지 않음)"
    stop_confirmed "$other_name" ||
      die $EXIT_ROLLBACK "활성 슬롯($active)은 확인을 통과했지만 이전 슬롯 앱($other_name)이 멈춘 것을 확인하지 못했습니다. 정상 배포로 보지 않습니다. 예약 작업이 함께 돌 수 있으니 손으로 멈추고 확인하세요(런북 \"종료 코드\" 17)"
  fi
  result=noop
  log "같은 이미지가 활성 슬롯에서 실행 중이고 확인을 통과했습니다. 새로 배포하지 않습니다"
  exit 0
fi

# ---- 3·4. Migration → GRANT (같은 이미지, 일회성, 비밀 폴더는 읽기 전용, 0이 아니면 새 앱을 시작하지 않는다)
# Migration 비밀 폴더는 내용을 읽지 않고 모양만 본다(04 6장 4개 파일 계약). 하나라도 어긋나면 Migration 전에 11로 멈춘다.
# - 폴더: 링크가 아닌 폴더, 소유자 MIGRATION_UID, 0500. 정해진 4개 이름만(앱 MigrationSettings와 같은 규칙)
# - 파일: 링크가 아닌 일반 파일, 소유자 MIGRATION_UID, 0400, 비어 있지 않음(크기만 보고 내용은 읽지 않음)
# - 상위 경로(/까지): 링크가 아니고 root 소유, 그룹·남 쓰기 막힘(SSM 문서의 전환기 검사와 같은 방식). 남이 폴더를 바꿔 끼우지 못하게
# 오류에는 이름·경로만 쓰고 값은 쓰지 않는다
check_migration_secrets() {
  local dir=$MIGRATION_SECRETS_DIR uid=${MIGRATION_UID%%:*} p om f
  local -a entries
  if [[ $dir == *..* || $dir == */ || $dir == *//* ]]; then
    log "Migration 비밀 폴더 경로에 .. 이나 // 가 있거나 /로 끝납니다"
    return 1
  fi
  if [[ -L $dir || ! -d $dir ]]; then
    log "Migration 비밀 폴더가 없거나 링크입니다: $dir"
    return 1
  fi
  if [[ "$(stat -c '%u %a' "$dir")" != "$uid 500" ]]; then
    log "Migration 비밀 폴더의 소유자·권한이 다릅니다(소유자 MIGRATION_UID, 0500): $dir"
    return 1
  fi
  p="$(dirname "$dir")"
  while :; do
    if [[ -L $p || ! -d $p ]]; then
      log "Migration 비밀 폴더의 상위 경로가 폴더가 아니거나 링크입니다: $p"
      return 1
    fi
    om="$(stat -c '%u %a' "$p")"
    if [[ ${om% *} != 0 ]] || ((8#${om#* } & 8#022)); then
      log "Migration 비밀 폴더의 상위 경로가 root 소유가 아니거나 그룹·남이 쓸 수 있습니다: $p"
      return 1
    fi
    [[ $p == / ]] && break
    p="$(dirname "$p")"
  done
  for f in spring.datasource.url spring.datasource.username spring.datasource.password app.migration.owner-role; do
    if [[ -L $dir/$f || ! -f $dir/$f ]]; then
      log "Migration 비밀 파일이 없거나 일반 파일이 아닙니다: $f"
      return 1
    fi
    if [[ "$(stat -c '%u %a' "$dir/$f")" != "$uid 400" ]]; then
      log "Migration 비밀 파일의 소유자·권한이 다릅니다(소유자 MIGRATION_UID, 0400): $f"
      return 1
    fi
    if [[ ! -s $dir/$f ]]; then
      log "Migration 비밀 파일이 비어 있습니다: $f"
      return 1
    fi
  done
  shopt -s nullglob dotglob
  entries=("$dir"/*)
  shopt -u nullglob dotglob
  if ((${#entries[@]} != 4)); then
    log "Migration 비밀 폴더에 정해진 4개 이름 밖의 항목이 있습니다"
    return 1
  fi
}
step=migrate
check_migration_secrets ||
  die $EXIT_MIGRATE "Migration 비밀 폴더 검사에 실패했습니다. Migration을 하지 않고 새 앱을 시작하지 않습니다"

# ---- 3a. 계획된 API 점검(--maintenance, 점검 중이 아닐 때): 503으로 바꾸고 이전 앱이 멈춘 것을 확인한 뒤에만 Migration한다.
# nginx 503은 새 요청만 막는다. 이미 들어온 요청·예약 작업의 쓰기는 이전 앱 프로세스가 끝나야 끝난다(커밋하지 못한 트랜잭션은
# 연결이 끊겨 PostgreSQL이 되돌림). 그래서 Running=false를 확인하지 못하면 Migration하지 않는다.
# 여기서부터는 점검 중 배포와 같다: 실패하면 점검(503)에 남고 이전 판으로 돌아가지 않는다(이전 앱은 손으로 멈춘 것이라 재부팅해도 뜨지 않음)
if [[ $planned == true && $active != maintenance ]]; then
  step=maintenance
  rc=0
  curl -s -o /dev/null --max-time 3 "http://127.0.0.1:$MAINTENANCE_PORT/" 2>/dev/null || rc=$?
  ((rc == 7)) || die $EXIT_STATE "점검 포트 $MAINTENANCE_PORT에 연결이 거절되지 않습니다(curl $rc). 점검으로 바꾸지 않았습니다. 아무것도 바꾸지 않았습니다"
  { printf '{"deploy_id":"%s","prev_slot":"%s","failed_slot":"%s","entered_at":"%s","image":"%s","planned":true}\n' \
    "$deploy_id" "$active" "$target" "$(date -u +%Y-%m-%dT%H:%M:%SZ)" "$image" >"$maint_file.tmp" &&
    mv "$maint_file.tmp" "$maint_file" && chmod 0640 "$maint_file"; } 2>/dev/null ||
    die $EXIT_STATE "점검 기록($maint_file)을 쓰지 못해 점검으로 바꾸지 않았습니다. 아무것도 바꾸지 않았습니다"
  if ! "$SWITCH_CMD" "127.0.0.1:$MAINTENANCE_PORT"; then
    rm -f "$maint_file"
    die $EXIT_SWITCH "점검 주소로 전환하지 못했습니다(전환기가 이전 주소로 되돌림). Migration하지 않았고 이전 앱이 그대로 답합니다"
  fi
  if ! verify maintenance; then
    if [[ $prev_running == true ]] && "$SWITCH_CMD" "127.0.0.1:$(slot_port "$active")" && verify "$active"; then
      rm -f "$maint_file"
      die $EXIT_SWITCH "점검(503)을 확인하지 못해 이전 슬롯($active)으로 되돌렸습니다. Migration하지 않았습니다"
    fi
    die $EXIT_ROLLBACK "점검(503)을 확인하지 못했고 이전 슬롯으로 되돌린 것도 확인하지 못했습니다. Migration하지 않았습니다(런북 \"손으로 되돌리기\")"
  fi
  in_maintenance=true
  maintenance=true
  old_slot=$active
  log "계획된 API 점검: /api/ 503 확인. 이전 앱($(slot_name "$active"))을 멈춥니다"
  stop_confirmed "$(slot_name "$active")" ||
    die $EXIT_ROLLBACK "API 점검(503)으로 바꿨지만 이전 앱($(slot_name "$active"))이 멈춘 것을 확인하지 못했습니다. Migration하지 않았습니다. 손으로 멈추고 확인한 뒤 같은 이미지로 다시 배포하세요(점검 중 배포, 런북 \"계획된 점검 배포\")"
  # 트래픽을 받지 않는 다른 슬롯의 앱도 멈춘다(끊긴 배포가 남긴 앱, 손으로 띄운 앱). 예약 작업이 Migration과 겹쳐 쓰지 않게
  stop_confirmed "$target_name" ||
    die $EXIT_ROLLBACK "API 점검(503)으로 바꿨지만 다른 슬롯의 앱($target_name)이 멈춘 것을 확인하지 못했습니다. Migration하지 않았습니다. 손으로 멈추고 확인한 뒤 같은 이미지로 다시 배포하세요(점검 중 배포, 런북 \"계획된 점검 배포\")"
  log "두 슬롯의 앱 멈춤 확인(Running=false). Migration을 시작합니다"
  step=migrate
fi
# 떼어 놓고 돌려 끝날 때까지(최대 제한 시간) 기다린다. 끝나면 출력(#173·#299: 값을 넣지 않는 문장)을 옮기고 지운다.
# 제한 시간을 넘기면 멈추고, 멈춘 것을 확인한 뒤에만 실패로 끝낸다. 멈춘 컨테이너는 docker logs로 보도록 남기고
# 다음 배포가 지운다. 멈추지 못하면 다음 배포는 그것이 끝날 때까지 종료 5로 거절한다(잠금이 풀려도 겹치지 않게)
run_once() {
  local name="$NAME_PREFIX-$1" limit=$3 code deadline
  docker run -d --name "$name" --pull never \
    --user "$MIGRATION_UID" --read-only --tmpfs /tmp:rw,nosuid,nodev,size=64m \
    --cap-drop ALL --security-opt no-new-privileges --memory "$APP_MEMORY" \
    --mount "type=bind,src=$MIGRATION_SECRETS_DIR,dst=/run/secrets/homestamp-migration,readonly" \
    -e TZ=UTC "$image" "$2" >/dev/null || return 1
  deadline=$((SECONDS + limit))
  while c_running "$name"; do
    if ((SECONDS >= deadline)); then
      log "$2가 ${limit}초 안에 끝나지 않았습니다(이 인자를 모르는 이미지면 웹 앱으로 뜸). 멈춥니다"
      docker stop -t "$STOP_TIMEOUT" "$name" >/dev/null 2>&1 || true
      if c_running "$name"; then
        log "$name을 멈추지 못했습니다. 끝날 때까지 다음 배포는 종료 5로 거절됩니다"
      else
        log "멈춘 $name은 남겨 둡니다(docker logs $name, 다음 배포가 지움)"
      fi
      return 1
    fi
    sleep 2
  done
  # inspect가 잠깐 실패해도 끝난 것으로 보지 않는다: 끝났음(exited)을 확인한 뒤에만 결과를 읽고 지운다
  if [[ "$(c_field "$name" '{{.State.Status}}')" != exited ]]; then
    log "$name 상태를 확인하지 못했습니다. 지우지 않고 남깁니다(실행 중이면 다음 배포는 종료 5)"
    return 1
  fi
  code="$(c_field "$name" '{{.State.ExitCode}}')"
  docker logs --tail 100 "$name" 2>&1 || true
  docker rm "$name" >/dev/null 2>&1 || true
  [[ $code == 0 ]]
}
step=migrate
log "--migrate"
run_once migrate --migrate "$MIGRATE_TIMEOUT" || die $EXIT_MIGRATE "--migrate가 실패했습니다. 새 앱을 시작하지 않습니다"
step=grants
log "--apply-grants"
run_once grants --apply-grants "$GRANTS_TIMEOUT" ||
  die $EXIT_GRANTS "--apply-grants가 실패했습니다. 새 앱을 시작하지 않습니다(Migration은 이미 반영됨, GRANT는 한 트랜잭션이라 바뀐 권한 없음)"

# ---- 5. 비활성 슬롯에 새 앱(이전에 멈춰 둔 앱이나 실패해 남긴 앱은 여기서 지운다)
park_new() { docker stop -t "$STOP_TIMEOUT" "$target_name" >/dev/null 2>&1 || true; }
step=start
# 슬롯마다 다른 바깥 포트(blue 9091, green 9092): 전환 중 두 앱이 함께 떠도 포트가 겹치지 않고, 수집은 슬롯별로 나뉜다
metrics_publish=()
if [[ -n $METRICS_ADDRESS ]]; then
  if [[ $target == blue ]]; then metrics_port=$METRICS_BLUE_PORT; else metrics_port=$METRICS_GREEN_PORT; fi
  metrics_publish=(-p "$METRICS_ADDRESS:$metrics_port:9091")
fi
if c_exists "$target_name"; then docker rm -f "$target_name" >/dev/null; fi
docker run -d --name "$target_name" --pull never --restart unless-stopped \
  -p "127.0.0.1:$target_port:8080" ${metrics_publish[@]+"${metrics_publish[@]}"} --memory "$APP_MEMORY" \
  --read-only --tmpfs /tmp:rw,nosuid,nodev,size=256m --cap-drop ALL --security-opt no-new-privileges \
  --log-driver json-file --log-opt max-size=10m --log-opt max-file=3 \
  --label "homestamp.slot=$target" --label "homestamp.deploy-id=$deploy_id" \
  -e SPRING_PROFILES_ACTIVE=prod -e TZ=UTC \
  "$image" >/dev/null || die $EXIT_START "새 앱 컨테이너를 만들지 못했습니다"

# ---- 6. 헬스 체크: 새 슬롯의 127.0.0.1 포트, /healthz 또는 /actuator/health가 200 + UP(DB 지표 포함, DOWN이면 503)
step=health
deadline=$((SECONDS + HEALTH_TIMEOUT))
while :; do
  state="$(c_field "$target_name" '{{.State.Status}} {{.RestartCount}}')"
  if [[ $state != "running 0" ]]; then
    step=start
    park_new
    die $EXIT_START "새 앱이 시작 직후 멈췄습니다(docker logs $target_name)"
  fi
  health_up "$target_port" && break
  if ((SECONDS >= deadline)); then
    park_new
    die $EXIT_HEALTH "${HEALTH_TIMEOUT}초 안에 헬스 체크를 통과하지 못했습니다. 이전 앱을 그대로 둡니다"
  fi
  sleep 3
done
log "헬스 체크 통과"

# ---- 7. nginx 전환(switch-upstream.sh: 검사·reload가 실패하면 스스로 이전 주소로 되돌리고 0이 아닌 값)
step=switch
if ! "$SWITCH_CMD" "127.0.0.1:$target_port"; then
  park_new
  die $EXIT_SWITCH "nginx 전환이 실패했습니다. 이전 앱을 그대로 둡니다"
fi

# API 점검으로 바꾼다(이전 판이 되돌리기 대상이 아님). 실패한 새 앱과 이전 판 앱을 모두 멈춘다(지우지 않음):
# 새 앱은 확인에 실패했고, 이전 판 앱의 예약 작업은 새 판이 쓴 값을 읽지 못해 거듭 실패하거나 잘못 판단할 수 있다.
# 멈춘 동안 아웃박스·기다림 줄은 대기로 남는다. 멈춘 컨테이너는 unless-stopped라 재부팅해도 뜨지 않는다
enter_maintenance() {
  local rc=0
  step=maintenance
  # 점검 포트에서 무언가 답하면 그 답이 사용자에게 나간다. 연결 거절(curl 7)일 때만 들어간다
  curl -s -o /dev/null --max-time 3 "http://127.0.0.1:$MAINTENANCE_PORT/" 2>/dev/null || rc=$?
  ((rc == 7)) || die $EXIT_ROLLBACK "점검 포트 $MAINTENANCE_PORT에 연결이 거절되지 않습니다(curl $rc). 점검으로 바꾸지 않고 두 앱을 남깁니다(런북 \"손으로 되돌리기\")"
  # 기록 없이 점검 주소로 바꾸면 다음 배포가 이전 판을 모른다(4). 쓰지 못하면 바꾸지 않고 17
  { printf '{"deploy_id":"%s","prev_slot":"%s","failed_slot":"%s","entered_at":"%s","image":"%s","planned":%s}\n' \
    "$deploy_id" "$old_slot" "$target" "$(date -u +%Y-%m-%dT%H:%M:%SZ)" "$image" "$planned" >"$maint_file.tmp" &&
    mv "$maint_file.tmp" "$maint_file" && chmod 0640 "$maint_file"; } 2>/dev/null ||
    die $EXIT_ROLLBACK "점검 기록($maint_file)을 쓰지 못해 점검으로 바꾸지 않았습니다. upstream은 새 슬롯이고 두 앱을 남깁니다(런북 \"손으로 되돌리기\")"
  if "$SWITCH_CMD" "127.0.0.1:$MAINTENANCE_PORT" && verify maintenance; then
    maintenance=true
    # 두 앱이 확인된 상태로 멈춰야 18이다. 남은 앱의 예약 작업이 새 판이 쓴 값을 되풀이해 읽지 않게(#626). 확인하지 못하면 남은 것으로 본다
    local left=()
    stop_confirmed "$target_name" || left+=("$target_name")
    if [[ $old_slot == blue || $old_slot == green ]]; then
      stop_confirmed "$(slot_name "$old_slot")" || left+=("$(slot_name "$old_slot")")
    fi
    step=verify
    ((${#left[@]} == 0)) || die $EXIT_ROLLBACK "API 점검(503)으로 바꿨지만 멈춘 것을 확인하지 못한 앱이 있습니다: ${left[*]}. 예약 작업이 돌 수 있으니 손으로 멈추고 멈춘 것을 확인하세요(런북 \"API 점검\")"
    die $EXIT_MAINTENANCE "API 점검(503)으로 바꿨습니다. 이전 판($old_slot)은 되돌리기 대상이 아니라 되돌리지 않았고 두 앱이 멈춘 것을 확인했습니다. 고친 이미지로 다시 배포하세요(런북 \"API 점검\")"
  fi
  die $EXIT_ROLLBACK "API 점검으로 바꾸지 못했습니다. 두 앱을 모두 남깁니다(런북 \"손으로 되돌리기\")"
}

# ---- 8. 전환 뒤 확인(verify, 위 정의)
step=verify
if ! verify "$target"; then
  log "전환 뒤 확인이 실패했습니다. 이 사이 새 앱이 받은 요청의 DB 변경은 그대로 남습니다"
  if [[ $in_maintenance == true || $previous_rollback == unsafe ]]; then enter_maintenance; fi
  if [[ $prev_running == true ]]; then
    step=rollback
    # 되돌린 주소만으로 끝내지 않는다: 이전 앱이 nginx를 거쳐 다시 답해야 되돌린 것으로 본다
    if "$SWITCH_CMD" "127.0.0.1:$(slot_port "$active")" && verify "$active"; then
      rolled_back=true
      park_new
      step=verify
      die $EXIT_VERIFY "이전 슬롯($active)으로 되돌렸습니다"
    fi
    die $EXIT_ROLLBACK "되돌리기를 확인하지 못했습니다. 두 앱을 모두 남깁니다(런북 \"손으로 되돌리기\")"
  fi
  die $EXIT_VERIFY "되돌릴 이전 앱이 없어 새 앱을 그대로 둡니다"
fi
log "전환 확인: $target"

# ---- 9. 이전 앱은 멈추되 지우지 않는다(빠른 손 복구용, 다음 배포가 이 슬롯을 쓸 때 지움). 점검에서 나왔으면 점검 기록을 지운다
step=finish
if [[ $in_maintenance == true ]]; then
  rm -f "$maint_file"
  # 점검에서는 upstream이 점검 주소라 아래 "이전 앱 멈추기"가 이전 판 앱을 보지 않는다. 시작할 때 멈췄어도 그 사이 누가 띄웠을 수 있어 다시 확인한다
  if [[ $old_slot != none ]] && ! stop_confirmed "$(slot_name "$old_slot")"; then
    die $EXIT_ROLLBACK "새 판($target)으로 바꿔 점검을 끝냈지만 이전 판 앱($(slot_name "$old_slot"))이 멈춘 것을 확인하지 못했습니다. 예약 작업이 함께 돌 수 있으니 손으로 멈추고 확인하세요(런북 \"API 점검\")"
  fi
  log "API 점검을 끝냈습니다(이전 판 슬롯 $old_slot의 앱은 멈춘 채 남김)"
fi
# 멈춘 것을 확인하지 못하면 경고로 넘기지 않고 17: 새 판은 정상으로 답하지만 이전 앱의 예약 작업이 함께 돌 수 있다(전체 보류 해제 전 조건, 런북)
if [[ $active == blue || $active == green ]] && ! stop_confirmed "$(slot_name "$active")"; then
  die $EXIT_ROLLBACK "새 판($target)으로 바꿨고 정상으로 답하지만 이전 앱($(slot_name "$active"))이 멈춘 것을 확인하지 못했습니다. 정상 배포로 보지 않습니다. 예약 작업이 함께 돌 수 있으니 손으로 멈추고 확인하세요(런북 \"종료 코드\" 17)"
fi
exit 0
