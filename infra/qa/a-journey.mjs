// A 담당 통합 HTTP 여정(#834, 상위 #845). 로컬 전용: 127.0.0.1 앱·격리 DB 컨테이너·가짜 솔라피(infra/load/fake_solapi.py)
// 사용: node infra/qa/a-journey.mjs <앱 포트> <작업 폴더> <main|gate|after|photo>
//   main  가입·로그인·재발급·비밀번호 변경 / 호실·부위·혼자 기록·초대·가입 전 링크·가입·연결 / 거주 종료
//   gate  (앱을 --terms.version.terms=v2로 다시 띄운 뒤) 약관 게이트 + 탈퇴 미리보기·탈퇴(게이트 중 권리 행사)
//   after (--purge-withdrawals·--verify-chain-all 뒤) 파기 결과와 같은 번호 재가입
// 단계 사이 상태는 <작업 폴더>/journey-state.json, 결과 줄은 <작업 폴더>/journey-<단계>.json. 실행법·결과는 같은 폴더 README.md
// 기존 기능별 API 테스트와 겹치는 세부 규칙은 다시 보지 않고, 기능과 기능 사이(쿠키·Origin·약관 게이트·멱등 키·문자 링크·파기)만 본다
import { execFileSync } from 'node:child_process';
import { randomInt, randomUUID } from 'node:crypto';
import fs from 'node:fs';
import path from 'node:path';

const [port, workDir, phase] = process.argv.slice(2);
if (!/^\d+$/.test(port ?? '') || !workDir || !['main', 'gate', 'after', 'photo'].includes(phase)) {
  console.error('사용: node infra/qa/a-journey.mjs <앱 포트> <작업 폴더> <main|gate|after|photo>');
  process.exit(2);
}
const BASE = `http://127.0.0.1:${port}`;
const ORIGIN = process.env.APP_ORIGIN || 'http://localhost:5173';
const PG = process.env.PG_CONTAINER || 'hs-journey-pg';
const FAKE_LOG = process.env.FAKE_LOG || path.join(workDir, 'fake.jsonl');
const STATE = path.join(workDir, 'journey-state.json');
const REGION = '1111010100';
// 공유 동의 판(application.yml terms.version.share-consent, #881). 앱 설정을 바꿔 돌리면 SHARE_VERSION으로 맞춘다
const SHARE_VERSION = process.env.SHARE_VERSION || '2026-12-03';
const PW = 'Journey-Test-1234';
const PW2 = 'Journey-Test-5678';

// 시험 DB가 이 PC 안(127.0.0.1)에만 열린 컨테이너인지 먼저 본다(운영·공유 DB에 돌지 않게)
const published = execFileSync('docker', ['port', PG, '5432'], { encoding: 'utf8' });
if (!/^127\.0\.0\.1:/m.test(published)) {
  console.error(`시험 DB(${PG})가 127.0.0.1에만 열려 있지 않아요: ${published.trim()}`);
  process.exit(2);
}
const psql = sql => execFileSync('docker', ['exec', PG, 'psql', '-U', 'homestamp', '-d', 'homestamp', '-v', 'ON_ERROR_STOP=1', '-Atc', sql], { encoding: 'utf8' }).trim();
const one = sql => psql(sql).split('\n')[0];

// ---- 결과 기록
const rows = [];
let failed = 0;
function check(id, what, actual, expected) {
  const ok = JSON.stringify(actual) === JSON.stringify(expected);
  if (!ok) failed++;
  rows.push({ id, what, ok, actual, expected });
  console.log(`${ok ? 'ok  ' : 'FAIL'} ${id} ${what}${ok ? '' : ` (기대 ${JSON.stringify(expected)}, 실제 ${JSON.stringify(actual)})`}`);
}
const note = (id, what, value) => {
  rows.push({ id, what, ok: null, actual: value });
  console.log(`info ${id} ${what}: ${JSON.stringify(value)}`);
};

// ---- HTTP
async function call(method, url, { body, token, key, cookie, origin, headers = {} } = {}) {
  const h = { 'Content-Type': 'application/json', ...headers };
  if (token) h.Authorization = `Bearer ${token}`;
  if (key) h['Idempotency-Key'] = key;
  if (cookie) h.Cookie = `refresh_token=${cookie}`;
  if (origin) h.Origin = origin;
  const res = await fetch(BASE + url, { method, headers: h, body: body === undefined ? undefined : JSON.stringify(body) });
  const text = await res.text();
  let json = null;
  try {
    json = text ? JSON.parse(text) : null;
  } catch {
    json = text;
  }
  const setCookie = res.headers.getSetCookie?.() ?? [];
  const rc = setCookie.find(c => c.startsWith('refresh_token='));
  return {
    status: res.status,
    code: json?.code ?? null,
    body: json,
    replayed: res.headers.get('idempotent-replayed') === 'true',
    cookie: rc ? /^refresh_token=([^;]*)/.exec(rc)[1] : null,
    cookieAttrs: rc ?? null,
  };
}
const sc = r => `${r.status}${r.code ? ' ' + r.code : ''}`;
const sleep = ms => new Promise(ok => setTimeout(ok, ms));

