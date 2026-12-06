#!/bin/bash
# 격리 QA 환경 켜기: 최신 dev 받기 → QA DB → 가짜 솔라피 → 백엔드(8080) → 프론트(5173)
# 사용: bash qa-up.sh            (기본: 사진은 로컬 가짜 저장소)
#       PHOTO=s3 bash qa-up.sh   (과정 허락 + 개발 버킷 apply 뒤에만. 이 셸에 homestamp-photos-dev 역할 임시 자격 증명)
#       QA_REF=<커밋> 고정 · QA_WIDE=1 문자 한도 넓힘 · QA_NIGHT=1 밤 보류 좁힘 · QA_V03=1 재통지·미확인·정산 자동 마감 작업자 켬
set -euo pipefail
# 켜기 옵션은 1일 때만 켠다(QA_V03=0처럼 0을 주면 꺼짐. 아래 ${X:+…}는 빈 값만 끔으로 보므로 여기서 1이 아니면 지운다)
for v in QA_WIDE QA_NIGHT QA_V03 RESUME; do [ "${!v:-0}" = 1 ] || unset "$v"; done
. "$(dirname "$0")/qa-env.sh"

# 0. 운영과 섞이지 않게 멈추는 조건
# 운영 프로필이 잡힌 셸에서는 시작하지 않는다
if [ -n "${AWS_PROFILE:-}" ]; then echo "멈춤: AWS_PROFILE=$AWS_PROFILE 가 잡혀 있어요. unset AWS_PROFILE 뒤 다시"; exit 1; fi
if [ "${PHOTO:-fake}" = s3 ]; then
  # 개발 버킷 역할의 임시 자격 증명만 받는다(infra/terraform-dev/photos/README "팀원 연결" 1번으로 이 셸에 넣은 값)
  WHO=$(aws sts get-caller-identity --query Arn --output text 2>/dev/null || true)
  case "$WHO" in *":assumed-role/homestamp-photos-dev/"*) ;; *) echo "멈춤: S3 모드는 homestamp-photos-dev 역할의 임시 자격 증명으로만(지금: $(printf "%s" "${WHO:-없음}" | sed -E "s/[0-9]{12}/<acct>/"))"; exit 1;; esac
elif [ -n "${AWS_ACCESS_KEY_ID:-}" ]; then echo "멈춤: 사진 가짜 모드인데 AWS 자격 증명이 셸에 있어요. unset AWS_ACCESS_KEY_ID AWS_SECRET_ACCESS_KEY AWS_SESSION_TOKEN"; exit 1; fi
for p in $APP_PORT $FAKE_PORT $QA_PG_PORT 5173; do
  if lsof -nP -iTCP:$p -sTCP:LISTEN >/dev/null 2>&1; then echo "멈춤: 포트 $p 를 이미 쓰는 프로그램이 있어요(lsof -nP -iTCP:$p). 끄거나 qa-down.sh 뒤 다시"; exit 1; fi
done
mkdir -p "$QA_DIR"

# 1. 최신 dev (QA 전용 worktree, detached)
# QA_REF로 커밋을 고정할 수 있다(기본 최신 origin/dev). 같은 QA 회차는 같은 커밋으로 다시 띄운다
git -C "$REPO" fetch -q origin dev
REF=$(git -C "$REPO" rev-parse --verify "${QA_REF:-origin/dev}^{commit}")
if [ -d "$QA_SRC" ]; then git -C "$QA_SRC" checkout -q --detach "$REF"; else git -C "$REPO" worktree add -q --detach "$QA_SRC" "$REF"; fi
. "$(dirname "$0")/qa-env.sh"   # 체크아웃한 dev 기준으로 가짜 솔라피 경로를 다시 고른다
grep -q "__fake/config" "$FAKE_PY" 2>/dev/null || { echo "멈춤: $FAKE_PY에 결과 모드가 없어요(#861 병합 전 커밋). 결과 모드가 있는 커밋을 QA_REF로 주거나 FAKE_PY=<파일>"; exit 1; }
{ echo "commit = $(git -C "$QA_SRC" log -1 --format='%H %s')"; echo "started = $(date '+%F %T %Z')";
  echo "options = PHOTO=${PHOTO:-fake} QA_WIDE=${QA_WIDE:-0} QA_NIGHT=${QA_NIGHT:-0} QA_V03=${QA_V03:-0}";
  echo "fake_solapi = $FAKE_PY @ $(git -C "$(dirname "$FAKE_PY")" log -1 --format=%h) + 작업 중 변경($(git -C "$(dirname "$FAKE_PY")" status --short -- . | wc -l | tr -d ' ')개 파일)"; 
  echo "운영과 다른 QA 설정 = 문자 solapi→가짜(127.0.0.1:18998, 받는 범위 all), 결과 조회 20s,1m,5m(운영 1m,5m,15m)·poller 5초(운영 30초), opt-out-seat 10초, 밤 보류 $([ -n "${QA_NIGHT:-}" ] && echo "04:00~04:01(운영 21:00~08:00)" || echo "운영과 같음"), 문자 한도 $([ -n "${QA_WIDE:-}" ] && echo "넓힘" || echo "운영과 같음"), v0.3 작업자 $([ -n "${QA_V03:-}" ] && echo "켬(운영 v0.3부터 켬)" || echo "꺼짐(운영 v0.3과 다름)")"; } | tee "$QA_DIR/version.txt"

