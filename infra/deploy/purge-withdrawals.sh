#!/usr/bin/env bash
# 탈퇴 삭제 작업(#775 7번) 손 실행 래퍼. 운영 EC2에서 root로, 기록이 남는 셸 문서(homestamp-shell)로 연 세션에서만 돌린다.
#
# 하는 일: 지금 트래픽을 받는 앱과 같은 이미지로 일회성 컨테이너를 띄워 `--purge-withdrawals`(#776)를 한 번 돌리고,
# 명령의 결과 한 줄과 종료 코드를 그대로 남긴다. 실제 삭제 명령이다(대상이 0건이어도 "시험 실행"이 아니다).
#
# 지키는 것
# - Purge 자격 증명은 호스트 /etc/homestamp/purge(UID 10003, 폴더 0500, 파일 0400)에만 있다. 웹 앱 컨테이너에는 올리지 않고
#   이 컨테이너에만 읽기 전용으로 올린다. 값은 읽지도 출력하지도 않는다(소유자·권한·파일 이름만 본다)
# - prod 프로필을 주지 않는다: prod의 SSM import가 앱(hs_app) 자격 증명을 섞지 않게. 접속은 configtree 파일로만 받는다
# - 배포와 같은 잠금을 쓴다(Migration·슬롯 전환과 겹치지 않음). 잠금은 정해진 시간만 기다린다
# - 컨테이너는 --user 10003 --read-only --cap-drop ALL --no-new-privileges, 제한 시간을 넘기면 멈춘다
# - 명령 출력은 결과 한 줄만 옮긴다(오류는 예외 이름만 나오는 명령 쪽 문장)
#
# 종료 코드: 명령의 코드를 그대로 돌려준다(0 모두 처리·남은 대상 없음, 4 남은 대상 있음(실패 또는 실행 중 새 탈퇴), 5 기한 초과 있음, 3 DB 연결 실패, 2 인자 오류, 1 그 밖).
# 그 밖의 값(137 강제 종료·143 SIGTERM 등)은 68로 바꾼다. 래퍼 자신의 거절은 64 이상: 64 사용법, 65 비밀 폴더 검사 실패,
# 66 활성 앱·이미지를 정하지 못함 또는 이미지에 이 명령이 없음, 67 배포 진행 중·잠금 대기 초과, 68 컨테이너 실행·제한 시간·중단.
# 종료 3(DB 연결)만 PURGE_RETRIES번까지 간격을 두고 다시 돌린다.
#
# 중단(Ctrl-C·SSM 끊김·제한 시간): 컨테이너를 멈추고(stop → kill) 멈춘 것을 확인한 뒤에만 끝낸다. 그래도 돌고 있으면 배포 잠금을
# 쥔 감시 프로세스를 남겨 컨테이너가 끝날 때까지 배포·Migration이 시작되지 않게 한다(잠금은 같은 열린 파일을 가진 프로세스가 모두
# 끝나야 풀린다).
set -Eeuo pipefail
umask 077

SECRETS_DIR=${PURGE_SECRETS_DIR:-/etc/homestamp/purge}
PURGE_UID=10003
LOCK_FILE=/run/lock/homestamp-deploy.lock
DEPLOY_STATE_DIR=/var/lib/homestamp/deploy
STATE_DIR=/var/lib/homestamp/purge
NAME_PREFIX=homestamp-app
CONTAINER=homestamp-purge-withdrawals
LOCK_WAIT=${PURGE_LOCK_WAIT:-600}
RUN_TIMEOUT=${PURGE_TIMEOUT:-900}
RETRIES=${PURGE_RETRIES:-2}
RETRY_GAP=${PURGE_RETRY_GAP:-60}
STOP_TIMEOUT=30
MEMORY=512m
REQUIRED_FILES=(spring.datasource.url spring.datasource.username spring.datasource.password)

log() { printf '%s purge-withdrawals: %s\n' "$(date -u +%Y-%m-%dT%H:%M:%SZ)" "$*" >&2; }
die() { local code=$1; shift; log "$*"; exit "$code"; }

