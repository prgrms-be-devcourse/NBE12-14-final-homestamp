// action·repair 부하 시험 준비(#814). 로컬 전용. 실행법·결과는 같은 폴더 README.md
// 사용: node infra/load/room-seed.mjs <앱 포트> <작업 폴더>  → <작업 폴더>/room-seed.json
//   PAIRS       현실·동시성 검증용 짝 호실 수(임대인·세입자 둘이 연결된 호실, 기본 200)
//   SOLOS       사진 조회 시험용 단독 호실 수(각기 다른 임대인, 기본 0)
//   RUSH_SETS   한계 검증용 혼자 쓰는 호실 묶음 수(몰림 1 + 나눔 SPREAD_ROOMS, 기본 0)
//   NO_REPAIR=1 짝 호실에 처리 중 수리 건을 만들지 않는다(실제 사진 photo.service=jpa로 띄운 앱용)
//   READ_SIZES  읽기 호실의 행동 수(쉼표, 기본 없음. 예: 100,500,1000,2000)
//
// 문자 인증 없이 준비한다: 회원 행은 시험 DB에 직접 넣고, 토큰은 local 고정 키로 만든다(./gradlew localAccessToken, docs/setup.md 7장).
// 세입자 회원에는 확인된 가짜 번호(0109…)를 넣고, 임대인이 그 번호로 호실을 만들면 세입자가 초대 목록에서 연결한다.
// local 문자는 fake라 초대 문자가 실제로 나가지 않는다. 사진은 local의 가짜 사진 구현이라 업로드 표는 아무 값이나 받는다.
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
const PAIRS = Number(process.env.PAIRS ?? 200);
const SOLOS = Number(process.env.SOLOS ?? 0);
if (!Number.isSafeInteger(SOLOS) || SOLOS < 0) throw new Error('SOLOS는 0 이상의 정수예요');
const NO_REPAIR = process.env.NO_REPAIR === '1';
const SPREAD_ROOMS = Number(process.env.SPREAD_ROOMS || 40);
// 한계 검증은 회차마다 새 호실을 쓴다: 같은 호실을 이어 쓰면 기록이 쌓여 요청 하나가 느려져 동시성 효과와 섞인다
const RUSH_SETS = Number(process.env.RUSH_SETS || 0);
const READ_SIZES = (process.env.READ_SIZES ?? '').split(',').filter(Boolean).map(Number);
const CONSENT = process.env.SHARE_CONSENT || 'v1'; // application.yml app.terms.share-consent
const BACK = path.resolve(import.meta.dirname, '../../back');
fs.mkdirSync(workDir, { recursive: true });

// SQL은 표준 입력으로 넘긴다(Windows 명령 줄 길이 제한)
function psql(sql) {
  return execFileSync('docker', ['exec', '-i', PG, 'psql', '-U', 'homestamp', '-d', 'homestamp', '-At', '-v', 'ON_ERROR_STOP=1'], { input: sql, encoding: 'utf8' }).trim();
}

/** 회원 여럿의 토큰을 Gradle 한 번으로 만든다(한 번에 약 3초). UUID는 파일로 넘긴다(Windows 명령 줄 길이 제한). */
function tokens(memberIds) {
  const gradle = path.join(BACK, process.platform === 'win32' ? 'gradlew.bat' : 'gradlew');
  const file = path.join(workDir, 'members.txt');
  fs.writeFileSync(file, memberIds.join('\n'));
  // 경로는 이 스크립트가 받은 작업 폴더다(Windows는 .bat이라 셸로 부른다)
  const out = execSync(`"${gradle}" -q localAccessToken "--args=--file=${file}"`, { cwd: BACK, encoding: 'utf8' });
  const lines = out.trim().split(/\r?\n/).slice(-memberIds.length);
  if (lines.length !== memberIds.length) throw new Error('토큰 수가 회원 수와 달라요');
  return lines;
}

async function call(method, url, tok, body) {
  const headers = { Authorization: `Bearer ${tok}`, 'Content-Type': 'application/json' };
  if (method !== 'GET') headers['Idempotency-Key'] = randomUUID();
  const res = await fetch(BASE + url, { method, headers, body: body === undefined ? undefined : JSON.stringify(body) });
  const text = await res.text();
  if (!res.ok) throw new Error(`${method} ${url} → ${res.status} ${text.slice(0, 200)}`);
  return text ? JSON.parse(text) : null;
}

/** 한 번에 width개씩 나눠 부른다(시드 시간 줄이기). */
async function all(items, fn, width = 8) {
  const out = new Array(items.length);
  let next = 0;
  await Promise.all(
    Array.from({ length: width }, async () => {
      while (next < items.length) {
        const i = next++;
        out[i] = await fn(items[i], i);
      }
    }),
  );
  return out;
}

/** 회원 n명. phones[i]가 있으면 그 번호를 확인된 번호로 넣는다(초대받는 세입자). 약관 동의까지 마친다. */
async function members(n, phones = []) {
  const ids = Array.from({ length: n }, () => randomUUID());
  const rows = ids.map((id, i) =>
    phones[i] ? `('${id}', '${phones[i]}', now(), 'ACTIVE', now(), 0)` : `('${id}', NULL, NULL, 'ACTIVE', now(), 0)`,
  );
  for (let i = 0; i < rows.length; i += 500) {
    psql(`INSERT INTO state.member (id, phone, phone_verified_at, status, created_at, version) VALUES ${rows.slice(i, i + 500).join(',')}`);
  }
  const toks = tokens(ids);
  const out = ids.map((id, i) => ({ id, token: toks[i], phone: phones[i] }));
  await all(out, async m => {
    const me = await call('GET', '/api/me', m.token);
    const pending = me.pendingAcknowledgements ?? [];
    if (pending.length) {
      await call('POST', '/api/me/agreements', m.token, { acknowledgements: pending.map(p => ({ kind: p.kind, textVersion: p.textVersion })) });
    }
  });
  return out;
}

