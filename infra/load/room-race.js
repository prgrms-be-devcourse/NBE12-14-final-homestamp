// 동시성 검증(#814): 한 호실의 두 사람(또는 한 사람의 두 기기)이 같은 순간에 누를 때 결과가 규칙대로인지 본다. 로컬 전용
// 준비는 room-seed.mjs(PAIRS), 끝난 뒤 기록 검사는 room-check.mjs. 실행법·결과는 README.md
//   VUS  동시에 겨루는 호실 수(가상 사용자마다 자기 호실 하나, 기본 20). 반복마다 새 수리 건을 만들고 아래 경우를 돌아가며 겨룬다
//
//   경우           동시에 보내는 것                              기대
//   start          임대인 시작 + 세입자 시작                      하나만 200, 다른 하나 409(행동 1개)
//   request-close  임대인 종료 요청 + 세입자 종료 요청            하나만 200, 다른 하나 409
//   answer-close   (임대인이 종료 요청한 뒤) 세입자 종료 확인 + 세입자 아직 안 됐어요(두 기기)  하나만 200, 다른 하나 409
//   notes          임대인 진행 기록 + 세입자 진행 기록            둘 다 201(행동 2개, room_seq 이어짐)
//   note-close     세입자 진행 기록 + 임대인 종료 요청            둘 다 성공(진행 기록은 상태와 상관없이 된다, 06 4장)
//   samekey        세입자 진행 기록 두 번(같은 Idempotency-Key)   둘 다 201, 하나는 재생(Idempotent-Replayed), 행동 1개
// 어느 경우든 5xx·그 밖의 상태는 결함(race_bad)이다. 성공해 새로 남긴 쓰기 수는 created로 세어 room-check.mjs의 행동 증가와 맞춘다
import http from 'k6/http';
import { check } from 'k6';
import { Counter } from 'k6/metrics';

const pairs = JSON.parse(open('/w/room-seed.json')).pairs;
const B = __ENV.BASE || 'http://host.docker.internal:18300';
if (!/^http:\/\/(127\.0\.0\.1|localhost|host\.docker\.internal):\d+$/.test(B)) {
  throw new Error('BASE는 로컬 주소(http://127.0.0.1·localhost·host.docker.internal:포트)만 받아요: ' + B);
}
const VUS = Number(__ENV.VUS || 20);
if (VUS > pairs.length) throw new Error('짝 호실이 ' + pairs.length + '개뿐이에요');
// 현실 검증과 같은 호실을 쓰지 않게 뒤쪽 호실부터 쓴다
const OFFSET = Number(__ENV.OFFSET ?? pairs.length - VUS);

const CASES = ['start', 'request-close', 'answer-close', 'notes', 'note-close', 'samekey'];
const ok = new Counter('race_ok');
const bad = new Counter('race_bad');
const created = new Counter('created');

export const options = {
  scenarios: { race: { executor: 'constant-vus', vus: VUS, duration: __ENV.DUR || '1m' } },
  tags: { mode: 'race', vus: String(VUS) },
  thresholds: { race_bad: ['count==0'] },
};

const uuid = () => 'xxxxxxxx-xxxx-4xxx-yxxx-xxxxxxxxxxxx'.replace(/[xy]/g, c => { const r = Math.random() * 16 | 0; return (c === 'x' ? r : (r & 3 | 8)).toString(16); });

function req(tok, url, body, key) {
  return {
    method: 'POST',
    url: B + url,
    body: JSON.stringify(body || {}),
    params: {
      headers: { Authorization: 'Bearer ' + tok, 'Content-Type': 'application/json', 'Idempotency-Key': key || uuid() },
      // 지는 쪽의 409는 기대한 결과라 실패율에 넣지 않는다
      responseCallback: http.expectedStatuses(200, 201, 409),
    },
  };
}

function send(r) {
  const res = http.post(r.url, r.body, Object.assign({}, r.params, { tags: { name: 'setup' } }));
  if (res.status < 300) created.add(1);
  return res;
}

const fresh = res => res.status < 300 && !res.headers['Idempotent-Replayed'];
const statuses = rs => rs.map(r => r.status).sort().join(',');

export default function () {
  const p = pairs[OFFSET + __VU - 1];
  const kind = CASES[__ITER % CASES.length];
  // 겨룰 새 수리 건(세입자 등록). note-close·notes·samekey는 처리 중이어야 해서 임대인이 시작해 둔다
  const reg = send(req(p.tenant, `/api/rooms/${p.room}/repair-cases`, { roomPartId: p.part, title: '경합', uploadTickets: ['fake-' + uuid()] }));
  if (reg.status !== 201) {
    bad.add(1, { kind: 'setup' });
    return;
  }
  const id = reg.json('id');
  const at = path => `/api/repair-cases/${id}/${path}`;
  if (kind !== 'start') send(req(p.landlord, at('start')));
  if (kind === 'answer-close') send(req(p.landlord, at('request-close')));

  let pair;
  let expect;
  if (kind === 'start') {
    pair = [req(p.landlord, at('start')), req(p.tenant, at('start'))];
    expect = '200,409';
  } else if (kind === 'request-close') {
    pair = [req(p.landlord, at('request-close')), req(p.tenant, at('request-close'))];
    expect = '200,409';
  } else if (kind === 'answer-close') {
    pair = [req(p.tenant, at('confirm-close')), req(p.tenant, at('not-yet'), { reason: '아직 물이 새요' })];
    expect = '200,409';
  } else if (kind === 'notes') {
    pair = [req(p.landlord, at('progress-notes'), { text: '임대인' }), req(p.tenant, at('progress-notes'), { text: '세입자' })];
    expect = '201,201';
  } else if (kind === 'note-close') {
    pair = [req(p.tenant, at('progress-notes'), { text: '세입자' }), req(p.landlord, at('request-close'))];
    expect = '200,201';
  } else {
    const key = uuid();
    pair = [req(p.tenant, at('progress-notes'), { text: '같은 키' }, key), req(p.tenant, at('progress-notes'), { text: '같은 키' }, key)];
    expect = '201,201';
  }
  pair.forEach(r => { r.params.tags = { name: kind }; });
  const rs = http.batch(pair);
  rs.forEach(r => { if (fresh(r)) created.add(1); });
  let good = statuses(rs) === expect;
  if (kind === 'samekey') good = good && rs.filter(r => r.headers['Idempotent-Replayed']).length === 1;
  (good ? ok : bad).add(1, { kind });
  check(rs, { [kind + ' ' + expect]: () => good });
  if (!good) console.warn(`${kind}: 기대 ${expect}, 받음 ${statuses(rs)} ${rs.map(r => r.status >= 400 ? r.body.slice(0, 80) : '').join(' ')}`);
}
