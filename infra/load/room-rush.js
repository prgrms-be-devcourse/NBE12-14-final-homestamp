// 한 호실 몰림(#814). 로컬 전용(가짜 사진·혼자 쓰는 호실). 준비는 room-seed.mjs, 실행법·결과는 같은 폴더 README.md
//   MODE=hot     VUS개 가상 사용자가 모두 같은 호실에 쓴다(호실 잠금에서 한 줄로 섬)
//   MODE=spread  같은 부하를 호실 40개에 나눠 쓴다(비교 기준, 잠금 경쟁 없음)
//   MODE=samekey 같은 Idempotency-Key로 같은 요청을 동시에 두 번 보낸다(행동이 한 번만 남는지는 room-check.mjs)
// 쓰기는 하자 등록과 진행 기록을 번갈아 한다. 둘 다 pipeline이 호실 행을 FOR UPDATE로 잠근다
import http from 'k6/http';
import { check } from 'k6';
import { Counter } from 'k6/metrics';

const all = JSON.parse(open('/w/room-seed.json')).rush;
// 회차마다 다른 묶음(SET)을 써서 앞 회차가 쌓은 기록이 섞이지 않게 한다(room-seed.mjs RUSH_SETS)
const SET = Number(__ENV.SET || 0);
if (!all.sets[SET]) throw new Error('room-seed.json에 SET ' + SET + '이 없어요(묶음 ' + all.sets.length + '개)');
const seed = { token: all.token, ...all.sets[SET] };
const B = __ENV.BASE || 'http://host.docker.internal:18300';
// 운영·외부 주소로 잘못 돌리지 않게 로컬 주소만 받는다
if (!/^http:\/\/(127\.0\.0\.1|localhost|host\.docker\.internal):\d+$/.test(B)) {
  throw new Error('BASE는 로컬 주소(http://127.0.0.1·localhost·host.docker.internal:포트)만 받아요: ' + B);
}
const MODE = __ENV.MODE || 'hot';
if (!['hot', 'spread', 'samekey'].includes(MODE)) throw new Error('MODE는 hot·spread·samekey: ' + MODE);
const VUS = Number(__ENV.VUS || 10);

// 잠금 대기 상한(app.db.lock-timeout 3초)을 넘겨 503 TRY_AGAIN을 받은 수
const tryAgain = new Counter('try_again');
const replayed = new Counter('replayed');

export const options = {
  scenarios: {
    [MODE]: { executor: 'constant-vus', vus: VUS, duration: __ENV.DUR || '1m', exec: MODE === 'samekey' ? 'samekey' : 'write' },
  },
  // Grafana에서 회차를 나눠 보려고 모든 지표에 붙인다
  tags: { mode: MODE, vus: String(VUS), set: String(SET) },
  summaryTrendStats: ['avg', 'p(50)', 'p(95)', 'p(99)', 'max'],
};

const uuid = () => 'xxxxxxxx-xxxx-4xxx-yxxx-xxxxxxxxxxxx'.replace(/[xy]/g, c => { const r = Math.random() * 16 | 0; return (c === 'x' ? r : (r & 3 | 8)).toString(16); });
const params = (name, key) => ({
  headers: { 'Content-Type': 'application/json', Authorization: 'Bearer ' + seed.token, 'Idempotency-Key': key || uuid() },
  tags: { name },
  responseCallback: http.expectedStatuses(200, 201),
});

function register(r, key) {
  return http.post(`${B}/api/rooms/${r.room}/repair-cases`, JSON.stringify({ roomPartId: r.part, title: '누수', uploadTickets: ['fake-' + uuid()] }), params('register', key));
}

function note(r, key, text) {
  return http.post(`${B}/api/repair-cases/${r.repair}/progress-notes`, JSON.stringify({ text: text || '진행' }), params('note', key));
}

function count(res) {
  if (res.status === 503) tryAgain.add(1);
  if (res.headers['Idempotent-Replayed']) replayed.add(1);
}

export function write() {
  const r = MODE === 'hot' ? seed.hot : seed.spread[(__VU - 1) % seed.spread.length];
  const res = __ITER % 2 === 0 ? register(r) : note(r);
  count(res);
  check(res, { '200·201': x => x.status === 200 || x.status === 201 });
}

export function samekey() {
  const r = seed.hot;
  const key = uuid();
  const body = JSON.stringify({ text: 'same-' + key });
  const req = { method: 'POST', url: `${B}/api/repair-cases/${r.repair}/progress-notes`, body, params: params('note-samekey', key) };
  const [a, b] = http.batch([req, req]);
  [a, b].forEach(count);
  check([a, b], { '둘 다 200·201': xs => xs.every(x => x.status === 200 || x.status === 201) });
}
