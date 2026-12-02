// 로그인·재발급 부하(#833). 로컬 전용(가짜 솔라피·시험 DB). 준비는 auth-seed.mjs, 실행법·결과는 같은 폴더 README.md "로그인·재발급"
//   MODE=cost    가상 사용자 1명이 순서대로: 맞는 비밀번호·틀린 비밀번호·없는 이메일(한 번의 비용, 부하 아님)
//   MODE=ramp    동시 사용자 단계 증가(STAGES, 단계마다 STEP 유지). 닫힌 모델이라 처리량 = 앱이 낼 수 있는 만큼
//   MODE=rate    초당 요청 단계 증가(RATES). 열린 모델이라 한계를 넘으면 지연·시간 초과·오류로 드러난다
//   MODE=spike   평소 BASE_RATE → 10초 만에 SPIKE → HOLD 유지 → 평소로(회복 시간)
//   MODE=soak    RATE로 DUR 동안 지속
//   MODE=steady  RATE로 DUR 동안. ACCOUNT=many(계정 나눔)·hot(한 계정에 몰림)을 같은 RATE로 비교
//   MODE=mix     로그인 20%·재발급 60%·GET /api/me 20%(합계 RATE)
//   MODE=burst   같은 리프레시 쿠키로 BURST번 동시 재발급을 초당 RATE묶음. 모두 같은 새 토큰을 받아야 한다(유예, ACC-2b)
//
// 결과는 auth_outcome 카운터의 outcome 이름표로 나눈다
//   ok              기대한 성공
//   expected_reject 시나리오가 일부러 만든 거절(틀린 비밀번호의 401 LOGIN_FAILED, 만료된 액세스 토큰의 401 LOGIN_REQUIRED)
//   overload_reject 로그인 동시 처리 제한이 일부러 거절한 503 SERVER_BUSY(로그인만, #833 B). 실패가 아니라 설계한 거절이라 따로 센다
//   violation       규칙 위반(틀린 비밀번호가 200, 동시 재발급이 서로 다른 토큰). 0이어야 한다
//   unexpected      예상하지 못한 오류: 5xx·TRY_AGAIN·시간 초과(TIMEOUT)·연결 실패(NETWORK)·기대와 다른 4xx.
//                   로컬은 nginx가 없어 429도 여기 든다(로그인 제한은 nginx IP별 제한뿐, 04 3-2)
import http from 'k6/http';
import { check } from 'k6';
import { Counter } from 'k6/metrics';
import exec from 'k6/execution';

const seed = JSON.parse(open('/w/auth-seed.json'));
const B = __ENV.BASE || 'http://host.docker.internal:18300';
// 운영·외부 주소로 잘못 돌리지 않게 로컬 주소만 받는다
if (!/^http:\/\/(127\.0\.0\.1|localhost|host\.docker\.internal):\d+$/.test(B)) {
  throw new Error('BASE는 로컬 주소(http://127.0.0.1·localhost·host.docker.internal:포트)만 받아요: ' + B);
}
// 재발급은 Origin이 앱의 app.origin과 같아야 한다(local 기본 http://localhost:5173)
const ORIGIN = __ENV.ORIGIN || seed.origin;
const MODE = __ENV.MODE || 'ramp';
const MODES = ['cost', 'ramp', 'rate', 'spike', 'soak', 'steady', 'mix', 'burst'];
if (!MODES.includes(MODE)) throw new Error('MODE는 ' + MODES.join('·') + ': ' + MODE);
const ACCOUNT = __ENV.ACCOUNT || 'many';
if (!['many', 'hot'].includes(ACCOUNT)) throw new Error('ACCOUNT는 many·hot: ' + ACCOUNT);
// 틀린 비밀번호 비율(같은 BCrypt 비용, 401이 정상)
const WRONG = Number(__ENV.WRONG ?? (MODE === 'cost' ? 0 : 0.1));
// burst는 묶음 하나가 요청 BURST개라 기본을 낮춘다
const RATE = Number(__ENV.RATE || (MODE === 'burst' ? 10 : 50));
const DUR = __ENV.DUR || (MODE === 'soak' ? '15m' : '1m');
const STEP = __ENV.STEP || '1m';
const RAMP = '10s';
const STAGES = (__ENV.STAGES || '10,25,50,100,200,400').split(',').map(Number);
const RATES = (__ENV.RATES || '20,40,60,80,100,150,200').split(',').map(Number);
const SPIKE = Number(__ENV.SPIKE || 300);
const BASE_RATE = Number(__ENV.BASE_RATE || 5);
const HOLD = __ENV.HOLD || '30s';
const BURST = Number(__ENV.BURST || 5);
const MAX_VUS = Number(__ENV.MAX_VUS || 2000);
// 한계를 넘었을 때 무한정 기다리지 않고 시간 초과를 오류로 센다(k6 기본 60초)
const TIMEOUT = __ENV.TIMEOUT || '10s';
// Grafana·요약에서 같은 시험의 조건을 나눠 보려는 이름표(예: host·cpu2)
const LABEL = __ENV.LABEL || 'host';