// ---- 가짜 솔라피 기록
const fakeLines = () => (fs.existsSync(FAKE_LOG) ? fs.readFileSync(FAKE_LOG, 'utf8').split('\n').filter(Boolean).map(l => JSON.parse(l)) : []);
const sentTo = to => fakeLines().filter(r => r.kind === 'send' && r.to === to);
async function waitSent(to, count, ms = 20000) {
  for (let t = 0; t < ms; t += 500) {
    if (sentTo(to).length >= count) return sentTo(to);
    await sleep(500);
  }
  return sentTo(to);
}
async function codeFor(to) {
  const before = sentTo(to).length;
  const list = await waitSent(to, before === 0 ? 1 : before, 15000);
  for (const r of [...list].reverse()) {
    const m = /(?<!\d)(\d{6})(?!\d)/.exec(r.text ?? '');
    if (m) return m[1];
  }
  throw new Error(`가짜 솔라피에 ${to}로 간 인증 문자가 없어요`);
}
// 가짜 번호(infra/load README "지키는 것"의 01030000000~01039999999 범위). 회차마다 새 번호
const phone = () => '0103' + String(randomInt(0, 10_000_000)).padStart(7, '0');

async function sendCode(ph, purpose) {
  const before = sentTo(ph).length;
  let s = await call('POST', '/api/auth/phone-verifications', { body: { phone: ph, purpose } });
  // 같은 번호의 다시 보내기 간격(verify.resend.interval, 기본 60초) 안이면 한 번 기다린다(시험이 사람보다 빨라서 생김)
  if (s.status === 429 && s.code === 'RATE_LIMITED') {
    note('-', `${ph.slice(0, 5)}… 인증 문자 간격 대기`, sc(s));
    await sleep(61_000);
    s = await call('POST', '/api/auth/phone-verifications', { body: { phone: ph, purpose } });
  }
  if (s.status !== 201) throw new Error(`인증 문자 ${purpose} ${sc(s)}`);
  await waitSent(ph, before + 1);
  const v = await call('POST', `/api/auth/phone-verifications/${s.body.id}/verify`, { body: { code: await codeFor(ph) } });
  if (v.status !== 200) throw new Error(`인증 확인 ${sc(v)}`);
  return v.body.ticket;
}
async function signup(ph, email, name, termsVersion = 'v1') {
  const ticket = await sendCode(ph, 'SIGNUP');
  return call('POST', '/api/auth/signup', {
    body: {
      email, password: PW, displayName: name, verificationTicket: ticket,
      ageConfirmed: true, ageTextVersion: termsVersion === 'v1' ? 'v1' : process.env.AGE_VERSION || 'v1',
      termsAgreed: true, termsTextVersion: termsVersion,
      privacyNoticeAcknowledged: true, privacyNoticeTextVersion: process.env.PRIVACY_VERSION || 'v1',
    },
  });
}
const login = (email, password = PW) => call('POST', '/api/auth/login', { body: { email, password } });
const refresh = (cookie, origin = ORIGIN) => call('POST', '/api/auth/refresh', { cookie, origin });
const k = () => randomUUID();
// 사진: 업로드 표는 실제 API로 받고(서명·DB 한도 계산), 붙이기는 로컬 가짜 사진 창구(FakePhotoService, 메모리)가 받는다. S3·실제 파일은 #849
const SHA = '47DEQpj8HBSa+/TImW+5JCeuQeRkm5NMpJWZG3hSuFU=';
async function tickets(room, token, n = 1) {
  const r = await call('POST', `/api/rooms/${room}/upload-tickets`, { token, body: { files: Array.from({ length: n }, () => ({ originalBytes: 200_000, thumbBytes: 20_000, originalSha256: SHA, thumbSha256: SHA })) } });
  if (r.status !== 200 && r.status !== 201) throw new Error(`업로드 표 ${sc(r)}`);
  return r.body.slots.map(x => x.ticket);
}

const save = s => fs.writeFileSync(STATE, JSON.stringify(s, null, 2));
const load = () => JSON.parse(fs.readFileSync(STATE, 'utf8'));
const roomStatus = id => one(`SELECT status FROM state.room_record WHERE id = '${id}'`);
const requestsOf = id => psql(`SELECT kind || ':' || status FROM state.response_request WHERE room_record_id = '${id}' ORDER BY kind, created_at`).split('\n').filter(Boolean);

