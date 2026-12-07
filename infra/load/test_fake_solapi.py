# fake_solapi.py 시험(로컬, 표준 라이브러리만). 실행: python3 -I infra/load/test_fake_solapi.py
import importlib.util, json, os, sys, tempfile, threading, time, unittest, urllib.parse, urllib.request

_spec = importlib.util.spec_from_file_location("fake_solapi", os.path.join(os.path.dirname(os.path.abspath(__file__)), "fake_solapi.py"))
fs = importlib.util.module_from_spec(_spec); _spec.loader.exec_module(fs)

A, B = "01090000001", "01090000002"  # 만든 번호(실제 번호 아님)


class FakeSolapiTest(unittest.TestCase):
    def setUp(self):
        self.dir = tempfile.mkdtemp()
        self.log = os.path.join(self.dir, "fake.jsonl")
        self.fake, self.server = fs.serve(0, self.log)
        threading.Thread(target=self.server.serve_forever, daemon=True).start()
        self.base = "http://127.0.0.1:%d" % self.server.server_address[1]

    def tearDown(self):
        self.server.shutdown(); self.server.server_close()

    def call(self, method, path, body=None):
        data = None if body is None else json.dumps(body).encode()
        req = urllib.request.Request(self.base + path, data=data, method=method, headers={"Content-Type": "application/json"})
        try:
            with urllib.request.urlopen(req) as r:
                return r.status, json.loads(r.read())
        except urllib.error.HTTPError as e:
            return e.code, json.loads(e.read())

    def send(self, to, batch="b1"):
        _, r = self.call("POST", "/messages/v4/send-many/detail", {"messages": [{"to": to, "text": "t", "customFields": {"batchLeadId": batch}}]})
        return r["messageList"][0]["messageId"]

    def lookup(self, *ids):
        q = urllib.parse.urlencode({"limit": 500, "messageIds": list(ids)}, doseq=True)
        return self.call("GET", "/messages/v4/list?" + q)[1]["messageList"]

    def test_기본은_예전과_같은_모양으로_접수_2000이고_조회는_4000과_묶음_ID를_돌려준다(self):
        _, r = self.call("POST", "/messages/v4/send-many/detail", {"messages": [{"to": A, "text": "t", "customFields": {"batchLeadId": "b1"}}]})
        self.assertEqual(set(r), {"groupInfo", "failedMessageList", "messageList"})
        self.assertEqual(r["groupInfo"]["count"], {"total": 1, "registeredFailed": 0})
        self.assertEqual(r["failedMessageList"], [])
        m = r["messageList"][0]
        self.assertEqual(set(m), {"messageId", "statusCode", "customFields"})
        self.assertEqual((m["statusCode"], m["customFields"]), ("2000", {"batchLeadId": "b1"}))
        got = self.lookup(m["messageId"], "Mnone")
        self.assertEqual(got, {m["messageId"]: {"messageId": m["messageId"], "statusCode": "4000", "customFields": {"batchLeadId": "b1"}}})
        with open(self.log) as f:
            recs = [json.loads(l) for l in f]
        self.assertEqual(recs[0], {"kind": "send", "path": "/messages/v4/send-many/detail", "to": A, "text": "t", "messageId": m["messageId"], "customFields": {"batchLeadId": "b1"}})
        self.assertEqual(recs[1]["kind"], "list")

    def test_번호별_모드와_기본값(self):
        self.assertEqual(self.call("POST", "/__fake/config", {"default": "fail-operational", "numbers": {A: "fail-recipient"}})[0], 200)
        a, b = self.send(A), self.send(B)
        got = self.lookup(a, b)
        self.assertEqual(got[a]["statusCode"], "3010")
        self.assertEqual(got[b]["statusCode"], "3059")

    def test_지연은_정한_시간_동안_2000_그_뒤_4000(self):
        self.call("POST", "/__fake/config", {"numbers": {A: "delay"}, "delaySeconds": 0.4})
        a = self.send(A)
        self.assertEqual(self.lookup(a)[a]["statusCode"], "2000")
        time.sleep(0.6)
        self.assertEqual(self.lookup(a)[a]["statusCode"], "4000")

    def test_모드를_바꿔도_이미_접수한_문자의_결과는_그대로다(self):
        self.call("POST", "/__fake/config", {"default": "fail-recipient"})
        a = self.send(A)
        self.call("POST", "/__fake/config", {"default": "normal", "numbers": {A: "fail-operational"}})
        self.assertEqual(self.lookup(a)[a]["statusCode"], "3010")
        a2 = self.send(A)
        self.assertEqual(self.lookup(a2)[a2]["statusCode"], "3059")

    def test_접수_횟수와_조회_횟수는_따로_세고_초기화된다(self):
        a = self.send(A); self.send(A); self.send(B)
        self.lookup(a); self.lookup(a, "Mnone")
        s = self.call("GET", "/__fake/stats")[1]
        self.assertEqual((s["accepted"], s["acceptedByNumber"], s["lookupCalls"], s["lookupIds"]), (3, {A: 2, B: 1}, 2, 3))
        self.call("POST", "/__fake/config", {"default": "delay"})
        self.call("POST", "/__fake/reset", {})
        s = self.call("GET", "/__fake/stats")[1]
        self.assertEqual((s["accepted"], s["acceptedByNumber"], s["lookupCalls"], s["config"]["default"]), (0, {}, 0, "normal"))
        self.assertEqual(self.lookup(a), {})

    def test_모르는_모드나_틀린_지연은_거절하고_설정을_바꾸지_않는다(self):
        for bad in ({"default": "fail"}, {"numbers": {A: "x"}}, {"delaySeconds": -1}, {"delaySeconds": True}):
            self.assertEqual(self.call("POST", "/__fake/config", bad)[0], 400)
        self.assertEqual(self.call("GET", "/__fake/stats")[1]["config"], {"default": "normal", "numbers": {}, "delaySeconds": 5.0})

    def test_동시에_보내도_기록이_빠지거나_섞이지_않는다(self):
        # #833: 잠금 없이 동시 50건에 23줄만 남았다. macOS·Linux 로컬 파일에서는 잠금 없이도 통과할 수 있어 Windows 공유 폴더 재현은 아니다
        n = 50
        start = threading.Barrier(n)
        def one(i):
            start.wait()
            self.send("010900%05d" % i, batch="c%d" % i)
        ts = [threading.Thread(target=one, args=(i,)) for i in range(n)]
        for t in ts: t.start()
        for t in ts: t.join()
        with open(self.log) as f:
            recs = [json.loads(l) for l in f]
        self.assertEqual(len(recs), n)
        self.assertEqual({r["customFields"]["batchLeadId"] for r in recs}, {"c%d" % i for i in range(n)})
        self.assertEqual(self.call("GET", "/__fake/stats")[1]["accepted"], n)

    def test_루프백에만_묶인다(self):
        self.assertEqual(self.server.server_address[0], "127.0.0.1")

    def test_코드는_앱의_분류와_맞는다(self):
        with open(os.path.join(os.path.dirname(os.path.abspath(__file__)), "../../back/src/main/java/com/chilsuitjo/back/notification/repository/SolapiSmsGateway.java"), encoding="utf-8") as f:
            src = f.read()
        op = src.split("OPERATIONAL_RESULT_CODES =", 1)[1].split(";", 1)[0]
        self.assertIn('"3059"', op)
        self.assertNotIn('"3010"', op)
        self.assertNotIn('"3010"', src.split("OPERATIONAL_CODES =", 1)[1].split(";", 1)[0])



class BindHostTest(unittest.TestCase):
    def test_묶을_주소는_루프백과_Docker_기본_브리지만_받는다(self):
        log = os.path.join(tempfile.mkdtemp(), "fake.jsonl")
        for host in ("0.0.0.0", "", "172.17.0.2", "::", "localhost", "10.0.0.5"):
            with self.assertRaises(ValueError, msg=host):
                fs.serve(0, log, host)
        fake, server = fs.serve(0, log)
        self.assertEqual(server.server_address[0], "127.0.0.1")
        server.server_close()


if __name__ == "__main__":
    unittest.main(verbosity=2)