const ms = d => {
  const m = /^(\d+)(ms|s|m)$/.exec(d);
  if (!m) throw new Error('시간은 숫자+ms·s·m: ' + d);
  return Number(m[1]) * { ms: 1, s: 1000, m: 60000 }[m[2]];
};

// 단계 구간: [시작 ms, 끝 ms, 이름]. 올리는 10초는 'ramp'로 따로 두고 유지 구간만 단계 이름으로 센다
function steps(values) {
  const out = [];
  let t = 0;
  for (const v of values) {
    out.push([t, t + ms(RAMP), 'ramp']);
    t += ms(RAMP);
    out.push([t, t + ms(STEP), String(v)]);
    t += ms(STEP);
  }
  return out;
}
const SPIKE_PHASES = (() => {
  const a = ms('30s'), b = a + ms('10s'), c = b + ms(HOLD), d = c + ms('10s'), e = d + ms('60s');
  return [[0, a, 'base'], [a, b, 'ramp'], [b, c, 'spike'], [c, d, 'ramp'], [d, e, 'recover']];
})();
const PHASES = MODE === 'ramp' ? steps(STAGES) : MODE === 'rate' ? steps(RATES) : MODE === 'spike' ? SPIKE_PHASES : [];
function step() {
  const t = exec.instance.currentTestRunDuration;
  const hit = PHASES.find(([s, e]) => t >= s && t < e);
  return hit ? hit[2] : 'all';
}

const arrival = (rate, fn, extra = {}) => ({ executor: 'constant-arrival-rate', rate, timeUnit: '1s', duration: DUR, preAllocatedVUs: Math.min(MAX_VUS, Math.max(10, rate * 2)), maxVUs: MAX_VUS, exec: fn, ...extra });
const scenarios = {
  cost: { cost: { executor: 'per-vu-iterations', vus: 1, iterations: Number(__ENV.ITER || 60), exec: 'cost', maxDuration: '10m' } },
  ramp: { ramp: { executor: 'ramping-vus', startVUs: 0, stages: STAGES.flatMap(v => [{ duration: RAMP, target: v }, { duration: STEP, target: v }]), gracefulRampDown: '10s', exec: 'login' } },
  rate: { rate: { executor: 'ramping-arrival-rate', startRate: 0, timeUnit: '1s', preAllocatedVUs: 100, maxVUs: MAX_VUS, stages: RATES.flatMap(r => [{ duration: RAMP, target: r }, { duration: STEP, target: r }]), exec: 'login' } },
  spike: { spike: { executor: 'ramping-arrival-rate', startRate: BASE_RATE, timeUnit: '1s', preAllocatedVUs: 100, maxVUs: MAX_VUS, stages: [{ duration: '30s', target: BASE_RATE }, { duration: '10s', target: SPIKE }, { duration: HOLD, target: SPIKE }, { duration: '10s', target: BASE_RATE }, { duration: '60s', target: BASE_RATE }], exec: 'login' } },
  soak: { soak: arrival(RATE, 'login') },
  steady: { steady: arrival(RATE, 'login') },
  // 셋을 따로 두어 비율을 지킨다. 재발급·읽기는 가상 사용자마다 처음 한 번 로그인한 묶음을 이어 쓴다
  mix: { 'mix-login': arrival(Math.max(1, Math.round(RATE * 0.2)), 'login'), 'mix-refresh': arrival(Math.max(1, Math.round(RATE * 0.6)), 'refresh'), 'mix-me': arrival(Math.max(1, Math.round(RATE * 0.2)), 'me') },
  burst: { burst: arrival(RATE, 'burst') },
}[MODE];

