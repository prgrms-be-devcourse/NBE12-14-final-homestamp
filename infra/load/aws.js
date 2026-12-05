// 기존 AWS 부하 시험(가짜 업체 시험 중인 https://homestamp.cloud, nginx·HTTPS 경로 그대로). 준비는 EC2에서 aws_seed.py, 실행법은 README "기존 AWS 부하 시험"
//   MODE=read          문자 없는 조회: 홈·호실 목록·호실 상세·타임라인·수리 건 목록·상세(혼자 쓰는 호실)
//   MODE=write-quiet   문자 없는 쓰기: 혼자 쓰는 호실에 진행 기록(asksCheck=false)
//   MODE=write-notify  알림 포함 쓰기: 짝 호실에 사진 1장 하자 등록 → 세입자에게 확인 요청 + 문자(가짜 업체). 업로드 표 → (AWS면 배포 사진 버킷에 올림) → 등록
//     PHOTOS=<1~10>  한 번에 붙일 사진 수(기본 1, NFR-PERF-2는 5). 원본·썸네일은 동시에 올린다
//     ORIG_KB=<n>    원본 크기(기본 0 = 아주 작은 JPEG, photo5.js와 맞추려면 64). 썸네일은 원본의 1/8
//     WHO=both       임대인·세입자가 번갈아 등록(기본 landlord). 사진 한도(회원당 하루 upload.daily.member)를 두 배로 나눠 쓴다
//   READ_RATE=<n>      어느 MODE든 같은 회차에 MODE=read 조회를 초당 n번 함께 돌린다(장마철 몰림 중 읽기, NFR-PERF-1). 로그인은 한 번
//                      (진행 기록 asksCheck=true는 한 건에 7일 한 번이라 반복 부하에 쓰지 않는다. 같은 사람에게 가는 문자는 묶여 요청 수보다 적다)
//   MODE=money         돈 조회만: aws_seed.py MONEY로 제안·지불을 쌓은 짝 호실 수리 건 상세(GET /api/repair-cases/{id}). TIER=<제안 수>로 단계를 골라 회차를 나눈다
//   MODE=race          같은 행 경합: 짝 호실의 같은 수리 건에 임대인·세입자가 동시에 진행 기록. 기대 = 둘 다 201(진행 기록은 상태를 바꾸지 않아 충돌이 없다,
//                      room-race.js notes와 같음). 409·5xx는 결함. 성공 수 race_created = 늘어난 record.action 수, room_seq 빈틈 0을 끝나고 확인한다
//                      (상태 바꾸기 경합의 정상 409 '이미 상태가 바뀌었어요'는 로컬 room-race.js가 본다. AWS에서는 같은 행 잠금 부하만 본다)
//   아웃박스·작업자 처리량은 write-notify를 돌리며 EC2에서 가짜 업체 /__fake/stats의 accepted 증가와 비교한다(API 2xx ≠ 작업자 완료)
//   RATE 초당 반복(기본 5) · DUR 시간(기본 2m, 액세스 토큰 15분 안) · VUS 최대 가상 사용자(기본 50)
// 토큰: setup()에서 계정마다 리프레시 1번(순서대로, 같은 계정 동시 재발급 없음) → 끝나면 handleSummary가 돌려받은 리프레시 토큰을
// /w/aws-seed.json에 다시 쓴다(재발급하면 이전 토큰은 못 쓴다). 측정 요청은 kind 태그로 나누고, 재발급은 기준에서 뺀다
// PASSWORD(aws_seed.py에 준 값, 환경 변수로만)를 주면 리프레시 대신 setup()에서 계정마다 로그인 1번(순서대로)을 한다. 시드는 앱 EC2에서 돌고
// 리프레시 토큰은 그 EC2의 aws-seed.json에만 있으므로, 다른 곳(노트북)의 k6는 토큰을 뺀 시드 파일과 이 값으로 돈다. 이때 aws-seed.json은 다시 쓰지 않는다
import http from 'k6/http';
import { check, sleep } from 'k6';
import { Counter, Trend } from 'k6/metrics';
import { b64decode } from 'k6/encoding';
import crypto from 'k6/crypto';

// 대상 주소: 로컬(검증용)이거나, 승인한 기존 AWS 한 곳 + 확인 문구(TARGET_CONFIRM)일 때만. 다른 infra/load 스크립트는 로컬 전용 그대로다
const APPROVED_REMOTE = 'https://homestamp.cloud';
const REMOTE_CONFIRM = 'existing-aws-fake-solapi';
const LOCAL = /^http:\/\/(127\.0\.0\.1|localhost|host\.docker\.internal):\d+$/;