async function main() {
  const run = Date.now().toString(36);
  const L = { phone: phone(), email: `jl-${run}@example.test`, name: '정호' };
  const T = { phone: phone(), email: `jt-${run}@example.test`, name: '서윤' };

  // ---- J1 가입 (ROOM-1b: 쪽을 고르지 않음, 첫 화면은 호실 없음)
  const sL = await signup(L.phone, L.email, L.name);
  check('J1', '집주인 가입 201', sc(sL), '201');
  const lg = await login(L.email);
  check('J1', '로그인 200 + 액세스 토큰', [lg.status, typeof lg.body?.accessToken], [200, 'string']);
  let tok = lg.body.accessToken;
  const me = await call('GET', '/api/me', { token: tok });
  check('J1', 'ROOM-1b 회원 응답에 쪽(side) 칸 없음', Object.keys(me.body ?? {}).some(x => /side/i.test(x)), false);
  check('J1', 'ROOM-1b 회원 표에 쪽 칸 없음', one(`SELECT count(*) FROM information_schema.columns WHERE table_schema='state' AND table_name='member' AND column_name ILIKE '%side%'`), '0');
  const rooms0 = await call('GET', '/api/rooms', { token: tok });
  check('J1', 'ROOM-1b 가입 직후 내 호실 0개', [rooms0.status, (rooms0.body?.items ?? []).length], [200, 0]);

  // ---- J2 로그인·쿠키 (ACC-2d, 04 4-1 쿠키 속성)
  const attrs = (lg.cookieAttrs ?? '').toLowerCase();
  check('J2', '리프레시 쿠키 HttpOnly·Secure·SameSite=Strict·Path=/api/auth/refresh',
    ['httponly', 'secure', 'samesite=strict', 'path=/api/auth/refresh'].every(a => attrs.includes(a)), true);
  const wrongPw = await login(L.email, 'Wrong-Pass-1234');
  const noUser = await login(`none-${run}@example.test`, PW);
  check('J2', 'ACC-2d 틀린 비밀번호·없는 이메일이 같은 답', [sc(wrongPw), wrongPw.body?.detail] , [sc(noUser), noUser.body?.detail]);
  check('J2', 'ACC-2d 코드는 LOGIN_FAILED', sc(wrongPw), '401 LOGIN_FAILED');

  // ---- J3 재발급(Origin·쿠키 회전·재사용 탐지)
  const d2 = await login(L.email);
  check('J3', 'Origin 없이 재발급 → 401 LOGIN_REQUIRED', sc(await call('POST', '/api/auth/refresh', { cookie: d2.cookie })), '401 LOGIN_REQUIRED');
  check('J3', '다른 Origin → 401 LOGIN_REQUIRED', sc(await refresh(d2.cookie, 'https://evil.example')), '401 LOGIN_REQUIRED');
  check('J3', '쿠키 없이 → 401 LOGIN_REQUIRED', sc(await call('POST', '/api/auth/refresh', { origin: ORIGIN })), '401 LOGIN_REQUIRED');
  const r1 = await refresh(d2.cookie);
  check('J3', '같은 Origin + 쿠키 → 200, 새 쿠키', [r1.status, !!r1.cookie && r1.cookie !== d2.cookie], [200, true]);
  const okToken = await call('GET', '/api/me', { token: r1.body?.accessToken });
  check('J3', '재발급한 액세스 토큰으로 조회', okToken.status, 200);
  await sleep(11_000); // 재사용 유예(10초) 뒤
  const reuse = await refresh(d2.cookie);
  check('J3', '유예 뒤 옛 쿠키 재사용 → 401 REFRESH_REUSED', sc(reuse), '401 REFRESH_REUSED');
  check('J3', '재사용 뒤 같은 묶음의 새 쿠키도 폐기(401)', (await refresh(r1.cookie)).status, 401);

  // ---- J4 비밀번호 변경(다른 기기 폐기, 이 기기 유지)
  const d3 = await login(L.email);
  const pc = await call('POST', '/api/me/password', { token: tok, body: { currentPassword: PW, newPassword: PW2 } });
  check('J4', '비밀번호 변경 204', pc.status, 204);
  check('J4', '다른 기기의 재발급 → 401', (await refresh(d3.cookie)).status, 401);
  const keep = await refresh(lg.cookie);
  check('J4', '바꾼 기기의 재발급은 200', keep.status, 200);
  check('J4', '옛 비밀번호 로그인 → LOGIN_FAILED', sc(await login(L.email, PW)), '401 LOGIN_FAILED');
  const lg2 = await login(L.email, PW2);
  check('J4', '새 비밀번호 로그인 200', lg2.status, 200);
  tok = lg2.body.accessToken;

  // ---- J5 호실 만들기·멱등 키·부위 (ROOM-1a는 기존 테스트, 여기선 키 재실행·헤더만)
  const key1 = k();
  const cr = await call('POST', '/api/rooms', { token: tok, key: key1, body: { side: 'LANDLORD', regionCode: REGION, alias: '여정 101호' } });
  check('J5', '호실 만들기 201', sc(cr), '201');
  const room = cr.body.roomRecordId ?? cr.body.id;
  const cr2 = await call('POST', '/api/rooms', { token: tok, key: key1, body: { side: 'LANDLORD', regionCode: REGION, alias: '여정 101호' } });
  check('J5', '같은 키 다시 → 201 같은 ID + Idempotent-Replayed', [cr2.status, cr2.body.roomRecordId ?? cr2.body.id, cr2.replayed], [201, room, true]);
  check('J5', '키 없이 → 400', (await call('POST', '/api/rooms', { token: tok, body: { side: 'LANDLORD', regionCode: REGION, alias: 'x' } })).status, 400);
  check('J5', '내 호실 1개(재실행이 새로 만들지 않음)', one(`SELECT count(*) FROM state.party p JOIN state.member m ON m.id = p.member_id WHERE m.email = '${L.email}'`), '1');
  const parts = (await call('GET', `/api/rooms/${room}/parts`, { token: tok })).body.parts;
  check('J5', '부위 29개 복사', parts.length, 29);
  // ROOM-4b: [나만 보기](번호 없이 만듦)면 문자도 링크도 없다
  check('J5', 'ROOM-4b 번호 없이 만든 호실: 링크 0·통지 0·아웃박스 0',
    [one(`SELECT count(*) FROM state.link WHERE room_record_id = '${room}'`), one(`SELECT count(*) FROM state.notice WHERE room_record_id = '${room}'`),
      one(`SELECT count(*) FROM state.outbox WHERE payload::text LIKE '%${room}%'`)], ['0', '0', '0']);
  const detail0 = (await call('GET', `/api/rooms/${room}`, { token: tok })).body;
  note('J5', '혼자 쓰는 호실 상대 자리·할 수 있는 행동', { counterpartStatus: detail0.counterpartStatus, availableActions: detail0.availableActions });

  // ---- J6 혼자 기록: 수리 건 혼자 종료(ROOM-8a) + 입주 점검 혼자 잠금 (ROOM-7b 준비)
  const part = parts.find(p => !p.hidden && p.enabled);
  const rp = await call('POST', `/api/rooms/${room}/repair-cases`, { token: tok, key: k(), body: { roomPartId: part.id, title: '여정 누수', description: '천장 얼룩', uploadTickets: await tickets(room, tok) } });
  check('J6', '하자 등록 201', rp.status, 201);
  const repair = rp.body.id;
  check('J6', 'ROOM-7a 상대 없이 등록한 하자: 문자 0·요청 0',
    [fakeLines().filter(r => r.kind === 'send' && (r.text ?? '').includes('여정')).length, requestsOf(room).length], [0, 0]);
  check('J6', '수리 시작 200', (await call('POST', `/api/repair-cases/${repair}/start`, { token: tok, key: k() })).status, 200);
  check('J6', '혼자 종료 200', (await call('POST', `/api/repair-cases/${repair}/close-alone`, { token: tok, key: k() })).status, 200);
  const rd = (await call('GET', `/api/repair-cases/${repair}`, { token: tok })).body;
  check('J6', 'ROOM-8a 혼자 종료 = 처리 완료(집주인 확인)', [rd.status, rd.closedBy], ['DONE', 'LANDLORD']);
  check('J6', 'ROOM-8a 돈은 합의되지 않음(UNDECIDED, agreed 없음)', [rd.money?.status, rd.money?.agreed], ['UNDECIDED', null]);
  const ins = await call('POST', `/api/rooms/${room}/inspections`, { token: tok, key: k(), body: { kind: 'MOVE_IN', moveInDate: '2026-11-01' } });
  check('J6', '입주 점검 시작 201', ins.status, 201);
  const insp = ins.body.id;
  check('J6', '점검 항목(사진 없이) 201', (await call('POST', `/api/inspections/${insp}/items`, { token: tok, key: k(), body: { roomPartId: part.id, description: '벽지 들뜸' } })).status, 201);
  const rq = await call('POST', `/api/inspections/${insp}/request-confirm`, { token: tok, key: k() });
  note('J6', '상대 없이 확인 요청(점검)', { status: rq.status, body: rq.body });
  const la = await call('POST', `/api/inspections/${insp}/lock-alone`, { token: tok, key: k() });
  check('J6', '상대 없이 혼자 잠금 200', la.status, 200);
  note('J6', '혼자 잠근 점검 상태', la.body);
  check('J6', '초대 전 요청 0', requestsOf(room).length, 0);

  // ---- J7 초대 → 가입 전 링크 열람 (ROOM-7b: 혼자 끝낸 두 기록에 요청이 한 번에)
  const inv = await call('POST', `/api/rooms/${room}/invite`, { token: tok, key: k(), body: { phone: T.phone, consentVersion: SHARE_VERSION } });
  check('J7', '초대 200 INVITED', [inv.status, inv.body?.status], [200, 'INVITED']);
  const reqAfterInvite = requestsOf(room);
  note('J7', 'ROOM-7b 초대 직후 요청', reqAfterInvite);
  check('J7', 'ROOM-7b 수리 건·점검 두 기록에 요청이 열림',
    [one(`SELECT count(DISTINCT coalesce(repair_case_id, inspection_id)) FROM state.response_request WHERE room_record_id = '${room}' AND status IN ('PENDING','WAITING')`)], ['2']);
  // 가입 전 상대에게 링크를 담은 문자는 모으지 않는다(03 1-4, OutboxCollectTest): 초대 1 + 기록 링크 확인 요청 2
  await waitSent(T.phone, 3);
  await sleep(6000); // 더 나가지 않는지 작업자 한 주기 더 본다
  const sms = sentTo(T.phone);
  check('J7', 'ROOM-7b 상대 번호 문자: 초대 1 + 기록 링크 확인 요청 2', [sms.length, sms.filter(m => m.text.includes('초대')).length], [3, 1]);
  check('J7', '통지: INVITE 1 + REQUEST 2', psql(`SELECT kind || ':' || count(*) FROM state.notice WHERE room_record_id = '${room}' GROUP BY kind ORDER BY 1`).split('\n'), ['INVITE:1', 'REQUEST:2']);
  const tokenOf = m => (/(https?:\/\/\S+)/.exec(m?.text ?? '')?.[1] ?? '').split('#')[1] ?? '';
  const linkToken = tokenOf(sms.find(m => m.text.includes('초대')));
  const recordToken = tokenOf(sms.find(m => !m.text.includes('초대')));
  check('J7', '문자 본문에 링크(토큰은 # 뒤)', [linkToken.length > 10, recordToken.length > 10], [true, true]);
  const view = await call('POST', '/api/public/links/view', { body: { token: linkToken } });
  check('J7', '가입 전 초대 링크 열람(로그인 없이) 200 ROOM_INVITE·TENANT', [view.status, view.body?.kind, view.body?.yourSide], [200, 'ROOM_INVITE', 'TENANT']);
  const rview = await call('POST', '/api/public/links/view', { body: { token: recordToken } });
  check('J7', '가입 전 기록 링크 열람 200 RECORD', [rview.status, rview.body?.kind], [200, 'RECORD']);
  note('J7', '링크 연 뒤 통지 상태', psql(`SELECT kind || ':' || status FROM state.notice WHERE room_record_id = '${room}' ORDER BY 1`).split('\n'));
  check('J7', '틀린 토큰 → 200 아님', (await call('POST', '/api/public/links/view', { body: { token: linkToken.slice(0, -2) + 'xx' } })).status !== 200, true);

  // ---- J8 세입자 가입 → 초대 목록 → 연결 (동의 없이 거절, 같은 키 재실행)
  const sT = await signup(T.phone, T.email, T.name);
  check('J8', '세입자 가입 201', sc(sT), '201');
  const tl = await login(T.email);
  const ttok = tl.body.accessToken;
  const invs = (await call('GET', '/api/invitations', { token: ttok })).body;
  check('J8', '초대 목록 1건(초대 번호 = 인증 번호)', invs.length, 1);
  const { partyId, inviteId } = invs[0];
  check('J8', '동의 없이 연결 → 400 CONSENT_REQUIRED', sc(await call('POST', `/api/invitations/${partyId}/connect`, { token: ttok, key: k(), body: { inviteId } })), '400 CONSENT_REQUIRED');
  const ck = k();
  const con = await call('POST', `/api/invitations/${partyId}/connect`, { token: ttok, key: ck, body: { consentVersion: SHARE_VERSION, inviteId } });
  check('J8', '연결 200', con.status, 200);
  const con2 = await call('POST', `/api/invitations/${partyId}/connect`, { token: ttok, key: ck, body: { consentVersion: SHARE_VERSION, inviteId } });
  check('J8', '같은 키 다시 → 200 + Idempotent-Replayed', [con2.status, con2.replayed], [200, true]);
  const tview = (await call('GET', `/api/rooms/${room}`, { token: ttok })).body;
  check('J8', '세입자가 본 호실: TENANT·연결됨', [tview.mySide, tview.myStatus], ['TENANT', 'CONNECTED']);
  const dead = await call('POST', '/api/public/links/view', { body: { token: linkToken } });
  check('J8', '연결 뒤 초대 링크 무효', dead.status !== 200, true);
  note('J8', '무효 초대 링크 응답', sc(dead));
  const reqAfterConnect = requestsOf(room);
  note('J8', 'ROOM-7b 연결 뒤 요청', reqAfterConnect);
  check('J8', 'ROOM-7b 초대 때 연 요청이 연결 뒤에도 이어짐', reqAfterInvite.every(r => reqAfterConnect.includes(r)), true);

  // 세입자 혼자 쓰는 호실(탈퇴 때 통째 파기 대상)
  const tr = await call('POST', '/api/rooms', { token: ttok, key: k(), body: { side: 'TENANT', regionCode: REGION, alias: '여정 세입자 혼자' } });
  check('J8', '세입자 혼자 쓰는 호실 201', tr.status, 201);
  const tsolo = tr.body.roomRecordId ?? tr.body.id;
  const tparts = (await call('GET', `/api/rooms/${tsolo}/parts`, { token: ttok })).body.parts;
  check('J8', '혼자 쓰는 호실에 하자 1건', (await call('POST', `/api/rooms/${tsolo}/repair-cases`, { token: ttok, key: k(), body: { roomPartId: tparts[0].id, title: '여정 혼자 하자', uploadTickets: await tickets(tsolo, ttok) } })).status, 201);

  // ---- J9 거주 종료(세입자 [이사했어요]) — 세부 3길은 #846 N7·#847 S4
  const before = sentTo(T.phone).length + sentTo(L.phone).length;
  const mo = await call('POST', `/api/rooms/${room}/move-out`, { token: ttok, key: k() });
  check('J9', '세입자 이사했어요 → 200 ENDED', [mo.status, mo.body?.status], [200, 'ENDED']);
  check('J9', 'DB 호실 ENDED', roomStatus(room), 'ENDED');
  check('J9', '거주 종료 뒤 새 하자 → 409 ROOM_ENDED 계열', (await call('POST', `/api/rooms/${room}/repair-cases`, { token: tok, key: k(), body: { roomPartId: part.id, title: '늦은 하자', uploadTickets: await tickets(room, tok).catch(() => ['x']) } })).code, 'ROOM_ENDED');
  await sleep(6000);
  check('J9', '거주 종료 안내는 문자 없음', sentTo(T.phone).length + sentTo(L.phone).length, before);
  note('J9', '거주 종료 뒤 요청', requestsOf(room));

  save({ run, L: { ...L, password: PW2 }, T, room, tsolo, repair, insp, linkToken, tCookie: tl.cookie });
}

