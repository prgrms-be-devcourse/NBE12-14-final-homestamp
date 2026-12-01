# 부하 시험 준비: 가짜 솔라피(fake_solapi.py)가 받은 인증 문자로 회원 30명·호실 90개를 만든다. 로컬 전용
# 사용: python3 -I infra/load/seed.py <앱 포트> <작업 폴더>  → <작업 폴더>/seed.json
import json, os, re, sys, time, uuid, urllib.error, urllib.request

PORT, W = int(sys.argv[1]), sys.argv[2]


def call(method, path, body=None, token=None, idem=False):
    h = {"Content-Type": "application/json"}
    if token:
        h["Authorization"] = "Bearer " + token
    if idem:
        h["Idempotency-Key"] = str(uuid.uuid4())
    req = urllib.request.Request(f"http://127.0.0.1:{PORT}{path}", data=None if body is None else json.dumps(body).encode(), method=method, headers=h)
    try:
        with urllib.request.urlopen(req) as r:
            return r.status, json.loads(r.read() or b"null")
    except urllib.error.HTTPError as e:
        return e.code, json.loads(e.read() or b"null")


def code_for(phone):
    for _ in range(20):
        for line in reversed(open(os.path.join(W, "fake.jsonl")).read().splitlines()):
            r = json.loads(line)
            if r.get("kind") == "send" and r.get("to") == phone:
                m = re.search(r"(?<!\d)(\d{6})(?!\d)", r.get("text") or "")
                if m:
                    return m.group(1)
        time.sleep(0.5)
    raise SystemExit("인증번호 없음: " + phone)


def signup(phone, email):
    s, r = call("POST", "/api/auth/phone-verifications", {"phone": phone, "purpose": "SIGNUP"})
    assert s == 201, (s, r)
    s, t = call("POST", f"/api/auth/phone-verifications/{r['id']}/verify", {"code": code_for(phone)})
    assert s == 200, (s, t)
    s, m = call("POST", "/api/auth/signup", {"email": email, "password": "Load-Test-1234", "displayName": email.split("@")[0],
        "verificationTicket": t["ticket"], "ageConfirmed": True, "ageTextVersion": "v1", "termsAgreed": True, "termsTextVersion": "v1",
        "privacyNoticeAcknowledged": True, "privacyNoticeTextVersion": "v1"})
    assert s in (200, 201), (s, m)
    s, r = call("POST", "/api/auth/login", {"email": email, "password": "Load-Test-1234"})
    assert s == 200, (s, r)
    return r["accessToken"]


tokens, rooms = [], []
for i in range(30):
    tok = signup(f"0101000{i:04d}", f"load{i:02d}@example.test")
    tokens.append(tok)
    for j in range(3):
        s, r = call("POST", "/api/rooms", {"side": "LANDLORD", "regionCode": "1111010100", "alias": f"부하{i}-{j}", "counterpartPhone": f"0102000{i:02d}{j:02d}"}, tok, idem=True)
        assert s == 201, (s, r)
        rooms.append({"tok": i, "room": r["id"]})
json.dump({"tokens": tokens, "rooms": rooms}, open(os.path.join(W, "seed.json"), "w"))
print(len(tokens), "명", len(rooms), "호실")