function base(fallback) {
  const b = __ENV.BASE || fallback;
  if (LOCAL.test(b)) return b;
  if (b === APPROVED_REMOTE && __ENV.TARGET_CONFIRM === REMOTE_CONFIRM) return b;
  if (b === APPROVED_REMOTE) {
    throw new Error(`원격(${APPROVED_REMOTE})은 TARGET_CONFIRM=${REMOTE_CONFIRM}을 함께 줄 때만 받아요(가짜 업체 시험 중인지 먼저 확인)`);
  }
  throw new Error(`BASE는 로컬 주소(http://127.0.0.1·localhost·host.docker.internal:포트) 또는 ${APPROVED_REMOTE}만 받아요: ${b}`);
}

const B = base(APPROVED_REMOTE);
const seed = JSON.parse(open('/w/aws-seed.json'));
const MODE = __ENV.MODE || 'read';
const RATE = Number(__ENV.RATE || 5);
const READ_RATE = Number(__ENV.READ_RATE || 0);
const PHOTOS = Number(__ENV.PHOTOS || 1);
if (!(PHOTOS >= 1 && PHOTOS <= 10)) throw new Error('PHOTOS는 1~10이에요(06 4-6 업로드 표 1~10개): ' + __ENV.PHOTOS);
const ORIG_KB = Number(__ENV.ORIG_KB || 0);
const WHO = __ENV.WHO || 'landlord';
if (WHO !== 'landlord' && WHO !== 'both') throw new Error('WHO는 landlord·both 중 하나예요: ' + WHO);
const PASSWORD = __ENV.PASSWORD || ''; // 있으면 setup()이 로그인으로 토큰을 받는다(요약·로그에 남기지 않음)
const KIND = { read: 'read', money: 'read', 'write-quiet': 'write', 'write-notify': 'write', race: 'write' }[MODE];
if (!KIND) throw new Error('MODE는 read·money·write-quiet·write-notify·race 중 하나예요: ' + MODE);
// 토큰은 setup()에서 한 번만 재발급한다(실행 중 재발급은 같은 계정을 여러 VU가 동시에 돌려 재사용 감지로 묶음이 폐기될 수 있음).
// 그래서 한 회차는 액세스 토큰 수명(15분) 안이어야 한다. 넘는 시험은 회차를 나눈다
const DUR = __ENV.DUR || '2m';
const durSec = (/^(\d+)(s|m)$/.exec(DUR) || []).slice(1);
if (!durSec.length || Number(durSec[0]) * (durSec[1] === 'm' ? 60 : 1) > 13 * 60) throw new Error('DUR은 13m 이하(예: 90s, 10m)만 받아요: ' + DUR);
const expired = new Counter('auth_expired');   // 실행 중 401(토큰 만료·폐기). 0이어야 한다
const flow = new Trend('notify_flow', true); // write-notify 한 번(표 → 올리기 → 등록)의 벽시계
const created = new Counter('race_created'); // race에서 201로 남긴 진행 기록 수(늘어난 행동 수와 맞춘다)
if ((MODE === 'write-notify' || MODE === 'race') && seed.pairs.length === 0) throw new Error('짝 호실이 없어요(PAIRS)');
// money: 돈 시드가 있는 짝 호실만(제안 0개 대조군 포함). TIER로 한 제안 수만 고를 수 있다(예: TIER=20)
const moneyPairs = seed.pairs.filter(p => p.money && (__ENV.TIER === undefined || p.money.proposals === Number(__ENV.TIER)));
if (MODE === 'money' && moneyPairs.length === 0) throw new Error('돈 시드가 있는 짝 호실이 없어요(aws_seed.py MONEY, TIER)');

