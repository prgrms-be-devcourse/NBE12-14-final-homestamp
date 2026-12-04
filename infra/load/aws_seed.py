# 기존 AWS 부하 시험 준비(가짜 업체 시험 중인 앱 EC2 안에서만 돌린다). 실행법은 README "기존 AWS 부하 시험"
#   python3 -I aws_seed.py <앱 포트 8081|8082> <가짜 업체 기록 fake.jsonl> <번호 파일> <결과 폴더>
# 정상 가입 API로만 계정을 만든다(DB에 직접 넣지 않음). 인증번호는 같은 EC2의 가짜 업체 기록에서 읽는다.
# 번호 파일: 한 줄에 하나, 0109로 시작하는 11자리 만든 번호(실제 누군가의 번호일 수 있다). 허용 목록에는 넣지 않는다: 시험 동안 받는 범위는
# SSM recipients=all(#897, 가짜 업체 시험 표시와 함께만)이고, 표시가 있으면 업체 주소가 가짜 업체 하나뿐이다
# 결과: <결과 폴더>/aws-seed.json(0600) — 계정(이메일·리프레시 토큰)·혼자 쓰는 호실·짝 호실. 이 파일은 저장소·S3·채팅에 올리지 않는다
#   SOLO   계정마다 상대 번호 없는 호실 수(기본 2, 문자 없음)
#   PAIRS  짝 호실 수(기본 계정 수의 절반, 임대인 i → 세입자 i+1, 초대 문자 1통씩 가짜 업체로)
#   REGION 법정동 코드(기본 1111010100) · CONSENT 공유 동의 판(application.yml app.terms.share-consent)
#   MONEY  짝 호실 수리 건마다 쌓을 수리비 제안 수(쉼표, 짝 호실 순서대로 돌려 씀. 예: 0,1,5,20 · 0은 돈 없음 대조군 · 기본 없음 = 돈 시드 안 함)
#   MONEY_PAYMENTS 제안을 쌓는 수리 건의 지불 수(기본 20). 임대인이 남기고 세입자가 [맞아요]로 확인해 나누기 금액에 들어간다
#     제안은 임대인 안 하나 + [바꾸기] N-1번(06 4-6 proposals, 같은 확인 요청에 묶임). 지불마다 세입자에게 금액 확인 요청이 열리고 답하면 닫힌다
import base64, hashlib, json, os, re, sys, time, urllib.error, urllib.request, uuid

if len(sys.argv) != 5 or sys.argv[1] not in ("8081", "8082"):
    sys.exit("사용: python3 -I aws_seed.py <8081|8082> <fake.jsonl> <번호 파일> <결과 폴더>")
port, fake_log, phone_file, out_dir = sys.argv[1:]
APP = "http://127.0.0.1:" + port  # nginx를 거치지 않는다(준비 전용. 측정은 k6가 HTTPS로)
# 기본은 앱 EC2(가짜 업체 172.17.0.1:18998, 앱 Origin homestamp.cloud). 로컬 검증만 127.0.0.1 가짜·localhost Origin을 받는다
FAKE = os.environ.get("FAKE_URL", "http://172.17.0.1:18998")
ORIGIN = os.environ.get("ORIGIN", "https://homestamp.cloud")
if not re.fullmatch(r"http://(172\.17\.0\.1:18998|127\.0\.0\.1:\d{4,5})", FAKE):
    sys.exit("FAKE_URL은 http://172.17.0.1:18998 또는 http://127.0.0.1:<포트>만 받아요")
if ORIGIN not in ("https://homestamp.cloud", "http://localhost:5173"):
    sys.exit("ORIGIN은 https://homestamp.cloud 또는 http://localhost:5173(로컬)만 받아요")
