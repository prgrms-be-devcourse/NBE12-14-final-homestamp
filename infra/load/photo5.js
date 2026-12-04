// 사진 5장 하자 등록(NFR-PERF-2 "쓰기 API(사진 5장 하자 등록 포함) p95 ≤ 1s", 06 REP-1). 로컬 앱 전용. 실행법·결과는 README.md "사진 5장 하자 등록"
// 준비: room-seed.mjs(PAIRS) → /w/room-seed.json, photo5-files.mjs → /w/photo5/
//   VUS   동시 사용자(기본 1). 사용자마다 자기 짝 호실의 임대인으로 등록한다
//   ITER  사용자마다 등록 횟수(기본 1). 업로드 표 하루 한도(upload.daily.member 100 = 등록 20번)를 넘기면 429가 나니 크게 돌릴 때는 앱 설정을 따로 올린다
//
// 한 번의 흐름(브라우저와 같은 순서):
//   ① 업로드 표 발급 POST /api/rooms/{id}/upload-tickets (5장)          → photo5_ticket
//   ② 원본·썸네일 5쌍 = S3 presigned POST 10개를 동시에                   → photo5_upload (10개가 모두 끝날 때까지)
//   ③ 하자 등록 POST /api/rooms/{id}/repair-cases (표 5개, 서버가 검사·복사) → photo5_register (NFR-PERF-2가 보는 값)
//   ①~③ 벽시계                                                          → photo5_flow
// 뒤이어(흐름 시간에 넣지 않음) 같은 멱등 키로 다시 보내 같은 ID·Idempotent-Replayed를 확인하고, 상세에서 사진 5장을 확인한다.
//
// 재지 않는 것: 브라우저의 사진 다시 그리기·썸네일 만들기·SHA-256 계산(미리 만든 파일을 씀), 사용자가 고르고 누르는 시간. 브라우저 체감은 따로 잰다(README).
// 가짜 사진(local 기본, photo.service=fake): 업로드 주소가 .invalid라 ②를 건너뛰고 photo5_upload_skipped를 센다. 그때 ③은 검사·복사 없이 붙이므로
// 서버 등록 시간은 사진 비용이 빠진 값이다. 실제 사진 비용은 개발용 S3(photo.service=jpa) 뒤에만 잰다.
import http from 'k6/http';
import { check } from 'k6';
import { Counter, Trend } from 'k6/metrics';

const seed = JSON.parse(open('/w/room-seed.json'));
const rooms = [...(seed.solos || []), ...seed.pairs];
const files = JSON.parse(open('/w/photo5/files.json')).files.map(f => ({
  ...f,
  originalBody: open('/w/photo5/' + f.original, 'b'),
  thumbBody: open('/w/photo5/' + f.thumb, 'b'),
}));
const B = __ENV.BASE || 'http://host.docker.internal:18300';
if (!/^http:\/\/(127\.0\.0\.1|localhost|host\.docker\.internal):\d+$/.test(B)) {
  throw new Error('BASE는 로컬 주소(http://127.0.0.1·localhost·host.docker.internal:포트)만 받아요: ' + B);
}
// 실제 업로드는 개발용 버킷에만. 운영 버킷 주소가 오면 멈춘다
const UPLOAD_OK = /^https:\/\/homestamp-photos-dev\.s3[.-]([a-z0-9-]+\.)?amazonaws\.com\/?$/;
const FAKE = /\.invalid\/?$/;
const VUS = Number(__ENV.VUS || 1);
const ITER = Number(__ENV.ITER || 1);
if (VUS > rooms.length) throw new Error('시험 호실이 ' + rooms.length + '개뿐이에요(room-seed.mjs의 SOLOS 또는 PAIRS를 늘려요)');

export const options = {
  scenarios: { photo5: { executor: 'per-vu-iterations', vus: VUS, iterations: ITER, maxDuration: '30m' } },
  thresholds: {
    'http_req_duration{name:register}': ['p(95)<1000'], // NFR-PERF-2
    http_req_failed: ['rate<0.01'],
    checks: ['rate>0.99'],
  },
};

