// 부하·동시성 시험 뒤 기록이 맞는지 본다(#814). 로컬 전용
// 사용: node infra/load/room-check.mjs <작업 폴더>   (PG_CONTAINER, 기본 hs-load-pg)
// room-seed.json의 모든 호실(짝·몰림·나눔)에서
// ① room_seq가 1부터 빈틈없이 이어지는가 ② 행동 시각이 room_seq 순서대로 늘어나는가(다른 요청이면 앞 행동보다 늦고, 한 요청의 행동끼리는 같은 시각. 05 2장 "시각", #799·#804)
// ③ 같은 회원·같은 키의 행동이 한 줄뿐인가
// 마지막 줄의 "짝 호실 행동 합계"를 시험 전후로 비교하면 room-race.js의 created(성공해 새로 남긴 쓰기 수)와 맞는지 볼 수 있다
import { execFileSync } from 'node:child_process';
import fs from 'node:fs';
import path from 'node:path';

const workDir = process.argv[2];
if (!workDir) {
  console.error('사용: node infra/load/room-check.mjs <작업 폴더>');
  process.exit(2);
}
const PG = process.env.PG_CONTAINER || 'hs-load-pg';
// SQL은 표준 입력으로 넘긴다(Windows 명령 줄 길이 제한)
const psql = sql => execFileSync('docker', ['exec', '-i', PG, 'psql', '-U', 'homestamp', '-d', 'homestamp', '-At', '-v', 'ON_ERROR_STOP=1'], { input: sql, encoding: 'utf8' }).trim();
const seed = JSON.parse(fs.readFileSync(path.join(workDir, 'room-seed.json'), 'utf8'));

const pairRooms = (seed.pairs ?? []).map(p => p.room);
const rushRooms = (seed.rush?.sets ?? []).flatMap(s => [s.hot.room, ...s.spread.map(r => r.room)]);
const rooms = [...pairRooms, ...rushRooms];
if (!rooms.length) {
  console.error('room-seed.json에 확인할 호실이 없어요');
  process.exit(2);
}
// 호실 ID는 시드가 만든 UUID라 그대로 넣는다
const list = ids => ids.map(id => `'${id}'`).join(',');

const problems = psql(`
WITH a AS (
  SELECT room_record_id, room_seq, created_at, actor_member_id, idempotency_key,
         lag(created_at) OVER (PARTITION BY room_record_id ORDER BY room_seq) AS prev,
         request_id, lag(request_id) OVER (PARTITION BY room_record_id ORDER BY room_seq) AS prev_request
  FROM record.action WHERE room_record_id IN (${list(rooms)})
), per_room AS (
  SELECT room_record_id, count(*) AS n, min(room_seq) AS lo, max(room_seq) AS hi,
         count(*) FILTER (WHERE created_at < prev OR (created_at = prev AND request_id IS DISTINCT FROM prev_request)) AS backwards
  FROM a GROUP BY room_record_id
), dup AS (
  SELECT room_record_id, count(*) AS dups FROM (
    SELECT room_record_id FROM a WHERE idempotency_key IS NOT NULL
    GROUP BY room_record_id, actor_member_id, idempotency_key HAVING count(*) > 1) d
  GROUP BY room_record_id
)
SELECT p.room_record_id, p.n, p.lo, p.hi, p.backwards, coalesce(d.dups, 0)
FROM per_room p LEFT JOIN dup d USING (room_record_id)
WHERE p.lo <> 1 OR p.hi - p.lo + 1 <> p.n OR p.backwards > 0 OR coalesce(d.dups, 0) > 0`);

const bad = problems ? problems.split('\n') : [];
for (const line of bad) {
  const [room, n, lo, hi, backwards, dups] = line.split('|');
  console.log(`문제: 호실 ${room} 행동 ${n}, room_seq ${lo}~${hi}, 시각 역순 ${backwards}, 같은 키 중복 ${dups}`);
}
const pairActions = pairRooms.length ? psql(`SELECT count(*) FROM record.action WHERE room_record_id IN (${list(pairRooms)})`) : 0;
console.log(`호실 ${rooms.length}개 확인(짝 ${pairRooms.length}·몰림/나눔 ${rushRooms.length}), 문제 있는 호실 ${bad.length}개, 짝 호실 행동 합계 ${pairActions}`);
process.exit(bad.length ? 1 : 0);