const region = psql('SELECT code FROM state.region WHERE active ORDER BY code LIMIT 1');

/** 호실 + 첫 부위 + 처리 중인 수리 건 하나(진행 기록을 남길 곳). tenant를 주면 그 세입자를 초대·연결한 뒤 수리 건을 만든다. */
async function room(tok, alias, tenant) {
  const body = { side: 'LANDLORD', regionCode: region, alias };
  if (tenant) body.counterpartPhone = tenant.phone;
  const { id } = await call('POST', '/api/rooms', tok, body);
  if (tenant) {
    // 호실을 만들면 번호만 남고(NUMBER_ONLY), 초대는 따로 보낸다
    await call('POST', `/api/rooms/${id}/invite`, tok, { consentVersion: CONSENT });
    const party = psql(`SELECT id FROM state.party WHERE room_record_id = '${id}' AND status = 'INVITED'`);
    const inv = (await call('GET', '/api/invitations', tenant.token)).find(x => x.partyId === party);
    if (!inv) throw new Error('세입자 초대 목록에 호실이 없어요: ' + id);
    await call('POST', `/api/invitations/${inv.partyId}/connect`, tenant.token, { consentVersion: CONSENT, inviteId: inv.inviteId });
  }
  const parts = await call('GET', `/api/rooms/${id}/parts`, tok);
  const list = Array.isArray(parts) ? parts : parts.parts ?? parts.items;
  const part = list[0].id;
  // 실제 사진(photo.service=jpa)에서는 가짜 업로드 표가 422라 NO_REPAIR=1로 수리 건 없이 만든다(photo5.js는 호실·부위만 씀)
  if (NO_REPAIR) return { room: id, part, repair: null };
  const repair = (await call('POST', `/api/rooms/${id}/repair-cases`, tok, { roomPartId: part, title: '누수', uploadTickets: [`fake-${randomUUID()}`] })).id;
  await call('POST', `/api/repair-cases/${repair}/start`, tok);
  return { room: id, part, repair };
}

const solos = [];
if (SOLOS > 0) {
  // 사진은 photo5.js가 실제 업로드로 붙인다. 단독 호실은 초대 없이 준비한다.
  if (!NO_REPAIR) throw new Error('사진 시험의 SOLOS에는 NO_REPAIR=1을 설정하세요');
  const landlords = await members(SOLOS);
  solos.push(...await all(landlords, async (landlord, i) => ({
    ...(await room(landlord.token, `사진${i}`)),
    landlord: landlord.token,
  })));
  console.log(`사진 시험용 단독 호실 ${solos.length}개`);
}

const actions = roomId => Number(psql(`SELECT count(*) FROM record.action WHERE room_record_id = '${roomId}'`));

// 현실·동시성 검증: 임대인·세입자 짝 호실. 세입자 번호는 실제로 쓰지 않는 0109… 범위에서 만든다
const pairs = [];
if (PAIRS > 0) {
  const base = 1000000 + Math.floor(Math.random() * 8000000);
  const phones = Array.from({ length: PAIRS }, (_, i) => '0109' + String(base + i).padStart(7, '0'));
  const people = await members(PAIRS * 2, phones.flatMap(p => [null, p]));
  await all(Array.from({ length: PAIRS }, (_, i) => i), async i => {
    const landlord = people[i * 2];
    const tenant = people[i * 2 + 1];
    pairs[i] = { ...(await room(landlord.token, `짝${i}`, tenant)), landlord: landlord.token, tenant: tenant.token };
  });
  console.log(`짝 호실 ${pairs.length}개(임대인·세입자 연결, 처리 중 수리 건 1)`);
}

// 한계 검증: 묶음 하나 = 몰림 호실 1 + 나눔 호실 SPREAD_ROOMS(한 회원이 혼자 쓰는 호실). room-rush.js는 SET 번호로 묶음을 고른다
const rush = { sets: [] };
if (RUSH_SETS > 0) {
  const [rusher] = await members(1);
  rush.token = rusher.token;
  for (let s = 0; s < RUSH_SETS; s++) {
    const hot = await room(rusher.token, `몰림${s}`);
    const spread = await all(Array.from({ length: SPREAD_ROOMS }, (_, i) => i), i => room(rusher.token, `나눔${s}-${i}`));
    rush.sets.push({ hot, spread });
  }
  console.log(`몰림 시험 묶음 ${rush.sets.length}개(몰림 호실 1 + 나눔 호실 ${SPREAD_ROOMS})`);
}

const read = { rooms: [] };
if (READ_SIZES.length) {
  const [reader] = await members(1);
  read.token = reader.token;
  for (const size of READ_SIZES) {
    const r = await room(reader.token, `읽기${size}`);
    // 행동 수를 진행 기록으로 채운다(한 번에 행동 하나)
    for (let n = actions(r.room); n < size; n++) {
      await call('POST', `/api/repair-cases/${r.repair}/progress-notes`, reader.token, { text: `진행 ${n}` });
    }
    read.rooms.push({ size, actions: actions(r.room), ...r });
    console.log(`읽기 호실: 행동 ${read.rooms.at(-1).actions}개`);
  }
}

fs.writeFileSync(path.join(workDir, 'room-seed.json'), JSON.stringify({ pairs, solos, rush, read }, null, 2));
console.log('→', path.join(workDir, 'room-seed.json'));