async function gate() {
  const s = load();
  const tv = process.env.TERMS_VERSION || 'v2';
  const lt = (await login(s.L.email, s.L.password)).body.accessToken;
  const tlg = await login(s.T.email);
  check('G1', '약관 판이 바뀌어도 로그인 200', tlg.status, 200);
  const tt = tlg.body.accessToken;
  check('G1', '조회는 막지 않음(GET /api/rooms 200)', (await call('GET', '/api/rooms', { token: lt })).status, 200);
  const blocked = await call('POST', '/api/rooms', { token: lt, key: k(), body: { side: 'LANDLORD', regionCode: REGION, alias: '게이트' } });
  check('G1', '상태 바꾸기 → 403 TERMS_UPDATE_REQUIRED', sc(blocked), '403 TERMS_UPDATE_REQUIRED');
  check('G1', '재발급은 막지 않음', (await refresh(tlg.cookie)).status, 200);
  const ag = await call('POST', '/api/me/agreements', { token: lt, body: { acknowledgements: [{ kind: 'TERMS_AGREED', textVersion: tv }] } });
  check('G1', '다시 확인 2xx', ag.status >= 200 && ag.status < 300, true);
  check('G1', '다시 확인 뒤 상태 바꾸기 201', (await call('POST', '/api/rooms', { token: lt, key: k(), body: { side: 'LANDLORD', regionCode: REGION, alias: '게이트 뒤' } })).status, 201);

  // ---- W 탈퇴(게이트 중에도 권리 행사는 받음): 미리보기 숫자와 실제 결과
  const pv = await call('GET', '/api/me/withdraw-preview', { token: tt });
  check('W1', '탈퇴 미리보기 200(게이트 중)', pv.status, 200);
  note('W1', '미리보기', pv.body);
  check('W1', '미리보기: 공유 호실 1·상대 1·혼자 호실 1', [pv.body.sharedRooms, pv.body.counterparts, pv.body.soloRooms], [1, 1, 1]);
  check('W1', '틀린 비밀번호로 탈퇴 → 거절', (await call('POST', '/api/me/withdraw', { token: tt, body: { password: PW + 'x' } })).status >= 400, true);
  const wd = await call('POST', '/api/me/withdraw', { token: tt, body: { password: PW } });
  check('W1', '탈퇴 204(게이트 중)', wd.status, 204);
  check('W1', '탈퇴 뒤 로그인 → LOGIN_FAILED', sc(await login(s.T.email)), '401 LOGIN_FAILED');
  check('W1', '탈퇴 뒤 재발급 → 401', (await refresh(tlg.cookie)).status, 401);
  check('W1', '탈퇴 회원 토큰 행 0', one(`SELECT count(*) FROM state.refresh_token t JOIN state.member m ON m.id = t.member_id WHERE m.status = 'WITHDRAWN'`), '0');
  const targets = psql(`SELECT t.target_kind || ':' || t.status FROM state.withdrawal_purge_target t JOIN state.member m ON m.id = t.member_id WHERE m.status = 'WITHDRAWN' ORDER BY 1`).split('\n').filter(Boolean);
  note('W1', '파기 목록', targets);
  check('W1', '미리보기 soloRooms = 통째 파기 목록 수', targets.filter(t => t.startsWith('ROOM_RECORD:PENDING')).length, pv.body.soloRooms);
  const lv = (await call('GET', `/api/rooms/${s.room}`, { token: lt })).body;
  note('W1', '집주인이 본 공유 호실(상대 상태)', { counterpartStatus: lv.counterpartStatus, status: lv.status });
  check('W1', '미리보기 sharedRooms: 공유 호실은 남음', roomStatus(s.room) !== '', true);
  save({ ...s, preview: pv.body, termsVersion: tv, purgeStart: new Date().toISOString() });
}

