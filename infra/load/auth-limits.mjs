// 인증 횟수 한도의 동시 요청 검증(#833). 로컬 전용(가짜 솔라피·시험 DB). 실행법·결과는 같은 폴더 README.md "로그인·재발급"
// 사용: node infra/load/auth-limits.mjs <앱 포트> <작업 폴더> <default|nointerval>
//
// 한 번에 N개(기본 30)를 동시에 보낸 뒤 응답을 셋으로 나누고, 끝난 뒤 DB·가짜 솔라피 기록과 맞춘다
//   expected   한도대로 받거나 거절함(예: 5번째까지 201, 그 뒤 429 DAILY_LIMIT)
//   violation  한도를 넘어 받아 줌(성공이 한도보다 많음, DB 횟수가 한도를 넘음, 문자가 한도보다 많이 나감)
//   unexpected 예상하지 못한 서버 오류·응답(5xx, 연결 실패, 다른 코드)
// 기존 Java 테스트(PhoneVerificationServiceTest·PasswordCheckLimitApiTest·AuthTokenServiceTest)가 같은 규칙을 2~3개 동시로 본다.
// 여기서는 실제 HTTP로 더 많이 몰았을 때 같은 결과인지 본다. 틀린 인증번호 동시 입력은 Java 테스트에 동시 요청이 없어 새로 본다.
//
// default    앱 기본 한도(verify.resend.interval 60s, verify.attempts.max 5, password.check.daily.member 10, sms.daily.total 40)
//            resend·attempts·pwcheck·refresh·total. total은 그날 전체 인증 문자 한도를 다 쓰므로 맨 끝에 둔다
// nointerval 앱을 --verify.resend.interval=0s --sms.daily.total=100000 으로 띄웠을 때: daily(한 번호 하루 5번)
import { execFileSync } from 'node:child_process';
import { randomInt, randomUUID } from 'node:crypto';
import fs from 'node:fs';
import path from 'node:path';

const [port, workDir, mode] = process.argv.slice(2);
if (!/^\d+$/.test(port ?? '') || !workDir || !['default', 'nointerval'].includes(mode)) {
  console.error('사용: node infra/load/auth-limits.mjs <앱 포트> <작업 폴더> <default|nointerval>');
  process.exit(2);
}
const BASE = `http://127.0.0.1:${port}`;
const PG = process.env.PG_CONTAINER || 'hs-load-pg';
const N = Number(process.env.N || 30);
const FAKE_LOG = process.env.FAKE_LOG || path.join(workDir, 'fake.jsonl');
const seed = JSON.parse(fs.readFileSync(path.join(workDir, 'auth-seed.json'), 'utf8'));
const ORIGIN = seed.origin;
// 앱 기본값(application.yml). 앱을 다른 값으로 띄웠으면 환경 변수로 맞춘다
const LIMIT = {
  attempts: Number(process.env.VERIFY_ATTEMPTS_MAX || 5),
  dailyPhone: Number(process.env.VERIFY_DAILY_PHONE || 5),
  pwCheck: Number(process.env.PASSWORD_CHECK_DAILY || 10),
  total: Number(process.env.SMS_DAILY_TOTAL || 40),
};

const psql = sql => execFileSync('docker', ['exec', PG, 'psql', '-U', 'homestamp', '-d', 'homestamp', '-v', 'ON_ERROR_STOP=1', '-Atc', sql], { encoding: 'utf8' }).trim();
const published = execFileSync('docker', ['port', PG, '5432'], { encoding: 'utf8' });
if (!/^127\.0\.0\.1:/m.test(published)) {
  console.error(`시험 DB(${PG})가 127.0.0.1에만 열려 있지 않아요: ${published.trim()}`);
  process.exit(2);
}
// 가짜 번호(README "지키는 것"의 010200… 범위). 회차마다 새 번호
const phone = () => '010200' + String(randomInt(0, 100000)).padStart(5, '0');
const today = "(now() AT TIME ZONE 'Asia/Seoul')::date";