[[ $# -eq 0 ]] || die 64 "인자를 받지 않습니다(이미지는 지금 활성 앱에서 정함)"
[[ $EUID -eq 0 ]] || die 64 "root로 실행하세요"
for tool in docker flock stat setsid python3 tar; do command -v "$tool" >/dev/null || die 64 "$tool 명령이 없습니다"; done
flock --version 2>/dev/null | grep -q util-linux || die 64 "flock은 util-linux 판이어야 합니다(대기 제한 -w)"

# ---- 비밀 폴더: 소유자·권한·파일 목록만 본다(값을 읽지 않음)
mode_owner() { stat -c '%a %u' "$1"; }
[[ -d $SECRETS_DIR && ! -L $SECRETS_DIR ]] || die 65 "$SECRETS_DIR 폴더가 없습니다(런북 \"비밀 폴더 준비\")"
[[ "$(mode_owner "$SECRETS_DIR")" == "500 $PURGE_UID" ]] || die 65 "$SECRETS_DIR는 소유자 $PURGE_UID, 권한 0500이어야 합니다"
for f in "${REQUIRED_FILES[@]}"; do
  p="$SECRETS_DIR/$f"
  [[ -f $p && ! -L $p && -s $p ]] || die 65 "$f 파일이 없거나 비어 있습니다"
  [[ "$(mode_owner "$p")" == "400 $PURGE_UID" ]] || die 65 "$f는 소유자 $PURGE_UID, 권한 0400이어야 합니다"
done
shopt -s nullglob dotglob
entries=("$SECRETS_DIR"/*)
shopt -u nullglob dotglob
[[ ${#entries[@]} -eq ${#REQUIRED_FILES[@]} ]] || die 65 "$SECRETS_DIR에 정해진 세 파일 말고 다른 것이 있습니다(configtree가 그대로 설정으로 읽음)"

# ---- 잠금: 배포와 같은 파일. 정해진 시간만 기다린다(배포·Migration 중에는 돌지 않음)
mkdir -p "$(dirname "$LOCK_FILE")"
exec 9>>"$LOCK_FILE"
flock -w "$LOCK_WAIT" 9 || die 67 "배포 잠금을 ${LOCK_WAIT}초 안에 얻지 못했습니다. 배포가 끝난 뒤 다시 돌리세요"
[[ ! -f $DEPLOY_STATE_DIR/in-progress.json ]] || die 67 "끝나지 않은 배포 기록(in-progress.json)이 있습니다. 배포 상태를 먼저 정리하세요"

# ---- 이미지: 지금 돌고 있는 앱 컨테이너가 정확히 하나일 때 그 digest를 쓴다
mapfile -t running < <(docker ps --filter "name=^${NAME_PREFIX}-(blue|green)$" --filter status=running --format '{{.Names}}')
[[ ${#running[@]} -eq 1 ]] || die 66 "돌고 있는 앱 컨테이너가 하나가 아닙니다(${#running[@]}개). 배포 직후 상태를 먼저 확인하세요"
image=$(docker container inspect -f '{{.Config.Image}}' "${running[0]}")
[[ $image =~ @sha256:[0-9a-f]{64}$ ]] || die 66 "활성 앱 이미지가 digest 고정이 아닙니다"

# ---- 이 이미지에 명령이 있는지: 실행하지 않고 jar 안 클래스만 본다. 명령을 모르는 옛 이미지는 인자를 무시하고 앱으로 뜬다
probe="$CONTAINER-probe"
docker rm -f "$probe" >/dev/null 2>&1 || true
docker create --name "$probe" --pull never "$image" >/dev/null || die 66 "이미지에서 검사용 컨테이너를 만들지 못했습니다"
has_cmd=$(docker cp "$probe:/app/app.jar" - 2>/dev/null | tar -xO 2>/dev/null | python3 -c '
import io, sys, zipfile
z = zipfile.ZipFile(io.BytesIO(sys.stdin.buffer.read()))
print("yes" if any(n.endswith("/room/service/WithdrawalPurgeCommand.class") for n in z.namelist()) else "no")
' 2>/dev/null || echo error)
docker rm "$probe" >/dev/null 2>&1 || true
[[ $has_cmd == yes ]] || die 66 "활성 앱 이미지에 --purge-withdrawals가 없습니다(검사 결과 $has_cmd). #776이 든 판이 배포됐는지 보세요"

if docker container inspect "$CONTAINER" >/dev/null 2>&1; then
  [[ "$(docker container inspect -f '{{.State.Running}}' "$CONTAINER")" != true ]] ||
    die 68 "이전 $CONTAINER가 아직 돌고 있습니다. 끝나거나 멈춘 것을 확인한 뒤 다시 돌리세요"
  docker rm "$CONTAINER" >/dev/null
fi

mkdir -p "$STATE_DIR"
chmod 700 "$STATE_DIR"

# 컨테이너 상태: running | stopped | gone(없음) | unknown(조회 실패: 데몬 응답 없음 등).
# unknown을 멈춤으로 보지 않는다. 돌고 있을지 모르는 동안 배포 잠금을 놓으면 파기와 Migration이 겹칠 수 있다(#791 리뷰)
c_state() {
  local out
  if out=$(docker container inspect -f '{{.State.Running}}' "$CONTAINER" 2>&1); then
    [[ $out == true ]] && echo running || echo stopped
  elif grep -qi 'no such container' <<<"$out"; then
    echo gone
  else
    echo unknown
  fi
}
c_stopped() {
  local st
  st=$(c_state)
  [[ $st == stopped || $st == gone ]]
}

# 컨테이너를 멈추고 멈춘 것을 확인한다(0 멈춤 확인, 1 확인 못 함).
# 확인하지 못하면(계속 돌거나 조회가 실패) 멈춤·없음이 확인될 때까지 배포 잠금(fd 9)을 쥐고 다시 보는 감시 프로세스를 남긴다
stop_container() {
  c_stopped && return 0
  docker stop -t "$STOP_TIMEOUT" "$CONTAINER" >/dev/null 2>&1 || true
  c_stopped && return 0
  docker kill "$CONTAINER" >/dev/null 2>&1 || true
  c_stopped && return 0
  log "$CONTAINER가 멈춘 것을 확인하지 못했습니다($(c_state)). 확인될 때까지 배포 잠금을 쥐는 감시를 남깁니다"
  # shellcheck disable=SC2016 # $1은 안쪽 bash가 받는 인자
  setsid bash -c '
    while :; do
      if out=$(docker container inspect -f "{{.State.Running}}" "$1" 2>&1); then
        [ "$out" = true ] || exit 0
      elif printf "%s" "$out" | grep -qi "no such container"; then
        exit 0
      fi
      sleep 5
    done' _ "$CONTAINER" </dev/null >/dev/null 2>&1 &
  return 1
}

# shellcheck disable=SC2329 # trap으로 부름
on_interrupt() {
  trap - INT TERM HUP
  log "중단 신호를 받았습니다. 컨테이너를 멈춥니다"
  stop_container || true
  printf '{"started_at":"%s","finished_at":"%s","image":"%s","attempts":%d,"exit_code":68,"result":"interrupted"}\n' \
    "${started:-}" "$(date -u +%Y-%m-%dT%H:%M:%SZ)" "$image" "${attempt:-0}" >>"$STATE_DIR/history.jsonl" || true
  exit 68
}
trap on_interrupt INT TERM HUP

run_once() {
  docker run -d --name "$CONTAINER" --pull never \
    --user "$PURGE_UID:$PURGE_UID" --read-only --tmpfs /tmp:rw,nosuid,nodev,size=64m \
    --cap-drop ALL --security-opt no-new-privileges --memory "$MEMORY" \
    --log-driver json-file --log-opt max-size=1m \
    --mount "type=bind,src=$SECRETS_DIR,dst=/run/secrets/homestamp-purge,readonly" \
    -e TZ=UTC -e SPRING_CONFIG_IMPORT=configtree:/run/secrets/homestamp-purge/ \
    "$image" --purge-withdrawals >/dev/null || return 68
  local deadline=$((SECONDS + RUN_TIMEOUT)) state
  # 조회가 실패(unknown)해도 끝난 것으로 보지 않고 계속 본다(제한 시간은 그대로 센다)
  while state=$(c_state) && [[ $state == running || $state == unknown ]]; do
    if ((SECONDS >= deadline)); then
      log "${RUN_TIMEOUT}초 안에 끝난 것을 확인하지 못해 멈춥니다(커밋된 대상은 DONE, 나머지는 PENDING으로 남음, 마지막 상태 $state)"
      stop_container || true
      return 68
    fi
    sleep 2
  done
  [[ $state == stopped && "$(docker container inspect -f '{{.State.Status}}' "$CONTAINER" 2>/dev/null)" == exited ]] || return 68
  local code
  code=$(docker container inspect -f '{{.State.ExitCode}}' "$CONTAINER")
  # 결과 줄(purge-withdrawals deleted=… overdue=…)만 stdout, 명령의 오류 문장은 stderr로 옮긴다
  result=$(docker logs "$CONTAINER" 2>/dev/null | grep -E '^purge-withdrawals( [a-z_]+=[0-9]+)+$' | tail -1 || true)
  docker logs "$CONTAINER" 2>&1 >/dev/null | tail -5 >&2 || true
  docker rm "$CONTAINER" >/dev/null
  case $code in
    0 | 1 | 2 | 3 | 4 | 5) return "$code" ;;
    *) log "명령이 정해지지 않은 종료 코드 $code로 끝났습니다(137 강제 종료, 143 SIGTERM 등). 68로 바꿉니다"; return 68 ;;
  esac
}

started=$(date -u +%Y-%m-%dT%H:%M:%SZ)
attempt=0
while :; do
  attempt=$((attempt + 1))
  result=""
  set +e
  run_once
  code=$?
  set -e
  if [[ $code -eq 3 && $attempt -le $RETRIES ]]; then
    log "DB에 연결하지 못했습니다(종료 3). ${RETRY_GAP}초 뒤 다시 시도합니다($attempt/$RETRIES)"
    sleep "$RETRY_GAP"
    continue
  fi
  break
done
finished=$(date -u +%Y-%m-%dT%H:%M:%SZ)

[[ -n $result ]] && printf '%s\n' "$result"
printf '{"started_at":"%s","finished_at":"%s","image":"%s","attempts":%d,"exit_code":%d,"result":"%s"}\n' \
  "$started" "$finished" "$image" "$attempt" "$code" "$result" >>"$STATE_DIR/history.jsonl"
# last-success는 종료 0일 때만 바꾼다(5는 처리했어도 기한 초과가 있어 갱신하지 않음). 반쯤 쓴 파일이 남지 않게 바꿔 끼운다
if [[ $code -eq 0 ]]; then
  printf '%s\n' "$finished" >"$STATE_DIR/last-success.tmp" && mv "$STATE_DIR/last-success.tmp" "$STATE_DIR/last-success"
fi
log "종료 $code (시작 $started, 끝 $finished, 시도 $attempt). 기록: $STATE_DIR/history.jsonl"
exit "$code"