async function after() {
  const s = load();
  check('P1', '파기 목록 PENDING 0', one(`SELECT count(*) FROM state.withdrawal_purge_target WHERE status = 'PENDING'`), '0');
  note('P1', '목록 결과', psql(`SELECT target_kind || ':' || status || ':' || coalesce(outcome,'') FROM state.withdrawal_purge_target ORDER BY 1`).split('\n'));
  check('P1', '세입자 혼자 쓴 호실 행 없음', one(`SELECT count(*) FROM state.room_record WHERE id = '${s.tsolo}'`), '0');
  check('P1', '그 호실의 수리 건·행동 없음', [one(`SELECT count(*) FROM state.repair_case WHERE room_record_id = '${s.tsolo}'`), one(`SELECT count(*) FROM record.action WHERE room_record_id = '${s.tsolo}'`)], ['0', '0']);
  const dl = psql(`SELECT target_kind || ':' || count(*) FROM log.deletion_log WHERE reason = 'WITHDRAWAL' GROUP BY target_kind ORDER BY 1`).split('\n').filter(Boolean);
  note('P1', 'deletion_log(WITHDRAWAL)', dl);
  check('P1', 'deletion_log에 호실 통째 삭제 1줄', dl.some(x => x.startsWith('ROOM_RECORD:1')), true);
  check('P1', '공유 호실은 남음(정책: 비식별 회원 행·공동 기록 유지)', one(`SELECT count(*) FROM state.room_record WHERE id = '${s.room}'`), '1');

  // ---- KEEP-4d 같은 번호로 다시 가입
  const tv = s.termsVersion || 'v1';
  const email2 = `jt2-${s.run}@example.test`;
  const re = await signup(s.T.phone, email2, '서윤', tv);
  check('K1', 'KEEP-4d 같은 번호로 다시 가입 201', sc(re), '201');
  const nt = (await login(email2)).body.accessToken;
  const rooms = (await call('GET', '/api/rooms', { token: nt })).body;
  check('K1', 'KEEP-4d 새 계정 호실 0', (rooms?.items ?? []).length, 0);
  check('K1', 'KEEP-4d 새 계정 초대 0', (await call('GET', '/api/invitations', { token: nt })).body.length, 0);
  check('K1', 'KEEP-4d 옛 공유 호실 조회 → 404', sc(await call('GET', `/api/rooms/${s.room}`, { token: nt })).startsWith('404'), true);
  const lt = (await login(s.L.email, s.L.password)).body.accessToken;
  const lv = (await call('GET', `/api/rooms/${s.room}`, { token: lt })).body;
  check('K1', 'KEEP-4d 집주인 쪽 상대는 탈퇴로 남음', lv.counterpartStatus, 'WITHDRAWN');
  check('K1', '같은 번호 회원: 탈퇴 1 + 새 1', one(`SELECT count(*) FROM state.member WHERE email = '${email2}' OR (status = 'WITHDRAWN')`), '2');
}