async function call(method, url, body, headers = {}) {
  try {
    const res = await fetch(BASE + url, { method, headers: { 'Content-Type': 'application/json', ...headers }, body: body === undefined ? undefined : JSON.stringify(body) });
    const text = await res.text();
    let json = null;
    try {
      json = text ? JSON.parse(text) : null;
    } catch {
      json = null;
    }
    return { status: res.status, code: json?.code ?? '', body: json, setCookie: res.headers.getSetCookie?.() ?? [] };
  } catch (e) {
    return { status: 0, code: 'NETWORK', body: null, setCookie: [] };
  }
}
const all = (n, fn) => Promise.all(Array.from({ length: n }, (_, i) => fn(i)));
const tally = rs => rs.reduce((m, r) => ((m[`${r.status}${r.code ? ' ' + r.code : ''}`] = (m[`${r.status}${r.code ? ' ' + r.code : ''}`] ?? 0) + 1), m), {});
const sentTo = to => (fs.existsSync(FAKE_LOG) ? fs.readFileSync(FAKE_LOG, 'utf8').trim().split('\n').filter(Boolean).map(l => JSON.parse(l)).filter(r => r.kind === 'send' && r.to === to).length : 0);
const cookieOf = r => (r.setCookie.map(c => /^refresh_token=([^;]*)/.exec(c)).find(Boolean) ?? [])[1] ?? null;

async function codeFor(to) {
  for (let i = 0; i < 20; i++) {
    const lines = fs.existsSync(FAKE_LOG) ? fs.readFileSync(FAKE_LOG, 'utf8').trim().split('\n').reverse() : [];
    for (const line of lines) {
      if (!line) continue;
      const r = JSON.parse(line);
      const m = r.kind === 'send' && r.to === to && /(?<!\d)(\d{6})(?!\d)/.exec(r.text ?? '');
      if (m) return m[1];
    }
    await new Promise(ok => setTimeout(ok, 500));
  }
  throw new Error(`가짜 솔라피(${FAKE_LOG})에 ${to}로 간 인증 문자가 없어요. 앱이 가짜 솔라피로 보내는지 확인하세요`);
}

// 결과 한 줄: 이름, 기대, 받은 응답 분포, 위반·예상 밖 수
const results = [];
function report(name, rule, rs, { okCount, rejects, checks }) {
  let violation = 0;
  let unexpected = 0;
  const ok = rs.filter(r => r.status >= 200 && r.status < 300).length;
  // 기대한 거절이 아닌 오류(5xx·연결 실패·다른 코드)
  unexpected += rs.filter(r => (r.status < 200 || r.status >= 300) && !rejects.includes(`${r.status} ${r.code}`)).length;
  // 한도보다 많이 받으면 위반, 적게 받으면(한도 안인데 거절) 예상 밖
  if (ok > okCount) violation += ok - okCount;
  if (ok < okCount) unexpected += okCount - ok;
  const failedChecks = checks.filter(c => !c.pass);
  violation += failedChecks.filter(c => c.kind === 'violation').length;
  unexpected += failedChecks.filter(c => c.kind !== 'violation').length;
  results.push({ name, rule, sent: rs.length, responses: tally(rs), ok, okExpected: okCount, checks: checks.map(c => `${c.pass ? '맞음' : '틀림'} ${c.label}`), violation, unexpected });
  console.log(`\n[${name}] ${rule}\n  응답 ${JSON.stringify(tally(rs))}\n  성공 ${ok} (기대 ${okCount})`);
  for (const c of checks) console.log(`  ${c.pass ? '맞음' : '틀림'} ${c.label}`);
  console.log(`  → 한도 위반 ${violation} · 예상 밖 ${unexpected}`);
}

// 1. 같은 번호·목적으로 동시에 → 간격(60초) 때문에 하나만 보낸다
async function resend() {
  const to = phone();
  const rs = await all(N, () => call('POST', '/api/auth/phone-verifications', { phone: to, purpose: 'SIGNUP' }));
  await new Promise(ok => setTimeout(ok, 1000));
  const sent = sentTo(to);
  report('resend', `같은 번호·목적 ${N}개 동시, verify.resend.interval 60s`, rs, {
    okCount: 1,
    rejects: ['429 RATE_LIMITED'],
    checks: [{ label: `가짜 솔라피가 받은 문자 ${sent}통 = 1`, pass: sent === 1, kind: sent > 1 ? 'violation' : 'other' }],
  });
}

