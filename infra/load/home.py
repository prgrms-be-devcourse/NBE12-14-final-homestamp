# 홈(GET /api/me/home) 한 번의 비용(#679·#682): 회원 셋(후보 수리 건 none·mixed·all)에 호실 1·5·10·20·40개를 만들며 부하 없이 20번씩 부른다. 로컬 전용
# 사용: PG_CONTAINER=<DB 컨테이너> python3 -I infra/load/home.py <앱 포트> <작업 폴더> <결과 json>
import json, os, re, statistics, subprocess, sys, time, uuid, urllib.error, urllib.request
PORT, W, OUT = int(sys.argv[1]), sys.argv[2], sys.argv[3]
def call(method, path, body=None, token=None, idem=False):
    h = {"Content-Type": "application/json"}
    if token: h["Authorization"] = "Bearer " + token
    if idem: h["Idempotency-Key"] = str(uuid.uuid4())
    req = urllib.request.Request(f"http://127.0.0.1:{PORT}{path}", data=None if body is None else json.dumps(body).encode(), method=method, headers=h)
    try:
        with urllib.request.urlopen(req) as r: return r.status, json.loads(r.read() or b"null")
    except urllib.error.HTTPError as e: return e.code, json.loads(e.read() or b"null")
def code_for(phone):
    for _ in range(30):
        for line in reversed(open(os.path.join(W, "fake.jsonl")).read().splitlines()):
            r = json.loads(line)
            if r.get("kind") == "send" and r.get("to") == phone:
                m = re.search(r"(?<!\d)(\d{6})(?!\d)", r.get("text") or "")
                if m: return m.group(1)
        time.sleep(0.5)
    raise SystemExit("no code")
def signup(phone, email):
    s, r = call("POST", "/api/auth/phone-verifications", {"phone": phone, "purpose": "SIGNUP"}); assert s == 201, (s, r)
    s, t = call("POST", f"/api/auth/phone-verifications/{r['id']}/verify", {"code": code_for(phone)}); assert s == 200, (s, t)
    s, m = call("POST", "/api/auth/signup", {"email": email, "password": "Load-Test-1234", "displayName": email.split("@")[0], "verificationTicket": t["ticket"], "ageConfirmed": True, "ageTextVersion": "v1", "termsAgreed": True, "termsTextVersion": "v1", "privacyNoticeAcknowledged": True, "privacyNoticeTextVersion": "v1"}); assert s in (200, 201), (s, m)
    s, r = call("POST", "/api/auth/login", {"email": email, "password": "Load-Test-1234"}); assert s == 200
    return r["accessToken"]
def psql(q):
    return subprocess.run(["docker", "exec", os.environ.get("PG_CONTAINER", "hs-load-pg"), "psql", "-U", "homestamp", "-d", "homestamp", "-Atc", q], capture_output=True, text=True).stdout.strip()
def stmts():
    return int(psql("select coalesce(sum(calls),0) from pg_stat_statements where dbid=(select oid from pg_database where datname='homestamp') and query not ilike '%pg_stat_statements%'"))
def add_room(tok, n, with_repair):
    s, r = call("POST", "/api/rooms", {"side": "LANDLORD", "regionCode": "1111010100", "alias": f"h{n}", "counterpartPhone": None}, tok, idem=True); assert s == 201, (s, r)
    rid = r["id"]
    if with_repair:
        s, parts = call("GET", f"/api/rooms/{rid}/parts", token=tok); assert s == 200, (s, parts)
        items = parts if isinstance(parts, list) else parts.get("parts") or parts.get("items")
        s, c = call("POST", f"/api/rooms/{rid}/repair-cases", {"roomPartId": items[0]["id"], "title": "누수", "uploadTickets": ["fake-" + str(uuid.uuid4())]}, tok, idem=True); assert s in (200, 201), (s, c)
        s, p = call("POST", f"/api/repair-cases/{c['id']}/start", token=tok, idem=True); assert s == 200, (s, p)
def home(tok):
    t = time.perf_counter(); s, _ = call("GET", "/api/me/home", token=tok); assert s == 200; return (time.perf_counter() - t) * 1000
rows = []
for i, mode in enumerate(["none", "mixed", "all"]):
    tok = signup(f"0109000{i:04d}", f"home-{mode}@example.test")
    n = 0
    for target in [1, 5, 10, 20, 40]:
        while n < target:
            add_room(tok, n, mode == "all" or (mode == "mixed" and n % 2 == 0)); n += 1
        home(tok); home(tok)  # 데우기
        time.sleep(0.5); a = stmts(); ms = [home(tok) for _ in range(20)]; b = stmts()
        ms.sort()
        rows.append({"mode": mode, "rooms": n, "sql_per_req": round((b - a) / 20, 1), "median_ms": round(statistics.median(ms), 1), "p95_ms": round(ms[18], 1), "max_ms": round(ms[-1], 1)})
        print(rows[-1], flush=True)
json.dump(rows, open(OUT, "w"), ensure_ascii=False, indent=1)
