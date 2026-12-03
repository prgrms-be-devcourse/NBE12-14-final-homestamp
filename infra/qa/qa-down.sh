#!/bin/bash
# 격리 QA 환경 끄기. 이 스크립트가 띄운 프로세스(pid 파일)와 hs-qa-pg 컨테이너만 다룬다. 기본은 DB 보존, RESET=1이면 덤프 뒤 삭제
. "$(dirname "$0")/qa-env.sh"
for n in front app fake; do
  f="$QA_DIR/$n.pid"; [ -f "$f" ] || continue
  pid=$(cat "$f"); if [ "$n" = front ]; then pkill -P "$pid" 2>/dev/null; fi; kill "$pid" 2>/dev/null && echo "끔: $n"; rm -f "$f"
done
pkill -f "vite.*$QA_SRC/front" 2>/dev/null || true
# 기본은 DB를 멈추기만 한다(결과 보존). RESET=1일 때만 덤프를 남기고 지운다(NO_DUMP=1이면 덤프 없이)
if [ "${RESET:-0}" = 1 ]; then
  if [ "${NO_DUMP:-0}" != 1 ] && docker inspect "$QA_PG" >/dev/null 2>&1; then
    docker start "$QA_PG" >/dev/null 2>&1; until docker exec "$QA_PG" pg_isready -U homestamp -q; do sleep 1; done
    out="$QA_DIR/db-$(date +%Y%m%d-%H%M%S).sql.gz"
    docker exec "$QA_PG" pg_dump -U homestamp -d homestamp --no-owner | gzip >"$out" && echo "덤프: $out"
  fi
  docker rm -f "$QA_PG" >/dev/null 2>&1 && echo "QA DB 지움(${QA_PG}만)"
else
  docker stop "$QA_PG" >/dev/null 2>&1 && echo "QA DB 멈춤(데이터 남음). 이어서: RESUME=1 bash qa-up.sh / 지우기: RESET=1 bash qa-down.sh"
fi
for p in $APP_PORT $FAKE_PORT 5173; do lsof -nP -iTCP:$p -sTCP:LISTEN >/dev/null 2>&1 && echo "아직 켜져 있음: 포트 $p (lsof -nP -iTCP:$p)"; done
echo "로그·가짜 문자 기록은 $QA_DIR 에 남아 있어요. 다 봤으면: mv \"$QA_DIR\" ~/.Trash/"
