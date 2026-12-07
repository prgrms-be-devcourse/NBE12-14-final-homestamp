# 가짜 솔라피(로컬 시험 전용). 받은 요청을 줄마다 JSON으로 적고, 보내기는 접수 성공, 결과 조회는 전달됨(4000)으로 답한다. 127.0.0.1에서만 받는다
# 기존 AWS 부하 시험만: 셋째 인자 172.17.0.1(앱 EC2의 Docker 기본 브리지)로 묶으면 같은 EC2의 앱 컨테이너가 닿는다. 다른 주소는 받지 않는다(외부 공개 금지)
# 결과 모드(통합 QA용, 기본은 위와 같은 normal): 번호별 표 + 기본값으로 정하고, 문자를 접수할 때의 모드를 그 문자에 고정한다(나중에 바꿔도 소급하지 않음)
#   normal            조회 4000(전달됨)
#   delay             접수 뒤 delaySeconds 동안 조회 2000(발송대기 = 앱은 결과 없음으로 보고 기다림), 그 뒤 4000
#   fail-recipient    조회 3010(받는 사람 탓 최종 실패: 3000이 아닌 3xxx이고 SolapiSmsGateway.OPERATIONAL_RESULT_CODES 밖)
#   fail-operational  조회 3059(운영 원인 최종 실패: OPERATIONAL_RESULT_CODES·OPERATIONAL_CODES 안, 운영 로그를 남기는 경로)
# 제어(같은 127.0.0.1 서버): POST /__fake/config {"default":모드,"numbers":{번호:모드},"delaySeconds":초} (준 칸만 바꿈, numbers는 표 전체를 바꿈)
#   GET /__fake/stats(접수 전체·번호별, 조회 호출 수·물은 ID 수) · POST /__fake/reset(접수한 문자·횟수·설정을 처음으로)
# 403·429·5xx·시간 초과·응답 유실은 RC 이후 범위라 여기 없다(단위 시험은 back의 MockSolapi)
import json, sys, threading, time, uuid, urllib.parse
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer

MODES = {"normal": "4000", "delay": "4000", "fail-recipient": "3010", "fail-operational": "3059"}
PENDING = "2000"  # 조회의 2000 = 발송대기(SolapiSmsGateway: 결과 없음)


class Fake:
    def __init__(self):
        self.lock = threading.Lock()
        self.reset()

    def reset(self):
        with getattr(self, "lock", threading.Lock()):
            self.sent = {}  # messageId -> {customFields, mode, at, delay}
            self.default = "normal"
            self.numbers = {}
            self.delay = 5.0
            self.accepted = 0
            self.accepted_by = {}
            self.lookups = 0
            self.lookup_ids = 0

    def configure(self, body):
        default, numbers, delay = body.get("default"), body.get("numbers"), body.get("delaySeconds")
        if default is not None and default not in MODES:
            raise ValueError("unknown mode")
        if numbers is not None and (not isinstance(numbers, dict) or any(m not in MODES for m in numbers.values())):
            raise ValueError("unknown mode")
        if delay is not None and (not isinstance(delay, (int, float)) or isinstance(delay, bool) or delay < 0):
            raise ValueError("bad delaySeconds")
        with self.lock:
            if default is not None:
                self.default = default
            if numbers is not None:
                self.numbers = dict(numbers)
            if delay is not None:
                self.delay = float(delay)

    def accept(self, m):
        mid = "M" + uuid.uuid4().hex[:20]
        to = m.get("to")
        with self.lock:
            self.sent[mid] = {"customFields": m.get("customFields", {}), "mode": self.numbers.get(to, self.default),
                              "at": time.monotonic(), "delay": self.delay}
            self.accepted += 1
            self.accepted_by[to] = self.accepted_by.get(to, 0) + 1
        return mid

    def status(self, mid):
        s = self.sent[mid]
        if s["mode"] == "delay" and time.monotonic() < s["at"] + s["delay"]:
            return PENDING
        return MODES[s["mode"]]

    def stats(self):
        with self.lock:
            return {"accepted": self.accepted, "acceptedByNumber": dict(self.accepted_by),
                    "lookupCalls": self.lookups, "lookupIds": self.lookup_ids,
                    "config": {"default": self.default, "numbers": dict(self.numbers), "delaySeconds": self.delay}}


def handler(fake, log):
    # 요청마다 스레드가 따로 돌아 같은 파일에 동시에 덧붙인다. 잠그지 않으면 Docker 공유 폴더(Windows)에서 줄이 사라졌다(#833: 동시 50건에 23줄).
    # 횟수(fake.lock)와 따로 둔다: 기록 쓰기가 느려도 접수·조회 판정을 막지 않게
    log_lock = threading.Lock()

    class H(BaseHTTPRequestHandler):
        def log_message(self, *a): pass
        def _w(self, rec):
            with log_lock, open(log, "a") as f: f.write(json.dumps(rec, ensure_ascii=False) + "\n")
        def _reply(self, obj, code=200):
            b = json.dumps(obj).encode(); self.send_response(code)
            self.send_header("Content-Type", "application/json"); self.send_header("Content-Length", str(len(b)))
            self.end_headers(); self.wfile.write(b)
        def _body(self):
            return json.loads(self.rfile.read(int(self.headers.get("Content-Length", 0))) or b"{}")
        def do_POST(self):
            path = urllib.parse.urlparse(self.path).path
            if path == "/__fake/config":
                try:
                    fake.configure(self._body())
                except (ValueError, json.JSONDecodeError) as e:
                    return self._reply({"error": str(e)}, 400)
                return self._reply(fake.stats()["config"])
            if path == "/__fake/reset":
                self._body(); fake.reset(); return self._reply({"reset": True})
            body = self._body()
            out = []
            for m in body.get("messages", []):
                mid = fake.accept(m)
                out.append({"messageId": mid, "statusCode": "2000", "customFields": m.get("customFields", {})})
                self._w({"kind": "send", "path": self.path, "to": m.get("to"), "text": m.get("text"), "messageId": mid, "customFields": m.get("customFields")})
            self._reply({"groupInfo": {"groupId": "G" + uuid.uuid4().hex[:12], "count": {"total": len(out), "registeredFailed": 0}}, "failedMessageList": [], "messageList": out})
        def do_GET(self):
            u = urllib.parse.urlparse(self.path)
            if u.path == "/__fake/stats":
                return self._reply(fake.stats())
            q = urllib.parse.parse_qs(u.query)
            # 앱은 메시지 ID마다 이름을 되풀이한다(messageIds=A&messageIds=B, 실제 업체·공식 Node SDK 모양, 2026-12-07)
            ids = q.get("messageIds", [])
            with fake.lock:
                fake.lookups += 1
                fake.lookup_ids += len(ids)
                found = {i: {"messageId": i, "statusCode": fake.status(i), "customFields": fake.sent[i]["customFields"]} for i in ids if i in fake.sent}
            self._w({"kind": "list", "ids": ids})
            self._reply({"messageList": found})
    return H


BIND_HOSTS = ("127.0.0.1", "172.17.0.1")


def serve(port, log, host="127.0.0.1"):
    """127.0.0.1(기본) 또는 Docker 기본 브리지 172.17.0.1에만 묶는다. port 0이면 빈 포트(시험용)."""
    if host not in BIND_HOSTS:
        raise ValueError("묶을 주소는 127.0.0.1 또는 172.17.0.1만 받아요: " + host)
    fake = Fake()
    return fake, ThreadingHTTPServer((host, port), handler(fake, log))


if __name__ == "__main__":
    serve(int(sys.argv[1]), sys.argv[2], *sys.argv[3:4])[1].serve_forever()
