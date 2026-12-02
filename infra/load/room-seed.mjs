// 한 호실 몰림·등록 뒤 읽기 부하 시험 준비(#814). 로컬 전용. 실행법·결과는 같은 폴더 README.md
// 사용: node infra/load/room-seed.mjs <앱 포트> <작업 폴더>  → <작업 폴더>/room-seed.json
//
// 문자 인증 없이 준비한다: 회원 행은 시험 DB에 직접 넣고, 토큰은 local 고정 키로 만든다(./gradlew localAccessToken, docs/setup.md 7장).
// 상대 없이 혼자 쓰는 호실만 만들어 초대 문자가 생기지 않는다. 사진은 local의 가짜 사진 구현이라 업로드 표는 아무 값이나 받는다.
import { execFileSync, execSync } from 'node:child_process';
import { randomUUID } from 'node:crypto';
import fs from 'node:fs';
import path from 'node:path';

const [port, workDir] = process.argv.slice(2);
if (!/^\d+$/.test(port ?? '') || !workDir) {
  console.error('사용: node infra/load/room-seed.mjs <앱 포트> <작업 폴더>');
  process.exit(2);
}
// 로컬 앱에만 요청한다(운영·외부 주소 금지)
const BASE = `http://127.0.0.1:${port}`;
const PG = process.env.PG_CONTAINER || 'hs-load-pg';
const SPREAD_ROOMS = Number(process.env.SPREAD_ROOMS || 40);
// 회차마다 새 호실을 쓴다: 같은 호실을 이어 쓰면 기록이 쌓여 요청 하나가 느려져 동시성 효과와 섞인다(#814 측정)
const RUSH_SETS = Number(process.env.RUSH_SETS || 8);
const READ_SIZES = (process.env.READ_SIZES ?? '100,500,1000,2000').split(',').filter(Boolean).map(Number);
const BACK = path.resolve(import.meta.dirname, '../../back');

function psql(sql) {
  return execFileSync('docker', ['exec', PG, 'psql', '-U', 'homestamp', '-d', 'homestamp', '-Atc', sql], { encoding: 'utf8' }).trim();
}

function token(memberId) {
  const gradle = path.join(BACK, process.platform === 'win32' ? 'gradlew.bat' : 'gradlew');
  // memberId는 여기서 만든 UUID라 명령 한 줄에 그대로 넣는다(Windows는 .bat이라 셸로 부른다)
  const out = execSync(`"${gradle}" -q localAccessToken --args=${memberId}`, { cwd: BACK, encoding: 'utf8' });
  return out.trim().split(/\r?\n/).pop();
}

async function call(method, url, tok, body) {
  const headers = { Authorization: `Bearer ${tok}`, 'Content-Type': 'application/json' };
  if (method !== 'GET') headers['Idempotency-Key'] = randomUUID();
  const res = await fetch(BASE + url, { method, headers, body: body === undefined ? undefined : JSON.stringify(body) });
  const text = await res.text();
  if (!res.ok) throw new Error(`${method} ${url} → ${res.status} ${text.slice(0, 200)}`);
  return text ? JSON.parse(text) : null;
}

async function member() {
  const id = randomUUID();
  psql(`INSERT INTO state.member (id, status, created_at, version) VALUES ('${id}', 'ACTIVE', now(), 0)`);
  const tok = token(id);
  const me = await call('GET', '/api/me', tok);
  const pending = me.pendingAcknowledgements ?? [];
  if (pending.length) {
    await call('POST', '/api/me/agreements', tok, { acknowledgements: pending.map(p => ({ kind: p.kind, textVersion: p.textVersion })) });
  }
  return { id, token: tok };
}

const region = psql('SELECT code FROM state.region WHERE active ORDER BY code LIMIT 1');

/** 혼자 쓰는 호실 + 첫 부위 + 처리 중인 수리 건 하나(진행 기록을 남길 곳). */
async function room(tok, alias) {
  const { id } = await call('POST', '/api/rooms', tok, { side: 'LANDLORD', regionCode: region, alias });
  const parts = await call('GET', `/api/rooms/${id}/parts`, tok);
  const list = Array.isArray(parts) ? parts : parts.parts ?? parts.items;
  const part = list[0].id;
  const repair = (await call('POST', `/api/rooms/${id}/repair-cases`, tok, { roomPartId: part, title: '누수', uploadTickets: [`fake-${randomUUID()}`] })).id;
  await call('POST', `/api/repair-cases/${repair}/start`, tok);
  return { room: id, part, repair };
}

const actions = roomId => Number(psql(`SELECT count(*) FROM record.action WHERE room_record_id = '${roomId}'`));

const rusher = await member();
// 묶음 하나 = 몰림 호실 1 + 나눔 호실 SPREAD_ROOMS. room-rush.js는 SET 번호로 묶음을 고른다
const sets = [];
for (let s = 0; s < RUSH_SETS; s++) {
  const hot = await room(rusher.token, `몰림${s}`);
  const spread = [];
  for (let i = 0; i < SPREAD_ROOMS; i++) spread.push(await room(rusher.token, `나눔${s}-${i}`));
  sets.push({ hot, spread });
}
console.log(`몰림 시험 묶음 ${sets.length}개(몰림 호실 1 + 나눔 호실 ${SPREAD_ROOMS})`);

const reader = await member();
const read = [];
for (const size of READ_SIZES) {
  const r = await room(reader.token, `읽기${size}`);
  // 행동 수를 진행 기록으로 채운다(한 번에 행동 하나)
  for (let n = actions(r.room); n < size; n++) {
    await call('POST', `/api/repair-cases/${r.repair}/progress-notes`, reader.token, { text: `진행 ${n}` });
  }
  read.push({ size, actions: actions(r.room), ...r });
  console.log(`읽기 호실: 행동 ${read.at(-1).actions}개`);
}

fs.mkdirSync(workDir, { recursive: true });
fs.writeFileSync(path.join(workDir, 'room-seed.json'), JSON.stringify({ rush: { token: rusher.token, sets }, read: { token: reader.token, rooms: read } }, null, 2));
console.log('→', path.join(workDir, 'room-seed.json'));
