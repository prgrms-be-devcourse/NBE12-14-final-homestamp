# 가짜 솔라피(로컬 시험 전용). 받은 요청을 줄마다 JSON으로 적고, 보내기는 접수 성공, 결과 조회는 전달됨(4000)으로 답한다. 127.0.0.1에서만 받는다
import json, sys, threading, uuid, urllib.parse
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
LOG = sys.argv[2]
sent = {}
# 요청마다 스레드가 따로 돌아 같은 파일에 동시에 덧붙인다. 잠그지 않으면 Docker 공유 폴더(Windows)에서 줄이 사라졌다(#833: 동시 50건에 23줄)
LOG_LOCK = threading.Lock()
class H(BaseHTTPRequestHandler):
    def log_message(self, *a): pass
    def _w(self, rec):
        with LOG_LOCK, open(LOG, "a") as f: f.write(json.dumps(rec, ensure_ascii=False) + "\n")
    def _reply(self, obj):
        b = json.dumps(obj).encode(); self.send_response(200)
        self.send_header("Content-Type", "application/json"); self.send_header("Content-Length", str(len(b)))
        self.end_headers(); self.wfile.write(b)
    def do_POST(self):
        body = json.loads(self.rfile.read(int(self.headers.get("Content-Length", 0))) or b"{}")
        out = []
        for m in body.get("messages", []):
            mid = "M" + uuid.uuid4().hex[:20]
            sent[mid] = m.get("customFields", {})
            out.append({"messageId": mid, "statusCode": "2000", "customFields": m.get("customFields", {})})
            self._w({"kind": "send", "path": self.path, "to": m.get("to"), "text": m.get("text"), "messageId": mid, "customFields": m.get("customFields")})
        self._reply({"groupInfo": {"groupId": "G" + uuid.uuid4().hex[:12], "count": {"total": len(out), "registeredFailed": 0}}, "failedMessageList": [], "messageList": out})
    def do_GET(self):
        q = urllib.parse.parse_qs(urllib.parse.urlparse(self.path).query)
        ids = json.loads(q.get("messageIds", ["[]"])[0])
        self._w({"kind": "list", "ids": ids})
        self._reply({"messageList": {i: {"messageId": i, "statusCode": "4000", "customFields": sent.get(i, {})} for i in ids if i in sent}})
ThreadingHTTPServer(("127.0.0.1", int(sys.argv[1])), H).serve_forever()
