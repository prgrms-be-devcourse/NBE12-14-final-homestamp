// 로그인·재발급 부하 시험 준비(#833). 로컬 전용. 실행법·결과는 같은 폴더 README.md "로그인·재발급"
// 사용: node infra/load/auth-seed.mjs <앱 포트> <작업 폴더>  → <작업 폴더>/auth-seed.json
//
// 비밀번호 해시(BCrypt)는 앱이 만든 것을 쓴다: 가짜 솔라피(fake_solapi.py)로 기준 회원 한 명만 가입하고, 그 해시를 시험 DB에서
// 회원 ACCOUNTS명에게 복사한다(가입 API를 N번 부르면 인증 문자 N통과 BCrypt N번이 든다). 복사한 회원은 휴대폰·확인 기록이 없지만
// 로그인·재발급·GET은 그것을 보지 않는다(약관 게이트는 GET이 아닌 요청만 본다).
import { execFileSync } from 'node:child_process';
import { randomUUID } from 'node:crypto';
import fs from 'node:fs';
import path from 'node:path';

const [port, workDir] = process.argv.slice(2);
if (!/^\d+$/.test(port ?? '') || !workDir) {
  console.error('사용: node infra/load/auth-seed.mjs <앱 포트> <작업 폴더>');
  process.exit(2);
}
// 로컬 앱에만 요청한다(운영·외부 주소 금지)
const BASE = `http://127.0.0.1:${port}`;
const PG = process.env.PG_CONTAINER || 'hs-load-pg';
const ACCOUNTS = Number(process.env.ACCOUNTS || 2000);
const FAKE_LOG = process.env.FAKE_LOG || path.join(workDir, 'fake.jsonl');
const PASSWORD = 'Load-Test-1234';
const BASE_EMAIL = 'auth-base@example.test';
const HOT_EMAIL = 'auth-hot@example.test';
// 가짜 번호 범위(README "지키는 것"의 010200…). 실제로 보내지지 않는다
const BASE_PHONE = '01020000000';

const psql = sql => execFileSync('docker', ['exec', PG, 'psql', '-U', 'homestamp', '-d', 'homestamp', '-v', 'ON_ERROR_STOP=1', '-Atc', sql], { encoding: 'utf8' }).trim();

// 시험 DB가 이 PC 안(127.0.0.1)에만 열린 컨테이너인지 먼저 본다
const published = execFileSync('docker', ['port', PG, '5432'], { encoding: 'utf8' });
if (!/^127\.0\.0\.1:/m.test(published)) {
  console.error(`시험 DB(${PG})가 127.0.0.1에만 열려 있지 않아요: ${published.trim()}`);
  process.exit(2);
}

async function call(method, url, body, headers = {}) {
  const res = await fetch(BASE + url, { method, headers: { 'Content-Type': 'application/json', ...headers }, body: body === undefined ? undefined : JSON.stringify(body) });
  const text = await res.text();
  return { status: res.status, body: text ? JSON.parse(text) : null };
}

// 가짜 솔라피가 받은 인증 문자에서 번호를 읽는다. 없으면 앱이 가짜 솔라피로 보내지 않는 것이라 멈춘다
async function codeFor(phone) {
  for (let i = 0; i < 20; i++) {
    const lines = fs.existsSync(FAKE_LOG) ? fs.readFileSync(FAKE_LOG, 'utf8').trim().split('\n').reverse() : [];
    for (const line of lines) {
      if (!line) continue;
      const r = JSON.parse(line);
      const m = r.kind === 'send' && r.to === phone && /(?<!\d)(\d{6})(?!\d)/.exec(r.text ?? '');
      if (m) return m[1];
    }
    await new Promise(ok => setTimeout(ok, 500));
  }
  console.error(`가짜 솔라피(${FAKE_LOG})에 ${phone}로 간 인증 문자가 없어요. 앱을 --app.sms.mode=solapi --app.sms.solapi.base-url=http://127.0.0.1:18998 로 띄웠는지 확인하세요`);
  process.exit(1);
}

const exists = email => psql(`SELECT count(*) FROM state.member WHERE lower(email) = '${email}'`) !== '0';

if (!exists(BASE_EMAIL)) {
  const sent = await call('POST', '/api/auth/phone-verifications', { phone: BASE_PHONE, purpose: 'SIGNUP' });
  if (sent.status !== 201) throw new Error(`인증 문자 보내기 ${sent.status} ${JSON.stringify(sent.body)}`);
  const verified = await call('POST', `/api/auth/phone-verifications/${sent.body.id}/verify`, { code: await codeFor(BASE_PHONE) });
  if (verified.status !== 200) throw new Error(`인증 ${verified.status} ${JSON.stringify(verified.body)}`);
  const signup = await call('POST', '/api/auth/signup', {
    email: BASE_EMAIL, password: PASSWORD, displayName: 'auth-base', verificationTicket: verified.body.ticket,
    ageConfirmed: true, ageTextVersion: 'v1', termsAgreed: true, termsTextVersion: 'v1', privacyNoticeAcknowledged: true, privacyNoticeTextVersion: 'v1',
  });
  if (signup.status !== 200 && signup.status !== 201) throw new Error(`가입 ${signup.status} ${JSON.stringify(signup.body)}`);
  console.log('기준 회원 가입(가짜 솔라피 인증 1통)');
}

// 기준 회원의 해시를 복사한다. 이미 있으면 건너뛴다(이메일 유일 키)
const copy = (emailSql, nameSql, from) => `
  INSERT INTO state.member (id, email, password_hash, display_name, status, created_at, version)
  SELECT gen_random_uuid(), ${emailSql}, b.password_hash, ${nameSql}, 'ACTIVE', now(), 0
  FROM ${from}, (SELECT password_hash FROM state.member WHERE lower(email) = '${BASE_EMAIL}') b
  ON CONFLICT DO NOTHING`;
psql(copy(`'auth' || lpad(g::text, 5, '0') || '@example.test'`, `'auth' || g`, `generate_series(1, ${ACCOUNTS}) g`));
psql(copy(`'${HOT_EMAIL}'`, `'auth-hot'`, '(SELECT 1) one'));
const count = Number(psql(`SELECT count(*) FROM state.member WHERE email LIKE 'auth%@example.test' AND email <> '${BASE_EMAIL}'`));

// 복사한 계정으로 실제 로그인이 되는지 한 번 본다
const probe = await call('POST', '/api/auth/login', { email: 'auth00001@example.test', password: PASSWORD });
if (probe.status !== 200) throw new Error(`복사한 계정 로그인 ${probe.status} ${JSON.stringify(probe.body)}`);

fs.mkdirSync(workDir, { recursive: true });
const out = path.join(workDir, 'auth-seed.json');
fs.writeFileSync(out, JSON.stringify({ password: PASSWORD, prefix: 'auth', accounts: ACCOUNTS, hot: HOT_EMAIL, origin: process.env.ORIGIN || 'http://localhost:5173', seededAt: new Date().toISOString(), run: randomUUID() }, null, 2));
console.log(`로그인 계정 ${count}명(같은 계정 몰림용 1명 포함) → ${out}`);