// 요약(--summary-export)에 단계·이름별 값이 나오게 하위 지표를 만든다. 한도는 판정용이 아니라 이름표 자리다(violation만 실제 판정)
const thresholds = { 'auth_outcome{outcome:violation}': ['count<1'] };
for (const o of ['ok', 'expected_reject', 'overload_reject', 'unexpected']) thresholds[`auth_outcome{outcome:${o}}`] = ['count>=0'];
const names = MODE === 'mix' ? ['login', 'refresh', 'me'] : MODE === 'burst' ? ['refresh'] : ['login'];
const stepNames = MODE === 'cost' ? ['cost-right', 'cost-wrong', 'cost-unknown'] : PHASES.length ? [...new Set(PHASES.map(p => p[2]).filter(s => s !== 'ramp'))] : ['all'];
for (const n of names) {
  thresholds[`http_req_duration{name:${n}}`] = ['p(95)>=0'];
  // 성공 응답(2xx)만의 시간. 빨리 끝나는 거절(503·401)이 섞여 p95가 좋아 보이지 않게 따로 본다
  thresholds[`http_req_duration{name:${n},expected_response:true}`] = ['p(95)>=0'];
  for (const s of stepNames) {
    thresholds[`http_req_duration{name:${n},step:${s}}`] = ['p(95)>=0'];
    thresholds[`http_req_duration{name:${n},step:${s},expected_response:true}`] = ['p(95)>=0'];
    thresholds[`http_reqs{name:${n},step:${s}}`] = ['count>=0'];
    thresholds[`auth_outcome{name:${n},step:${s},outcome:unexpected}`] = ['count>=0'];
    thresholds[`auth_outcome{name:${n},step:${s},outcome:overload_reject}`] = ['count>=0'];
  }
}

export const options = {
  scenarios,
  thresholds,
  // Grafana(#820 대시보드)는 mode·name으로 회차와 주소를 나눈다
  tags: { mode: MODE, account: ACCOUNT, label: LABEL },
  summaryTrendStats: ['avg', 'p(50)', 'p(95)', 'p(99)', 'max'],
  // 쿠키는 직접 다룬다: 리프레시 쿠키가 Secure라 k6 쿠키 저장소는 http로 보내지 않는다
  noCookiesReset: true,
};

const outcome = new Counter('auth_outcome');
const emptyJar = () => new http.CookieJar();

function codeOf(res) {
  if (res.status === 0) return res.error_code === 1050 ? 'TIMEOUT' : 'NETWORK';
  if (res.status < 400) return '';
  try {
    return res.json('code') || String(res.status);
  } catch (e) {
    return String(res.status);
  }
}

// expect: 기대한 결과. 'ok'면 2xx, 아니면 '401:LOGIN_FAILED'처럼 상태:코드
function record(res, name, expect, s) {
  const code = codeOf(res);
  let kind;
  if (name === 'login' && res.status === 503 && code === 'SERVER_BUSY') kind = 'overload_reject';
  else if (expect === 'ok') kind = res.status >= 200 && res.status < 300 ? 'ok' : 'unexpected';
  else if (`${res.status}:${code}` === expect) kind = 'expected_reject';
  else if (res.status >= 200 && res.status < 300) kind = 'violation';
  else kind = 'unexpected';
  outcome.add(1, { outcome: kind, code: code || String(res.status), name, step: s });
  return kind;
}

function email(i) {
  if (ACCOUNT === 'hot') return seed.hot;
  return seed.prefix + String((i % seed.accounts) + 1).padStart(5, '0') + '@example.test';
}