export const options = {
  scenarios: Object.assign({ [MODE]: { executor: 'constant-arrival-rate', rate: RATE, timeUnit: '1s', duration: DUR, preAllocatedVUs: Math.min(20, Number(__ENV.VUS || 50)), maxVUs: Number(__ENV.VUS || 50), exec: 'run' } },
    READ_RATE > 0 ? { 'read-bg': { executor: 'constant-arrival-rate', rate: READ_RATE, timeUnit: '1s', duration: DUR, preAllocatedVUs: Math.min(20, Number(__ENV.VUS || 50)), maxVUs: Number(__ENV.VUS || 50), exec: 'bg' } } : {}),
  thresholds: {
    'http_req_duration{kind:read}': ['p(95)<300'],
    'http_req_duration{kind:write}': ['p(95)<1000'],
    'http_req_failed{kind:read}': ['rate<0.01'],
    'http_req_failed{kind:write}': ['rate<0.01'],
    auth_expired: ['count==0'],
    // money: 제안 수 단계마다 따로 요약에 나오게(name 태그 하위 지표는 기준이 있어야 요약에 남는다)
    // write-notify: 등록 API만 따로(NFR-PERF-2가 보는 값)
    ...(MODE === 'write-notify' ? { 'http_req_duration{name:register-notify}': ['p(95)<1000'], 'http_req_duration{name:ticket}': ['p(95)<1000'] } : {}),
    ...(MODE === 'money' ? Object.fromEntries([...new Set(moneyPairs.map(p => p.money.proposals))].map(n => [`http_req_duration{name:money-p${n}}`, ['p(95)<300']])) : {}),
  },
  setupTimeout: '180s', // 로그인 8번이 IP 한도로 나뉘어도 끝나게
  summaryTrendStats: ['avg', 'p(50)', 'p(95)', 'p(99)', 'max'],
};

const uuid = () => 'xxxxxxxx-xxxx-4xxx-yxxx-xxxxxxxxxxxx'.replace(/[xy]/g, c => { const r = Math.random() * 16 | 0; return (c === 'x' ? r : (r & 3 | 8)).toString(16); });
const pick = a => a[Math.floor(Math.random() * a.length)];
// photo5-files.mjs와 같은 위치 정보 없는 48×24 JPEG. 사진마다 지문이 다르게 뒤에 임의 바이트를 붙인다(서버 검사는 SOS에서 멈춤)
const JPEG = new Uint8Array(b64decode('/9j/4AAQSkZJRgABAQAASABIAAD/wAARCAAYADADASIAAhEBAxEB/8QAHwAAAQUBAQEBAQEAAAAAAAAAAAECAwQFBgcICQoL/8QAtRAAAgEDAwIEAwUFBAQAAAF9AQIDAAQRBRIhMUEGE1FhByJxFDKBkaEII0KxwRVS0fAkM2JyggkKFhcYGRolJicoKSo0NTY3ODk6Q0RFRkdISUpTVFVWV1hZWmNkZWZnaGlqc3R1dnd4eXqDhIWGh4iJipKTlJWWl5iZmqKjpKWmp6ipqrKztLW2t7i5usLDxMXGx8jJytLT1NXW19jZ2uHi4+Tl5ufo6erx8vP09fb3+Pn6/8QAHwEAAwEBAQEBAQEBAQAAAAAAAAECAwQFBgcICQoL/8QAtREAAgECBAQDBAcFBAQAAQJ3AAECAxEEBSExBhJBUQdhcRMiMoEIFEKRobHBCSMzUvAVYnLRChYkNOEl8RcYGRomJygpKjU2Nzg5OkNERUZHSElKU1RVVldYWVpjZGVmZ2hpanN0dXZ3eHl6goOEhYaHiImKkpOUlZaXmJmaoqOkpaanqKmqsrO0tba3uLm6wsPExcbHyMnK0tPU1dbX2Nna4uPk5ebn6Onq8vP09fb3+Pn6/9sAQwAEBAQEBAQGBAQGCQYGBgkMCQkJCQwPDAwMDAwPEg8PDw8PDxISEhISEhISFRUVFRUVGRkZGRkcHBwcHBwcHBwc/9sAQwEEBQUHBwcMBwcMHRQQFB0dHR0dHR0dHR0dHR0dHR0dHR0dHR0dHR0dHR0dHR0dHR0dHR0dHR0dHR0dHR0dHR0d/90ABAAD/9oADAMBAAIRAxEAPwD5HkmkAO2Q5XnG0YxnHXr+lUd7/wB4/nVl+ZSPVD3z0yf6VUrVbkC73/vH86Xe/wDeP502imIdvf8AvH86cjOXUbj1Heo6cn31+ooA/9D5FZCJFlGCB1GP8PX2qBo1bbsXZzg/eP49Ku0Vqu5Bn+UcH64+6fz6UpiPzY5x0+U8/pV+imFigYjzz0H908/pTkiw68+h6H8ulXaKAsf/2Q=='));
const UPLOAD_OK = /^https:\/\/homestamp-photos\.s3[.-]([a-z0-9-]+\.)?amazonaws\.com\/?$/;
const FAKE_UPLOAD = /\.invalid\/?$/;
function photo(extra) {
  const b = new Uint8Array(JPEG.length + extra);
  b.set(JPEG);
  for (let i = JPEG.length; i < b.length; i++) b[i] = Math.floor(Math.random() * 256);
  return b.buffer;
}
function multipart(fields, body) {
  const boundary = '----k6' + uuid().replace(/-/g, '');
  let head = '';
  for (const [k, v] of Object.entries(fields)) head += `--${boundary}\r\nContent-Disposition: form-data; name="${k}"\r\n\r\n${v}\r\n`;
  head += `--${boundary}\r\nContent-Disposition: form-data; name="file"; filename="p.jpg"\r\nContent-Type: image/jpeg\r\n\r\n`;
  const tail = `\r\n--${boundary}--\r\n`;
  const enc = str => { const a = new Uint8Array(str.length); for (let i = 0; i < str.length; i++) a[i] = str.charCodeAt(i); return a; };
  const h = enc(head), t = enc(tail), m = new Uint8Array(body);
  const out = new Uint8Array(h.length + m.length + t.length);
  out.set(h); out.set(m, h.length); out.set(t, h.length + m.length);
  return { body: out.buffer, contentType: 'multipart/form-data; boundary=' + boundary };
}

