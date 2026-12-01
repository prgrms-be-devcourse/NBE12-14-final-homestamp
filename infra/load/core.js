// 로컬 부하 시험(가짜 솔라피, local,monitoring 프로필). 운영 수치가 아니다. 실행법·결과는 같은 폴더 README.md
import http from 'k6/http';
import { check } from 'k6';
const seed = JSON.parse(open('/w/seed.json'));
const B = __ENV.BASE || 'http://host.docker.internal:18300';
// 운영·외부 주소로 잘못 돌리지 않게 로컬 주소만 받는다
if (!/^http:\/\/(127\.0\.0\.1|localhost|host\.docker\.internal):\d+$/.test(B)) {
  throw new Error('BASE는 로컬 주소(http://127.0.0.1·localhost·host.docker.internal:포트)만 받아요: ' + B);
}
const uuid = () => 'xxxxxxxx-xxxx-4xxx-yxxx-xxxxxxxxxxxx'.replace(/[xy]/g, c => { const r = Math.random() * 16 | 0; return (c === 'x' ? r : (r & 3 | 8)).toString(16); });
const h = (t, idem) => ({ headers: Object.assign({ 'Content-Type': 'application/json', Authorization: 'Bearer ' + t }, idem ? { 'Idempotency-Key': uuid() } : {}) });
export const options = {
  scenarios: {
    read: { executor: 'constant-arrival-rate', rate: Number(__ENV.READ_RPS || 50), timeUnit: '1s', duration: __ENV.DUR || '2m', preAllocatedVUs: 50, maxVUs: 200, exec: 'read' },
    write: { executor: 'constant-arrival-rate', rate: Number(__ENV.WRITE_RPS || 5), timeUnit: '1s', duration: __ENV.DUR || '2m', preAllocatedVUs: 20, maxVUs: 100, exec: 'write' },
  },
  thresholds: {
    'http_req_duration{kind:read}': ['p(95)<300'],
    'http_req_duration{kind:write}': ['p(95)<1000'],
    'http_req_failed': ['rate<0.01'],
  },
  summaryTrendStats: ['avg', 'p(50)', 'p(95)', 'p(99)', 'max'],
};
export function read() {
  const r = seed.rooms[Math.floor(Math.random() * seed.rooms.length)];
  const t = seed.tokens[r.tok];
  const which = Math.floor(Math.random() * 3);
  const res = which === 0 ? http.get(`${B}/api/me/home`, Object.assign(h(t), { tags: { kind: 'read', name: 'home' } }))
    : which === 1 ? http.get(`${B}/api/rooms`, Object.assign(h(t), { tags: { kind: 'read', name: 'rooms' } }))
    : http.get(`${B}/api/rooms/${r.room}`, Object.assign(h(t), { tags: { kind: 'read', name: 'room' } }));
  check(res, { 'read 200': x => x.status === 200 });
}
export function write() {
  const i = Math.floor(Math.random() * seed.tokens.length);
  const t = seed.tokens[i];
  const phone = '0103' + String(Math.floor(Math.random() * 1e7)).padStart(7, '0');
  const c = http.post(`${B}/api/rooms`, JSON.stringify({ side: 'LANDLORD', regionCode: '1111010100', alias: 'w' + Math.floor(Math.random() * 1e6), counterpartPhone: phone }), Object.assign(h(t, true), { tags: { kind: 'write', name: 'room-create' } }));
  if (!check(c, { 'create 201': x => x.status === 201 })) return;
  const inv = http.post(`${B}/api/rooms/${c.json('id')}/invite`, JSON.stringify({ phone: null, consentVersion: 'v1' }), Object.assign(h(t, true), { tags: { kind: 'write', name: 'invite' } }));
  check(inv, { 'invite 2xx': x => x.status >= 200 && x.status < 300 });
}
