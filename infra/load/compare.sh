#!/usr/bin/env bash
# 같은 조건으로 한 jar를 잰다(#682 전후 비교): 새 DB(pg_stat_statements) → home.py → seed.py → core.js 50/5 2분 → 100/10 1분. 로컬 전용
# 사용: infra/load/compare.sh <이름> <jar 경로> <결과 폴더>. 같은 노트북에서 두 jar를 이어서 돌린다
set -u
# k6는 이 README의 결과를 낸 판으로 고정한다(v2.4.0, 2026-12-01에 받은 grafana/k6:latest 이미지 묶음 digest)
K6=grafana/k6@sha256:3d8e5c7f1d53ec59408c2ffbd9943602a0985ffcbd4a2430ec00f3ffca89796e
C="$(cd "$(dirname "$0")" && pwd)"; L=$1; JAR=$2; O=${3:?결과 폴더}/$L; mkdir -p "$O"
docker rm -f hs-load-pg >/dev/null 2>&1
# 중간에 끊겨도 앱·가짜 솔라피·부하 측정·DB를 남기지 않는다
cleanup() { kill ${SP:-} ${AP:-} ${FP:-} 2>/dev/null; docker rm -f hs-load-pg >/dev/null 2>&1; }
trap cleanup EXIT; trap 'exit 130' INT TERM
docker run -d --name hs-load-pg -e POSTGRES_USER=homestamp -e POSTGRES_PASSWORD=homestamp -e POSTGRES_DB=homestamp \
  -p 127.0.0.1:55435:5432 postgres:18.6 -c shared_preload_libraries=pg_stat_statements -c pg_stat_statements.track=all >/dev/null
until docker exec hs-load-pg pg_isready -U homestamp -q; do sleep 1; done; sleep 2
docker exec hs-load-pg psql -U homestamp -d homestamp -qc "create extension pg_stat_statements"
python3 -I "$C/fake_solapi.py" 18997 "$O/fake.jsonl" > /dev/null 2>&1 & FP=$!
java -Xms768m -Xmx768m -jar "$JAR" --spring.profiles.active=local,monitoring --spring.docker.compose.enabled=false \
  --spring.datasource.url=jdbc:postgresql://127.0.0.1:55435/homestamp --spring.datasource.username=homestamp --spring.datasource.password=homestamp \
  --notice.quiet-hours.start=04:00 --notice.quiet-hours.end=04:01 \
  --app.sms.mode=solapi --app.sms.solapi.base-url=http://127.0.0.1:18997 --app.sms.solapi.api-key=k --app.sms.solapi.api-secret=s \
  --app.sms.solapi.sender=0200000000 --app.sms.solapi.recipients=all --app.delivery.poller.enabled=true \
  --sms.daily.total=1000000 --sms.daily.recipient=1000 --sms.daily.member=100000 --server.port=18300 > "$O/app.log" 2>&1 & AP=$!
for i in $(seq 1 120); do curl -fs http://127.0.0.1:9091/actuator/health >/dev/null 2>&1 && break; sleep 1; done
echo "[$L] app up"
PG_CONTAINER=hs-load-pg python3 -I "$C/home.py" 18300 "$O" "$O/home.json" > "$O/home.txt" 2>&1 || { echo "[$L] home measure failed"; tail -5 "$O/home.txt"; }
python3 -I "$C/seed.py" 18300 "$O" > "$O/seed.txt" 2>&1 || { echo "[$L] seed failed"; tail -3 "$O/seed.txt"; }
sampler() { # 1초마다 연결 대기·사용 최댓값
  while :; do curl -s http://127.0.0.1:9091/actuator/prometheus | awk '/^hikaricp_connections_(pending|active)\{/{split($1,a,"{"); print a[1], $2}' | tr '\n' ' '; echo; sleep 1; done
}
for run in "50 5 2m" "100 10 1m"; do
  set -- $run
  sampler > "$O/hikari-$1.txt" & SP=$!
  docker run --rm -v "$C:/s:ro" -v "$O:/w" -e READ_RPS=$1 -e WRITE_RPS=$2 -e DUR=$3 "$K6" run --quiet --summary-export=/w/k6-$1.json /s/core.js > "$O/k6-$1.txt" 2>&1
  kill $SP; SP=; echo "[$L] load $1/$2 done"
  docker exec hs-load-pg psql -U homestamp -d homestamp -Atc "select count(*) from state.room_record" > "$O/rooms-after-$1.txt"
done
kill $AP $FP; wait $AP 2>/dev/null; AP= FP=; docker rm -f hs-load-pg >/dev/null
echo "[$L] done"