export function setup() {
  if (PASSWORD) {
    const sessions = seed.accounts.map(a => {
      // 로그인은 nginx IP별 limit_req(분당 10, burst 5)를 지난다. 429면 Retry-After만큼 기다렸다 다시 한다(한도를 넘기지 않음, 최대 8번)
      let res;
      for (let i = 0; i < 8; i++) {
        res = http.post(`${B}/api/auth/login`, JSON.stringify({ email: a.email, password: PASSWORD }), { headers: { 'Content-Type': 'application/json', Origin: seed.origin }, tags: { kind: 'auth', name: 'login' }, jar: new http.CookieJar() });
        if (res.status !== 429) break;
        sleep(Number(res.headers['Retry-After']) || 7);
      }
      if (res.status !== 200) throw new Error(`로그인 ${res.status}(${a.email}): PASSWORD가 시드 때 값과 같은지 보세요`);
      return { email: a.email, access: res.json('accessToken') };
    });
    return { sessions, login: true };
  }
  const sessions = seed.accounts.map(a => {
    const res = http.post(`${B}/api/auth/refresh`, null, { headers: { Origin: seed.origin, Cookie: 'refresh_token=' + a.refresh }, tags: { kind: 'auth', name: 'refresh' }, jar: new http.CookieJar() });
    if (res.status !== 200) throw new Error(`재발급 ${res.status}(${a.email}): aws_seed.py를 다시 돌리거나 이전 회차의 /w/aws-seed.json을 쓰세요`);
    const c = res.cookies.refresh_token;
    return { email: a.email, access: res.json('accessToken'), refresh: c && c.length ? c[0].value : a.refresh };
  });
  return { sessions };
}

const opts = (t, name, idem, extra) => Object.assign({ headers: Object.assign({ 'Content-Type': 'application/json', Authorization: 'Bearer ' + t }, idem ? { 'Idempotency-Key': uuid() } : {}), tags: { kind: KIND, name } }, extra || {});
const seen = res => { if (res.status === 401) expired.add(1); return res; };

function read(s) {
  const r = pick(seed.solo);
  const t = s[r.owner].access;
  const which = Math.floor(Math.random() * 6);
  const [name, url] = [['home', '/api/me/home'], ['rooms', '/api/rooms'], ['room', `/api/rooms/${r.room}`], ['timeline', `/api/rooms/${r.room}/timeline`],
    ['repairs', `/api/rooms/${r.room}/repair-cases`], ['repair', `/api/repair-cases/${r.repair}`]][which];
  // read-bg로 돌 때도 kind:read로 센다(쓰기 MODE의 KIND와 섞이지 않게)
  check(seen(http.get(B + url, Object.assign(opts(t, name), { tags: { kind: 'read', name } }))), { 'read 200': x => x.status === 200 });
}

export function bg(data) { return read(data.sessions); }

function note(t, repair, asksCheck, name) {
  return seen(http.post(`${B}/api/repair-cases/${repair}/progress-notes`, JSON.stringify({ text: 'aws ' + Date.now(), uploadTickets: [], asksCheck }), opts(t, name, true)));
}