# 2. QA DB (빈 DB. 앱이 켜질 때 Flyway가 V1~ 최신까지 만든다)
if docker inspect "$QA_PG" >/dev/null 2>&1; then
  if [ "${RESUME:-0}" = 1 ]; then docker start "$QA_PG" >/dev/null; echo "이전 QA DB를 다시 씀(RESUME=1)";
  else echo "멈춤: 이전 QA DB($QA_PG)가 남아 있어요. 이어서 쓰려면 RESUME=1, 지우려면 RESET=1 bash qa-down.sh"; exit 1; fi
else docker run -d --name "$QA_PG" -e POSTGRES_USER=homestamp -e POSTGRES_PASSWORD=homestamp -e POSTGRES_DB=homestamp \
  -p 127.0.0.1:$QA_PG_PORT:5432 postgres:18.6 >/dev/null
fi
until docker exec "$QA_PG" pg_isready -U homestamp -q; do sleep 1; done

# 3. 가짜 솔라피 (127.0.0.1만 받음, 받은 문자는 fake.jsonl)
nohup python3 -I "$FAKE_PY" $FAKE_PORT "$QA_DIR/fake.jsonl" </dev/null >"$QA_DIR/fake.out" 2>&1 & echo $! >"$QA_DIR/fake.pid"

# 4. 백엔드
(cd "$QA_SRC/back" && ./gradlew -q bootJar -x test)
JAR=$(ls "$QA_SRC"/back/build/libs/*-SNAPSHOT.jar | grep -v plain | head -1)
PHOTO_ARGS=()
if [ "${PHOTO:-fake}" = s3 ]; then
  PHOTO_ARGS=(--photo.service=jpa --app.photo-erase.worker.enabled=true --app.photo-erase.worker.paused=false --app.orphan-check.worker.enabled=true
              --app.photo-erase.worker.interval-ms=10000 --app.orphan-check.worker.interval-ms=10000)
  export PHOTO_S3_BUCKET=homestamp-photos-dev PHOTO_S3_REGION=ap-northeast-2
  AWS_ENV=(AWS_SHARED_CREDENTIALS_FILE=/dev/null AWS_CONFIG_FILE=/dev/null AWS_EC2_METADATA_DISABLED=true)   # 셸의 임시 자격 증명만
else
  unset PHOTO_S3_BUCKET
  AWS_ENV=(-u AWS_ACCESS_KEY_ID -u AWS_SECRET_ACCESS_KEY -u AWS_SESSION_TOKEN AWS_SHARED_CREDENTIALS_FILE=/dev/null AWS_CONFIG_FILE=/dev/null AWS_EC2_METADATA_DISABLED=true)
fi
nohup env "${AWS_ENV[@]}" java -jar "$JAR" --spring.profiles.active=local --spring.docker.compose.enabled=false \
  --spring.datasource.url=jdbc:postgresql://127.0.0.1:$QA_PG_PORT/homestamp --spring.datasource.username=homestamp --spring.datasource.password=homestamp \
  --app.sms.mode=solapi --app.sms.solapi.base-url=$F --app.sms.solapi.api-key=qa-fake-key --app.sms.solapi.api-secret=qa-fake-secret \
  --app.sms.solapi.sender=0200000000 --app.sms.solapi.recipients=all \
  --app.delivery.poller.enabled=true --app.delivery.poller.interval-ms=5000 --app.delivery.poll=20s,1m,5m \
  --app.opt-out-seat.worker.enabled=true --app.opt-out-seat.worker.interval-ms=10000 \
  ${QA_V03:+--app.wait.renotify-worker.enabled=true --app.wait.unconfirmed-worker.enabled=true --app.settlement.autoclose-worker.enabled=true --app.settlement.autoclose-worker.interval-ms=60000} \
  ${QA_WIDE:+--sms.daily.total=1000000 --sms.daily.recipient=1000 --sms.daily.member=100000} \
  ${QA_NIGHT:+--notice.quiet-hours.start=04:00 --notice.quiet-hours.end=04:01} \
  ${PHOTO_ARGS[@]+"${PHOTO_ARGS[@]}"} --server.port=$APP_PORT </dev/null >"$QA_DIR/app.log" 2>&1 & echo $! >"$QA_DIR/app.pid"
for i in $(seq 1 90); do curl -fs "http://127.0.0.1:$APP_PORT/v3/api-docs" >/dev/null 2>&1 && break; sleep 2; done
curl -fs "http://127.0.0.1:$APP_PORT/v3/api-docs" >/dev/null || { echo "멈춤: 백엔드가 안 떴어요. tail -50 $QA_DIR/app.log"; exit 1; }

# 5. 프론트
(cd "$QA_SRC/front" && npm ci --silent >/dev/null)
cd "$QA_SRC/front"; nohup npm run dev -- --strictPort </dev/null >"$QA_DIR/front.log" 2>&1 & echo $! >"$QA_DIR/front.pid"; cd - >/dev/null
for i in $(seq 1 30); do curl -fs --max-time 2 http://localhost:5173/ >/dev/null 2>&1 && break; sleep 1; done

echo "준비됨: 화면 http://localhost:5173  | Swagger http://localhost:$APP_PORT/swagger-ui/index.html | 가짜 문자 $F/__fake/stats"
echo "DB 127.0.0.1:$QA_PG_PORT homestamp/homestamp | 로그 $QA_DIR/app.log"