# 앱 EC2에서는 첫 문자를 보내기 전에, 이 포트의 앱(blue 8081·green 8082)이 가짜 업체 시험 표시를 켜고 떴는지 시작 로그로 본다
# (SmsModeGuard가 표시를 받아들이면 "가짜 업체 시험 중"을 남긴다). 없으면 실제 업체일 수 있으므로 아무것도 보내지 않고 멈춘다
if FAKE == "http://172.17.0.1:18998":
    import subprocess
    slot = "homestamp-app-" + ("blue" if port == "8081" else "green")
    # docker logs는 같은 컨테이너의 이전 실행 로그도 보여 주므로, 지금 실행이 시작한 뒤의 로그만 본다(실행 중이 아니면 멈춤)
    state = subprocess.run(["docker", "inspect", "-f", "{{.State.Running}} {{.State.StartedAt}}", slot], capture_output=True, text=True, timeout=30)
    running, started = (state.stdout.split() + ["", ""])[:2]
    if state.returncode != 0 or running != "true" or not started:
        sys.exit(f"{slot}이 실행 중이 아니에요(아무것도 보내지 않음)")
    logs = subprocess.run(["docker", "logs", "--since", started, slot], capture_output=True, text=True, timeout=30)
    if logs.returncode != 0 or "가짜 업체 시험 중" not in (logs.stdout + logs.stderr):
        sys.exit(f"{slot} 시작 로그에 '가짜 업체 시험 중'이 없어요. 가짜 업체 시험 표시를 켜고 배포했는지 먼저 확인하세요(아무것도 보내지 않음)")
PASSWORD = os.environ.get("PASSWORD") or ("Aws-Load-" + uuid.uuid4().hex[:12])
SOLO = int(os.environ.get("SOLO", "2"))
REGION = os.environ.get("REGION", "1111010100")
CONSENT = os.environ.get("CONSENT", "2026-12-03")
RUN = uuid.uuid4().hex[:8]

phones = [l.strip() for l in open(phone_file, encoding="utf8") if l.strip()]
bad = [p for p in phones if not re.fullmatch(r"0109\d{7}", p)]
if bad or not phones or len(set(phones)) != len(phones):
    sys.exit("번호 파일은 서로 다른 0109xxxxxxx(만든 번호)만 받아요")