function postLogin(mail, password, name, s, expectOk) {
  return http.post(`${B}/api/auth/login`, JSON.stringify({ email: mail, password }), {
    headers: { 'Content-Type': 'application/json' },
    tags: { name, step: s },
    timeout: TIMEOUT,
    jar: emptyJar(),
    responseCallback: expectOk ? http.expectedStatuses(200) : http.expectedStatuses(401),
  });
}

function refreshCookie(res) {
  const c = res.cookies && res.cookies.refresh_token;
  return c && c.length ? c[0].value : null;
}

export function cost() {
  const variant = ['right', 'wrong', 'unknown'][exec.scenario.iterationInTest % 3];
  const s = 'cost-' + variant;
  const mail = variant === 'unknown' ? `nobody-${exec.scenario.iterationInTest}@example.test` : email(0);
  const res = postLogin(mail, variant === 'right' ? seed.password : seed.password + 'x', 'login', s, variant === 'right');
  record(res, 'login', variant === 'right' ? 'ok' : '401:LOGIN_FAILED', s);
}

export function login() {
  const s = step();
  const wrong = Math.random() < WRONG;
  const res = postLogin(email(exec.scenario.iterationInTest), wrong ? seed.password + 'x' : seed.password, 'login', s, !wrong);
  const kind = record(res, 'login', wrong ? '401:LOGIN_FAILED' : 'ok', s);
  if (!wrong) check(res, { 'login 200·쿠키': r => kind === 'ok' && refreshCookie(r) !== null });
}

// 가상 사용자마다 이어 쓰는 로그인 상태(재발급·읽기)
let session = null;

function ensureSession(s) {
  if (session) return true;
  const res = postLogin(email(exec.vu.idInTest), seed.password, 'login', s, true);
  if (record(res, 'login', 'ok', s) !== 'ok') return false;
  session = { access: res.json('accessToken'), cookie: refreshCookie(res) };
  return true;
}

function postRefresh(cookie, s) {
  return {
    method: 'POST',
    url: `${B}/api/auth/refresh`,
    body: null,
    params: { headers: { Origin: ORIGIN, Cookie: 'refresh_token=' + cookie }, tags: { name: 'refresh', step: s }, timeout: TIMEOUT, jar: emptyJar(), responseCallback: http.expectedStatuses(200) },
  };
}

export function refresh() {
  const s = step();
  if (!ensureSession(s)) return;
  const r = postRefresh(session.cookie, s);
  const res = http.request(r.method, r.url, r.body, r.params);
  if (record(res, 'refresh', 'ok', s) === 'ok') session = { access: res.json('accessToken'), cookie: refreshCookie(res) };
  else session = null;
}

export function me() {
  const s = step();
  if (!ensureSession(s)) return;
  const res = http.get(`${B}/api/me`, { headers: { Authorization: 'Bearer ' + session.access }, tags: { name: 'me', step: s }, timeout: TIMEOUT, jar: emptyJar(), responseCallback: http.expectedStatuses(200, 401) });
  // 액세스 토큰(15분)이 끝났으면 다시 로그인한다. 이 401은 시나리오가 만든 것이다
  if (res.status === 401 && codeOf(res) === 'LOGIN_REQUIRED') {
    record(res, 'me', '401:LOGIN_REQUIRED', s);
    session = null;
    return;
  }
  record(res, 'me', 'ok', s);
}

export function burst() {
  const s = step();
  if (!ensureSession(s)) return;
  const r = postRefresh(session.cookie, s);
  const responses = http.batch(Array.from({ length: BURST }, () => [r.method, r.url, r.body, r.params]));
  const kinds = responses.map(res => record(res, 'refresh', 'ok', s));
  const cookies = new Set(responses.filter((res, i) => kinds[i] === 'ok').map(refreshCookie));
  // 같은 쿠키로 동시에 온 재발급은 모두 같은 다음 토큰을 받아야 한다(유예 10초 안, ACC-2b)
  if (cookies.size > 1) outcome.add(1, { outcome: 'violation', code: 'GRACE_MISMATCH', name: 'refresh', step: s });
  const next = responses.find((res, i) => kinds[i] === 'ok');
  session = next ? { access: next.json('accessToken'), cookie: refreshCookie(next) } : null;
}