// 2. 한 인증번호에 틀린 번호를 동시에 → CODE_INVALID는 attempts.max번만, 그 뒤 맞는 번호도 거절
async function attempts() {
  const to = phone();
  const sent = await call('POST', '/api/auth/phone-verifications', { phone: to, purpose: 'SIGNUP' });
  if (sent.status !== 201) throw new Error(`attempts 준비: 인증 문자 ${sent.status} ${sent.code}`);
  const right = await codeFor(to);
  const wrong = right === '000000' ? '111111' : '000000';
  const rs = await all(N, () => call('POST', `/api/auth/phone-verifications/${sent.body.id}/verify`, { code: wrong }));
  const invalid = rs.filter(r => r.code === 'CODE_INVALID').length;
  const count = Number(psql(`SELECT attempt_count FROM state.phone_verification WHERE id = '${sent.body.id}'`) || -1);
  const after = await call('POST', `/api/auth/phone-verifications/${sent.body.id}/verify`, { code: right });
  report('attempts', `한 인증번호에 틀린 번호 ${N}개 동시, verify.attempts.max ${LIMIT.attempts}`, rs, {
    okCount: 0,
    rejects: ['400 CODE_INVALID', '400 CODE_EXPIRED'],
    checks: [
      { label: `CODE_INVALID ${invalid}번 = ${LIMIT.attempts}`, pass: invalid === LIMIT.attempts, kind: invalid > LIMIT.attempts ? 'violation' : 'other' },
      { label: `DB attempt_count ${count} = ${LIMIT.attempts}`, pass: count === LIMIT.attempts, kind: count > LIMIT.attempts ? 'violation' : 'other' },
      { label: `그 뒤 맞는 번호는 거절(${after.status} ${after.code})`, pass: after.status === 400 && after.code === 'CODE_EXPIRED', kind: after.status === 200 ? 'violation' : 'other' },
    ],
  });
}

// 시험 전용 새 회원(기준 회원 해시 복사). 오늘의 확인 횟수가 0인 사람으로 시작한다
function freshMember() {
  const mail = `auth-limit-${randomUUID().slice(0, 8)}@example.test`;
  psql(`INSERT INTO state.member (id, email, password_hash, display_name, status, created_at, version)
        SELECT gen_random_uuid(), '${mail}', password_hash, 'auth-limit', 'ACTIVE', now(), 0 FROM state.member WHERE lower(email) = 'auth-base@example.test'`);
  return mail;
}

// 3. 틀린 현재 비밀번호로 비밀번호 변경을 동시에 → PASSWORD_MISMATCH는 하루 한도까지, 넘으면 429. 비밀번호는 바뀌지 않는다
async function pwcheck() {
  const mail = freshMember();
  const login = await call('POST', '/api/auth/login', { email: mail, password: seed.password });
  if (login.status !== 200) throw new Error(`pwcheck 준비: 로그인 ${login.status} ${login.code}`);
  const auth = { Authorization: 'Bearer ' + login.body.accessToken };
  const rs = await all(N, () => call('POST', '/api/me/password', { currentPassword: seed.password + 'x', newPassword: 'Load-Test-5678' }, auth));
  const id = psql(`SELECT id FROM state.member WHERE email = '${mail}'`);
  const counted = Number(psql(`SELECT coalesce(max(count), 0) FROM state.rate_counter WHERE counter_key = 'pw-check:${id}' AND window_date = ${today}`));
  const mismatch = rs.filter(r => r.code === 'PASSWORD_MISMATCH').length;
  const still = await call('POST', '/api/auth/login', { email: mail, password: seed.password });
  report('pwcheck', `틀린 현재 비밀번호로 변경 ${N}개 동시, password.check.daily.member ${LIMIT.pwCheck}`, rs, {
    okCount: 0,
    rejects: ['400 PASSWORD_MISMATCH', '429 RATE_LIMITED'],
    checks: [
      { label: `PASSWORD_MISMATCH ${mismatch}번 = ${LIMIT.pwCheck}`, pass: mismatch === LIMIT.pwCheck, kind: mismatch > LIMIT.pwCheck ? 'violation' : 'other' },
      { label: `DB pw-check 횟수 ${counted} = ${LIMIT.pwCheck}`, pass: counted === LIMIT.pwCheck, kind: counted > LIMIT.pwCheck ? 'violation' : 'other' },
      { label: `옛 비밀번호로 여전히 로그인(${still.status})`, pass: still.status === 200, kind: 'violation' },
    ],
  });
}

