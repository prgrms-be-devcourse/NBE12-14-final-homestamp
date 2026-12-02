// 현실 검증(#814): 호실마다 임대인·세입자 둘이 화면을 쓰듯 읽고 쓴다. 로컬 전용. 준비는 room-seed.mjs(PAIRS), 실행법·결과는 README.md
//   ROOMS  동시에 쓰이는 호실 수(가상 사용자 = ROOMS × 2, 호실마다 동시 요청은 최대 2개). 기본 100
//   THINK  한 화면에서 다음 동작까지 쉬는 시간(초, "최소-최대"), 기본 1-5
//   OFFSET 쓸 짝 호실의 시작 번호(기본 0). 회차마다 겹치지 않게 준다: 같은 호실을 이어 쓰면 진행 기록·수리 건이 쌓여 상세·홈이 무거워져 부하 효과와 섞인다
// 기준(06 6장 NFR-PERF): 읽기 p95 ≤ 300ms(PERF-1), 쓰기 p95 ≤ 1s(PERF-2), 실패율 < 1%(PERF-3). 넘으면 k6가 0이 아닌 코드로 끝난다
import http from 'k6/http';
import { check, sleep } from 'k6';

const pairs = JSON.parse(open('/w/room-seed.json')).pairs;
const B = __ENV.BASE || 'http://host.docker.internal:18300';
// 운영·외부 주소로 잘못 돌리지 않게 로컬 주소만 받는다
if (!/^http:\/\/(127\.0\.0\.1|localhost|host\.docker\.internal):\d+$/.test(B)) {
  throw new Error('BASE는 로컬 주소(http://127.0.0.1·localhost·host.docker.internal:포트)만 받아요: ' + B);
}
const ROOMS = Number(__ENV.ROOMS || 100);
const OFFSET = Number(__ENV.OFFSET || 0);
if (OFFSET + ROOMS > pairs.length) throw new Error('짝 호실이 ' + pairs.length + '개뿐이에요(room-seed.mjs PAIRS를 늘리거나 OFFSET을 줄여요)');
const [THINK_MIN, THINK_MAX] = (__ENV.THINK || '1-5').split('-').map(Number);

export const options = {
  scenarios: { real: { executor: 'constant-vus', vus: ROOMS * 2, duration: __ENV.DUR || '2m' } },
  tags: { mode: 'real', rooms: String(ROOMS) },
  summaryTrendStats: ['avg', 'p(50)', 'p(95)', 'p(99)', 'max'],
  thresholds: {
    'http_req_duration{kind:read}': ['p(95)<300'],
    'http_req_duration{kind:write}': ['p(95)<1000'],
    http_req_failed: ['rate<0.01'],
  },
};

const uuid = () => 'xxxxxxxx-xxxx-4xxx-yxxx-xxxxxxxxxxxx'.replace(/[xy]/g, c => { const r = Math.random() * 16 | 0; return (c === 'x' ? r : (r & 3 | 8)).toString(16); });
const think = () => sleep(THINK_MIN + Math.random() * (THINK_MAX - THINK_MIN));

// 가상 사용자 하나 = 한 사람. 2명씩 같은 호실(앞은 임대인, 뒤는 세입자)
const pair = () => pairs[OFFSET + (Math.floor((__VU - 1) / 2) % ROOMS)];
const isTenant = () => (__VU - 1) % 2 === 1;

function get(name, url, tok) {
  return http.get(B + url, { headers: { Authorization: 'Bearer ' + tok }, tags: { name, kind: 'read' } });
}

function post(name, url, tok, body) {
  return http.post(B + url, JSON.stringify(body), {
    headers: { Authorization: 'Bearer ' + tok, 'Content-Type': 'application/json', 'Idempotency-Key': uuid() },
    tags: { name, kind: 'write' },
  });
}

// 화면 하나에 해당하는 동작의 비율(읽기 65%, 쓰기 35%. 실제보다 쓰기를 많게 잡아 보수적으로 본다)
const ACTIONS = [
  [25, 'home'],
  [25, 'detail'],
  [15, 'timeline'],
  [25, 'note'],
  [10, 'register'],
];

function pick() {
  let r = Math.random() * 100;
  for (const [w, name] of ACTIONS) if ((r -= w) < 0) return name;
  return ACTIONS[0][1];
}

export default function () {
  if (__ITER === 0) sleep(Math.random() * THINK_MAX); // 처음에 한꺼번에 몰리지 않게
  const p = pair();
  const tok = isTenant() ? p.tenant : p.landlord;
  let res;
  switch (pick()) {
    case 'home':
      res = get('home', '/api/me/home', tok);
      break;
    case 'detail':
      res = get('detail', `/api/repair-cases/${p.repair}`, tok);
      break;
    case 'timeline':
      res = get('timeline', `/api/rooms/${p.room}/timeline`, tok);
      break;
    case 'note':
      res = post('note', `/api/repair-cases/${p.repair}/progress-notes`, tok, { text: '진행 상황' });
      break;
    default:
      res = post('register', `/api/rooms/${p.room}/repair-cases`, tok, { roomPartId: p.part, title: '누수', uploadTickets: ['fake-' + uuid()] });
  }
  check(res, { '2xx': r => r.status >= 200 && r.status < 300 });
  think();
}
