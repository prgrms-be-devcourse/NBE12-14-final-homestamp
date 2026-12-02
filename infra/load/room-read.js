// 등록 뒤 읽기: 행동이 쌓인 호실의 타임라인·내려받기를 동시에 읽는다(#814). 로컬 전용. 준비는 room-seed.mjs, 실행법·결과는 README.md
//   SIZE  읽을 호실의 행동 수(room-seed.mjs의 READ_SIZES 가운데 하나, 기본 1000)
//   VUS   동시에 읽는 가상 사용자 수(기본 10). 타임라인과 내려받기를 번갈아 부른다
import http from 'k6/http';
import { check } from 'k6';

const seed = JSON.parse(open('/w/room-seed.json')).read;
const B = __ENV.BASE || 'http://host.docker.internal:18300';
// 운영·외부 주소로 잘못 돌리지 않게 로컬 주소만 받는다
if (!/^http:\/\/(127\.0\.0\.1|localhost|host\.docker\.internal):\d+$/.test(B)) {
  throw new Error('BASE는 로컬 주소(http://127.0.0.1·localhost·host.docker.internal:포트)만 받아요: ' + B);
}
const SIZE = Number(__ENV.SIZE || 1000);
const room = seed.rooms.find(r => r.size === SIZE);
if (!room) throw new Error('room-seed.json에 행동 ' + SIZE + '개 호실이 없어요: ' + seed.rooms.map(r => r.size).join(','));
const VUS = Number(__ENV.VUS || 10);

export const options = {
  scenarios: { read: { executor: 'constant-vus', vus: VUS, duration: __ENV.DUR || '1m' } },
  tags: { mode: 'read' + SIZE, vus: String(VUS) },
  summaryTrendStats: ['avg', 'p(50)', 'p(95)', 'p(99)', 'max'],
};

const params = name => ({ headers: { Authorization: 'Bearer ' + seed.token }, tags: { name } });

export default function () {
  const kind = __ITER % 2 === 0 ? 'timeline' : 'download';
  const res = http.get(`${B}/api/rooms/${room.room}/${kind}`, params(kind));
  check(res, { 200: r => r.status === 200 });
}
