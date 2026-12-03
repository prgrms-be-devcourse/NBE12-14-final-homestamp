#!/usr/bin/env bash
# A 통합 HTTP 여정(#834) 전체를 새 격리 DB에서 처음부터 돌린다. 로컬 전용(127.0.0.1 DB·가짜 솔라피·앱). 운영에서 돌리지 않는다
#   run-a-journey.sh <앱 jar> <빈 작업 폴더>
#   예) (cd back && ./gradlew bootJar -x test) && infra/qa/run-a-journey.sh back/build/libs/back-0.0.1-SNAPSHOT.jar "$(mktemp -d)"
# 순서: main → (약관 판 v2로 재기동) gate → --purge-withdrawals → --verify-chain-all → after → (업로드 한도만 넓혀 재기동) photo
# 만드는 것: 컨테이너 hs-journey-pg(127.0.0.1:55435), hs-journey-fake(127.0.0.1:18999), 앱 127.0.0.1:18310. 끝나면 모두 지운다
set -u
SRC="$(cd "$(dirname "$0")/../.." && pwd -P)"
JAR="$(cd "$(dirname "${1:?앱 jar}")" && pwd -P)/$(basename "$1")"
W="${2:?빈 작업 폴더}"
[ -d "$W" ] && [ -z "$(ls -A "$W")" ] || { echo "빈 폴더가 아닙니다: $W" >&2; exit 2; }
W="$(cd "$W" && pwd -P)"
for c in hs-journey-pg hs-journey-fake; do
  [ -z "$(docker ps -aq --filter "name=^$c\$")" ] || { echo "이미 $c 컨테이너가 있습니다(지우지 않음)" >&2; exit 2; }
done
PORT=18310
DB_URL=jdbc:postgresql://127.0.0.1:55435/homestamp
hostpath() { if command -v cygpath >/dev/null; then cygpath -w "$1"; else echo "$1"; fi; }
APP_PID=""
app_up() {
  java -Xmx768m -Duser.timezone=UTC -jar "$JAR" --spring.profiles.active=local --spring.docker.compose.enabled=false \
    --spring.datasource.url=$DB_URL --spring.datasource.username=homestamp --spring.datasource.password=homestamp \
    --app.sms.mode=solapi --app.sms.solapi.base-url=http://127.0.0.1:18999 --app.sms.solapi.api-key=journey-key \
    --app.sms.solapi.api-secret=journey-secret --app.sms.solapi.sender=0200000000 --app.sms.solapi.recipients=all \
    --app.delivery.poller.enabled=true --server.port=$PORT \
    --notice.quiet-hours.start=04:00 --notice.quiet-hours.end=04:01 "$@" >>"$W/app.log" 2>&1 &
  APP_PID=$!
  for _ in $(seq 1 120); do
    [ "$(curl -s -o /dev/null -w '%{http_code}' http://127.0.0.1:$PORT/api/regions)" = 401 ] && return 0
    sleep 1
  done
  echo "앱이 뜨지 않음(app.log)" >&2
  return 1
}
app_down() { [ -n "$APP_PID" ] && kill "$APP_PID" 2>/dev/null; wait "$APP_PID" 2>/dev/null; APP_PID=""; sleep 2; }
cleanup() { app_down; docker rm -f hs-journey-pg hs-journey-fake >/dev/null 2>&1; }
trap cleanup EXIT

docker run -d --name hs-journey-pg -e POSTGRES_USER=homestamp -e POSTGRES_PASSWORD=homestamp -e POSTGRES_DB=homestamp \
  -p 127.0.0.1:55435:5432 postgres:18.6 >/dev/null
# 가짜 솔라피: PC에 Python이 없어도 되게 컨테이너에서 같은 파일을 돌린다(컨테이너 안 0.0.0.0, 밖에는 127.0.0.1만, infra/load README).
# 묶는 줄은 지금 dev 모양과 #897 뒤 모양((host, port)) 둘 다 받는다. 파일 안 허용 주소 목록은 넓히지 않고 이 컨테이너 안에서만 바꾼다
: >"$W/fake.jsonl"
MSYS_NO_PATHCONV=1 docker run -d --name hs-journey-fake -p 127.0.0.1:18999:18999 -v "$(hostpath "$SRC/infra/load"):/s:ro" \
  -v "$(hostpath "$W"):/w" python:3.13-slim python -I -c "import sys; sys.argv=['fake_solapi.py','18999','/w/fake.jsonl']; \
src=open('/s/fake_solapi.py').read(); hits=[b for b in ('(\"127.0.0.1\", port)','(host, port)') if src.count(b)]; \
assert len(hits)==1 and src.count(hits[0])==1, 'fake_solapi.py bind line changed'; src=src.replace(hits[0],'(\"0.0.0.0\", port)'); \
exec(compile(src,'fake_solapi.py','exec'))" >/dev/null
for _ in $(seq 1 30); do docker exec hs-journey-pg pg_isready -q -U homestamp -d homestamp && break; sleep 1; done
sleep 2
J="$SRC/infra/qa/a-journey.mjs"
export FAKE_LOG="$W/fake.jsonl"

app_up || exit 1
node "$J" $PORT "$W" main; m=$?
app_down
app_up --terms.version.terms=v2 || exit 1
node "$J" $PORT "$W" gate; g=$?
DBENV=(SPRING_DATASOURCE_URL=$DB_URL SPRING_DATASOURCE_USERNAME=homestamp SPRING_DATASOURCE_PASSWORD=homestamp)
env "${DBENV[@]}" java -Duser.timezone=UTC -jar "$JAR" --purge-withdrawals >"$W/purge.out" 2>&1; p=$?
echo "purge exit=$p: $(grep '^purge-withdrawals' "$W/purge.out")"
env "${DBENV[@]}" java -Duser.timezone=UTC -jar "$JAR" --verify-chain-all >"$W/verify.out" 2>&1; v=$?
echo "verify-chain-all exit=$v: ok $(grep -c 'result=ok' "$W/verify.out"), broken·unverifiable $(grep -c 'result=broken\|result=unverifiable' "$W/verify.out")"
node "$J" $PORT "$W" after; a=$?
app_down
# 사진 비용은 회원 하루 업로드 표 한도(upload.daily.member 100)를 넘게 받으므로 이 회차만 넓힌다
app_up --terms.version.terms=v2 --upload.daily.member=100000 || exit 1
node "$J" $PORT "$W" photo; f=$?
echo "SUMMARY main=$m gate=$g purge=$p verify=$v after=$a photo=$f"
[ $((m + g + p + v + a + f)) -eq 0 ]