PAIRS = int(os.environ.get("PAIRS", str(len(phones) // 2)))
MONEY = [int(x) for x in os.environ.get("MONEY", "").split(",") if x.strip()]
MONEY_PAYMENTS = int(os.environ.get("MONEY_PAYMENTS", "20"))
if any(n < 0 or n > 50 for n in MONEY) or not 1 <= MONEY_PAYMENTS <= 50:
    sys.exit("MONEY는 0~50 정수(쉼표), MONEY_PAYMENTS는 1~50이에요")
if MONEY and PAIRS < 1:
    sys.exit("MONEY에는 짝 호실이 필요해요(PAIRS)")


def call(method, path, body=None, token=None, base=APP, headers=None):
    h = {"Content-Type": "application/json", "Idempotency-Key": str(uuid.uuid4())}
    if token:
        h["Authorization"] = "Bearer " + token
    h.update(headers or {})
    req = urllib.request.Request(base + path, method=method, headers=h,
                                 data=None if body is None else json.dumps(body).encode())
    try:
        with urllib.request.urlopen(req, timeout=15) as r:
            text = r.read().decode()
            return r.status, (json.loads(text) if text else None), r.headers
    except urllib.error.HTTPError as e:
        text = e.read().decode()
        return e.code, (json.loads(text) if text.startswith("{") else text), e.headers


def need(ok, what, status, body):
    # 응답 본문(토큰·가린 이름 등)은 출력하지 않고 오류 코드만 남긴다
    if not ok:
        code = body.get("code") if isinstance(body, dict) else ("" if body is None else str(body)[:80])
        sys.exit(f"{what} 실패 {status} {code}")


def fake_accepted():
    s, b, _ = call("GET", "/__fake/stats", base=FAKE)
    need(s == 200, "가짜 업체 상태(먼저 fake_solapi.py 18998 … 172.17.0.1을 띄우세요)", s, b)
    return b["accepted"]


def code_for(phone):
    for _ in range(40):
        if os.path.exists(fake_log):
            for line in reversed(open(fake_log, encoding="utf8").read().strip().split("\n")):
                if not line:
                    continue
                r = json.loads(line)
                m = r.get("kind") == "send" and r.get("to") == phone and re.search(r"(?<!\d)(\d{6})(?!\d)", r.get("text") or "")
                if m:
                    return m.group(1)
        time.sleep(0.5)
    sys.exit(f"가짜 업체 기록에 {phone} 인증 문자가 없어요. 앱이 가짜 업체 시험 중인지, 받는 범위가 all인지(SSM recipients) 보세요")


def refresh_cookie(headers):
    for v in headers.get_all("Set-Cookie") or []:
        m = re.match(r"refresh_token=([^;]+)", v)
        if m:
            return m.group(1)
    return None


def account(i, phone):
    before = fake_accepted()
    s, b, _ = call("POST", "/api/auth/phone-verifications", {"phone": phone, "purpose": "SIGNUP"})
    need(s == 201, "인증 문자 보내기", s, b)
    # 실제 업체가 아니라 가짜 업체가 받았는지 첫 문자부터 확인한다
    need(fake_accepted() > before, "가짜 업체 접수 확인(앱이 가짜 업체로 보내지 않음)", s, "")
    s, v, _ = call("POST", f"/api/auth/phone-verifications/{b['id']}/verify", {"code": code_for(phone)})
    need(s == 200, "인증", s, v)
    email = f"aws-{RUN}-{i:03d}@example.test"
    s, b, _ = call("POST", "/api/auth/signup", {
        "email": email, "password": PASSWORD, "displayName": f"aws{i}", "verificationTicket": v["ticket"],
        "ageConfirmed": True, "ageTextVersion": "v1", "termsAgreed": True, "termsTextVersion": "v1",
        "privacyNoticeAcknowledged": True, "privacyNoticeTextVersion": "v1"})
    need(s in (200, 201), "가입", s, b)
    s, b, h = call("POST", "/api/auth/login", {"email": email, "password": PASSWORD}, headers={"Origin": ORIGIN})
    need(s == 200, "로그인", s, b)
    token = b["accessToken"]
    s, me, _ = call("GET", "/api/me", token=token)
    pending = (me or {}).get("pendingAcknowledgements") or []
    if pending:
        call("POST", "/api/me/agreements", {"acknowledgements": [{"kind": p["kind"], "textVersion": p["textVersion"]} for p in pending]}, token)
    return {"email": email, "phone": phone, "access": token, "refresh": refresh_cookie(h)}


# 하자 등록에는 사진이 한 장 이상 필요하다(PHOTO_REQUIRED). photo5-files.mjs와 같은 위치 정보 없는 48×24 JPEG를 원본·썸네일로 쓴다
JPEG = base64.b64decode("/9j/4AAQSkZJRgABAQAASABIAAD/wAARCAAYADADASIAAhEBAxEB/8QAHwAAAQUBAQEBAQEAAAAAAAAAAAECAwQFBgcICQoL/8QAtRAAAgEDAwIEAwUFBAQAAAF9AQIDAAQRBRIhMUEGE1FhByJxFDKBkaEII0KxwRVS0fAkM2JyggkKFhcYGRolJicoKSo0NTY3ODk6Q0RFRkdISUpTVFVWV1hZWmNkZWZnaGlqc3R1dnd4eXqDhIWGh4iJipKTlJWWl5iZmqKjpKWmp6ipqrKztLW2t7i5usLDxMXGx8jJytLT1NXW19jZ2uHi4+Tl5ufo6erx8vP09fb3+Pn6/8QAHwEAAwEBAQEBAQEBAQAAAAAAAAECAwQFBgcICQoL/8QAtREAAgECBAQDBAcFBAQAAQJ3AAECAxEEBSExBhJBUQdhcRMiMoEIFEKRobHBCSMzUvAVYnLRChYkNOEl8RcYGRomJygpKjU2Nzg5OkNERUZHSElKU1RVVldYWVpjZGVmZ2hpanN0dXZ3eHl6goOEhYaHiImKkpOUlZaXmJmaoqOkpaanqKmqsrO0tba3uLm6wsPExcbHyMnK0tPU1dbX2Nna4uPk5ebn6Onq8vP09fb3+Pn6/9sAQwAEBAQEBAQGBAQGCQYGBgkMCQkJCQwPDAwMDAwPEg8PDw8PDxISEhISEhISFRUVFRUVGRkZGRkcHBwcHBwcHBwc/9sAQwEEBQUHBwcMBwcMHRQQFB0dHR0dHR0dHR0dHR0dHR0dHR0dHR0dHR0dHR0dHR0dHR0dHR0dHR0dHR0dHR0dHR0d/90ABAAD/9oADAMBAAIRAxEAPwD5HkmkAO2Q5XnG0YxnHXr+lUd7/wB4/nVl+ZSPVD3z0yf6VUrVbkC73/vH86Xe/wDeP502imIdvf8AvH86cjOXUbj1Heo6cn31+ooA/9D5FZCJFlGCB1GP8PX2qBo1bbsXZzg/eP49Ku0Vqu5Bn+UcH64+6fz6UpiPzY5x0+U8/pV+imFigYjzz0H908/pTkiw68+h6H8ulXaKAsf/2Q==")
UPLOAD_OK = re.compile(r"https://homestamp-photos\.s3[.-]([a-z0-9-]+\.)?amazonaws\.com/?")  # 배포 사진 버킷만
FAKE_UPLOAD = re.compile(r"\.invalid/?$")  # local 가짜 사진(photo.service=fake)


def multipart_post(form, body):
    boundary = uuid.uuid4().hex
    parts = [f"--{boundary}\r\nContent-Disposition: form-data; name=\"{k}\"\r\n\r\n{v}\r\n".encode() for k, v in form["fields"].items()]
    parts.append(f"--{boundary}\r\nContent-Disposition: form-data; name=\"file\"; filename=\"p.jpg\"\r\nContent-Type: image/jpeg\r\n\r\n".encode() + body + f"\r\n--{boundary}--\r\n".encode())
    req = urllib.request.Request(form["url"], data=b"".join(parts), method="POST", headers={"Content-Type": "multipart/form-data; boundary=" + boundary})
    with urllib.request.urlopen(req, timeout=30) as r:
        return r.status


def photo_ticket(token, rid):
    original = JPEG + os.urandom(256)  # 사진마다 지문이 다르게
    thumb = JPEG + os.urandom(64)
    sha = lambda b: base64.b64encode(hashlib.sha256(b).digest()).decode()
    s, b, _ = call("POST", f"/api/rooms/{rid}/upload-tickets", {"files": [{"originalBytes": len(original), "thumbBytes": len(thumb), "originalSha256": sha(original), "thumbSha256": sha(thumb)}]}, token)
    need(s == 200, "업로드 표", s, b)
    slot = b["slots"][0]
    for form, body in ((slot["original"], original), (slot["thumb"], thumb)):
        if FAKE_UPLOAD.search(form["url"]):
            continue
        need(UPLOAD_OK.fullmatch(form["url"]) is not None, "업로드 주소(배포 사진 버킷이 아님)", 0, form["url"].split("?")[0])
        st = multipart_post(form, body)
        need(200 <= st < 300, "사진 올리기", st, "")
    return slot["ticket"]


def first_part(token, room):
    s, parts, _ = call("GET", f"/api/rooms/{room}/parts", token=token)
    lst = parts if isinstance(parts, list) else (parts.get("parts") or parts.get("items"))
    return lst[0]["id"]


def room(owner, alias, tenant=None):
    body = {"side": "LANDLORD", "regionCode": REGION, "alias": alias}
    if tenant:
        body["counterpartPhone"] = tenant["phone"]
    s, b, _ = call("POST", "/api/rooms", body, owner["access"])
    need(s == 201, "호실 만들기", s, b)
    rid = b["id"]
    if tenant:
        s, b, _ = call("POST", f"/api/rooms/{rid}/invite", {"consentVersion": CONSENT}, owner["access"])
        need(200 <= s < 300, "초대", s, b)
        s, invs, _ = call("GET", "/api/invitations", token=tenant["access"])
        # 초대 목록에는 호실 ID가 없다. 이 준비에서는 세입자마다 초대가 하나뿐이라(짝 i: 2i → 2i+1) 하나가 아니면 멈춘다
        need(s == 200 and isinstance(invs, list) and len(invs) == 1, "초대 목록(세입자마다 하나)", s, invs)
        inv = invs[0]
        s, b, _ = call("POST", f"/api/invitations/{inv['partyId']}/connect", {"consentVersion": CONSENT, "inviteId": inv["inviteId"]}, tenant["access"])
        need(200 <= s < 300, "연결", s, b)
    part = first_part(owner["access"], rid)
    # 사진 한 장 하자 등록. 혼자 쓰는 호실이면 상대가 없어 확인 요청·문자가 생기지 않는다
    s, b, _ = call("POST", f"/api/rooms/{rid}/repair-cases", {"roomPartId": part, "title": "누수", "uploadTickets": [photo_ticket(owner["access"], rid)]}, owner["access"])
    need(s == 201, "하자 등록", s, b)
    s, st, _ = call("POST", f"/api/repair-cases/{b['id']}/start", None, owner["access"])
    need(200 <= s < 300, "수리 시작", s, st)
    return {"room": rid, "part": part, "repair": b["id"]}


def money(pair, land, ten, n):
    """짝 호실 수리 건에 지불 MONEY_PAYMENTS건(세입자 확인)과 제안 n개를 쌓는다. 정상 API만 쓴다."""
    rid = pair["repair"]
    if n == 0:
        return {"proposals": 0, "payments": 0}
    paid_on = time.strftime("%Y-%m-%d", time.gmtime(time.time() + 9 * 3600))  # 한국 날짜(미래 날짜는 거절)
    total = 0
    for k in range(MONEY_PAYMENTS):
        amount = 10000 + k  # 금액이 모두 달라 같은 지불 안내(DUPLICATE_PAYMENT)에 걸리지 않는다
        s, b, _ = call("POST", f"/api/repair-cases/{rid}/payments", {"payer": {"kind": "LANDLORD"}, "payee": {"kind": "VENDOR"},
                       "amount": amount, "paidOn": paid_on, "similarConfirmed": True}, land["access"])
        need(s == 201, "지불 기록", s, b)
        s, b, _ = call("POST", f"/api/payments/{b['id']}/respond", {"answer": "ACK", "seenVersionNo": 1}, ten["access"])
        need(s == 200, "지불 확인(세입자 맞아요)", s, b)
        total += amount
    seen = None
    for k in range(n):
        landlord = total // 2 + k  # 안마다 금액을 조금씩 달리한다. 줄 합 = 확인된 지불 합(SUM_MISMATCH 방지)
        body = {"lines": [{"kind": "LANDLORD", "amount": landlord}, {"kind": "TENANT", "amount": total - landlord}], "noCost": False}
        if seen:
            body["seenProposalId"] = seen  # 기다리는 안이 내 안이면 [바꾸기] = 새 제안 행
        s, b, _ = call("POST", f"/api/repair-cases/{rid}/proposals", body, land["access"])
        need(s == 201, "수리비 제안", s, b)
        seen = b["id"]
    s, d, _ = call("GET", f"/api/repair-cases/{rid}", token=land["access"])
    need(s == 200 and (d.get("money") or {}).get("waiting", {}).get("proposalId") == seen, "제안 확인(마지막 안이 기다리는 안)", s, d)
    need(len(d["money"].get("payments") or []) >= MONEY_PAYMENTS, "지불 수 확인", s, d)
    return {"proposals": n, "payments": MONEY_PAYMENTS}


os.makedirs(out_dir, mode=0o700, exist_ok=True)
start = fake_accepted()
accounts = [account(i, p) for i, p in enumerate(phones)]
solo = [dict(room(a, f"solo-{RUN}-{i}-{k}"), owner=i) for i, a in enumerate(accounts) for k in range(SOLO)]
pairs = []
for i in range(min(PAIRS, len(accounts) // 2)):
    land, ten = accounts[2 * i], accounts[2 * i + 1]
    pair = dict(room(land, f"pair-{RUN}-{i}", ten), landlord=2 * i, tenant=2 * i + 1)
    if MONEY:
        pair["money"] = money(pair, land, ten, MONEY[i % len(MONEY)])
    pairs.append(pair)
out = os.path.join(out_dir, "aws-seed.json")
fd = os.open(out, os.O_WRONLY | os.O_CREAT | os.O_TRUNC, 0o600)
with os.fdopen(fd, "w") as f:
    json.dump({"run": RUN, "origin": ORIGIN, "accounts": [{k: a[k] for k in ("email", "refresh")} for a in accounts],
               "solo": solo, "pairs": pairs, "seededAt": time.strftime("%Y-%m-%dT%H:%M:%SZ", time.gmtime())}, f)
tiers = sorted({p["money"]["proposals"] for p in pairs if "money" in p})
print(f"계정 {len(accounts)} · 혼자 쓰는 호실 {len(solo)} · 짝 호실 {len(pairs)}" + (f" · 돈 시드 제안 {tiers}개·지불 {MONEY_PAYMENTS}건" if MONEY else "") + f" · 가짜 업체 접수 {fake_accepted() - start}통 → {out}")