// 점검 사진: 로컬 가짜 사진 창구(FakePhotoService, 메모리)와 업로드 표(실제 서명·DB 한도 계산)의 비용만 잰다. 실제 업로드·S3·파일 삭제는 #849
async function photo() {
  const s = load();
  const N = Number(process.env.PHOTO_N || 20);
  const lt = (await login(s.L.email, s.L.password)).body.accessToken;
  const made = (await call('POST', '/api/rooms', { token: lt, key: k(), body: { side: 'LANDLORD', regionCode: REGION, alias: '사진 비용' } })).body;
  const room = made.roomRecordId ?? made.id;
  const part = (await call('GET', `/api/rooms/${room}/parts`, { token: lt })).body.parts[0];
  const insp = (await call('POST', `/api/rooms/${room}/inspections`, { token: lt, key: k(), body: { kind: 'MOVE_IN', moveInDate: '2026-11-01' } })).body.id;
  const scans = () => Number(one('SELECT sum(seq_scan) + sum(coalesce(idx_scan, 0)) FROM pg_stat_user_tables'));
  const commits = () => Number(one("SELECT xact_commit FROM pg_stat_database WHERE datname = 'homestamp'"));
  async function measure(name, fn) {
    await fn(); // 데우기
    const ms = [];
    await sleep(11_000); // 쉬는 앱 연결의 통계는 최대 10초 뒤에 반영된다(PostgreSQL idle 통계 반영 간격)
    const s0 = scans(), c0 = commits();
    for (let i = 0; i < N; i++) {
      const t = performance.now();
      const r = await fn();
      ms.push(performance.now() - t);
      if (r.status >= 300) throw new Error(`${name} ${sc(r)}`);
    }
    await sleep(11_000);
    const s1 = scans(), c1 = commits();
    ms.sort((a, b) => a - b);
    const q = p => Math.round(ms[Math.min(ms.length - 1, Math.floor(p * ms.length))]);
    // 조회 수·커밋 수 차이에는 이 SELECT와 작업자 잡음이 섞인다(같은 조건 비교용)
    note('F1', name, { n: N, p50ms: q(0.5), p95ms: q(0.95), scansPerReq: +((s1 - s0) / N).toFixed(1), commitsPerReq: +((c1 - c0) / N).toFixed(1) });
  }
  const files = n => Array.from({ length: n }, () => ({ originalBytes: 200_000, thumbBytes: 20_000, originalSha256: SHA, thumbSha256: SHA }));
  await measure('업로드 표 1장', () => call('POST', `/api/rooms/${room}/upload-tickets`, { token: lt, body: { files: files(1) } }));
  await measure('업로드 표 10장', () => call('POST', `/api/rooms/${room}/upload-tickets`, { token: lt, body: { files: files(10) } }));
  await measure('점검 항목(사진 0장)', () => call('POST', `/api/inspections/${insp}/items`, { token: lt, key: k(), body: { roomPartId: part.id, description: '사진 없음' } }));
  await measure('점검 항목(사진 10장, 표 받기 포함)', async () =>
    call('POST', `/api/inspections/${insp}/items`, { token: lt, key: k(), body: { roomPartId: part.id, description: '사진 10장', uploadTickets: await tickets(room, lt, 10) } }));
  await measure('부위 사진(10장, 표 받기 포함)', async () =>
    call('POST', `/api/inspections/${insp}/part-photos`, { token: lt, key: k(), body: { roomPartId: part.id, uploadTickets: await tickets(room, lt, 10) } }));
  check('F1', '가짜 창구라 사진 행(record.photo)은 DB에 생기지 않음', one(`SELECT count(*) FROM record.photo WHERE room_record_id = '${room}'`), '0');
  const detail = await call('GET', `/api/inspections/${insp}`, { token: lt });
  note('F1', '점검 상세(항목·사진 카드 수, 메모리)', { status: detail.status, items: detail.body?.items?.length, partPhotos: detail.body?.partPhotos?.reduce((a, p) => a + p.photos.length, 0) });
}

try {
  await { main, gate, after, photo }[phase]();
} catch (e) {
  failed++;
  rows.push({ id: 'ERROR', what: String(e?.stack ?? e), ok: false });
  console.error('FAIL 중단:', e);
}
fs.writeFileSync(path.join(workDir, `journey-${phase}.json`), JSON.stringify({ phase, at: new Date().toISOString(), failed, rows }, null, 2));
console.log(`${phase}: 통과 ${rows.filter(r => r.ok).length}, 실패 ${failed}, 기록 ${rows.filter(r => r.ok === null).length}`);
process.exitCode = failed ? 1 : 0; // process.exit는 Windows에서 남은 fetch 핸들과 겹쳐 assert로 죽는다(127)
