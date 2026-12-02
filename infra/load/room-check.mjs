// 한 호실 몰림(room-rush.js) 뒤 기록이 맞는지 본다(#814). 로컬 전용
// 사용: node infra/load/room-check.mjs <작업 폴더>   (PG_CONTAINER, 기본 hs-load-pg)
// ① room_seq가 1부터 빈틈없이 이어지는가 ② 행동 시각이 room_seq 순서대로 늘어나는가(#804) ③ 같은 회원·같은 키의 행동이 한 줄뿐인가
import { execFileSync } from 'node:child_process';
import fs from 'node:fs';
import path from 'node:path';

const workDir = process.argv[2];
if (!workDir) {
  console.error('사용: node infra/load/room-check.mjs <작업 폴더>');
  process.exit(2);
}
const PG = process.env.PG_CONTAINER || 'hs-load-pg';
const psql = sql => execFileSync('docker', ['exec', PG, 'psql', '-U', 'homestamp', '-d', 'homestamp', '-Atc', sql], { encoding: 'utf8' }).trim();
const { rush } = JSON.parse(fs.readFileSync(path.join(workDir, 'room-seed.json'), 'utf8'));

let bad = 0;
const rooms = rush.sets.flatMap(s => [s.hot, ...s.spread]);
for (const { room } of rooms) {
  const where = `room_record_id = '${room}'`;
  const [n, min, max] = psql(`SELECT count(*), min(room_seq), max(room_seq) FROM record.action WHERE ${where}`).split('|').map(Number);
  const backwards = Number(psql(`SELECT count(*) FROM (SELECT created_at, lag(created_at) OVER (ORDER BY room_seq) AS prev FROM record.action WHERE ${where}) t WHERE created_at <= prev`));
  const dupKeys = Number(psql(`SELECT count(*) FROM (SELECT 1 FROM record.action WHERE ${where} AND idempotency_key IS NOT NULL GROUP BY actor_member_id, idempotency_key HAVING count(*) > 1) t`));
  const gap = !(min === 1 && max - min + 1 === n);
  if (gap || backwards || dupKeys) {
    bad++;
    console.log(`문제: 호실 ${room} 행동 ${n}, room_seq ${min}~${max}${gap ? ' (빈틈)' : ''}, 시각 역순 ${backwards}, 같은 키 중복 ${dupKeys}`);
  }
}
const hot = rush.sets.map(s => psql(`SELECT count(*) FROM record.action WHERE room_record_id = '${s.hot.room}'`)).join(', ');
console.log(`호실 ${rooms.length}개 확인, 묶음별 몰림 호실 행동 ${hot}개, 문제 있는 호실 ${bad}개`);
process.exit(bad ? 1 : 0);