// 4. 같은 리프레시 쿠키로 동시에 재발급 → 한 번만 바꾸고 모두 같은 다음 토큰. 유예(10초)가 지난 뒤 옛 쿠키는 재사용 감지
async function refresh() {
  const mail = freshMember();
  const login = await call('POST', '/api/auth/login', { email: mail, password: seed.password });
  const cookie = cookieOf(login);
  if (login.status !== 200 || !cookie) throw new Error(`refresh 준비: 로그인 ${login.status} ${login.code}`);
  const headers = { Origin: ORIGIN, Cookie: 'refresh_token=' + cookie };
  const rs = await all(N, () => call('POST', '/api/auth/refresh', undefined, headers));
  const next = new Set(rs.filter(r => r.status === 200).map(cookieOf));
  const id = psql(`SELECT id FROM state.member WHERE email = '${mail}'`);
  const rows = Number(psql(`SELECT count(*) FROM state.refresh_token WHERE member_id = '${id}'`));
  await new Promise(ok => setTimeout(ok, 11000));
  const reused = await call('POST', '/api/auth/refresh', undefined, headers);
  const live = Number(psql(`SELECT count(*) FROM state.refresh_token WHERE member_id = '${id}' AND revoked_at IS NULL`));
  report('refresh', `같은 리프레시 쿠키 ${N}개 동시, auth.refresh.grace 10s`, rs, {
    okCount: N,
    rejects: [],
    checks: [
      { label: `받은 다음 토큰 ${next.size}가지 = 1`, pass: next.size === 1, kind: next.size > 1 ? 'violation' : 'other' },
      { label: `DB 토큰 행 ${rows} = 2(처음 + 다음 하나)`, pass: rows === 2, kind: rows > 2 ? 'violation' : 'other' },
      { label: `11초 뒤 옛 쿠키는 401 REFRESH_REUSED(${reused.status} ${reused.code})`, pass: reused.status === 401 && reused.code === 'REFRESH_REUSED', kind: reused.status === 200 ? 'violation' : 'other' },
      { label: `그 뒤 묶음의 살아 있는 토큰 ${live} = 0`, pass: live === 0, kind: 'violation' },
    ],
  });
}

// 5. 서로 다른 번호로 동시에 → 그날 전체 문자 한도(sms.daily.total)까지만 보낸다
async function total() {
  const before = Number(psql(`SELECT coalesce(max(count), 0) FROM state.rate_counter WHERE counter_key = 'sms-total' AND window_date = ${today}`));
  const room = Math.max(0, LIMIT.total - before);
  const n = Math.max(N, room + 20);
  const phones = Array.from({ length: n }, phone);
  const rs = await all(n, i => call('POST', '/api/auth/phone-verifications', { phone: phones[i], purpose: 'SIGNUP' }));
  await new Promise(ok => setTimeout(ok, 1000));
  const after = Number(psql(`SELECT coalesce(max(count), 0) FROM state.rate_counter WHERE counter_key = 'sms-total' AND window_date = ${today}`));
  const sent = phones.reduce((s, p) => s + sentTo(p), 0);
  report('total', `서로 다른 번호 ${n}개 동시, sms.daily.total ${LIMIT.total}(시작 때 이미 ${before})`, rs, {
    okCount: room,
    rejects: ['429 DAILY_LIMIT'],
    checks: [
      { label: `DB sms-total ${after} ≤ ${LIMIT.total}`, pass: after <= LIMIT.total, kind: 'violation' },
      { label: `가짜 솔라피가 받은 문자 ${sent}통 = 성공 ${rs.filter(r => r.status === 201).length}`, pass: sent === rs.filter(r => r.status === 201).length, kind: sent > room ? 'violation' : 'other' },
    ],
  });
}

// 6. (간격 0) 같은 번호로 동시에 → 하루 verify.daily.phone번만 보낸다
async function daily() {
  const to = phone();
  const rs = await all(N, () => call('POST', '/api/auth/phone-verifications', { phone: to, purpose: 'SIGNUP' }));
  await new Promise(ok => setTimeout(ok, 1000));
  const sent = sentTo(to);
  if (rs.some(r => r.code === 'RATE_LIMITED')) console.log('  주의: RATE_LIMITED가 나왔어요. 앱을 --verify.resend.interval=0s로 띄웠는지 확인하세요');
  report('daily', `같은 번호 ${N}개 동시, verify.daily.phone ${LIMIT.dailyPhone}(간격 0)`, rs, {
    okCount: LIMIT.dailyPhone,
    rejects: ['429 DAILY_LIMIT'],
    checks: [{ label: `가짜 솔라피가 받은 문자 ${sent}통 = ${LIMIT.dailyPhone}`, pass: sent === LIMIT.dailyPhone, kind: sent > LIMIT.dailyPhone ? 'violation' : 'other' }],
  });
}

const cases = mode === 'default' ? [resend, attempts, pwcheck, refresh, total] : [daily];
for (const c of cases) await c();

const out = path.join(workDir, `auth-limits-${mode}.json`);
fs.writeFileSync(out, JSON.stringify({ at: new Date().toISOString(), n: N, results }, null, 2));
const v = results.reduce((s, r) => s + r.violation, 0);
const u = results.reduce((s, r) => s + r.unexpected, 0);
console.log(`\n합계: 한도 위반 ${v} · 예상 밖 ${u} → ${out}`);
process.exit(v || u ? 1 : 0);