function money(s) {
  const p = pick(moneyPairs);
  const res = seen(http.get(`${B}/api/repair-cases/${p.repair}`, opts(s[p.landlord].access, 'money-p' + p.money.proposals)));
  check(res, { 'money 200': x => x.status === 200 && (x.json('money.payments') || []).length >= p.money.payments });
}

export function run(data) {
  const s = data.sessions;
  if (MODE === 'read') return read(s);
  if (MODE === 'money') return money(s);
  if (MODE === 'write-quiet') {
    const r = pick(seed.solo);
    return check(note(s[r.owner].access, r.repair, false, 'note-quiet'), { 'note 2xx': x => x.status >= 200 && x.status < 300 });
  }
  const p = pick(seed.pairs);
  if (MODE === 'write-notify') {
    const who = WHO === 'both' && Math.random() < 0.5 ? p.tenant : p.landlord;
    const t = s[who].access;
    const t0 = Date.now();
    const sha = b => crypto.sha256(b, 'base64');
    const files = Array.from({ length: PHOTOS }, () => { const o = photo(Math.max(256, ORIG_KB * 1024 - JPEG.length)); return { o, th: photo(Math.max(64, (ORIG_KB * 1024) / 8 - JPEG.length)) }; });
    const tRes = seen(http.post(`${B}/api/rooms/${p.room}/upload-tickets`, JSON.stringify({ files: files.map(f => ({ originalBytes: f.o.byteLength, thumbBytes: f.th.byteLength, originalSha256: sha(f.o), thumbSha256: sha(f.th) })) }), opts(t, 'ticket')));
    if (!check(tRes, { 'ticket 200': x => x.status === 200 })) return;
    const slots = tRes.json('slots');
    const ups = [];
    slots.forEach((slot, i) => {
      for (const [form, body] of [[slot.original, files[i].o], [slot.thumb, files[i].th]]) {
        if (FAKE_UPLOAD.test(form.url)) continue;
        if (!UPLOAD_OK.test(form.url)) throw new Error('배포 사진 버킷이 아닌 업로드 주소라 멈춰요');
        const m = multipart(form.fields, body);
        ups.push(['POST', form.url, m.body, { headers: { 'Content-Type': m.contentType }, tags: { kind: 'upload', name: 's3-upload' } }]);
      }
    });
    // 앱처럼 원본·썸네일을 동시에 올린다(photo5.js ②와 같음)
    if (ups.length && !check(http.batch(ups), { 's3 2xx': rs => rs.every(x => x.status >= 200 && x.status < 300) })) return;
    const r = seen(http.post(`${B}/api/rooms/${p.room}/repair-cases`, JSON.stringify({ roomPartId: p.part, title: '부하 ' + Date.now(), uploadTickets: slots.map(x => x.ticket) }), opts(t, 'register-notify', true)));
    const ok = check(r, { 'register 201': x => x.status === 201 });
    if (ok) flow.add(Date.now() - t0);
    return ok;
  }
  // race: 두 사람이 같은 수리 건에 동시에. 둘 다 201이어야 한다
  const res = http.batch([
    ['POST', `${B}/api/repair-cases/${p.repair}/progress-notes`, JSON.stringify({ text: 'L', uploadTickets: [], asksCheck: false }), opts(s[p.landlord].access, 'race-landlord', true)],
    ['POST', `${B}/api/repair-cases/${p.repair}/progress-notes`, JSON.stringify({ text: 'T', uploadTickets: [], asksCheck: false }), opts(s[p.tenant].access, 'race-tenant', true)],
  ]);
  res.forEach(x => { seen(x); if (x.status === 201) created.add(1); });
  check(res, { 'race 둘 다 201': rs => rs.every(y => y.status === 201) });
}

export function handleSummary(data) {
  const out = { 'stdout': JSON.stringify(data.metrics.http_req_duration ? { p95: data.metrics.http_req_duration.values['p(95)'] } : {}) + '\n' };
  // 요약 파일은 결과 근거로 옮길 수 있으니 setup_data(액세스·리프레시 토큰)를 빼고 쓴다. 토큰은 aws-seed.json에만 둔다
  out[`/w/aws-summary-${MODE}-${Date.now()}.json`] = JSON.stringify(Object.assign({}, data, { setup_data: undefined }));
  if (data.setup_data && data.setup_data.sessions && !data.setup_data.login) {
    const next = Object.assign({}, seed, { accounts: data.setup_data.sessions.map(x => ({ email: x.email, refresh: x.refresh })) });
    out['/w/aws-seed.json'] = JSON.stringify(next);
  }
  return out;
}