const ticketT = new Trend('photo5_ticket', true);
const uploadT = new Trend('photo5_upload', true);
const registerT = new Trend('photo5_register', true);
const flowT = new Trend('photo5_flow', true);
const skipped = new Counter('photo5_upload_skipped');
const uuid = () => 'xxxxxxxx-xxxx-4xxx-yxxx-xxxxxxxxxxxx'.replace(/[xy]/g, c => { const r = Math.random() * 16 | 0; return (c === 'x' ? r : (r & 3 | 8)).toString(16); });
const json = tok => ({ Authorization: 'Bearer ' + tok, 'Content-Type': 'application/json' });

// S3 POST는 file이 마지막 칸이어야 한다. k6의 객체 폼은 칸 순서를 보장하지 않아 본문을 직접 만든다
function multipart(fields, body) {
  const boundary = '----hsphoto5' + uuid().replace(/-/g, '');
  let head = '';
  for (const [k, v] of Object.entries(fields)) head += `--${boundary}\r\nContent-Disposition: form-data; name="${k}"\r\n\r\n${v}\r\n`;
  head += `--${boundary}\r\nContent-Disposition: form-data; name="file"; filename="p.jpg"\r\nContent-Type: image/jpeg\r\n\r\n`;
  const tail = `\r\n--${boundary}--\r\n`;
  const enc = s => Uint8Array.from(s, c => c.charCodeAt(0)); // 칸 값은 ASCII(키·서명·base64)
  const a = enc(head), f = new Uint8Array(body), t = enc(tail);
  const out = new Uint8Array(a.length + f.length + t.length);
  out.set(a, 0); out.set(f, a.length); out.set(t, a.length + f.length);
  return { body: out.buffer, contentType: 'multipart/form-data; boundary=' + boundary };
}

export default function () {
  const p = rooms[__VU - 1];
  const tok = p.landlord;
  const start = Date.now();

  const tRes = http.post(`${B}/api/rooms/${p.room}/upload-tickets`, JSON.stringify({
    files: files.map(f => ({ originalBytes: f.originalBytes, thumbBytes: f.thumbBytes, originalSha256: f.originalSha256, thumbSha256: f.thumbSha256 })),
  }), { headers: json(tok), tags: { name: 'ticket' } });
  ticketT.add(tRes.timings.duration);
  if (!check(tRes, { 'ticket 200': r => r.status === 200 })) return;
  const slots = tRes.json('slots');

  const uploads = [];
  for (const s of slots) {
    const f = files[s.index];
    for (const [form, body] of [[s.original, f.originalBody], [s.thumb, f.thumbBody]]) {
      if (FAKE.test(form.url)) { skipped.add(1); continue; }
      if (!UPLOAD_OK.test(form.url)) throw new Error('개발용 버킷이 아닌 업로드 주소라 멈춰요: ' + form.url);
      const m = multipart(form.fields, body);
      uploads.push(['POST', form.url, m.body, { headers: { 'Content-Type': m.contentType }, tags: { name: 's3-upload' } }]);
    }
  }
  if (uploads.length) {
    const u0 = Date.now();
    const ups = http.batch(uploads);
    uploadT.add(Date.now() - u0);
    if (!check(ups, { 'upload 10 all 2xx': rs => rs.every(r => r.status >= 200 && r.status < 300) })) return;
  }

  const key = uuid();
  const body = JSON.stringify({ roomPartId: p.part, title: '장마철 누수', uploadTickets: slots.map(s => s.ticket) });
  const rRes = http.post(`${B}/api/rooms/${p.room}/repair-cases`, body, { headers: { ...json(tok), 'Idempotency-Key': key }, tags: { name: 'register' } });
  registerT.add(rRes.timings.duration);
  flowT.add(Date.now() - start);
  if (!check(rRes, { 'register 201': r => r.status === 201 })) return;
  const id = rRes.json('id');

  const again = http.post(`${B}/api/rooms/${p.room}/repair-cases`, body, { headers: { ...json(tok), 'Idempotency-Key': key }, tags: { name: 'replay' } });
  check(again, {
    'replay same id': r => r.status === 201 && r.json('id') === id,
    'replay header': r => r.headers['Idempotent-Replayed'] === 'true',
  });
  const d = http.get(`${B}/api/repair-cases/${id}`, { headers: json(tok), tags: { name: 'detail' } });
  check(d, { 'detail 5 photos': r => r.status === 200 && (r.json('photos') || []).length === 5 });
}
