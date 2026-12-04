# 격리 QA 환경 공통 값 (source 해서 쓴다). 운영 값은 하나도 없다: 주소는 모두 127.0.0.1, 키는 local 기본값·가짜 값
REPO=$(dirname "$(git -C "$(dirname "${BASH_SOURCE[0]}")" rev-parse --path-format=absolute --git-common-dir)")  # 원본 체크아웃(worktree에서 불러도 같음)
QA_SRC=$REPO/.claude/worktrees/qa-dev                                         # 최신 dev를 받는 QA 전용 worktree(다른 브랜치 작업과 분리)
# 가짜 솔라피: 실행 대상 커밋의 파일(결과 모드 #861). 다른 파일을 쓰려면 FAKE_PY=<경로>를 주고, version.txt에 남는다
FAKE_PY=${FAKE_PY:-$QA_SRC/infra/load/fake_solapi.py}
QA_DIR=$HOME/hs-qa                                                            # 이번 QA의 작업 폴더(로그·가짜 문자 기록)
QA_PG=hs-qa-pg; QA_PG_PORT=55440                                              # QA 전용 DB 컨테이너(로컬 개발 DB 볼륨과 따로)
FAKE_PORT=18998; APP_PORT=8080                                                # 화면(5173)의 /api는 8080으로 간다(vite.config.ts)
F=http://127.0.0.1:$FAKE_PORT

# DB 한 줄 조회: qdb "SELECT ..."
qdb() { docker exec -i "$QA_PG" psql -U homestamp -d homestamp -X -P pager=off -v ON_ERROR_STOP=1 -c "$1"; }
# 가짜 솔라피가 받은 문자(받는 번호·본문): qsms [개수]
qsms() { tail -n "${1:-5}" "$QA_DIR/fake.jsonl" | python3 -I -c 'import json,sys
for l in sys.stdin:
    r=json.loads(l)
    if r.get("kind")=="send": print(r.get("to"), "|", (r.get("text") or "").replace("\n"," / "))'; }
